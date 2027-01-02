package io.github.tophtab.lspstore.data.repository

import android.content.Context
import io.github.tophtab.lspstore.data.cache.readJsonCache
import io.github.tophtab.lspstore.data.cache.writeJsonCache
import io.github.tophtab.lspstore.data.device.AndroidInstalledPackageSource
import io.github.tophtab.lspstore.data.device.InstalledPackageScanner
import io.github.tophtab.lspstore.data.device.InstalledPackageSource
import io.github.tophtab.lspstore.data.device.PackageFingerprint
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.installedCopyForRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

interface InstalledModulesRepository {
    /** Last scan from this or a previous app session, if any. */
    suspend fun getCachedInstalledModules(): List<InstalledModule>?

    /** Enumerates packages; unchanged packages reuse their module fields. */
    suspend fun getInstalledModules(force: Boolean = false): List<InstalledModule>

    /** Live single-package lookup; never enumerates the installed list. */
    suspend fun getInstalledModule(packageName: String): InstalledModule?
}

class InstalledModulesRepositoryImpl internal constructor(
    private val cacheFile: File,
    private val json: Json,
    private val source: InstalledPackageSource,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val trackedPackages: suspend () -> Set<String> = { emptySet() },
) : InstalledModulesRepository {
    constructor(
        context: Context,
        json: Json,
        trackedPackages: suspend () -> Set<String> = { emptySet() },
    ) : this(
        File(context.cacheDir, "installed_modules.json"),
        json,
        AndroidInstalledPackageSource(context),
        trackedPackages = trackedPackages,
    )

    private val scanner = InstalledPackageScanner(source)

    /** Serializes full PackageManager scans, not single-package lookups or cache reads. */
    private val scanMutex = Mutex()

    /** Serializes in-memory cache updates and cold-start reads. */
    private val cacheMutex = Mutex()

    /** Serializes background writes of installed_modules.json off [cacheMutex]. */
    private val persistMutex = Mutex()
    private val cacheWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var pendingWriteJob: Job? = null
    private val persistedWrites = AtomicInteger(0)

    private data class CompletedScan(
        val revision: Long,
        val mutationEpoch: Long,
        val environment: String,
        val tracked: Set<String>,
        val modules: List<InstalledModule>,
    )

    private data class CacheState(
        val modules: List<InstalledModule>? = null,
        val diskLoaded: Boolean = false,
        /** Monotonic scan time; null for a disk-cache read or single-package mutation. */
        val scannedAt: Long? = null,
        val scannedEnvironment: String? = null,
        val scannedTracked: Set<String>? = null,
        val revision: Long = 0,
        val mutationEpoch: Long = 0,
        val completed: CompletedScan? = null,
    )

    /** One immutable snapshot for request tickets, single-package mutations and completed scans. */
    @Volatile private var cacheState = CacheState()

    /**
     * Last scan from this or a previous app session. Screens paint this first and
     * then rescan PackageManager in the background.
     */
    override suspend fun getCachedInstalledModules(): List<InstalledModule>? {
        cacheState.modules?.let { return it }
        return cacheMutex.withLock {
            cacheState.modules?.let { return@withLock it }
            readCache()?.let { cache ->
                scanner.seed(cache.modules, cache.fingerprints)
                cacheState = cacheState.copy(modules = cache.modules, diskLoaded = true)
                return@withLock cache.modules
            }
            cacheState = cacheState.copy(diskLoaded = true)
            null
        }
    }

    override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> {
        // Seed persisted fingerprints before the first cold-start scan so unchanged APKs skip ZipFile I/O.
        if (!cacheState.diskLoaded) getCachedInstalledModules()
        val ticket = cacheState
        return scanMutex.withLock {
            // Screens, diagnostics and the worker all ask for the same scan; a short
            // window avoids walking PackageManager again for every caller. Anything
            // triggered by a package broadcast or pull-to-refresh passes force=true,
            // and overlapping forced callers coalesce onto the in-flight scan.
            val environment = source.environmentKey
            val tracked = trackedPackages().toSet()
            completedSince(ticket, environment, tracked)?.let { return@withLock it }
            val now = clock()
            val current = cacheState
            val lastScan = current.scannedAt
            current.modules?.let {
                if (!force && lastScan != null && now - lastScan in 0 until SCAN_TTL_MILLIS &&
                    current.scannedEnvironment == environment &&
                    current.scannedTracked == tracked
                ) {
                    return@withLock it
                }
            }
            val startEpoch = cacheMutex.withLock { cacheState.mutationEpoch }
            val modules = withContext(Dispatchers.IO) { scanner.scan(tracked) }
            val fingerprints = scanner.fingerprints()
            val snapshot = InstalledCache(modules, fingerprints)
            cacheMutex.withLock {
                val latest = cacheState
                if (latest.mutationEpoch == startEpoch) {
                    val revision = latest.revision + 1
                    cacheState =
                        latest.copy(
                            modules = modules,
                            scannedAt = clock(),
                            scannedEnvironment = environment,
                            scannedTracked = tracked,
                            revision = revision,
                            completed = CompletedScan(revision, startEpoch, environment, tracked, modules),
                        )
                    pendingWriteJob =
                        cacheWriteScope.launch {
                            persistMutex.withLock {
                                val stillCurrent =
                                    cacheMutex.withLock {
                                        cacheState.mutationEpoch == startEpoch && cacheState.revision == revision
                                    }
                                if (stillCurrent) writeCache(snapshot)
                            }
                        }
                    modules
                } else {
                    latest.modules ?: modules
                }
            }
        }
    }

    /** Only callers that arrived before a matching full scan completed can share its result. */
    private fun completedSince(
        ticket: CacheState,
        environment: String,
        tracked: Set<String>,
    ): List<InstalledModule>? {
        val current = cacheState
        if (current.mutationEpoch != ticket.mutationEpoch) return null
        return current.completed
            ?.takeIf {
                it.mutationEpoch == ticket.mutationEpoch &&
                    it.revision > ticket.revision &&
                    it.environment == environment &&
                    it.tracked == tracked
            }?.modules
    }

    internal suspend fun awaitPendingWrite() {
        pendingWriteJob?.join()
    }

    internal val cacheWriteCount: Int
        get() = persistedWrites.get()

    override suspend fun getInstalledModule(packageName: String): InstalledModule? {
        val module = withContext(Dispatchers.IO) { scanner.find(packageName) }
        cacheMutex.withLock {
            val current = cacheState
            current.modules?.let { list ->
                if (list.firstOrNull { it.packageName == packageName } != module) {
                    cacheState =
                        current.copy(
                            modules = list.filterNot { it.packageName == packageName } + listOfNotNull(module),
                            scannedAt = null,
                            mutationEpoch = current.mutationEpoch + 1,
                            completed = null,
                        )
                }
            }
        }
        return module
    }

    private suspend fun readCache(): InstalledCache? = readJsonCache(cacheFile, json, InstalledCache.serializer())

    private suspend fun writeCache(cache: InstalledCache) {
        writeJsonCache(cacheFile, json, InstalledCache.serializer(), cache)
        persistedWrites.incrementAndGet()
    }
}

@Serializable
private data class InstalledCache(
    val modules: List<InstalledModule> = emptyList(),
    val fingerprints: Map<String, PackageFingerprint> = emptyMap(),
)

/** How long a PackageManager scan is reused for callers that did not force one. */
private const val SCAN_TTL_MILLIS = 30_000L

/** Query only the direct package and its known renamed copies, in real time. */
internal suspend fun InstalledModulesRepository.findInstalledCopy(
    repoPackage: String,
    links: Map<String, String>,
    preferredPackage: String?,
): InstalledModule? {
    val names = setOf(repoPackage) + links.filterValues { it == repoPackage }.keys
    val installed = names.mapNotNull { getInstalledModule(it) }
    return installedCopyForRepo(repoPackage, installed, links, preferredPackage)
}
