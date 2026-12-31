package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.resolveInstallHistoryAction
import io.github.tophtab.lspstore.domain.usecase.resolveHistoryChangelogs
import io.github.tophtab.lspstore.ui.screens.library.prepareHistoryChangelogs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import java.time.Instant

class ResolveHistoryChangelogsTest {
    private fun release(
        code: Long,
        versionName: String,
        day: Int,
        prerelease: Boolean = false,
        tag: String = "$code-$versionName",
    ) = uiRelease(
        tag = tag,
        names = emptyList(),
        isPrerelease = prerelease,
        publishedAt = Instant.parse("2026-11-${day.toString().padStart(2, '0')}T00:00:00Z"),
        descriptionHtml = "<p>Changes in $versionName</p>",
        name = versionName,
    )

    private fun detail(
        stable: List<Release> = emptyList(),
        beta: List<Release> = emptyList(),
        snapshots: List<Release> = emptyList(),
    ) = uiDetail(
        module =
            uiModule(
                packageName = "io.example.mod",
                title = "Example",
                stars = 10,
                latest = stable.firstOrNull()?.version?.raw,
                latestBeta = beta.firstOrNull()?.version?.raw,
                latestSnapshot = snapshots.firstOrNull()?.version?.raw,
            ),
        releases = stable,
        betaReleases = beta,
        snapshotReleases = snapshots,
    )

    private fun historyEntry(
        action: InstallAction = InstallAction.UPDATE,
        previousVersionCode: Long? = 12,
        previousVersionName: String? = "1.2",
        previousReleaseTag: String? = null,
        versionCode: Long = 15,
        versionName: String = "1.5",
        releaseTag: String? = "15-1.5",
    ) = InstallHistoryEntry(
        id = "e1",
        repoPackageName = "io.example.mod",
        packageName = "io.example.mod",
        title = "Example",
        action = action,
        succeeded = true,
        previousVersionCode = previousVersionCode,
        previousVersionName = previousVersionName,
        previousReleaseTag = previousReleaseTag,
        versionCode = versionCode,
        versionName = versionName,
        releaseTag = releaseTag,
        timestamp = 1_000L,
    )

    @Test
    fun crossVersionStableUpdateReturnsAllIntermediateReleasesAndExcludesBetas() {
        val stable =
            listOf(
                release(15, "1.5", day = 15),
                release(14, "1.4", day = 14),
                release(13, "1.3", day = 13),
                release(12, "1.2", day = 12),
                release(11, "1.1", day = 11),
            )
        val beta =
            listOf(
                release(14, "1.5-beta1", day = 14, prerelease = true, tag = "14-1.5-beta1"),
            )
        val result = resolveHistoryChangelogs(historyEntry(), detail(stable = stable, beta = beta))
        assertEquals(listOf("15-1.5", "14-1.4", "13-1.3"), result.map { it.tagName })
    }

    @Test
    fun preReleaseUpdateUsesPreReleaseStream() {
        val stable =
            listOf(
                release(12, "1.2", day = 10),
            )
        val beta =
            listOf(
                release(14, "1.4-beta1", day = 14, prerelease = true),
                release(13, "1.3-beta1", day = 12, prerelease = true),
            )
        val entry =
            historyEntry(
                previousVersionCode = 12,
                previousVersionName = "1.2",
                versionCode = 14,
                versionName = "1.4-beta1",
                releaseTag = "14-1.4-beta1",
            )
        val result = resolveHistoryChangelogs(entry, detail(stable = stable, beta = beta))
        assertEquals(listOf("14-1.4-beta1", "13-1.3-beta1"), result.map { it.tagName })
    }

    @Test
    fun sameVersionCodeUpdateSlicesUsingPreviousReleaseTag() {
        val stable =
            listOf(
                release(100, "1.5", day = 15, tag = "100-1.5"),
                release(100, "1.4", day = 14, tag = "100-1.4"),
                release(100, "1.3", day = 13, tag = "100-1.3"),
                release(100, "1.2", day = 12, tag = "100-1.2"),
            )
        val entry =
            historyEntry(
                previousVersionCode = 100,
                previousVersionName = "1.2",
                previousReleaseTag = "100-1.2",
                versionCode = 100,
                versionName = "1.5",
                releaseTag = "100-1.5",
            )
        val result = resolveHistoryChangelogs(entry, detail(stable = stable))
        assertEquals(listOf("100-1.5", "100-1.4", "100-1.3"), result.map { it.tagName })
    }

    @Test
    fun missingPreviousReleaseFallsBackToVersionCodeRange() {
        val stable =
            listOf(
                release(16, "1.6", day = 16),
                release(15, "1.5", day = 15),
                release(14, "1.4", day = 14),
                release(13, "1.3", day = 13),
            )
        val result =
            resolveHistoryChangelogs(
                historyEntry(previousVersionCode = 12, previousVersionName = "1.2", versionCode = 15, versionName = "1.5"),
                detail(stable = stable),
            )
        assertEquals(listOf("15-1.5", "14-1.4", "13-1.3"), result.map { it.tagName })
    }

    @Test
    fun nonUpdateActionsReturnOnlyTargetRelease() {
        val stable =
            listOf(
                release(15, "1.5", day = 15),
                release(14, "1.4", day = 14),
                release(13, "1.3", day = 13),
            )
        val d = detail(stable = stable)

        assertEquals(
            listOf("15-1.5"),
            resolveHistoryChangelogs(
                historyEntry(action = InstallAction.INSTALL, previousVersionCode = null, previousVersionName = null),
                d,
            ).map {
                it.tagName
            },
        )
        assertEquals(
            listOf("14-1.4"),
            resolveHistoryChangelogs(
                historyEntry(
                    action = InstallAction.DOWNGRADE,
                    previousVersionCode = 15,
                    previousVersionName = "1.5",
                    versionCode = 14,
                    versionName = "1.4",
                    releaseTag = "14-1.4",
                ),
                d,
            ).map { it.tagName },
        )
        assertEquals(
            listOf("15-1.5"),
            resolveHistoryChangelogs(
                historyEntry(action = InstallAction.REINSTALL, previousVersionCode = 15, previousVersionName = "1.5"),
                d,
            ).map { it.tagName },
        )
    }

    @Test
    fun resolveActionClassifiesInstallUpdateDowngradeAndReinstall() {
        assertEquals(
            InstallAction.INSTALL,
            resolveInstallHistoryAction(null, null, null, 10, "1.0", "10-1.0"),
        )
        assertEquals(
            InstallAction.UPDATE,
            resolveInstallHistoryAction(10, "1.0", "10-1.0", 12, "1.2", "12-1.2"),
        )
        assertEquals(
            InstallAction.DOWNGRADE,
            resolveInstallHistoryAction(12, "1.2", "12-1.2", 10, "1.0", "10-1.0"),
        )
        assertEquals(
            InstallAction.UPDATE,
            resolveInstallHistoryAction(10, "1.0", "10-1.0", 10, "1.1", "10-1.1"),
        )
        assertEquals(
            InstallAction.UPDATE,
            resolveInstallHistoryAction(10, "1.0", "10-a", 10, "1.0", "10-b"),
        )
        assertEquals(
            InstallAction.REINSTALL,
            resolveInstallHistoryAction(10, "1.0", "10-1.0", 10, "1.0", "10-1.0"),
        )
    }

    @Test
    fun excludesNewerReleasesSharingSameVersionCode() {
        val d =
            detail(
                stable =
                    listOf(
                        release(10, "1.0.2", day = 3),
                        release(10, "1.0.1", day = 2),
                        release(9, "0.9.0", day = 1),
                    ),
            )
        val entry =
            historyEntry(
                previousVersionCode = 9L,
                previousVersionName = "0.9.0-unlisted",
                versionCode = 10L,
                versionName = "1.0.1",
                releaseTag = "10-1.0.1",
            )
        assertEquals(listOf("10-1.0.1"), resolveHistoryChangelogs(entry, d).map { it.tagName })
    }

    @Test
    fun prepareHistoryChangelogsParsesHtmlOnWorkerThread() =
        runBlocking {
            val caller = Thread.currentThread()
            val workerThreads = mutableListOf<Thread>()
            val stable =
                listOf(
                    release(15, "1.5", day = 15),
                    release(14, "1.4", day = 14),
                    release(13, "1.3", day = 13),
                    release(12, "1.2", day = 12),
                )
            val prepared =
                prepareHistoryChangelogs(historyEntry(), detail(stable = stable)) { html ->
                    workerThreads += Thread.currentThread()
                    html?.replace(Regex("<[^>]*>"), "")?.trim()
                }
            assertEquals(listOf("15-1.5", "14-1.4", "13-1.3"), prepared.map { it.release.tagName })
            assertEquals(listOf("Changes in 1.5", "Changes in 1.4", "Changes in 1.3"), prepared.map { it.plainNotes })
            assertEquals(3, workerThreads.size)
            workerThreads.forEach { assertNotSame(caller, it) }
        }
}
