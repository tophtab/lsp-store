@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.tophtab.lspstore.data.repository

import android.content.Context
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
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import io.github.tophtab.lspstore.data.device.AndroidInstalledPackageSource
import io.github.tophtab.lspstore.data.device.InstalledPackageScanner
import io.github.tophtab.lspstore.data.device.InstalledPackageSource
import io.github.tophtab.lspstore.data.device.PackageFingerprint
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.installedCopyForRepo
import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream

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
) : InstalledModulesRepository {
    constructor(context: Context, json: Json) : this(
        File(context.cacheDir, "installed_modules.json"), json, AndroidInstalledPackageSource(context),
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

    @Volatile
    private var cached: List<InstalledModule>? = null

    @Volatile
    private var diskLoaded = false

    /** Monotonic scan time; null for a disk-cache read. */
    @Volatile
    private var scannedAt: Long? = null
    private var scannedEnvironment: String? = null
    private var mutationSeq = 0L

    /**
     * Last scan from this or a previous app session. Screens paint this first and
     * then rescan PackageManager in the background.
     */
    override suspend fun getCachedInstalledModules(): List<InstalledModule>? {
        cached?.let { return it }
        return cacheMutex.withLock {
            cached?.let { return@withLock it }
            readCache()?.let { cache ->
                scanner.seed(cache.modules, cache.fingerprints)
                diskLoaded = true
                cached = cache.modules
                return@withLock cache.modules
            }
            diskLoaded = true
            null
        }
    }

    override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> {
        // Seed persisted fingerprints before the first cold-start scan so unchanged APKs skip ZipFile I/O.
        if (!diskLoaded) getCachedInstalledModules()
        return scanMutex.withLock {
            val now = clock()
            // Screens, diagnostics and the worker all ask for the same scan; a short
            // window avoids walking PackageManager again for every caller. Anything
            // triggered by a package broadcast or pull-to-refresh passes force=true.
            val environment = source.environmentKey
            val lastScan = scannedAt
            cached?.let {
                if (!force && lastScan != null && now - lastScan in 0 until SCAN_TTL_MILLIS &&
                    scannedEnvironment == environment
                ) return@withLock it
            }
            val startSeq = cacheMutex.withLock { mutationSeq }
            val modules = withContext(Dispatchers.IO) { scanner.scan() }
            val fingerprints = scanner.fingerprints()
            val snapshot = InstalledCache(modules, fingerprints)
            cacheMutex.withLock {
                if (mutationSeq == startSeq) {
                    cached = modules
                    scannedAt = clock()
                    scannedEnvironment = environment
                    pendingWriteJob = cacheWriteScope.launch {
                        persistMutex.withLock {
                            val stillCurrent = cacheMutex.withLock { mutationSeq == startSeq }
                            if (stillCurrent) writeCache(snapshot)
                        }
                    }
                    modules
                } else {
                    cached ?: modules
                }
            }
        }
    }

    internal suspend fun awaitPendingWrite() {
        pendingWriteJob?.join()
    }

    override suspend fun getInstalledModule(packageName: String): InstalledModule? {
        val module = withContext(Dispatchers.IO) { scanner.find(packageName) }
        cacheMutex.withLock {
            cached?.let { current ->
                if (current.firstOrNull { it.packageName == packageName } != module) {
                    cached = current.filterNot { it.packageName == packageName } + listOfNotNull(module)
                    scannedAt = null
                    mutationSeq++
                }
            }
        }
        return module
    }

    private suspend fun readCache(): InstalledCache? = withContext(Dispatchers.IO) {
        runCatching {
            if (!cacheFile.exists()) return@runCatching null
            BufferedInputStream(FileInputStream(cacheFile)).use {
                json.decodeFromStream(InstalledCache.serializer(), it)
            }
        }.getOrNull()
    }

    private suspend fun writeCache(cache: InstalledCache) = withContext(Dispatchers.IO) {
        runCatching {
            writeCacheAtomically(cacheFile) { output ->
                json.encodeToStream(InstalledCache.serializer(), cache, output)
            }
        }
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
