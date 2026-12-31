package io.github.tophtab.lspstore.data.device

import io.github.tophtab.lspstore.domain.model.InstalledModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** Cheap PackageManager fields that invalidate labels and module metadata. */
@Serializable
internal data class PackageFingerprint(
    val versionCode: Long,
    val versionName: String?,
    val lastUpdateTime: Long,
    val sourceDir: String?,
    val splitSourceDirs: List<String>,
    val environment: String,
    val minSdk: Int,
    val targetSdk: Int,
    val flags: Int,
    val nativeLibraryDir: String?,
    val labelLoaded: Boolean = true,
) {
    /** Compares APK/package metadata and SDK version while ignoring locale changes. */
    fun structuralEquals(other: PackageFingerprint): Boolean =
        versionCode == other.versionCode &&
            versionName == other.versionName &&
            lastUpdateTime == other.lastUpdateTime &&
            sourceDir == other.sourceDir &&
            splitSourceDirs == other.splitSourceDirs &&
            environment.substringBefore(':') == other.environment.substringBefore(':') &&
            minSdk == other.minSdk &&
            targetSdk == other.targetSdk &&
            flags == other.flags &&
            nativeLibraryDir == other.nativeLibraryDir

    /** Compares all structural fields plus full environment (SDK + locale). */
    fun fullEquals(other: PackageFingerprint): Boolean = structuralEquals(other) && environment == other.environment
}

internal data class InstalledPackageRead(
    val module: InstalledModule,
    val reusable: Boolean,
    val labelLoaded: Boolean = true,
)

internal class InstalledPackageCandidate(
    val packageName: String,
    val fingerprint: PackageFingerprint,
    val fallback: InstalledModule,
    val requireLabel: Boolean = false,
    val read: () -> InstalledPackageRead,
)

internal interface InstalledPackageSource {
    val environmentKey: String

    fun allPackages(trackedPackages: Set<String> = emptySet()): List<InstalledPackageCandidate>

    fun packageNamed(packageName: String): InstalledPackageCandidate?
}

/** Thread-safe per-package metadata cache; failed reads are never memoized. */
internal class InstalledPackageScanner(
    private val source: InstalledPackageSource,
) {
    private data class Entry(
        val fingerprint: PackageFingerprint,
        val module: InstalledModule,
    ) {
        fun matches(candidate: InstalledPackageCandidate): Boolean {
            if (candidate.requireLabel && !fingerprint.labelLoaded) return false
            return if (fingerprint.labelLoaded) {
                fingerprint.fullEquals(candidate.fingerprint)
            } else {
                fingerprint.structuralEquals(candidate.fingerprint)
            }
        }
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    fun seed(
        modules: List<InstalledModule>,
        fingerprints: Map<String, PackageFingerprint>,
    ) {
        if (fingerprints.isEmpty()) return
        modules.forEach { module ->
            val fp = fingerprints[module.packageName] ?: return@forEach
            entries.putIfAbsent(module.packageName, Entry(fp, module))
        }
    }

    fun fingerprints(): Map<String, PackageFingerprint> = entries.entries.associate { (pkg, entry) -> pkg to entry.fingerprint }

    suspend fun scan(trackedPackages: Set<String> = emptySet()): List<InstalledModule> {
        val packages = source.allPackages(trackedPackages)
        val seen = HashSet<String>(packages.size)
        val unique = ArrayList<InstalledPackageCandidate>(packages.size)
        for (candidate in packages) {
            if (seen.add(candidate.packageName)) unique += candidate
        }
        val results = arrayOfNulls<InstalledModule>(unique.size)
        val uncached = mutableListOf<Pair<Int, InstalledPackageCandidate>>()
        for (index in unique.indices) {
            val candidate = unique[index]
            val hit = entries[candidate.packageName]?.takeIf { it.matches(candidate) }
            if (hit != null) {
                results[index] = hit.module
            } else {
                uncached += index to candidate
            }
        }
        if (uncached.isNotEmpty()) {
            coroutineScope {
                val semaphore = Semaphore(MAX_SCAN_CONCURRENCY)
                uncached
                    .map { (index, candidate) ->
                        async(Dispatchers.IO) {
                            results[index] = semaphore.withPermit { readUncached(candidate) }
                        }
                    }.awaitAll()
            }
        }
        entries.keys.retainAll(seen)
        return results.map { it!! }
    }

    /** Always checks the current package, independently of the full-list TTL. */
    fun find(packageName: String): InstalledModule? {
        val candidate = source.packageNamed(packageName)
        if (candidate == null) {
            entries.remove(packageName)
            return null
        }
        return read(candidate)
    }

    private fun read(candidate: InstalledPackageCandidate): InstalledModule {
        entries[candidate.packageName]?.let {
            if (it.matches(candidate)) return it.module
        }
        return readUncached(candidate)
    }

    private fun readUncached(candidate: InstalledPackageCandidate): InstalledModule {
        entries.remove(candidate.packageName)
        val result =
            try {
                candidate.read()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                InstalledPackageRead(candidate.fallback, reusable = false, labelLoaded = false)
            }
        if (result.reusable) {
            entries[candidate.packageName] = Entry(candidate.fingerprint.copy(labelLoaded = result.labelLoaded), result.module)
        }
        return result.module
    }

    internal companion object {
        const val MAX_SCAN_CONCURRENCY = 4
    }
}
