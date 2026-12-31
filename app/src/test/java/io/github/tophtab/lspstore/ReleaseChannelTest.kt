package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The module page's three stream buttons (stable / pre-release / all) have to
 * pick the same versions the update checker would for the two streams it knows,
 * and simply add snapshots for "all".
 */
class ReleaseChannelTest {
    private fun release(
        raw: String,
        publishedAt: String,
        isPrerelease: Boolean = false,
    ): Release =
        uiRelease(
            tag = raw,
            names = listOf("$raw.apk"),
            isPrerelease = isPrerelease,
            publishedAt = Instant.parse(publishedAt),
            descriptionHtml = null,
            name = null,
        )

    private fun detail(
        latestStable: ModuleVersion?,
        latestBeta: ModuleVersion?,
        latestSnapshot: ModuleVersion? = null,
        stable: List<Release> = emptyList(),
        beta: List<Release> = emptyList(),
        snapshot: List<Release> = emptyList(),
    ): ModuleDetail =
        uiDetail(
            module =
                uiModule(
                    packageName = "a.b",
                    title = "T",
                    latest = latestStable?.raw,
                    latestBeta = latestBeta?.raw,
                    latestSnapshot = latestSnapshot?.raw,
                    latestTime = "2026-01-01T00:00:00Z",
                    latestBetaTime = "2026-01-02T00:00:00Z",
                    latestSnapshotTime = "2026-01-03T00:00:00Z",
                ),
            releases = stable,
            betaReleases = beta,
            snapshotReleases = snapshot,
        )

    private fun tags(releases: List<Release>) = releases.map { it.tagName }

    @Test
    fun aReleasePublishedAfterTheUpdateCheckDoesNotInvalidateTheRequestedBuild() {
        val requested = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val newer = release("61-3.6.0", "2026-01-02T00:00:00Z")
        val detail = detail(newer.version, null, stable = listOf(newer, requested))
        assertEquals(requested, detail.releaseForUpdate(requested.version!!, false))
    }

    @Test
    fun aNewerDetailCanSatisfyAnUpdateWhenTheRequestedReleaseIsMissing() {
        val requested = ModuleVersion.parse("60-3.5.0")!!
        val newer = release("61-3.6.0", "2026-01-02T00:00:00Z")
        val detail = detail(newer.version, null, stable = listOf(newer))
        assertEquals(newer, detail.releaseForUpdate(requested, false))
    }

    @Test
    fun aNewerApkCanSatisfyAnUpdateWhenTheRequestedApkWasRemoved() {
        val requested = release("60-3.5.0", "2026-01-01T00:00:00Z").copy(assets = emptyList())
        val newer = release("61-3.6.0", "2026-01-02T00:00:00Z")
        val detail = detail(newer.version, null, stable = listOf(newer, requested))
        assertEquals(newer, detail.releaseForUpdate(requested.version!!, false))
    }

    @Test
    fun aStaleDetailMustNotSubstituteAnOlderRelease() {
        val old = release("59-3.4.0", "2026-01-01T00:00:00Z")
        val requested = ModuleVersion.parse("60-3.5.0")!!
        val detail = detail(old.version, null, stable = listOf(old))
        assertNull(detail.releaseForUpdate(requested, false))
    }

    @Test
    fun requestedSameCodeVersionAndReleaseChannelAreHonoured() {
        val stable = release("1-1.0", "2026-01-01T00:00:00Z")
        val beta = release("1-1.1-beta", "2026-01-02T00:00:00Z", isPrerelease = true)
        val detail = detail(stable.version, beta.version, stable = listOf(stable), beta = listOf(beta))
        assertEquals(stable, detail.releaseForUpdate(stable.version!!, true))
        assertEquals(beta, detail.releaseForUpdate(beta.version!!, true))
        assertNull(detail.releaseForUpdate(beta.version, false))
    }

    @Test
    fun stableChannelListsOnlyStableReleases() {
        val stable = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val beta = release("37-2.7.0-beta", "2026-01-02T00:00:00Z", isPrerelease = true)
        val detail = detail(stable.version, beta.version, stable = listOf(stable), beta = listOf(beta))

        assertEquals(listOf("60-3.5.0"), tags(detail.releasesFor(ReleaseChannel.STABLE)))
        assertEquals("60-3.5.0", detail.latestReleaseFor(ReleaseChannel.STABLE)?.tagName)
    }

    @Test
    fun preReleaseChannelMergesBothStreamsNewestFirst() {
        val stable = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val beta = release("37-2.7.0-beta", "2026-01-02T00:00:00Z", isPrerelease = true)
        val detail = detail(stable.version, beta.version, stable = listOf(stable), beta = listOf(beta))

        assertEquals(
            listOf("37-2.7.0-beta", "60-3.5.0"),
            tags(detail.releasesFor(ReleaseChannel.PRE_RELEASE)),
        )
        // 24 of 29 modules publish a beta older than their stable build, so the
        // pre-release channel must still pick the stable one there.
        assertEquals("60-3.5.0", detail.latestReleaseFor(ReleaseChannel.PRE_RELEASE)?.tagName)
    }

    @Test
    fun allChannelAddsSnapshots() {
        val stable = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val beta = release("61-3.6.0-beta", "2026-01-02T00:00:00Z", isPrerelease = true)
        val snapshot = release("62-3.7.0-snapshot", "2026-01-03T00:00:00Z", isPrerelease = true)
        val detail =
            detail(
                latestStable = stable.version,
                latestBeta = beta.version,
                latestSnapshot = snapshot.version,
                stable = listOf(stable),
                beta = listOf(beta),
                snapshot = listOf(snapshot),
            )

        assertEquals(
            listOf("62-3.7.0-snapshot", "61-3.6.0-beta", "60-3.5.0"),
            tags(detail.releasesFor(ReleaseChannel.ALL)),
        )
        assertEquals("62-3.7.0-snapshot", detail.latestReleaseFor(ReleaseChannel.ALL)?.tagName)
        // "All" also reaches a snapshot-only module, which pre-release mode skips.
        assertEquals(62L, detail.module.latestFor(ReleaseChannel.ALL)?.versionCode)
    }

    @Test
    fun moduleWithoutPreReleasesOffersNothingOnThePreReleaseChannel() {
        val stable = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val detail = detail(latestStable = stable.version, latestBeta = null, stable = listOf(stable))

        assertTrue(!detail.module.hasPreReleases)
        assertEquals(tags(detail.releasesFor(ReleaseChannel.STABLE)), tags(detail.releasesFor(ReleaseChannel.PRE_RELEASE)))
        assertEquals(tags(detail.releasesFor(ReleaseChannel.STABLE)), tags(detail.releasesFor(ReleaseChannel.ALL)))
        assertNull(detail.module.latestSnapshotRelease)
    }

    @Test
    fun channelReleasesReusesSingleSortForLatestAndManualSelection() {
        val stable = release("60-3.5.0", "2026-01-01T00:00:00Z")
        val beta = release("61-3.6.0-beta", "2026-01-02T00:00:00Z", isPrerelease = true)
        val snapshot = release("62-3.7.0-snapshot", "2026-01-03T00:00:00Z", isPrerelease = true)
        val detail =
            detail(
                latestStable = stable.version,
                latestBeta = beta.version,
                latestSnapshot = snapshot.version,
                stable = listOf(stable),
                beta = listOf(beta),
                snapshot = listOf(snapshot),
            )

        var releasesForCalls = 0
        val channelReleases =
            detail.channelReleases(
                channel = ReleaseChannel.ALL,
                releases = detail.releasesFor(ReleaseChannel.ALL).also { releasesForCalls++ },
            )
        assertEquals(1, releasesForCalls)
        assertEquals(detail.releasesFor(ReleaseChannel.ALL), channelReleases.releases)
        assertEquals(detail.latestReleaseFor(ReleaseChannel.ALL), channelReleases.latestRelease)

        repeat(5) {
            assertEquals(snapshot, channelReleases.selectedRelease(null))
            assertEquals(snapshot, channelReleases.selectedRelease(""))
            assertEquals(beta, channelReleases.selectedRelease("61-3.6.0-beta"))
            assertEquals(stable, channelReleases.selectedRelease("60-3.5.0"))
            assertNull(channelReleases.selectedRelease("missing-tag"))
        }
        assertEquals(1, releasesForCalls)
    }
}
