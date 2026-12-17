package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.normalizeVersionName

/**
 * Resolves the releases whose changelogs apply to [entry], newest first.
 *
 * For an update that jumped across multiple versions (e.g. 1.2 -> 1.5), this
 * returns every release in the matching channel between the previous version
 * (exclusive) and the target release (inclusive), so intermediate notes are
 * never missed. Stable updates stay on the stable stream and do not pull in
 * intermediate pre-releases.
 */
fun resolveHistoryChangelogs(
    entry: InstallHistoryEntry,
    detail: ModuleDetail,
): List<Release> {
    val channel = matchingChannel(entry, detail)
    val stream = detail.releasesFor(channel)
    if (stream.isEmpty()) return emptyList()

    val targetIdx = findTargetIndex(stream, entry)
    val targetRelease = targetIdx.takeIf { it >= 0 }?.let(stream::get)

    if (entry.action != InstallAction.UPDATE) {
        return listOfNotNull(targetRelease)
    }

    if (targetIdx >= 0) {
        val previousIdx = findPreviousIndex(stream, entry, startIndex = targetIdx + 1)
        if (previousIdx > targetIdx) {
            return stream.subList(targetIdx, previousIdx)
        }
    }

    val prevCode = entry.previousVersionCode
    val upperCode = targetRelease?.version?.versionCode ?: entry.versionCode
    if (prevCode != null && upperCode > prevCode) {
        val searchWindow = if (targetIdx >= 0) stream.subList(targetIdx, stream.size) else stream
        val matched = searchWindow.filter { release ->
            val code = release.version?.versionCode
            (code != null && code > prevCode && code <= upperCode) ||
                (targetRelease != null && release.tagName == targetRelease.tagName)
        }
        if (matched.isNotEmpty()) return matched
    }

    return listOfNotNull(targetRelease)
}

private fun matchingChannel(entry: InstallHistoryEntry, detail: ModuleDetail): ReleaseChannel {
    if (containsTarget(detail.releases, entry)) return ReleaseChannel.STABLE
    if (containsTarget(detail.betaReleases, entry)) return ReleaseChannel.PRE_RELEASE
    return ReleaseChannel.ALL
}

private fun containsTarget(releases: List<Release>, entry: InstallHistoryEntry): Boolean =
    findTargetIndex(releases, entry) >= 0

private fun findTargetIndex(stream: List<Release>, entry: InstallHistoryEntry): Int {
    val tag = entry.releaseTag?.takeIf { it.isNotBlank() }
    if (tag != null) {
        val byTag = stream.indexOfFirst { it.tagName == tag }
        if (byTag >= 0) return byTag
    }
    if (entry.versionCode > 0L) {
        val normalizedName = normalizeVersionName(entry.versionName)
        if (normalizedName.isNotEmpty()) {
            val byCodeAndName = stream.indexOfFirst { release ->
                val v = release.version ?: return@indexOfFirst false
                v.versionCode == entry.versionCode &&
                    normalizeVersionName(v.versionName) == normalizedName
            }
            if (byCodeAndName >= 0) return byCodeAndName
        }
        val byCode = stream.indexOfFirst { it.version?.versionCode == entry.versionCode }
        if (byCode >= 0) return byCode
    }
    return -1
}

private fun findPreviousIndex(
    stream: List<Release>,
    entry: InstallHistoryEntry,
    startIndex: Int,
): Int {
    if (startIndex >= stream.size) return -1
    val prevTag = entry.previousReleaseTag?.takeIf { it.isNotBlank() }
    if (prevTag != null) {
        for (i in startIndex until stream.size) {
            if (stream[i].tagName == prevTag) return i
        }
    }
    val prevCode = entry.previousVersionCode ?: return -1
    val prevName = normalizeVersionName(entry.previousVersionName)
    if (prevName.isNotEmpty()) {
        for (i in startIndex until stream.size) {
            val v = stream[i].version ?: continue
            if (v.versionCode == prevCode && normalizeVersionName(v.versionName) == prevName) {
                return i
            }
        }
    }
    if (entry.versionCode != prevCode) {
        for (i in startIndex until stream.size) {
            if (stream[i].version?.versionCode == prevCode) return i
        }
    }
    return -1
}
