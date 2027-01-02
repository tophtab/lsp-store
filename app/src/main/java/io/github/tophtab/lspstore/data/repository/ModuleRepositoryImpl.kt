package io.github.tophtab.lspstore.data.repository

import android.content.Context
import io.github.tophtab.lspstore.data.cache.readJsonCache
import io.github.tophtab.lspstore.data.cache.writeJsonCache
import io.github.tophtab.lspstore.data.probe.KeyedMutex
import io.github.tophtab.lspstore.data.remote.ConditionalResponse
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.dto.ModuleListItemDto
import io.github.tophtab.lspstore.data.remote.toDetail
import io.github.tophtab.lspstore.data.remote.toModule
import io.github.tophtab.lspstore.data.remote.toModuleListItem
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

interface ModuleRepository {
    suspend fun getCachedIndex(): List<Module>?

    suspend fun getIndex(force: Boolean = false): List<Module>

    suspend fun revalidateIndex(): List<Module> = getIndex(force = true)

    suspend fun refreshIndexIfNeeded(
        force: Boolean,
        onPartial: (suspend (List<Module>) -> Unit)? = null,
    ): List<Module>

    /**
     * True once this process fetched the catalogue, or the loaded cache is still
     * within the short freshness window for the active source. A screen that finds
     * it true reuses the index without showing a refresh indicator.
     */
    fun hasFetchedIndexThisSession(): Boolean

    suspend fun getDetail(packageName: String): ModuleDetail

    suspend fun getDetail(
        packageName: String,
        force: Boolean,
    ): ModuleDetail = getDetail(packageName)

    suspend fun clearCache()

    fun cacheSizeBytes(): Long
}

class ModuleRepositoryImpl internal constructor(
    private val cacheFile: File,
    private val api: LsposedRepoApi,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val writeDisk: suspend (suspend () -> Unit) -> Unit = { it() },
) : ModuleRepository {
    constructor(context: Context, api: LsposedRepoApi, json: Json) : this(
        File(context.cacheDir, "module_index.json"),
        api,
        json,
    )

    /** Serializes network refreshes; never held while the cache is read for first paint. */
    private val refreshMutex = Mutex()

    /** Serializes in-memory cache state updates and cold-start reads. */
    private val cacheMutex = Mutex()

    /** Serializes disk writes and deletes of module_index.json off [cacheMutex]. */
    private val persistMutex = Mutex()

    /** Persists index snapshots off the UI return path; writes re-check (epoch, revision) under [cacheMutex]. */
    private val cacheWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var pendingWriteJob: Job? = null

    private data class CompletedRefresh(
        val epoch: Long,
        val revision: Long,
        val modules: List<Module>,
    )

    private data class CacheState(
        val modules: List<Module>? = null,
        val dtos: List<ModuleListItemDto>? = null,
        val savedAt: Long = 0,
        val fullSyncedAt: Long = 0,
        val page1Etag: String? = null,
        val fullIndexEtag: String? = null,
        val pageCount: Int = 0,
        val diskSource: Boolean? = null,
        val epoch: Long = 0,
        val revision: Long = 0,
        val refreshedSource: Boolean? = null,
        val completed: Map<Boolean, CompletedRefresh> = emptyMap(),
    )

    private data class IncrementalBase(
        val dtos: List<ModuleListItemDto>,
        val modules: List<Module>,
        val fullSyncedAt: Long,
        val page1Etag: String?,
        val pageCount: Int,
        val watermark: ReleaseSortKey?,
    )

    private sealed interface FetchOutcome {
        data class Unchanged(
            val page1Etag: String?,
            val fullIndexEtag: String?,
            val pageCount: Int,
            val fromPaginated: Boolean,
        ) : FetchOutcome

        data class Incremental(
            val freshDtos: List<ModuleListItemDto>,
            val page1Etag: String?,
            val pageCount: Int,
            val preMappedModules: List<Module>? = null,
        ) : FetchOutcome

        data class Full(
            val dtos: List<ModuleListItemDto>,
            val page1Etag: String?,
            val fullIndexEtag: String? = null,
            val pageCount: Int,
            val fromPaginated: Boolean,
            val preMappedModules: List<Module>? = null,
        ) : FetchOutcome
    }

    /** One immutable snapshot for request tickets, cache clear and successful refreshes. */
    @Volatile private var cacheState = CacheState()

    /**
     * Reads the last saved index without touching the network. Used by screens to
     * paint their cached content immediately, before a background refresh.
     */
    override suspend fun getCachedIndex(): List<Module>? {
        cacheState.modules?.let { return it }
        return cacheMutex.withLock {
            cacheState.modules?.let { return@withLock it }
            readCache()?.let { cache ->
                val modules = mapModules(cache.modules)
                cacheState =
                    cacheState.copy(
                        modules = modules,
                        dtos = cache.modules,
                        savedAt = cache.savedAt,
                        fullSyncedAt = cache.fullSyncedAt,
                        page1Etag = cache.page1Etag,
                        fullIndexEtag = cache.fullIndexEtag,
                        pageCount = cache.pageCount,
                        diskSource = cache.source,
                    )
                return@withLock modules
            }
            null
        }
    }

    override suspend fun getIndex(force: Boolean): List<Module> {
        val ticket = cacheState
        val source = api.awaitPrefersFullIndex()
        var writeJob: Job? = null
        val modules =
            refreshMutex.withLock {
                completedSince(ticket, source)?.let { return@withLock it }
                val now = clock()
                val current = cacheState
                val sourceMatches =
                    (current.refreshedSource == null && (current.diskSource == null || current.diskSource == source)) ||
                        current.refreshedSource == source
                current.modules?.let {
                    if (!force && sourceMatches && now - current.savedAt in 0 until TTL_MILLIS) return@withLock it
                }

                var stale: List<Module>? = if (!force) current.modules else null
                if (!force && current.modules == null) {
                    getCachedIndex()?.let { modules ->
                        val loaded = cacheState
                        val loadedSourceMatches = loaded.diskSource == null || loaded.diskSource == source
                        if (loadedSourceMatches && now - loaded.savedAt in 0 until TTL_MILLIS) return@withLock modules
                        stale = modules
                    }
                }

                try {
                    val (fetched, job) = fetchAndCache(source, ticket.epoch, allowIncremental = !force)
                    writeJob = job
                    fetched
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    // An ordinary read keeps stale content; forced refreshes report
                    // failures so the worker can retry. A stale fallback is never
                    // counted as a successful refresh for waiting callers.
                    stale ?: throw error
                }
            }
        writeJob?.join()
        return modules
    }

    /**
     * Revalidates the index against the network for periodic background checks:
     * loads cached disk metadata on cold starts, uses ETag/watermark incremental
     * sync within the calibration window, bypasses local HTTP cache, propagates
     * network errors for WorkManager retry, and awaits disk persistence.
     */
    override suspend fun revalidateIndex(): List<Module> {
        val ticket = cacheState
        val source = api.awaitPrefersFullIndex()
        var writeJob: Job? = null
        val modules =
            refreshMutex.withLock {
                completedSince(ticket, source)?.let { return@withLock it }
                if (cacheState.modules == null) getCachedIndex()
                val (fetched, job) =
                    fetchAndCache(
                        source = source,
                        epoch = ticket.epoch,
                        allowIncremental = true,
                        forceNetwork = true,
                    )
                writeJob = job
                fetched
            }
        writeJob?.join()
        return modules
    }

    /**
     * Refreshes the index unless this process already refreshed it or the cached
     * index is still within the short freshness window. Non-forced refreshes on
     * the official paginated source use ETag/watermark incremental sync; multi-page
     * refreshes stream partial snapshots to [onPartial] as pages arrive.
     */
    override suspend fun refreshIndexIfNeeded(
        force: Boolean,
        onPartial: (suspend (List<Module>) -> Unit)?,
    ): List<Module> {
        val ticket = cacheState
        val source = api.awaitPrefersFullIndex()
        return refreshMutex.withLock {
            completedSince(ticket, source)?.let { return@withLock it }
            val now = clock()
            if (!force) {
                if (cacheState.modules == null) getCachedIndex()
                val current = cacheState
                if (current.refreshedSource == source || isRecentlySynced(current, source, now)) {
                    current.modules?.let { return@withLock it }
                }
            }
            fetchAndCache(
                source = source,
                epoch = ticket.epoch,
                allowIncremental = !force,
                onPartial = onPartial,
            ).first
        }
    }

    override fun hasFetchedIndexThisSession(): Boolean {
        val current = cacheState
        val source = api.prefersFullIndex()
        return current.refreshedSource == source || isRecentlySynced(current, source, clock())
    }

    private data class CachedDetail(
        val detail: ModuleDetail,
        val cachedAt: Long,
        val etag: String? = null,
    )

    private data class CompletedDetail(
        val epoch: Long,
        val revision: Long,
        val detail: ModuleDetail,
    )

    private val detailLocks = KeyedMutex<String>()

    private val detailCache =
        object : LinkedHashMap<String, CachedDetail>(DETAIL_CACHE_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDetail>): Boolean = size > DETAIL_CACHE_ENTRIES
        }

    private val completedDetails =
        object : LinkedHashMap<String, CompletedDetail>(DETAIL_CACHE_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompletedDetail>): Boolean = size > DETAIL_CACHE_ENTRIES
        }

    private var detailRevision = 0L

    override suspend fun getDetail(packageName: String): ModuleDetail = getDetail(packageName, force = false)

    override suspend fun getDetail(
        packageName: String,
        force: Boolean,
    ): ModuleDetail {
        val now = clock()
        val ticketEpoch: Long
        val ticketRevision: Long
        synchronized(detailCache) {
            if (!force) {
                detailCache[packageName]?.takeIf { now - it.cachedAt in 0 until DETAIL_TTL_MILLIS }?.let {
                    return it.detail
                }
            }
            ticketEpoch = cacheState.epoch
            ticketRevision = detailRevision
        }
        return detailLocks.withLock(packageName) {
            val existing: CachedDetail?
            synchronized(detailCache) {
                completedDetails[packageName]
                    ?.takeIf { it.epoch == ticketEpoch && it.revision > ticketRevision }
                    ?.let { return@withLock it.detail }
                val cached = detailCache[packageName]
                if (!force && cached != null && clock() - cached.cachedAt in 0 until DETAIL_TTL_MILLIS) {
                    return@withLock cached.detail
                }
                existing = cached
            }
            val (detail, etag) =
                withContext(Dispatchers.IO) {
                    when (
                        val response =
                            api.moduleDetailConditional(
                                packageName = packageName,
                                forceNetwork = force,
                                ifNoneMatch = existing?.etag,
                            )
                    ) {
                        is ConditionalResponse.NotModified -> {
                            if (existing != null) {
                                existing.detail to (response.etag ?: existing.etag)
                            } else {
                                when (
                                    val fallback =
                                        api.moduleDetailConditional(
                                            packageName = packageName,
                                            forceNetwork = force,
                                            ifNoneMatch = null,
                                        )
                                ) {
                                    is ConditionalResponse.Modified -> fallback.value.toDetail() to fallback.etag
                                    is ConditionalResponse.NotModified -> throw HttpStatusException(304)
                                }
                            }
                        }

                        is ConditionalResponse.Modified -> {
                            response.value.toDetail() to response.etag
                        }
                    }
                }
            val fetchedAt = clock()
            synchronized(detailCache) {
                if (cacheState.epoch == ticketEpoch) {
                    detailCache[packageName] = CachedDetail(detail, fetchedAt, etag)
                }
                val revision = ++detailRevision
                completedDetails[packageName] = CompletedDetail(ticketEpoch, revision, detail)
            }
            detail
        }
    }

    override suspend fun clearCache() {
        val clearedEpoch: Long
        val writeToCancel: Job?
        cacheMutex.withLock {
            val current = cacheState
            clearedEpoch = current.epoch + 1
            cacheState = CacheState(epoch = clearedEpoch, revision = current.revision)
            writeToCancel = pendingWriteJob
            pendingWriteJob = null
            synchronized(detailCache) {
                detailCache.clear()
                completedDetails.clear()
            }
        }
        writeToCancel?.cancel()
        withContext(Dispatchers.IO) {
            api.clearHttpCache()
            persistMutex.withLock {
                val shouldDelete =
                    cacheMutex.withLock {
                        cacheState.epoch == clearedEpoch && cacheState.modules == null
                    }
                if (shouldDelete) {
                    runCatchingCancellable { cacheFile.delete() }
                }
            }
        }
    }

    internal suspend fun awaitPendingWrite() {
        pendingWriteJob?.join()
    }

    internal fun inFlightDetailLockCount(): Int = detailLocks.size

    override fun cacheSizeBytes(): Long = runCatching { if (cacheFile.exists()) cacheFile.length() else 0L }.getOrDefault(0L)

    private fun isRecentlySynced(
        state: CacheState,
        source: Boolean,
        now: Long,
    ): Boolean =
        state.modules != null &&
            state.diskSource == source &&
            now - state.savedAt in 0 until FRESH_COOLDOWN_MILLIS

    private fun incrementalBase(
        state: CacheState,
        now: Long,
    ): IncrementalBase? {
        val dtos = state.dtos?.takeIf { it.isNotEmpty() } ?: return null
        val modules = state.modules?.takeIf { it.isNotEmpty() } ?: return null
        if (state.diskSource != false) return null
        if (state.fullSyncedAt <= 0L || now - state.fullSyncedAt !in 0 until FULL_SYNC_INTERVAL_MILLIS) return null
        val watermark = dtos.mapNotNull(::releaseSortKey).maxOrNull()
        if (state.page1Etag == null && watermark == null) return null
        return IncrementalBase(
            dtos = dtos,
            modules = modules,
            fullSyncedAt = state.fullSyncedAt,
            page1Etag = state.page1Etag,
            pageCount = state.pageCount,
            watermark = watermark,
        )
    }

    private fun fullIndexRevalidationEtag(
        state: CacheState,
        now: Long,
    ): String? {
        if (state.dtos.isNullOrEmpty() || state.modules.isNullOrEmpty()) return null
        if (state.diskSource != true) return null
        if (state.fullSyncedAt <= 0L || now - state.fullSyncedAt !in 0 until FULL_SYNC_INTERVAL_MILLIS) return null
        return state.fullIndexEtag
    }

    /** Caller must hold [refreshMutex]. */
    private suspend fun fetchAndCache(
        source: Boolean,
        epoch: Long,
        allowIncremental: Boolean,
        forceNetwork: Boolean = !allowIncremental,
        onPartial: (suspend (List<Module>) -> Unit)? = null,
    ): Pair<List<Module>, Job?> {
        val now = clock()
        val currentState = cacheState
        val existingModules = currentState.modules
        val base = if (allowIncremental && !source) incrementalBase(currentState, now) else null
        val fullIndexEtag = if (allowIncremental && source) fullIndexRevalidationEtag(currentState, now) else null
        val outcome =
            fetchAll(
                prefersFullIndex = source,
                base = base,
                fullIndexEtag = fullIndexEtag,
                existingModules = existingModules,
                onPartial = onPartial,
                forceNetwork = forceNetwork,
            )
        val dtos: List<ModuleListItemDto>
        val modules: List<Module>
        val fullSyncedAt: Long
        val page1Etag: String?
        val cachedFullIndexEtag: String?
        val pageCount: Int
        val actualSource: Boolean
        when (outcome) {
            is FetchOutcome.Unchanged -> {
                if (outcome.fromPaginated) {
                    dtos = base!!.dtos
                    modules = base.modules
                    fullSyncedAt = base.fullSyncedAt
                    page1Etag = outcome.page1Etag
                    cachedFullIndexEtag = null
                    pageCount = outcome.pageCount
                    actualSource = false
                } else {
                    dtos = currentState.dtos!!
                    modules = currentState.modules!!
                    fullSyncedAt = currentState.fullSyncedAt
                    page1Etag = null
                    cachedFullIndexEtag = outcome.fullIndexEtag
                    pageCount = 0
                    actualSource = true
                }
            }

            is FetchOutcome.Incremental -> {
                val freshNames = outcome.freshDtos.mapTo(HashSet(outcome.freshDtos.size)) { it.name }
                dtos = outcome.freshDtos + base!!.dtos.filterNot { it.name in freshNames }
                val freshModules = outcome.preMappedModules ?: mapModules(outcome.freshDtos)
                modules = freshModules + base.modules.filterNot { it.packageName in freshNames }
                fullSyncedAt = base.fullSyncedAt
                page1Etag = outcome.page1Etag
                cachedFullIndexEtag = null
                pageCount = outcome.pageCount
                actualSource = false
            }

            is FetchOutcome.Full -> {
                dtos = outcome.dtos
                modules = outcome.preMappedModules ?: mapModules(dtos)
                actualSource = !outcome.fromPaginated
                fullSyncedAt = if (actualSource == source) now else 0L
                page1Etag = outcome.page1Etag
                cachedFullIndexEtag = outcome.fullIndexEtag
                pageCount = outcome.pageCount
            }
        }
        var writeJob: Job? = null
        cacheMutex.withLock {
            // A clear invalidates every request started before it, even one
            // that was still waiting for the refresh mutex.
            val valid = cacheState.epoch == epoch
            val current = cacheState
            val revision = current.revision + 1
            cacheState =
                current.copy(
                    modules = if (valid) modules else current.modules,
                    dtos = if (valid) dtos else current.dtos,
                    savedAt = if (valid) now else current.savedAt,
                    fullSyncedAt = if (valid) fullSyncedAt else current.fullSyncedAt,
                    page1Etag = if (valid) page1Etag else current.page1Etag,
                    fullIndexEtag = if (valid) cachedFullIndexEtag else current.fullIndexEtag,
                    pageCount = if (valid) pageCount else current.pageCount,
                    diskSource = if (valid) actualSource else current.diskSource,
                    refreshedSource = if (valid) actualSource else current.refreshedSource,
                    revision = revision,
                    completed =
                        if (actualSource == source) {
                            current.completed + (source to CompletedRefresh(epoch, revision, modules))
                        } else {
                            current.completed
                        },
                )
            if (valid && outcome !is FetchOutcome.Unchanged) {
                val payload =
                    IndexCache(
                        savedAt = now,
                        modules = dtos,
                        fullSyncedAt = fullSyncedAt,
                        page1Etag = page1Etag,
                        fullIndexEtag = cachedFullIndexEtag,
                        pageCount = pageCount,
                        source = actualSource,
                    )
                writeJob =
                    cacheWriteScope.launch {
                        persistMutex.withLock {
                            val stillCurrent =
                                cacheMutex.withLock {
                                    cacheState.epoch == epoch && cacheState.revision == revision
                                }
                            if (stillCurrent) {
                                writeCache(payload)
                            }
                        }
                    }
                pendingWriteJob = writeJob
            }
        }
        return modules to writeJob
    }

    /** Only callers that started before this source completed can share that result. */
    private fun completedSince(
        ticket: CacheState,
        source: Boolean,
    ): List<Module>? {
        val current = cacheState
        return current.completed[source]
            ?.takeIf {
                it.epoch == ticket.epoch && it.revision > ticket.revision
            }?.modules
    }

    private suspend fun mapModules(dtos: List<ModuleListItemDto>): List<Module> =
        withContext(Dispatchers.Default) {
            dtos.map { it.toModule() }.distinctBy { it.packageName }
        }

    /**
     * The paginated module-list endpoint is the default: the official host serves it in
     * real time, and updates are computed from this index, so a stale catalogue would
     * hide fresh releases. The single-file `modules.json` is the fallback — one request
     * instead of ~60, but only the backup host serves it and its publishers mirror a
     * deployment that is several days old.
     *
     * A user who pinned the backup host overrules that default: pinning it means the
     * official CDN does not reach them, and the backup has no paginated list at all, so
     * the choice is only meaningful as "take the older single file".
     *
     * The first page doubles as the cheap probe: when the paginated endpoint is
     * unreachable the failure costs one request, not one per page.
     */
    private suspend fun fetchAll(
        prefersFullIndex: Boolean,
        base: IncrementalBase?,
        fullIndexEtag: String?,
        existingModules: List<Module>?,
        onPartial: (suspend (List<Module>) -> Unit)?,
        forceNetwork: Boolean,
    ): FetchOutcome {
        val primary: suspend () -> FetchOutcome =
            if (prefersFullIndex) {
                { fetchFullIndex(forceNetwork, fullIndexEtag) }
            } else {
                { fetchPaginated(base, existingModules, onPartial, forceNetwork) }
            }
        val fallback: suspend () -> FetchOutcome =
            if (prefersFullIndex) {
                { fetchPaginated(base = null, existingModules = existingModules, onPartial = onPartial, forceNetwork = forceNetwork) }
            } else {
                { fetchFullIndex(forceNetwork, ifNoneMatch = null) }
            }
        return try {
            primary()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (firstError: Throwable) {
            try {
                fallback()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (secondError: Throwable) {
                secondError.addSuppressed(firstError)
                throw secondError
            }
        }
    }

    private suspend fun fetchFullIndex(
        forceNetwork: Boolean,
        ifNoneMatch: String? = null,
    ): FetchOutcome =
        when (val result = api.fullModuleIndex(forceNetwork, ifNoneMatch)) {
            is ConditionalResponse.NotModified -> {
                FetchOutcome.Unchanged(
                    page1Etag = null,
                    fullIndexEtag = result.etag ?: ifNoneMatch,
                    pageCount = 0,
                    fromPaginated = false,
                )
            }

            is ConditionalResponse.Modified -> {
                if (ifNoneMatch != null && result.etag != null && result.etag == ifNoneMatch) {
                    FetchOutcome.Unchanged(
                        page1Etag = null,
                        fullIndexEtag = result.etag,
                        pageCount = 0,
                        fromPaginated = false,
                    )
                } else {
                    val dtos =
                        result.value
                            .filter { it.name.isNotBlank() }
                            .map { it.toModuleListItem() }
                            .distinctBy { it.name }
                    FetchOutcome.Full(
                        dtos = dtos,
                        page1Etag = null,
                        fullIndexEtag = result.etag,
                        pageCount = 0,
                        fromPaginated = false,
                    )
                }
            }
        }

    /**
     * The official `module-list/{page}.json` pages are sorted strictly by
     * `latestReleaseTime` descending, then `latestBetaReleaseTime` descending.
     * When [base] is present, page 1's ETag can short-circuit an unchanged repo
     * in a single request, and otherwise pagination stops once the page tail
     * drops strictly below the cached release watermark.
     */
    private suspend fun fetchPaginated(
        base: IncrementalBase?,
        existingModules: List<Module>?,
        onPartial: (suspend (List<Module>) -> Unit)?,
        forceNetwork: Boolean,
    ): FetchOutcome {
        val first =
            when (val result = api.moduleListPage(1, forceNetwork, ifNoneMatch = base?.page1Etag)) {
                is ConditionalResponse.NotModified -> {
                    return FetchOutcome.Unchanged(
                        page1Etag = result.etag ?: base?.page1Etag,
                        fullIndexEtag = null,
                        pageCount = base!!.pageCount,
                        fromPaginated = true,
                    )
                }

                is ConditionalResponse.Modified -> {
                    result
                }
            }
        val rawPageCount = first.value.pageCount
        if (rawPageCount > MAX_PAGINATED_PAGES) {
            throw IOException("Paginated module list pageCount $rawPageCount exceeds maximum $MAX_PAGINATED_PAGES")
        }
        val pageCount = rawPageCount.coerceAtLeast(1)

        if (base != null && first.etag != null && first.etag == base.page1Etag && pageCount == base.pageCount) {
            return FetchOutcome.Unchanged(
                page1Etag = first.etag,
                fullIndexEtag = null,
                pageCount = pageCount,
                fromPaginated = true,
            )
        }

        val items = mutableListOf<ModuleListItemDto>().apply { addAll(first.value.modules) }
        if (pageCount <= 1) {
            return FetchOutcome.Full(cleanDtos(items), first.etag, pageCount = pageCount, fromPaginated = true)
        }

        val watermark = base?.watermark
        val firstTail =
            if (watermark != null && first.value.modules.isNotEmpty()) {
                tailSortKey(first.value.modules.last())
            } else {
                null
            }
        if (watermark != null && firstTail != null && firstTail < watermark) {
            return FetchOutcome.Incremental(cleanDtos(items), first.etag, pageCount)
        }

        return streamRemainingPages(pageCount, first.value.modules, existingModules, onPartial) { onPage ->
            if (watermark != null && first.value.modules.isNotEmpty()) {
                var lastPage = 1
                var lastTail = firstTail
                val maxProbePage = minOf(pageCount, MAX_INCREMENTAL_PAGES)
                while (lastPage < maxProbePage && lastTail != null && lastTail >= watermark) {
                    val batchEnd = minOf(lastPage + INCREMENTAL_BATCH_SIZE, maxProbePage)
                    val pages = fetchPageRange(lastPage + 1, batchEnd, forceNetwork, onPage)
                    var passedWatermark = false
                    for (pageModules in pages) {
                        items.addAll(pageModules)
                        val tail = pageModules.lastOrNull()?.let(::tailSortKey)
                        lastTail = tail
                        if (tail != null && tail < watermark) passedWatermark = true
                    }
                    lastPage = batchEnd
                    if (passedWatermark) {
                        return@streamRemainingPages if (lastPage >= pageCount) {
                            FetchOutcome.Full(cleanDtos(items), first.etag, pageCount = pageCount, fromPaginated = true)
                        } else {
                            FetchOutcome.Incremental(cleanDtos(items), first.etag, pageCount)
                        }
                    }
                }
                if (lastPage < pageCount) {
                    fetchPageRange(lastPage + 1, pageCount, forceNetwork, onPage).forEach { items.addAll(it) }
                }
                FetchOutcome.Full(cleanDtos(items), first.etag, pageCount = pageCount, fromPaginated = true)
            } else {
                fetchPageRange(2, pageCount, forceNetwork, onPage).forEach { items.addAll(it) }
                FetchOutcome.Full(cleanDtos(items), first.etag, pageCount = pageCount, fromPaginated = true)
            }
        }
    }

    private suspend fun streamRemainingPages(
        pageCount: Int,
        page1Dtos: List<ModuleListItemDto>,
        existingModules: List<Module>?,
        onPartial: (suspend (List<Module>) -> Unit)?,
        fetchRemaining: suspend (onPage: (suspend (Int, List<ModuleListItemDto>) -> Unit)?) -> FetchOutcome,
    ): FetchOutcome {
        if (onPartial == null) return fetchRemaining(null)
        val emitter = PartialPageEmitter(pageCount, existingModules, onPartial)
        return coroutineScope {
            // Emit page 1 right away while remaining pages start downloading in parallel.
            val page1Done =
                launch {
                    emitter.record(1, page1Dtos, notify = false)
                    emitter.emitIfChanged()
                }
            val streamJob =
                launch {
                    page1Done.join()
                    emitter.run()
                }
            val outcome =
                fetchRemaining { page, dtos ->
                    emitter.record(page, dtos, notify = true)
                }
            page1Done.join()
            streamJob.cancelAndJoin()
            val mapped = emitter.collectMapped()
            when (outcome) {
                is FetchOutcome.Full -> outcome.copy(preMappedModules = mapped)
                is FetchOutcome.Incremental -> outcome.copy(preMappedModules = mapped)
                is FetchOutcome.Unchanged -> outcome
            }
        }
    }

    private suspend fun fetchPageRange(
        startPage: Int,
        endPage: Int,
        forceNetwork: Boolean,
        onPage: (suspend (Int, List<ModuleListItemDto>) -> Unit)? = null,
    ): List<List<ModuleListItemDto>> {
        val count = endPage - startPage + 1
        if (count <= 0) return emptyList()
        val results = arrayOfNulls<List<ModuleListItemDto>>(count)
        val nextPage = AtomicInteger(startPage)
        val workerCount = minOf(MAX_CONCURRENT_PAGES, count)
        coroutineScope {
            repeat(workerCount) {
                launch(Dispatchers.IO) {
                    while (true) {
                        val page = nextPage.getAndIncrement()
                        if (page > endPage) break
                        val modules = api.moduleList(page, forceNetwork).modules
                        results[page - startPage] = modules
                        onPage?.invoke(page, modules)
                    }
                }
            }
        }
        return results.map { it.orEmpty() }
    }

    /**
     * Merges freshly fetched pages onto the cached catalogue and coalesces rapid arrivals
     * through a conflated channel so network pagination never blocks on UI recomputation.
     */
    private class PartialPageEmitter(
        pageCount: Int,
        private val existingModules: List<Module>?,
        private val deliver: suspend (List<Module>) -> Unit,
    ) {
        private val pages = arrayOfNulls<List<Module>>(pageCount)
        private val lock = Any()
        private var version = 0
        private var emittedVersion = 0
        private val signals = Channel<Unit>(Channel.CONFLATED)

        suspend fun record(
            page: Int,
            dtos: List<ModuleListItemDto>,
            notify: Boolean,
        ) {
            if (dtos.isEmpty() || page !in 1..pages.size) return
            val mapped =
                withContext(Dispatchers.Default) {
                    dtos
                        .asSequence()
                        .filter { it.name.isNotBlank() }
                        .map { it.toModule() }
                        .distinctBy { it.packageName }
                        .toList()
                }
            if (mapped.isEmpty()) return
            synchronized(lock) {
                pages[page - 1] = mapped
                version++
            }
            if (notify) signals.trySend(Unit)
        }

        suspend fun emitIfChanged() {
            val received =
                synchronized(lock) {
                    if (version == emittedVersion) return
                    emittedVersion = version
                    pages.filterNotNull()
                }
            if (received.isEmpty()) return
            val totalFresh = received.sumOf { it.size }
            val seen = HashSet<String>(totalFresh)
            val fresh = ArrayList<Module>(totalFresh)
            for (page in received) {
                for (module in page) {
                    if (seen.add(module.packageName)) fresh += module
                }
            }
            val snapshot =
                if (existingModules.isNullOrEmpty()) {
                    fresh
                } else {
                    ArrayList<Module>(fresh.size + existingModules.size).apply {
                        addAll(fresh)
                        for (module in existingModules) {
                            if (module.packageName !in seen) add(module)
                        }
                    }
                }
            if (snapshot.isNotEmpty()) deliver(snapshot)
        }

        suspend fun run() {
            for (ignored in signals) {
                emitIfChanged()
            }
        }

        fun collectMapped(): List<Module> {
            val received = synchronized(lock) { pages.filterNotNull() }
            if (received.isEmpty()) return emptyList()
            val total = received.sumOf { it.size }
            val seen = HashSet<String>(total)
            val result = ArrayList<Module>(total)
            for (page in received) {
                for (module in page) {
                    if (seen.add(module.packageName)) result += module
                }
            }
            return result
        }
    }

    private fun cleanDtos(items: List<ModuleListItemDto>): List<ModuleListItemDto> = items.filter { it.name.isNotBlank() }.distinctBy { it.name }

    private suspend fun readCache(): IndexCache? = readJsonCache(cacheFile, json, IndexCache.serializer())

    private suspend fun writeCache(cache: IndexCache) =
        writeDisk {
            writeJsonCache(cacheFile, json, IndexCache.serializer(), cache)
        }

    private data class ReleaseSortKey(
        val releaseTime: String,
        val betaReleaseTime: String,
    ) : Comparable<ReleaseSortKey> {
        override fun compareTo(other: ReleaseSortKey): Int {
            val primary = releaseTime.compareTo(other.releaseTime)
            return if (primary != 0) primary else betaReleaseTime.compareTo(other.betaReleaseTime)
        }
    }

    private fun releaseSortKey(dto: ModuleListItemDto): ReleaseSortKey? {
        val release = dto.latestReleaseTime?.trim().orEmpty()
        if (release.isEmpty() || release <= EPOCH_ISO) return null
        return ReleaseSortKey(release, dto.latestBetaReleaseTime?.trim().orEmpty())
    }

    private fun tailSortKey(dto: ModuleListItemDto): ReleaseSortKey? {
        val release = dto.latestReleaseTime?.trim().orEmpty()
        if (release.isEmpty()) return null
        return ReleaseSortKey(release, dto.latestBetaReleaseTime?.trim().orEmpty())
    }

    internal companion object {
        // Measured against modules.lsposed.org (59 pages, ~2-3 releases/hour, ~69/day, ~190/3d, ~322/7d):
        // 5 min skips back-to-back reopen churn without hiding fresh releases; 72 h full calibration keeps
        // daily visits on 1-4 page incremental fetches while catching rare deep-page beta/metadata drift.
        private const val FRESH_COOLDOWN_MILLIS = 5 * 60 * 1000L
        private const val TTL_MILLIS = 6 * 60 * 60 * 1000L
        private const val FULL_SYNC_INTERVAL_MILLIS = 72 * 60 * 60 * 1000L
        private const val DETAIL_TTL_MILLIS = 2 * 60 * 1000L
        private const val DETAIL_CACHE_ENTRIES = 24
        private const val MAX_CONCURRENT_PAGES = 20
        internal const val MAX_PAGINATED_PAGES = 200
        private const val INCREMENTAL_BATCH_SIZE = 3
        private const val MAX_INCREMENTAL_PAGES = 12
        private const val EPOCH_ISO = "1970-01-01T00:00:00Z"
    }
}

@Serializable
private data class IndexCache(
    val savedAt: Long = 0,
    val modules: List<ModuleListItemDto> = emptyList(),
    val fullSyncedAt: Long = 0,
    val page1Etag: String? = null,
    val fullIndexEtag: String? = null,
    val pageCount: Int = 0,
    val source: Boolean? = null,
)
