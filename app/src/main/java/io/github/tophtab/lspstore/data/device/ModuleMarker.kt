package io.github.tophtab.lspstore.data.device

import java.io.File
import java.util.zip.ZipFile

/**
 * libxposed modules declare themselves with files under `META-INF/xposed/` and
 * nothing in the manifest, so a PackageManager scan cannot see them.
 *
 * LSPosed itself looks for `java_init.list` (in the base APK or any split);
 * `native_init.list` covers native-only modules and `module.prop` is part of
 * the same format. In the LSPosed repository every modern module carries
 * `java_init.list` and `module.prop` together, but checking the whole set costs
 * nothing and cannot miss a variant.
 */
object ModuleMarker {
    const val LEGACY_INIT = "assets/xposed_init"
    const val MODULE_PROP = "META-INF/xposed/module.prop"
    const val SCOPE_LIST = "META-INF/xposed/scope.list"
    const val XPOSED_PROVIDER = "io.github.libxposed.service.XposedProvider"
    const val META_XPOSED_MODULE = "xposedmodule"
    const val META_XPOSED_MIN_VERSION = "xposedminversion"
    const val META_XPOSED_DESCRIPTION = "xposeddescription"

    val MODERN_MARKERS = setOf(
        "META-INF/xposed/java_init.list",
        "META-INF/xposed/native_init.list",
        MODULE_PROP,
    )

    internal enum class ArchiveMarker { NONE, LEGACY, MODERN }

    /** null means an unreadable archive, so a scan must allow another attempt. */
    internal fun readModernModule(sourceDir: String?, splitSourceDirs: Array<String>?): Boolean? =
        readArchiveMarker(sourceDir, splitSourceDirs)?.let { it == ArchiveMarker.MODERN }

    internal fun readArchiveMarker(sourceDir: String?, splitSourceDirs: Array<String>?): ArchiveMarker? {
        val apks = buildList {
            if (!sourceDir.isNullOrBlank()) add(sourceDir)
            splitSourceDirs?.forEach { if (it.isNotBlank()) add(it) }
        }
        if (apks.isEmpty()) return null
        var hasLegacy = false
        var unreadable = false
        for (path in apks) {
            when (readMarker(path)) {
                ArchiveMarker.MODERN -> return ArchiveMarker.MODERN
                ArchiveMarker.LEGACY -> hasLegacy = true
                null -> unreadable = true
                ArchiveMarker.NONE -> Unit
            }
        }
        return when {
            hasLegacy -> ArchiveMarker.LEGACY
            unreadable -> null
            else -> ArchiveMarker.NONE
        }
    }

    private fun readMarker(apkPath: String): ArchiveMarker? {
        if (!File(apkPath).isFile) return null
        return runCatching {
            ZipFile(apkPath).use { zip ->
                when {
                    MODERN_MARKERS.any { zip.getEntry(it) != null } -> ArchiveMarker.MODERN
                    zip.getEntry(LEGACY_INIT) != null -> ArchiveMarker.LEGACY
                    else -> ArchiveMarker.NONE
                }
            }
        }.getOrNull()
    }
}
