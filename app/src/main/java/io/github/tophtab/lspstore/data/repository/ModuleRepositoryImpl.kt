@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.tophtab.lspstore.data.repository

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
import io.github.tophtab.lspstore.data.remote.dto.ModuleListItemDto
import io.github.tophtab.lspstore.data.remote.toDetail
import io.github.tophtab.lspstore.data.remote.toModule
import io.github.tophtab.lspstore.data.remote.toModuleListItem
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.coroutines.cancellation.CancellationException

interface ModuleRepository {
    suspend fun getCachedIndex(): List<Module>?
    suspend fun getIndex(force: Boolean = false): List<Module>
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
    suspend fun getDetail(packageName: String, force: Boolean): ModuleDetail = getDetail(packageName)
    suspend fun clearCache()
    fun cacheSizeBytes(): Long
}

class ModuleRepositoryImpl internal constructor(
    private val cacheFile: File,
    private val api: LsposedRepoApi,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
) : ModuleRepository {
    constructor(context: Context, api: LsposedRepoApi, json: Json) : this(
        File(context.cacheDir, "module_index.json"), api, json,
    )

    /** Serializes network refreshes; never held while the cache is read for first paint. */
    private val refreshMutex = Mutex()

    /** Serializes the on-disk cache read/write. */
    private val cacheMutex = Mutex()

    /** Persists index snapshots off the UI return path; writes re-check (epoch, revision) under [cacheMutex]. */
    private val cacheWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var pendingWriteJob: Job? = null

    private data class CompletedRefresh(val epoch: Long, val revision: Long, val modules: List<Module>)
    private data class CacheState(
        val modules: List<Module>? = null,
        val dtos: List<ModuleListItemDto>? = null,
        val savedAt: Long = 0,
        val fullSyncedAt: Long = 0,
        val page1Etag: String? = null,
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
        data class Unchanged(val page1Etag: String?, val pageCount: Int) : FetchOutcome
        data class Incremental(
            val freshDtos: List<ModuleListItemDto>,
            val page1Etag: String?,
            val pageCount: Int,
        ) : FetchOutcome
        data class Full(
            val dtos: List<ModuleListItemDto>,
            val page1Etag: String?,
            val pageCount: Int,
            val fromPaginated: Boolean,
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
                cacheState = cacheState.copy(
                    modules = modules,
                    dtos = cache.modules,
                    savedAt = cache.savedAt,
                    fullSyncedAt = cache.fullSyncedAt,
                    page1Etag = cache.page1Etag,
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
        return refreshMutex.withLock {
            completedSince(ticket, source)?.let { return@withLock it }
            val now = clock()
            val current = cacheState
            val sourceMatches = (current.refreshedSource == null && (current.diskSource == null || current.diskSource == source)) ||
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
                fetchAndCache(source, ticket.epoch, allowIncremental = !force, awaitPersist = true)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                // An ordinary read keeps stale content; forced refreshes report
                // failures so the worker can retry. A stale fallback is never
                // counted as a successful refresh for waiting callers.
                stale ?: throw error
            }
        }
    }

    /**
     * Refreshes the index unless this process already refreshed it or the cached
     * index is still within the short freshness window. Non-forced refreshes on
     * the official paginated source use ETag/watermark incremental sync; multi-page
     * full refreshes invoke [onPartial] as soon as page 1 arrives.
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
                awaitPersist = false,
                onPartial = onPartial,
            )
        }
    }

    override fun hasFetchedIndexThisSession(): Boolean {
        val current = cacheState
        val source = api.prefersFullIndex()
        return current.refreshedSource == source || isRecentlySynced(current, source, clock())
    }

    private data class CachedDetail(val detail: ModuleDetail, val cachedAt: Long)

    private val detailCache = object : LinkedHashMap<String, CachedDetail>(DETAIL_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDetail>): Boolean =
            size > DETAIL_CACHE_ENTRIES
    }

    override suspend fun getDetail(packageName: String): ModuleDetail = getDetail(packageName, force = false)

    override suspend fun getDetail(packageName: String, force: Boolean): ModuleDetail {
        if (!force) {
            val now = clock()
            synchronized(detailCache) {
                detailCache[packageName]?.takeIf { now - it.cachedAt in 0 until DETAIL_TTL_MILLIS }?.let {
                    return it.detail
                }
            }
        }
        val fetched = withContext(Dispatchers.IO) { api.moduleDetail(packageName, forceNetwork = force).toDetail() }
        synchronized(detailCache) {
            detailCache[packageName] = CachedDetail(fetched, clock())
        }
        return fetched
    }

    override suspend fun clearCache() = cacheMutex.withLock {
        val current = cacheState
        cacheState = CacheState(epoch = current.epoch + 1, revision = current.revision)
        pendingWriteJob?.cancel()
        pendingWriteJob = null
        synchronized(detailCache) { detailCache.clear() }
        withContext(Dispatchers.IO) {
            api.clearHttpCache()
            runCatchingCancellable { cacheFile.delete() }
        }
        Unit
    }

    internal suspend fun awaitPendingWrite() {
        pendingWriteJob?.join()
    }

    override fun cacheSizeBytes(): Long = runCatching { if (cacheFile.exists()) cacheFile.length() else 0L }.getOrDefault(0L)

    private fun isRecentlySynced(state: CacheState, source: Boolean, now: Long): Boolean =
        state.modules != null &&
            state.diskSource == source &&
            now - state.savedAt in 0 until FRESH_COOLDOWN_MILLIS

    private fun incrementalBase(state: CacheState, now: Long): IncrementalBase? {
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

    /** Caller must hold [refreshMutex]. */
    private suspend fun fetchAndCache(
        source: Boolean,
        epoch: Long,
        allowIncremental: Boolean,
        awaitPersist: Boolean,
        onPartial: (suspend (List<Module>) -> Unit)? = null,
    ): List<Module> {
        val now = clock()
        val existingModules = cacheState.modules
        val base = if (allowIncremental && !source) incrementalBase(cacheState, now) else null
        val onPage1: (suspend (List<ModuleListItemDto>) -> Unit)? = onPartial?.let { deliver ->
            { page1Dtos ->
                val freshPage1 = mapModules(page1Dtos)
                val preview = if (existingModules.isNullOrEmpty()) {
                    freshPage1
                } else {
                    val freshNames = freshPage1.mapTo(HashSet(freshPage1.size)) { it.packageName }
                    freshPage1 + existingModules.filterNot { it.packageName in freshNames }
                }
                if (preview.isNotEmpty()) deliver(preview)
            }
        }
        val outcome = fetchAll(source, base, onPage1, forceNetwork = !allowIncremental)
        val dtos: List<ModuleListItemDto>
        val modules: List<Module>
        val fullSyncedAt: Long
        val page1Etag: String?
        val pageCount: Int
        val actualSource: Boolean
        when (outcome) {
            is FetchOutcome.Unchanged -> {
                dtos = base!!.dtos
                modules = base.modules
                fullSyncedAt = base.fullSyncedAt
                page1Etag = outcome.page1Etag
                pageCount = outcome.pageCount
                actualSource = false
            }
            is FetchOutcome.Incremental -> {
                val freshNames = outcome.freshDtos.mapTo(HashSet(outcome.freshDtos.size)) { it.name }
                dtos = outcome.freshDtos + base!!.dtos.filterNot { it.name in freshNames }
                val freshModules = mapModules(outcome.freshDtos)
                modules = freshModules + base.modules.filterNot { it.packageName in freshNames }
                fullSyncedAt = base.fullSyncedAt
                page1Etag = outcome.page1Etag
                pageCount = outcome.pageCount
                actualSource = false
            }
            is FetchOutcome.Full -> {
                dtos = outcome.dtos
                modules = mapModules(dtos)
                actualSource = !outcome.fromPaginated
                fullSyncedAt = if (actualSource == source) now else 0L
                page1Etag = outcome.page1Etag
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
            cacheState = current.copy(
                modules = if (valid) modules else current.modules,
                dtos = if (valid) dtos else current.dtos,
                savedAt = if (valid) now else current.savedAt,
                fullSyncedAt = if (valid) fullSyncedAt else current.fullSyncedAt,
                page1Etag = if (valid) page1Etag else current.page1Etag,
                pageCount = if (valid) pageCount else current.pageCount,
                diskSource = if (valid) actualSource else current.diskSource,
                refreshedSource = if (valid) actualSource else current.refreshedSource,
                revision = revision,
                completed = if (actualSource == source) {
                    current.completed + (source to CompletedRefresh(epoch, revision, modules))
                } else {
                    current.completed
                },
            )
            if (valid) {
                val payload = IndexCache(
                    savedAt = now,
                    modules = dtos,
                    fullSyncedAt = fullSyncedAt,
                    page1Etag = page1Etag,
                    pageCount = pageCount,
                    source = actualSource,
                )
                writeJob = cacheWriteScope.launch {
                    cacheMutex.withLock {
                        if (cacheState.epoch == epoch && cacheState.revision == revision) {
                            writeCache(payload)
                        }
                    }
                }
                pendingWriteJob = writeJob
            }
        }
        if (awaitPersist) writeJob?.join()
        return modules
    }

    /** Only callers that started before this source completed can share that result. */
    private fun completedSince(ticket: CacheState, source: Boolean): List<Module>? {
        val current = cacheState
        return current.completed[source]?.takeIf {
            it.epoch == ticket.epoch && it.revision > ticket.revision
        }?.modules
    }

    private suspend fun mapModules(dtos: List<ModuleListItemDto>): List<Module> = withContext(Dispatchers.Default) {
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
        onPage1: (suspend (List<ModuleListItemDto>) -> Unit)?,
        forceNetwork: Boolean,
    ): FetchOutcome {
        val primary: suspend () -> FetchOutcome = if (prefersFullIndex) {
            { fetchFullIndex(forceNetwork) }
        } else {
            { fetchPaginated(base, onPage1, forceNetwork) }
        }
        val fallback: suspend () -> FetchOutcome = if (prefersFullIndex) {
            { fetchPaginated(base = null, onPage1 = onPage1, forceNetwork = forceNetwork) }
        } else {
            { fetchFullIndex(forceNetwork) }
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

    private suspend fun fetchFullIndex(forceNetwork: Boolean): FetchOutcome.Full {
        val dtos = api.fullModuleIndex(forceNetwork)
            .filter { it.name.isNotBlank() }
            .map { it.toModuleListItem() }
            .distinctBy { it.name }
        return FetchOutcome.Full(dtos = dtos, page1Etag = null, pageCount = 0, fromPaginated = false)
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
        onPage1: (suspend (List<ModuleListItemDto>) -> Unit)?,
        forceNetwork: Boolean,
    ): FetchOutcome {
        val first = api.moduleListPage(1, forceNetwork)
        val pageCount = first.response.pageCount.coerceAtLeast(1)

        if (base != null && first.etag != null && first.etag == base.page1Etag && pageCount == base.pageCount) {
            return FetchOutcome.Unchanged(page1Etag = first.etag, pageCount = pageCount)
        }

        val items = mutableListOf<ModuleListItemDto>().apply { addAll(first.response.modules) }
        if (pageCount <= 1) {
            return FetchOutcome.Full(cleanDtos(items), first.etag, pageCount, fromPaginated = true)
        }

        val watermark = base?.watermark
        if (watermark != null && first.response.modules.isNotEmpty()) {
            var lastPage = 1
            var lastTail = tailSortKey(first.response.modules.last())
            if (lastTail != null && lastTail < watermark) {
                return FetchOutcome.Incremental(cleanDtos(items), first.etag, pageCount)
            }
            val maxProbePage = minOf(pageCount, MAX_INCREMENTAL_PAGES)
            while (lastPage < maxProbePage && lastTail != null && lastTail >= watermark) {
                val batchEnd = minOf(lastPage + INCREMENTAL_BATCH_SIZE, maxProbePage)
                val pages = fetchPageRange(lastPage + 1, batchEnd, forceNetwork)
                var passedWatermark = false
                for (pageModules in pages) {
                    items.addAll(pageModules)
                    val tail = pageModules.lastOrNull()?.let(::tailSortKey)
                    lastTail = tail
                    if (tail != null && tail < watermark) passedWatermark = true
                }
                lastPage = batchEnd
                if (passedWatermark) {
                    return if (lastPage >= pageCount) {
                        FetchOutcome.Full(cleanDtos(items), first.etag, pageCount, fromPaginated = true)
                    } else {
                        FetchOutcome.Incremental(cleanDtos(items), first.etag, pageCount)
                    }
                }
            }
            if (lastPage < pageCount) {
                fetchPageRange(lastPage + 1, pageCount, forceNetwork).forEach { items.addAll(it) }
            }
            return FetchOutcome.Full(cleanDtos(items), first.etag, pageCount, fromPaginated = true)
        }

        // Launch remaining pages immediately while emitting page 1 to the UI in parallel.
        val rest = coroutineScope {
            val restDeferred = async { fetchPageRange(2, pageCount, forceNetwork) }
            if (onPage1 != null && first.response.modules.isNotEmpty()) {
                onPage1(cleanDtos(items))
            }
            restDeferred.await()
        }
        rest.forEach { items.addAll(it) }
        return FetchOutcome.Full(cleanDtos(items), first.etag, pageCount, fromPaginated = true)
    }

    private suspend fun fetchPageRange(
        startPage: Int,
        endPage: Int,
        forceNetwork: Boolean,
    ): List<List<ModuleListItemDto>> = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT_PAGES)
        (startPage..endPage)
            .map { page ->
                async(Dispatchers.IO) {
                    semaphore.withPermit { api.moduleList(page, forceNetwork).modules }
                }
            }
            .awaitAll()
    }

    private fun cleanDtos(items: List<ModuleListItemDto>): List<ModuleListItemDto> =
        items.filter { it.name.isNotBlank() }.distinctBy { it.name }

    private suspend fun readCache(): IndexCache? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            if (!cacheFile.exists()) return@runCatchingCancellable null
            BufferedInputStream(FileInputStream(cacheFile)).use {
                json.decodeFromStream(IndexCache.serializer(), it)
            }
        }.getOrNull()
    }

    private suspend fun writeCache(cache: IndexCache) =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                writeCacheAtomically(cacheFile) { output ->
                    json.encodeToStream(IndexCache.serializer(), cache, output)
                }
            }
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

    private companion object {
        // Measured against modules.lsposed.org (59 pages, ~2-3 releases/hour, ~69/day, ~190/3d, ~322/7d):
        // 5 min skips back-to-back reopen churn without hiding fresh releases; 72 h full calibration keeps
        // daily visits on 1-4 page incremental fetches while catching rare deep-page beta/metadata drift.
        const val FRESH_COOLDOWN_MILLIS = 5 * 60 * 1000L
        const val TTL_MILLIS = 6 * 60 * 60 * 1000L
        const val FULL_SYNC_INTERVAL_MILLIS = 72 * 60 * 60 * 1000L
        const val DETAIL_TTL_MILLIS = 2 * 60 * 1000L
        const val DETAIL_CACHE_ENTRIES = 24
        const val MAX_CONCURRENT_PAGES = 20
        const val INCREMENTAL_BATCH_SIZE = 3
        const val MAX_INCREMENTAL_PAGES = 12
        const val EPOCH_ISO = "1970-01-01T00:00:00Z"
    }
}

@Serializable
private data class IndexCache(
    val savedAt: Long = 0,
    val modules: List<ModuleListItemDto> = emptyList(),
    val fullSyncedAt: Long = 0,
    val page1Etag: String? = null,
    val pageCount: Int = 0,
    val source: Boolean? = null,
)
