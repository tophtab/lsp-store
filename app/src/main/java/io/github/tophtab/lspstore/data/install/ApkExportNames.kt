package io.github.tophtab.lspstore.data.install

import io.github.tophtab.lspstore.domain.model.ReleaseAsset

/** Matches the identity suffix appended to downloads exported by this store. */
internal val OWN_EXPORTED_APK_NAME = Regex("-[0-9a-f]{16}\\.[A-Za-z0-9]+$")

internal fun shouldDeleteExportedApk(name: String, storedAtMillis: Long, weeks: Int, nowMillis: Long): Boolean =
    OWN_EXPORTED_APK_NAME.containsMatchIn(name) && DownloadRetention.isExpired(storedAtMillis, weeks, nowMillis)

/** Asset names that many repositories use verbatim, so they say nothing about the module. */
private val GENERIC_NAMES = setOf(
    "app",
    "app-release",
    "apprelease",
    "app-debug",
    "appdebug",
    "release",
    "debug",
    "module",
    "app-release-unsigned",
    "app-release-signed",
)

private val SAFE_EXPORT_CHARS = Regex("[^A-Za-z0-9._-]")

/**
 * Name for the public copy in the download folder (`Download/LSP_Store` by
 * default).
 *
 * The identity hash goes after the human-readable part and before the
 * extension (`Wren-1a2b3c4d5e6f7a8b.apk`), so two modules that both publish
 * `app-release.apk` never overwrite each other and the name stays recognisable.
 */
internal fun exportedApkName(key: String, asset: ReleaseAsset): String {
    val baseName = asset.name
        .substringAfterLast('/')
        .substringAfterLast('\\')
    val display = displayNameFor(baseName, asset)
    val stem = display.substringBeforeLast('.', display)
    val ext = display.substringAfterLast('.', "")
    return if (ext.isBlank()) "$stem-$key" else "$stem-$key.$ext"
}

/** Human-readable part of the file name; the identity hash is appended later. */
private fun displayNameFor(baseName: String, asset: ReleaseAsset): String {
    val stem = baseName.substringBeforeLast('.', baseName)
    val isGeneric = GENERIC_NAMES.any { stem.equals(it, ignoreCase = true) }
    val candidate = (if (isGeneric) projectNameFrom(asset) else stem).orEmpty()
    val clean = (candidate.ifBlank { stem })
        .replace(SAFE_EXPORT_CHARS, "_")
        .take(80)
        .ifBlank { "module" }
    return if (clean.endsWith(".apk", ignoreCase = true)) clean else "$clean.apk"
}

/**
 * Extracts the project name from the download URL when the asset file name is
 * a generic `app-release.apk` style name. GitHub release URLs carry it right
 * before the `releases/download` segment; assets.lsposed.org places it right
 * after the `/a/` marker.
 */
private fun projectNameFrom(asset: ReleaseAsset): String? {
    val url = asset.downloadUrl.ifBlank { asset.fallbackUrl.orEmpty() }
    val path = runCatching { java.net.URI(url).path }.getOrNull() ?: return null
    val segments = path.split('/').filter { it.isNotBlank() }
    if (segments.isEmpty()) return null

    val releaseIdx = segments.indexOfLast { it.equals("releases", ignoreCase = true) }
    if (releaseIdx >= 1) return segments[releaseIdx - 1]

    val aIdx = segments.indexOfFirst { it.equals("a", ignoreCase = true) }
    if (aIdx in 0 until segments.lastIndex) return segments[aIdx + 1]

    return segments.dropLast(1).lastOrNull { it.contains('.') }
}
