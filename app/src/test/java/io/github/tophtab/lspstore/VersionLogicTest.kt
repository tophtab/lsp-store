package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.model.expectedPackage
import io.github.tophtab.lspstore.domain.model.installAction
import io.github.tophtab.lspstore.domain.model.selectedRelease
import io.github.tophtab.lspstore.domain.model.tracksPreReleases
import io.github.tophtab.lspstore.domain.usecase.UpdateChecker
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.onUserPicked
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class VersionLogicTest {
    @Test
    fun parsesAndRejectsModuleVersionTags() {
        val version = ModuleVersion.parse("4019-3.4.3")
        assertEquals(4019L, version?.versionCode)
        assertEquals("3.4.3", version?.versionName)
        listOf(null, "", "no-dash", "-1.0", "abc-1.0").forEach { assertNull(ModuleVersion.parse(it)) }
    }

    @Test
    fun upgradeRulesAndSameCodeTimestampGate() {
        val installTime = 1_700_000_000_000L
        val version = ModuleVersion.parse("4019-3.4.3")!!
        val releaseTime = "2026-04-02T00:00:00Z"
        assertTrue(UpdateChecker.isUpdateAvailable(version, uiInstalled("a.b", code = 4018, name = "3.4.2"), releaseTime))
        assertFalse(UpdateChecker.isUpdateAvailable(version, uiInstalled("a.b", code = 4019, name = "3.4.3"), releaseTime))
        assertTrue(UpdateChecker.isUpdateAvailable(version, uiInstalled("a.b", code = 4019, name = "3.4.2", updatedAt = Instant.parse("2026-04-01T00:00:00Z").toEpochMilli()), releaseTime))
        assertFalse(UpdateChecker.isUpdateAvailable(version, uiInstalled("a.b", code = 4020, name = "3.4.3"), releaseTime))

        // Same-code timestamp gate & detail page agreement.
        fun mod(
            code: Long,
            name: String,
            published: String?,
        ) = uiModule("com.example.module", latest = "$code-$name", latestTime = published)

        fun inst(
            code: Long,
            name: String,
            at: Long = installTime,
        ) = uiInstalled("com.example.module", code = code, name = name, updatedAt = at)

        fun hasUpdate(
            i: InstalledModule,
            m: Module,
        ) = UpdateChecker.findUpdates(listOf(i), listOf(m)).isNotEmpty()

        fun detailUpdate(
            i: InstalledModule,
            m: Module,
        ) = ModuleDetailUiState(detail = uiDetail(m, releases = emptyList()), installed = i).updateAvailable

        assertTrue(hasUpdate(inst(10, "1.0"), mod(11, "1.0", null)))
        assertFalse(hasUpdate(inst(11, "1.0"), mod(10, "1.0", null)))
        assertFalse(hasUpdate(inst(10, "1.0"), mod(10, "1.0", "2023-11-15T00:00:00Z")))
        assertFalse(hasUpdate(inst(10, "1.0", at = 0L), mod(10, "1.0b", "2023-11-15T00:00:00Z")))

        val reupload = mod(10, "1.0b", "2023-11-15T00:00:00Z")
        assertTrue(hasUpdate(inst(10, "1.0"), reupload))
        assertTrue(detailUpdate(inst(10, "1.0"), reupload))

        val drift = mod(10, "4.7_AraafRoyall", "2023-11-14T00:00:00Z")
        assertFalse(hasUpdate(inst(10, "4.8"), drift))
        assertFalse(detailUpdate(inst(10, "4.8"), drift))

        // Beta stream uses beta timestamp.
        val betaReupload =
            mod(10, "1.0b", "2023-11-01T00:00:00Z").copy(
                latestBetaRelease = ModuleVersion.parse("10-1.0b"),
                latestBetaReleaseTime = "2023-11-15T00:00:00Z",
            )
        assertEquals(
            "1.0b",
            UpdateChecker
                .findUpdates(listOf(inst(10, "1.0")), listOf(betaReupload), preReleases = setOf("com.example.module"))
                .single()
                .latest.versionName,
        )
    }

    @Test
    fun preReleaseOptInRulesAndLegacyKeys() {
        val newerBeta = uiModule("a.b", latest = "10-1.0", latestBeta = "12-1.2-beta")
        val outdated = uiInstalled("a.b", code = 9, name = "0.9")
        assertTrue(newerBeta.hasPreReleases)
        assertEquals(
            "1.0",
            UpdateChecker
                .findUpdates(listOf(outdated), listOf(newerBeta))
                .single()
                .latest.versionName,
        )
        assertEquals(
            "1.2-beta",
            UpdateChecker
                .findUpdates(listOf(outdated), listOf(newerBeta), preReleases = setOf("a.b"))
                .single()
                .latest.versionName,
        )
        assertTrue(UpdateChecker.findUpdates(listOf(uiInstalled("a.b", code = 12, name = "1.2-beta")), listOf(newerBeta), preReleases = setOf("a.b")).isEmpty())
        assertTrue(UpdateChecker.findUpdates(listOf(uiInstalled("c.d", code = 1, xposed = false)), listOf(newerBeta)).isEmpty())

        // Newer stable wins even when opted into pre-releases.
        val olderBeta = uiModule("a.b", latest = "60-3.5.0", latestBeta = "37-2.7.0", latestTime = "2026-09-30T06:58:32Z", latestBetaTime = "2024-09-08T15:29:29Z")
        assertEquals(
            "3.5.0",
            UpdateChecker
                .findUpdates(listOf(uiInstalled("a.b", code = 30)), listOf(olderBeta), preReleases = setOf("a.b"))
                .single()
                .latest.versionName,
        )

        // Pre-release-only module surfaces only when opted in.
        val betaOnly = uiModule("a.b", latest = null, latestBeta = "5-0.5.0", latestBetaTime = "2026-09-23T06:57:41Z")
        assertTrue(UpdateChecker.findUpdates(listOf(uiInstalled("a.b", code = 1)), listOf(betaOnly)).isEmpty())
        assertEquals(
            "0.5.0",
            UpdateChecker
                .findUpdates(listOf(uiInstalled("a.b", code = 1)), listOf(betaOnly), preReleases = setOf("a.b"))
                .single()
                .latest.versionName,
        )

        // Identity helpers & legacy installed-package pre-release key.
        assertEquals("com.vendor.alias", expectedPackage("com.vendor.alias", "repo.pkg"))
        assertEquals("repo.pkg", expectedPackage(null, "repo.pkg"))
        assertEquals("repo.pkg", expectedPackage("", "repo.pkg"))
        assertTrue(setOf("com.vendor.alias").tracksPreReleases("com.vendor.alias", "repo.pkg"))
        assertFalse(setOf("com.vendor.alias").tracksPreReleases(null, "repo.pkg"))

        val linkedMod = uiModule("repo.pkg", latest = "10-1.0", latestBeta = "12-1.2-beta")
        val linkedInst = uiInstalled("com.vendor.alias", code = 9)
        assertEquals(
            "1.2-beta",
            UpdateChecker
                .findUpdates(listOf(linkedInst), listOf(linkedMod), preReleases = setOf("com.vendor.alias"), links = mapOf("com.vendor.alias" to "repo.pkg"))
                .single()
                .latest.versionName,
        )

        // Boolean latestFor/latestTimeFor never borrow stable timestamp for beta.
        val noBetaTime = uiModule(latest = "10-1.0", latestBeta = "12-1.2-beta", latestTime = "2026-04-01T00:00:00Z", latestBetaTime = null)
        assertEquals(noBetaTime.latestFor(ReleaseChannel.PRE_RELEASE), noBetaTime.latestFor(true))
        assertNull(noBetaTime.latestTimeFor(true))
    }

    @Test
    fun skippedIgnoredLinkedAndVariantStateRules() {
        val mod = uiModule("repo.pkg", latest = "10-1.0")
        val inst = uiInstalled("com.vendor.alias", code = 9)
        val links = mapOf("com.vendor.alias" to "repo.pkg")

        assertTrue(UpdateChecker.findUpdates(listOf(inst), listOf(mod)).isEmpty())
        assertEquals(
            "repo.pkg",
            UpdateChecker
                .findUpdates(listOf(inst), listOf(mod), links = links)
                .single()
                .module.packageName,
        )
        assertTrue(UpdateChecker.findUpdates(listOf(inst), listOf(mod), skipped = mapOf("repo.pkg" to SkippedVersion("10")), links = links).isEmpty())
        assertTrue(UpdateChecker.findUpdates(listOf(inst), listOf(mod), ignored = setOf("com.vendor.alias"), links = links).isEmpty())
        assertTrue(UpdateChecker.findUpdates(listOf(inst), listOf(mod), ignored = setOf("repo.pkg"), links = links).isEmpty())
        assertEquals(1, UpdateChecker.findUpdates(listOf(inst), listOf(mod), skipped = mapOf("com.vendor.alias" to SkippedVersion("9")), links = links).size)

        // Exact skipped tag vs legacy code-only skip.
        val sameCodeMod = uiModule("a.b", latest = "1-1.1", latestTime = "2023-11-15T00:00:00Z")
        val sameCodeInst = uiInstalled("a.b", code = 1, name = "1.0", updatedAt = 1_700_000_000_000L)
        assertTrue(UpdateChecker.findUpdates(listOf(sameCodeInst), listOf(sameCodeMod), skipped = mapOf("a.b" to SkippedVersion("1"))).isEmpty())
        assertEquals(1, UpdateChecker.findUpdates(listOf(sameCodeInst), listOf(sameCodeMod), skipped = mapOf("a.b" to SkippedVersion("1-1.0"))).size)

        // Legacy NOT_APPLICABLE verdicts never hide updates (stale, undated, or fresh).
        val naMod = uiModule("a.b", latest = "11-1.1", latestTime = "2026-11-08T06:52:49Z")
        val naCases =
            listOf(
                naMod to ModuleVariantState(ModuleVariantState.Status.NOT_APPLICABLE, reason = "API_TOO_NEW\u001f102", updatedAt = Instant.parse("2026-11-04T09:50:31Z").toEpochMilli()),
                naMod.copy(latestReleaseTime = null) to ModuleVariantState(ModuleVariantState.Status.NOT_APPLICABLE, reason = "MIN_SDK_TOO_HIGH\u001f35\u001f33", updatedAt = Instant.parse("2026-11-10T09:50:31Z").toEpochMilli()),
                naMod to ModuleVariantState(ModuleVariantState.Status.NOT_APPLICABLE, reason = "MIN_SDK_TOO_HIGH\u001f35\u001f33", updatedAt = Instant.parse("2026-11-10T09:50:31Z").toEpochMilli()),
            )
        for ((m, verdict) in naCases) {
            assertEquals(1, UpdateChecker.findUpdates(listOf(uiInstalled("a.b", code = 10)), listOf(m), variantStates = mapOf("a.b" to verdict)).size)
        }

        // Renamed copy coexistence, confirmed choice precedence, and non-Xposed repo app.
        val repoPkg = "com.example.module"
        val m10 = uiModule(repoPkg, latest = "10-1.0")
        val m11 = m10.copy(latestRelease = ModuleVersion.parse("11-1.1"))
        val orig = uiInstalled(repoPkg, code = 9)
        val renamed = uiInstalled("com.example.renamed", code = 10)
        val renamedLinks = mapOf(renamed.packageName to repoPkg)
        assertTrue(UpdateChecker.findUpdates(listOf(orig, renamed), listOf(m10), links = renamedLinks).isEmpty())
        assertEquals(
            renamed.packageName,
            UpdateChecker
                .findUpdates(listOf(orig, renamed), listOf(m11), links = renamedLinks)
                .single()
                .installed.packageName,
        )
        assertEquals(
            repoPkg,
            UpdateChecker
                .findUpdates(listOf(orig), listOf(m11), links = renamedLinks)
                .single()
                .installed.packageName,
        )

        val selected = uiInstalled("com.example.selected", code = 8, xposed = false)
        assertEquals(
            selected.packageName,
            UpdateChecker
                .findUpdates(
                    listOf(uiInstalled(repoPkg, code = 10), selected),
                    listOf(m10),
                    links = mapOf(selected.packageName to repoPkg),
                    variantStates = mapOf(repoPkg to ModuleVariantState(signature = VariantSignature.ofAsset("selected_1.0.apk", selected.packageName))),
                ).single()
                .installed.packageName,
        )
        assertEquals(
            repoPkg,
            UpdateChecker
                .findUpdates(
                    listOf(uiInstalled(repoPkg, code = 9, xposed = false)),
                    listOf(m10),
                    variantStates = mapOf(repoPkg to ModuleVariantState(signature = VariantSignature.ofAsset("module.apk", repoPkg))),
                ).single()
                .installed.packageName,
        )
    }

    @Test
    fun confirmedInstallSourceEvidenceAndInstallActions() {
        val publishedAt = "2026-11-01T00:00:00Z"
        val release = uiRelease("4571-2.10", listOf("OS2_module.apk"), publishedAt = Instant.parse(publishedAt))
        val target =
            ResolvedInstallTarget.of(release, release.assets.single()).copy(
                apkPackageName = "com.example.module",
                apkVersionCode = 4559,
                apkVersionName = "2.10",
            )
        val installed = uiInstalled("com.example.module", code = 4559, name = "2.10", updatedAt = 1793577601000L)
        val record = ConfirmedInstallRecord(target, installed.packageName, installed.versionCode, installed.versionName, installed.lastUpdateTime)

        assertFalse(UpdateChecker.isUpdateAvailable(release.version!!, installed, publishedAt, record))
        assertTrue(UpdateChecker.isUpdateAvailable(ModuleVersion.parse("4572-next")!!, installed, "2026-11-02T00:00:00Z", record))
        assertTrue(UpdateChecker.isUpdateAvailable(release.version, installed, "2026-11-02T00:00:00Z", record))
        assertFalse(UpdateChecker.isUpdateAvailable(ModuleVersion.parse("4570-old")!!, installed, "2026-11-03T00:00:00Z", record))
        assertFalse(UpdateChecker.isUpdateAvailable(release.version, installed, publishedRaw = null, confirmed = record.copy(target = target.copy(publishedAt = null))))

        // Higher APK code does not hide newer source release; same-code source uses publishedAt.
        val highInst = installed.copy(versionCode = 5000)
        assertTrue(UpdateChecker.isUpdateAvailable(ModuleVersion.parse("4572-next")!!, highInst, "2026-11-02T00:00:00Z", record.copy(versionCode = 5000, target = target.copy(apkVersionCode = 5000))))
        val sameCodeRec = record.copy(target = target.copy(releaseTag = "1-one", releaseVersion = ModuleVersion.parse("1-one")))
        assertTrue(UpdateChecker.isUpdateAvailable(ModuleVersion.parse("1-two")!!, installed, "2026-11-02T00:00:00Z", sameCodeRec))
        assertFalse(UpdateChecker.isUpdateAvailable(ModuleVersion.parse("1-two")!!, installed, "2026-10-31T00:00:00Z", sameCodeRec))

        // Any external package mutation invalidates confirmedInstall while preserving explicitPreference.
        val state = ModuleVariantState(confirmedInstall = record, preferenceMigrated = true).onUserPicked(VariantSignature.ofAsset("OS3_module.apk"))
        listOf(null, installed.copy(packageName = "other"), installed.copy(versionCode = 4560), installed.copy(versionName = "external"), installed.copy(lastUpdateTime = installed.lastUpdateTime + 1)).forEach { external ->
            val checked = state.forInstalled(external)
            assertNull(checked.confirmedInstall)
            assertEquals(state.explicitPreference, checked.explicitPreference)
            assertTrue(UpdateChecker.isUpdateAvailable(release.version, external ?: installed, publishedAt, checked.confirmedInstall))
        }

        // installAction decisions.
        assertEquals(InstallAction.INSTALL, installAction(target, null, null))
        assertEquals(InstallAction.UPDATE, installAction(target.copy(apkVersionCode = 4560), installed, null))
        assertEquals(InstallAction.REINSTALL, installAction(target, installed, null))
        assertEquals(InstallAction.UPDATE, installAction(target.copy(publishedAt = "2026-11-10T00:00:00Z"), installed, ModuleVariantState(confirmedInstall = record)))
        assertEquals(InstallAction.DOWNGRADE, installAction(target.copy(apkVersionCode = 4558), installed, null))
        val confirmedState = ModuleVariantState(confirmedInstall = record)
        assertEquals(InstallAction.REINSTALL, installAction(target.copy(apkVersionCode = null), installed, confirmedState))
        assertEquals(InstallAction.DOWNGRADE, installAction(target.copy(apkVersionCode = null, releaseVersion = ModuleVersion.parse("4570-old")), installed, confirmedState))
        assertEquals(InstallAction.REINSTALL, installAction(target.copy(apkVersionCode = null, releaseVersion = null), installed, confirmedState))
        val unprobedSameCode = ResolvedInstallTarget("10-1.0.1", ModuleVersion.parse("10-1.0.1"), "2023-11-15T00:00:00Z", uiAsset("mod.apk"), VariantSignature(), apkVersionCode = null)
        assertEquals(InstallAction.UPDATE, installAction(unprobedSameCode, uiInstalled(code = 10, name = "1.0.0", updatedAt = 1_700_000_000_000L), null))
    }

    @Test
    fun releaseMatchingFallbackAndSelection() {
        val r42 = uiRelease("42-2.0.5", emptyList())
        assertTrue(r42.matchesVersion(ModuleVersion.parse("42-2.0.5")!!))
        assertFalse(r42.matchesVersion(ModuleVersion.parse("14-1.1.1")!!))

        val detail =
            uiDetail(
                module = uiModule(latest = "10-1.0"),
                releases = listOf(uiRelease("15-1.5"), uiRelease("25-2.5"), uiRelease("20-2.0")),
            )
        assertEquals("25-2.5", detail.releaseForUpdate(ModuleVersion.parse("12-1.2")!!, ReleaseChannel.STABLE)?.tagName)

        val current = uiRelease("4571-2.10", publishedAt = Instant.parse("2026-11-01T00:00:00Z"))
        val old = uiRelease("4570-old", publishedAt = Instant.parse("2026-10-01T00:00:00Z"))
        val newer = uiRelease("4572-next", publishedAt = Instant.parse("2026-11-02T00:00:00Z"))
        assertEquals(current, uiDetail(uiModule(latest = "4571-2.10"), releases = listOf(current, old)).selectedRelease(ReleaseChannel.STABLE, null))
        val refreshed = uiDetail(uiModule(latest = "4572-next"), releases = listOf(newer, old))
        assertEquals(newer, refreshed.selectedRelease(ReleaseChannel.STABLE, null))
        assertEquals(old, refreshed.selectedRelease(ReleaseChannel.STABLE, old.tagName))
        assertNull(refreshed.selectedRelease(ReleaseChannel.STABLE, "removed"))
        assertNull(uiDetail(uiModule(latest = "4571-2.10"), releases = listOf(old)).selectedRelease(ReleaseChannel.STABLE, null))
    }

    @Test
    fun lastPublishedAtUsesNewestStreamWithATagAndIgnoresRepoUpdatedAt() {
        val starBump = uiModule(updatedAt = Instant.parse("2026-10-24T02:18:44Z"), latest = "118-2.0.3", latestTime = "2026-10-22T04:34:14Z")
        assertEquals(Instant.parse("2026-10-22T04:34:14Z"), starBump.lastPublishedAt)

        val newestStream =
            uiModule(
                updatedAt = Instant.parse("2026-10-24T02:18:44Z"),
                latest = "1-1.0",
                latestBeta = "2-2.0",
                latestSnapshot = "3-3.0",
                latestTime = "2026-10-20T00:00:00Z",
                latestBetaTime = "2026-10-22T00:00:00Z",
                latestSnapshotTime = "2026-10-23T00:00:00Z",
            )
        assertEquals(Instant.parse("2026-10-23T00:00:00Z"), newestStream.lastPublishedAt)

        val betaOnly =
            uiModule(
                updatedAt = Instant.parse("2026-10-24T02:18:44Z"),
                latest = null,
                latestBeta = "2-2.0",
                latestSnapshot = null,
                latestTime = "2026-10-20T00:00:00Z",
                latestBetaTime = "2026-10-22T00:00:00Z",
                latestSnapshotTime = "2026-10-23T00:00:00Z",
            )
        assertEquals(Instant.parse("2026-10-22T00:00:00Z"), betaOnly.lastPublishedAt)
        assertNull(uiModule(updatedAt = Instant.parse("2026-10-24T02:18:44Z"), latest = null).lastPublishedAt)
        assertNull(uiModule(updatedAt = null, latest = null).lastPublishedAt)
    }

    @Test
    fun latestEntryForAndDetailUiStateAgreeAcrossChannelsAndConfirmedInstalls() {
        val empty = uiModule("com.example.empty", latest = null)
        assertNull(empty.latestEntryFor(ReleaseChannel.STABLE))
        assertNull(empty.latestEntryFor(ReleaseChannel.PRE_RELEASE))
        assertNull(empty.latestEntryFor(ReleaseChannel.ALL))

        val module =
            uiModule(
                packageName = "com.example.multi",
                latest = "10-1.0",
                latestBeta = "10-1.0-beta2",
                latestSnapshot = "12-1.2-snap",
                latestTime = "2026-11-01T00:00:00Z",
                latestBetaTime = "2026-11-05T00:00:00Z",
                latestSnapshotTime = "2026-11-06T00:00:00Z",
            )
        assertEquals(ModuleVersion.parse("10-1.0") to "2026-11-01T00:00:00Z", module.latestEntryFor(ReleaseChannel.STABLE))
        assertEquals(ModuleVersion.parse("10-1.0-beta2") to "2026-11-05T00:00:00Z", module.latestEntryFor(ReleaseChannel.PRE_RELEASE))
        assertEquals(ModuleVersion.parse("12-1.2-snap") to "2026-11-06T00:00:00Z", module.latestEntryFor(ReleaseChannel.ALL))
        for (channel in ReleaseChannel.entries) {
            assertEquals(module.latestFor(channel), module.latestEntryFor(channel)?.first)
            assertEquals(module.latestTimeFor(channel), module.latestEntryFor(channel)?.second)
        }

        val installed =
            uiInstalled(
                packageName = "com.example.multi",
                code = 10,
                name = "1.0",
                updatedAt = Instant.parse("2026-11-02T00:00:00Z").toEpochMilli(),
            )
        val detail = uiDetail(module = module, releases = emptyList())
        val baseState = ModuleDetailUiState(detail = detail, installed = installed)

        assertEquals(ModuleVersion.parse("10-1.0"), baseState.latestVersion)
        assertFalse(baseState.updateAvailable)

        val preReleaseState = baseState.copy(channel = ReleaseChannel.PRE_RELEASE)
        assertEquals(ModuleVersion.parse("10-1.0-beta2"), preReleaseState.latestVersion)
        assertTrue(preReleaseState.updateAvailable)

        val allState = baseState.copy(channel = ReleaseChannel.ALL)
        assertEquals(ModuleVersion.parse("12-1.2-snap"), allState.latestVersion)
        assertTrue(allState.updateAvailable)

        // Confirmed install suppresses update until a newer release or re-upload arrives.
        val confirmedBetaTarget =
            uiTarget(
                tag = "10-1.0-beta2",
                publishedAt = "2026-11-05T00:00:00Z",
                apkPackage = installed.packageName,
                apkCode = installed.versionCode,
                apkName = installed.versionName,
            )
        val confirmedBeta =
            ConfirmedInstallRecord(
                target = confirmedBetaTarget,
                packageName = installed.packageName,
                versionCode = installed.versionCode,
                versionName = installed.versionName,
                lastUpdateTime = installed.lastUpdateTime,
            )
        assertFalse(preReleaseState.copy(variantState = ModuleVariantState(confirmedInstall = confirmedBeta)).updateAvailable)
        assertTrue(allState.copy(variantState = ModuleVariantState(confirmedInstall = confirmedBeta)).updateAvailable)

        val reuploadedBeta = module.copy(latestBetaReleaseTime = "2026-11-07T00:00:00Z")
        assertTrue(
            preReleaseState
                .copy(
                    detail = detail.copy(module = reuploadedBeta),
                    variantState = ModuleVariantState(confirmedInstall = confirmedBeta),
                ).updateAvailable,
        )
    }
}
