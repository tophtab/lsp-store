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

    val MODERN_MARKERS =
        setOf(
            "META-INF/xposed/java_init.list",
            "META-INF/xposed/native_init.list",
            MODULE_PROP,
        )

    private val DENSITY_QUALIFIERS =
        setOf("ldpi", "mdpi", "tvdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")

    private val LOCALE_QUALIFIER =
        Regex("^[a-z]{2,3}(?:[_-](?:[a-z]{4}|r?[a-z]{2}|[0-9]{3}))*$")

    internal enum class ArchiveMarker { NONE, LEGACY, MODERN }

    internal fun isResourceConfigSplit(apkPath: String): Boolean {
        val name = apkPath.substringAfterLast('/').substringAfterLast('\\').lowercase()
        if (!name.endsWith(".apk")) return false
        val stem = name.removeSuffix(".apk")
        val qualifier =
            when {
                stem.startsWith("split_config.") -> stem.removePrefix("split_config.")
                stem.startsWith("split_") && ".config." in stem -> stem.substringAfterLast(".config.")
                else -> return false
            }
        if (qualifier in DENSITY_QUALIFIERS) return true
        return qualifier != "arm" && LOCALE_QUALIFIER.matches(qualifier)
    }

    internal fun readArchiveMarker(
        sourceDir: String?,
        splitSourceDirs: Array<String>?,
        onOpenArchive: ((String) -> Unit)? = null,
    ): ArchiveMarker? {
        val apks =
            buildList {
                if (!sourceDir.isNullOrBlank()) add(sourceDir)
                splitSourceDirs?.forEach { split ->
                    if (split.isNotBlank() && !isResourceConfigSplit(split)) add(split)
                }
            }
        if (apks.isEmpty()) return null
        var hasLegacy = false
        var unreadable = false
        for (path in apks) {
            when (readMarker(path, onOpenArchive)) {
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

    private fun readMarker(
        apkPath: String,
        onOpenArchive: ((String) -> Unit)?,
    ): ArchiveMarker? {
        if (!File(apkPath).isFile) return null
        return runCatching {
            onOpenArchive?.invoke(apkPath)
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
