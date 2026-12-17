package io.github.tophtab.lspstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.installAction
import io.github.tophtab.lspstore.domain.usecase.UpdateChecker
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState

/**
 * LSPosed treats "same versionCode, different versionName" as an update, which
 * is right for re-uploads but loops forever on pure naming drift. The store adds
 * a timestamp gate: an equal code only counts when the release was published
 * after the installed copy landed.
 */
class SameCodeUpdateTest {

    private val installTime = 1_700_000_000_000L

    private fun installed(code: Long, name: String) = InstalledModule(
        packageName = "com.example.module",
        versionCode = code,
        versionName = name,
        label = "Example",
        isXposedModule = true,
        description = null,
        lastUpdateTime = installTime,
    )

    private fun module(code: Long, name: String, published: String?) = Module(
        packageName = "com.example.module",
        title = "Example",
        summary = null,
        url = null,
        homepageUrl = null,
        sourceUrl = null,
        updatedAt = null,
        stars = 0,
        contributor = null,
        contributorAvatarUrl = null,
        latestRelease = io.github.tophtab.lspstore.domain.model.ModuleVersion(code, name, "$code-$name"),
        latestBetaRelease = null,
        latestSnapshotRelease = null,
        latestReleaseTime = published,
    )

    private fun hasUpdate(installed: InstalledModule, module: Module): Boolean =
        UpdateChecker.findUpdates(
            installed = listOf(installed),
            index = listOf(module),
        ).isNotEmpty()

    @Test
    fun higherCodeIsAlwaysAnUpdate() {
        assertTrue(hasUpdate(installed(10, "1.0"), module(11, "1.0", null)))
    }

    @Test
    fun lowerCodeIsNeverAnUpdate() {
        assertEquals(false, hasUpdate(installed(11, "1.0"), module(10, "1.0", null)))
    }

    @Test
    fun sameCodeAndSameNameIsNotAnUpdate() {
        val published = "2023-11-15T00:00:00Z"
        assertEquals(false, hasUpdate(installed(10, "1.0"), module(10, "1.0", published)))
    }

    @Test
    fun unknownInstallTimestampFallsBackToCodeOnly() {
        val published = "2023-11-15T00:00:00Z"
        val cached = installed(10, "1.0").copy(lastUpdateTime = 0L)
        assertEquals(false, hasUpdate(cached, module(10, "1.0b", published)))
    }

    @Test
    fun preReleaseStreamUsesTheBetaTimestamp() {
        val betaPublished = "2023-11-15T00:00:00Z"
        val stablePublished = "2023-11-01T00:00:00Z"
        val module = module(10, "1.0b", stablePublished).copy(
            latestBetaRelease = io.github.tophtab.lspstore.domain.model.ModuleVersion(10, "1.0b", "10-1.0b"),
            latestBetaReleaseTime = betaPublished,
        )
        val updates = UpdateChecker.findUpdates(
            installed = listOf(installed(10, "1.0")),
            index = listOf(module),
            preReleases = setOf("com.example.module"),
        )
        assertEquals(1, updates.size)
        assertEquals("1.0b", updates.first().latest.versionName)
    }

    /** The module page asks the same question for its "update available" hint. */
    private fun detail(module: Module) = ModuleDetail(
        module = module,
        readmeHtml = null,
        collaborators = emptyList(),
        scope = emptyList(),
        releases = emptyList(),
        betaReleases = emptyList(),
        snapshotReleases = emptyList(),
        sourceUrl = null,
        homepageUrl = null,
    )

    private fun detailSaysUpdate(installed: InstalledModule, module: Module): Boolean =
        ModuleDetailUiState(detail = detail(module), installed = installed).updateAvailable

    @Test
    fun detailPageAgreesOnSameCodeReUploads() {
        val published = "2023-11-15T00:00:00Z"
        val reupload = module(10, "1.0b", published)

        assertTrue(hasUpdate(installed(10, "1.0"), reupload))
        assertTrue(detailSaysUpdate(installed(10, "1.0"), reupload))
    }

    @Test
    fun detailPageAgreesOnNamingDrift() {
        val published = "2023-11-14T00:00:00Z"
        val drift = module(10, "4.7_AraafRoyall", published)

        assertEquals(false, hasUpdate(installed(10, "4.8"), drift))
        assertEquals(false, detailSaysUpdate(installed(10, "4.8"), drift))
    }

    @Test
    fun confirmedSameReleaseTagWithoutTimestampsDoesNotLoopUpdates() {
        val copy = installed(100, "1.0")
        val latest = ModuleVersion(200L, "1.0", "200-1.0")
        val asset = uiAsset("mod.apk")
        val confirmed = ConfirmedInstallRecord(
            target = ResolvedInstallTarget(
                releaseTag = "200-1.0",
                releaseVersion = latest,
                publishedAt = null,
                asset = asset,
                signature = VariantSignature.ofAsset(asset.name),
                apkPackageName = copy.packageName,
                apkVersionCode = copy.versionCode,
                apkVersionName = copy.versionName,
            ),
            packageName = copy.packageName,
            versionCode = copy.versionCode,
            versionName = copy.versionName,
            lastUpdateTime = copy.lastUpdateTime,
        )
        assertFalse(UpdateChecker.isUpdateAvailable(latest, copy, publishedRaw = null, confirmed = confirmed))
    }

    @Test
    fun singleApkSameCodeRepublishedReleaseShowsUpdateAction() {
        val target = ResolvedInstallTarget(
            releaseTag = "10-1.0.1",
            releaseVersion = ModuleVersion.parse("10-1.0.1"),
            publishedAt = "2023-11-15T00:00:00Z",
            asset = uiAsset("mod.apk"),
            signature = VariantSignature(),
            apkVersionCode = null,
        )
        assertEquals(InstallAction.UPDATE, installAction(target, installed(10, "1.0.0"), state = null))
    }
}
