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
        val matched =
            searchWindow.filter { release ->
                val code = release.version?.versionCode
                (code != null && code > prevCode && code <= upperCode) ||
                    (targetRelease != null && release.tagName == targetRelease.tagName)
            }
        if (matched.isNotEmpty()) return matched
    }

    return listOfNotNull(targetRelease)
}

private fun matchingChannel(
    entry: InstallHistoryEntry,
    detail: ModuleDetail,
): ReleaseChannel {
    if (containsTarget(detail.releases, entry)) return ReleaseChannel.STABLE
    if (containsTarget(detail.betaReleases, entry)) return ReleaseChannel.PRE_RELEASE
    return ReleaseChannel.ALL
}

private fun containsTarget(
    releases: List<Release>,
    entry: InstallHistoryEntry,
): Boolean = findTargetIndex(releases, entry) >= 0

private fun findTargetIndex(
    stream: List<Release>,
    entry: InstallHistoryEntry,
): Int =
    findReleaseIndex(
        stream = stream,
        tag = entry.releaseTag,
        versionCode = entry.versionCode.takeIf { it > 0L },
        versionName = entry.versionName,
    )

private fun findPreviousIndex(
    stream: List<Release>,
    entry: InstallHistoryEntry,
    startIndex: Int,
): Int =
    findReleaseIndex(
        stream = stream,
        tag = entry.previousReleaseTag,
        versionCode = entry.previousVersionCode,
        versionName = entry.previousVersionName,
        startIndex = startIndex,
        allowCodeFallback = entry.versionCode != entry.previousVersionCode,
    )

private fun findReleaseIndex(
    stream: List<Release>,
    tag: String?,
    versionCode: Long?,
    versionName: String?,
    startIndex: Int = 0,
    allowCodeFallback: Boolean = true,
): Int {
    if (startIndex >= stream.size) return -1
    val range = startIndex until stream.size
    val cleanTag = tag?.takeIf { it.isNotBlank() }
    if (cleanTag != null) {
        range.firstOrNull { stream[it].tagName == cleanTag }?.let { return it }
    }
    if (versionCode == null) return -1
    val normalizedName = normalizeVersionName(versionName)
    if (normalizedName.isNotEmpty()) {
        range
            .firstOrNull { idx ->
                val v = stream[idx].version
                v != null && v.versionCode == versionCode && normalizeVersionName(v.versionName) == normalizedName
            }?.let { return it }
    }
    if (allowCodeFallback) {
        range.firstOrNull { stream[it].version?.versionCode == versionCode }?.let { return it }
    }
    return -1
}
