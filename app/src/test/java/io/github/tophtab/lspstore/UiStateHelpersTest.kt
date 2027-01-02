package io.github.tophtab.lspstore

import android.Manifest
import android.provider.Settings
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.ModuleInstallRun
import io.github.tophtab.lspstore.data.install.UnexpectedContentTypeException
import io.github.tophtab.lspstore.data.remote.CleartextNotPermittedException
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledCopies
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.domain.usecase.VariantResolution
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.Reason
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.ui.LocalizedError
import io.github.tophtab.lspstore.ui.RefreshScrollGate
import io.github.tophtab.lspstore.ui.resolveUserError
import io.github.tophtab.lspstore.ui.screens.author.buildAuthorShelf
import io.github.tophtab.lspstore.ui.screens.detail.AiBodyLine
import io.github.tophtab.lspstore.ui.screens.detail.AiBodySection
import io.github.tophtab.lspstore.ui.screens.detail.EmptyTargetReason
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import io.github.tophtab.lspstore.ui.screens.detail.emptyAssetPickerLabelRes
import io.github.tophtab.lspstore.ui.screens.detail.emptyTargetLabelRes
import io.github.tophtab.lspstore.ui.screens.detail.isInstalledRelease
import io.github.tophtab.lspstore.ui.screens.detail.parseAiBody
import io.github.tophtab.lspstore.ui.screens.detail.releaseLine
import io.github.tophtab.lspstore.ui.screens.detail.resolveEmptyTargetReason
import io.github.tophtab.lspstore.ui.screens.detail.shouldProbeOnOpenAssets
import io.github.tophtab.lspstore.ui.screens.detail.shouldShowAssetPickerChevron
import io.github.tophtab.lspstore.ui.screens.detail.withoutProgress
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUiState
import io.github.tophtab.lspstore.ui.screens.installed.resolveLaunchIntent
import io.github.tophtab.lspstore.ui.screens.installed.withoutProgress
import io.github.tophtab.lspstore.ui.screens.library.IgnoredKeywordItem
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModuleItem
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModulesSnapshot
import io.github.tophtab.lspstore.ui.screens.library.PinnedHistoryTarget
import io.github.tophtab.lspstore.ui.screens.library.SkippedItem
import io.github.tophtab.lspstore.ui.screens.library.buildFavouriteModules
import io.github.tophtab.lspstore.ui.screens.library.buildIgnoredModulesSnapshot
import io.github.tophtab.lspstore.ui.screens.library.buildSkippedItems
import io.github.tophtab.lspstore.ui.screens.library.computePinnedHeaderTranslationY
import io.github.tophtab.lspstore.ui.screens.library.countKeywordMatches
import io.github.tophtab.lspstore.ui.screens.library.normalizeKeywordCacheKey
import io.github.tophtab.lspstore.ui.screens.library.resolveFavouriteInstalledCopies
import io.github.tophtab.lspstore.ui.screens.library.resolvePinnedHistoryTarget
import io.github.tophtab.lspstore.ui.screens.library.resolvePinnedHistoryTranslationY
import io.github.tophtab.lspstore.ui.screens.library.skippedItemsFlow
import io.github.tophtab.lspstore.ui.screens.onboarding.GET_INSTALLED_APPS_PERMISSION
import io.github.tophtab.lspstore.ui.screens.onboarding.permissionSettingsFallbackActions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@OptIn(ExperimentalCoroutinesApi::class)
class UiStateHelpersTest {
    @Test
    fun permissionSettingsFallbackActionsMatchPermissionAndRationaleState() {
        assertEquals(
            emptyList<String>(),
            permissionSettingsFallbackActions(Manifest.permission.POST_NOTIFICATIONS, canAskAgain = true),
        )
        assertEquals(
            emptyList<String>(),
            permissionSettingsFallbackActions(GET_INSTALLED_APPS_PERMISSION, canAskAgain = true),
        )
        assertEquals(
            listOf(
                Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            permissionSettingsFallbackActions(Manifest.permission.POST_NOTIFICATIONS, canAskAgain = false),
        )
        assertEquals(
            listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
            permissionSettingsFallbackActions(GET_INSTALLED_APPS_PERMISSION, canAskAgain = false),
        )
    }

    @Test
    fun refreshScrollGateConsumesMonotonicTicksOnce() {
        val gate = RefreshScrollGate()
        assertFalse(gate.consume(0))
        assertTrue(gate.consume(1))
        assertFalse(gate.consume(1))
        assertTrue(gate.consume(2))
        assertFalse(gate.consume(2))
        assertTrue(gate.consume(5))
        assertFalse(gate.consume(5))

        assertEquals("v1.x", releaseLine(uiRelease("1-v1.2.0")))
        assertEquals("v2.x", releaseLine(uiRelease("2-V2.0.1")))
        assertNull(releaseLine(uiRelease("snapshot-abc")))
    }

    @Test
    fun pinnedHistoryTargetShortCircuitsEmptyExpandedAndDecouplesTranslationY() {
        var layoutReads = 0
        val emptyResult =
            resolvePinnedHistoryTarget(emptySet()) {
                layoutReads++
                fakeLazyListLayoutInfo(emptyList())
            }
        assertNull(emptyResult)
        assertEquals(0, layoutReads)

        // beforeContentPadding = 12 shifts offset -20 -> visualTop -8 (spanning top)
        val layoutInfo =
            fakeLazyListLayoutInfo(
                items =
                    listOf(
                        fakeLazyListItemInfo(index = 0, key = 999, offset = -100, size = 300),
                        fakeLazyListItemInfo(index = 1, key = "collapsed", offset = -100, size = 300),
                        fakeLazyListItemInfo(index = 2, key = "past", offset = -412, size = 400),
                        fakeLazyListItemInfo(index = 3, key = "target", offset = -20, size = 1200),
                        fakeLazyListItemInfo(index = 4, key = "next", offset = 1200, size = 500),
                    ),
                beforeContentPadding = 12,
            )
        assertEquals(
            PinnedHistoryTarget(id = "target", index = 3),
            resolvePinnedHistoryTarget(setOf("past", "target", "next")) {
                layoutReads++
                layoutInfo
            },
        )
        assertEquals(1, layoutReads)

        // Expanded items at or below the top edge (visualTop >= 0) must not pin.
        val unpinnedLayout =
            fakeLazyListLayoutInfo(
                items =
                    listOf(
                        fakeLazyListItemInfo(index = 0, key = "atTop", offset = -12, size = 1200),
                        fakeLazyListItemInfo(index = 1, key = "belowTop", offset = 0, size = 1200),
                    ),
                beforeContentPadding = 12,
            )
        assertNull(resolvePinnedHistoryTarget(setOf("atTop")) { unpinnedLayout })
        assertNull(resolvePinnedHistoryTarget(setOf("belowTop")) { unpinnedLayout })

        // Translation boundaries: unmeasured header, fully pinned, partially pushed, fully departed.
        assertEquals(0, computePinnedHeaderTranslationY(visualTop = -1100, size = 1200, headerHeightPx = 0))
        assertEquals(0, computePinnedHeaderTranslationY(visualTop = -400, size = 1200, headerHeightPx = 180))
        assertEquals(0, computePinnedHeaderTranslationY(visualTop = -1020, size = 1200, headerHeightPx = 180))
        assertEquals(-80, computePinnedHeaderTranslationY(visualTop = -1100, size = 1200, headerHeightPx = 180))
        assertEquals(-180, computePinnedHeaderTranslationY(visualTop = -1200, size = 1200, headerHeightPx = 180))
        assertEquals(-180, computePinnedHeaderTranslationY(visualTop = -1250, size = 1200, headerHeightPx = 180))

        // Draw-phase translation resolution: unmeasured height, active push-off, and transient missing target.
        val pushingLayout =
            fakeLazyListLayoutInfo(
                items = listOf(fakeLazyListItemInfo(index = 0, key = "target", offset = -1112, size = 1200)),
                beforeContentPadding = 12,
            )
        assertEquals(0f, resolvePinnedHistoryTranslationY("target", pushingLayout, headerHeightPx = 0))
        assertEquals(-80f, resolvePinnedHistoryTranslationY("target", pushingLayout, headerHeightPx = 180))
        assertEquals(0f, resolvePinnedHistoryTranslationY("missing", pushingLayout, headerHeightPx = 180))
    }

    @Test
    fun progressStrippingIsolatesByteUpdatesOnInstalledAndDetailPages() =
        runTest {
            val dl = BatchInstallState(BatchInstallPhase.DOWNLOADING, total = 1_000)
            val installedFull = MutableStateFlow(InstalledUiState(rowStates = mapOf("a" to dl, "b" to dl)))
            val installedPages = mutableListOf<InstalledUiState>()
            val rowA = mutableListOf<BatchInstallState?>()
            val rowB = mutableListOf<BatchInstallState?>()
            backgroundScope.launch { installedFull.map(InstalledUiState::withoutProgress).distinctUntilChanged().collect { installedPages += it } }
            backgroundScope.launch { installedFull.map { it.rowStates["a"] }.distinctUntilChanged().collect { rowA += it } }
            backgroundScope.launch { installedFull.map { it.rowStates["b"] }.distinctUntilChanged().collect { rowB += it } }
            runCurrent()
            repeat(50) { n ->
                installedFull.value = installedFull.value.copy(rowStates = installedFull.value.rowStates + ("a" to dl.copy(downloaded = n + 1L)))
                runCurrent()
            }
            assertEquals(1, installedPages.size)
            assertEquals(51, rowA.size)
            assertEquals(1, rowB.size)
            installedFull.value = installedFull.value.copy(rowStates = installedFull.value.rowStates + ("a" to dl.copy(phase = BatchInstallPhase.COMPLETED)))
            runCurrent()
            installedFull.value =
                installedFull.value.copy(
                    rowStates =
                        installedFull.value.rowStates + (
                            "a" to
                                installedFull.value.rowStates
                                    .getValue("a")
                                    .copy(noticeVisible = false)
                        ),
                )
            runCurrent()
            installedFull.value = installedFull.value.copy(rowStates = emptyMap(), message = "cancelled")
            runCurrent()
            assertEquals(4, installedPages.size)
            assertEquals("cancelled", installedPages.last().message)

            val run = ModuleInstallRun(asset = null, stage = InstallStage.DOWNLOADING, total = 1_000)
            val detailFull = MutableStateFlow(ModuleDetailUiState(activeInstall = run))
            val detailPages = mutableListOf<ModuleDetailUiState>()
            val buttons = mutableListOf<ModuleInstallRun?>()
            backgroundScope.launch { detailFull.map(ModuleDetailUiState::withoutProgress).distinctUntilChanged().collect { detailPages += it } }
            backgroundScope.launch { detailFull.map { it.activeInstall }.distinctUntilChanged().collect { buttons += it } }
            runCurrent()
            repeat(50) { n ->
                detailFull.value = detailFull.value.copy(activeInstall = run.copy(downloaded = n + 1L))
                runCurrent()
            }
            assertEquals(1, detailPages.size)
            assertEquals(51, buttons.size)
            detailFull.value = detailFull.value.copy(activeInstall = run.copy(stage = InstallStage.INSTALLING, logs = listOf("ready")), installLogs = listOf("ready"))
            runCurrent()
            detailFull.value = detailFull.value.copy(activeInstall = null, message = "finished")
            runCurrent()
            assertEquals(3, detailPages.size)
            assertEquals("finished", detailPages.last().message)
            assertEquals(listOf("ready"), detailPages[1].installLogs)
        }

    @Test
    fun parseAiBodyExtractsBracketSectionsAndBullets() {
        val raw =
            """
            【一句话】用来去除开屏广告
            【为什么】
            · 当前手机已安装目标应用
            - 与其他模块无冲突
            【如果要装】
            勾选目标应用后重启
            """.trimIndent()
        assertEquals(
            listOf(
                AiBodySection("一句话", listOf(AiBodyLine("用来去除开屏广告", isBullet = false))),
                AiBodySection(
                    "为什么",
                    listOf(
                        AiBodyLine("当前手机已安装目标应用", isBullet = true),
                        AiBodyLine("与其他模块无冲突", isBullet = true),
                    ),
                ),
                AiBodySection("如果要装", listOf(AiBodyLine("勾选目标应用后重启", isBullet = false))),
            ),
            parseAiBody(raw),
        )
        assertEquals(
            listOf(AiBodySection(null, listOf(AiBodyLine("普通纯文本", isBullet = false)))),
            parseAiBody("普通纯文本"),
        )
    }

    @Test
    fun isInstalledReleaseMatchesCodeAndNormalizedVersionName() {
        val r = uiRelease("100-v1.2.0")
        assertTrue(isInstalledRelease(r, 100L, "1.2.0"))
        assertTrue(isInstalledRelease(r, 100L, "v1.2.0"))
        assertTrue(isInstalledRelease(r, 100L, null))
        assertFalse(isInstalledRelease(r, 101L, "1.2.0"))
        assertFalse(isInstalledRelease(r, 100L, "1.2.1"))
    }

    @Test
    fun detailProbeOnOpenAssetsReusesCompletedCacheAndSkipsSingleApk() {
        val single = uiRelease("1-1.0", names = listOf("only.apk"))
        val multi = uiRelease("2-2.0", names = listOf("a.apk", "b.apk"))
        val other = uiRelease("3-3.0", names = listOf("c.apk", "d.apk"))
        val pick =
            VariantResolution(
                decision = VariantDecision.Pick(multi.apkAssets.first(), emptyList(), VariantDecision.Confidence.HIGH),
            )

        assertFalse(shouldProbeOnOpenAssets(null, ModuleDetailUiState()))
        assertFalse(shouldProbeOnOpenAssets(single, ModuleDetailUiState()))
        assertTrue(shouldProbeOnOpenAssets(multi, ModuleDetailUiState()))
        assertFalse(shouldProbeOnOpenAssets(multi, ModuleDetailUiState(probedRelease = multi, isProbing = true)))
        assertTrue(shouldProbeOnOpenAssets(multi, ModuleDetailUiState(probedRelease = multi, isProbing = false, variantResolution = null)))
        assertTrue(
            shouldProbeOnOpenAssets(
                multi,
                ModuleDetailUiState(
                    probedRelease = multi,
                    variantResolution = pick,
                    probes = mapOf("a.apk" to ApkMeta()),
                ),
            ),
        )
        assertFalse(
            shouldProbeOnOpenAssets(
                multi,
                ModuleDetailUiState(
                    probedRelease = multi,
                    variantResolution = pick,
                    probes = mapOf("a.apk" to ApkMeta(), "b.apk" to ApkMeta()),
                ),
            ),
        )
        assertTrue(
            shouldProbeOnOpenAssets(
                other,
                ModuleDetailUiState(
                    probedRelease = multi,
                    variantResolution = pick,
                    probes = mapOf("a.apk" to ApkMeta(), "b.apk" to ApkMeta()),
                ),
            ),
        )
    }

    @Test
    fun detailEmptyTargetAndAssetPickerHelpersDistinguishNoReleaseNoApkAndIncompatible() {
        val incompatible = VariantDecision.NotApplicable(Reason(Reason.Kind.ABI_INCOMPATIBLE))
        val pick = VariantDecision.Pick(uiAsset("a.apk"), emptyList(), VariantDecision.Confidence.HIGH)

        assertEquals(EmptyTargetReason.NO_RELEASE, resolveEmptyTargetReason(hasRelease = false, apkCount = 0, decision = null))
        assertEquals(EmptyTargetReason.NO_APK, resolveEmptyTargetReason(hasRelease = true, apkCount = 0, decision = incompatible))
        assertEquals(EmptyTargetReason.INCOMPATIBLE, resolveEmptyTargetReason(hasRelease = true, apkCount = 1, decision = incompatible))
        assertEquals(EmptyTargetReason.INCOMPATIBLE, resolveEmptyTargetReason(hasRelease = true, apkCount = 2, decision = incompatible))
        assertEquals(EmptyTargetReason.NO_RELEASE, resolveEmptyTargetReason(hasRelease = true, apkCount = 1, decision = pick))

        assertEquals(R.string.detail_no_release, emptyTargetLabelRes(EmptyTargetReason.NO_RELEASE))
        assertEquals(R.string.detail_no_apk, emptyTargetLabelRes(EmptyTargetReason.NO_APK))
        assertEquals(R.string.detail_incompatible, emptyTargetLabelRes(EmptyTargetReason.INCOMPATIBLE))

        assertEquals(R.string.detail_no_apk, emptyAssetPickerLabelRes(apkCount = 0))
        assertEquals(R.string.variant_field_choose, emptyAssetPickerLabelRes(apkCount = 1))
        assertEquals(R.string.variant_field_choose, emptyAssetPickerLabelRes(apkCount = 2))

        assertFalse(shouldShowAssetPickerChevron(apkCount = 0, hasSelectedAsset = false))
        assertTrue(shouldShowAssetPickerChevron(apkCount = 1, hasSelectedAsset = false))
        assertFalse(shouldShowAssetPickerChevron(apkCount = 1, hasSelectedAsset = true))
        assertTrue(shouldShowAssetPickerChevron(apkCount = 2, hasSelectedAsset = false))
        assertTrue(shouldShowAssetPickerChevron(apkCount = 2, hasSelectedAsset = true))
    }

    @Test
    fun resolveLaunchIntentRunsOffCallerThreadAndReturnsNullOnFailure() =
        runBlocking {
            val callerThread = Thread.currentThread()
            var lookupThread: Thread? = null
            val resolved =
                resolveLaunchIntent {
                    lookupThread = Thread.currentThread()
                    "launch-intent"
                }
            assertEquals("launch-intent", resolved)
            assertNotEquals(callerThread, lookupThread)

            val failed = resolveLaunchIntent<String> { throw SecurityException("removed") }
            assertNull(failed)
        }

    @Test
    fun ignoredModulesSnapshotMatchesLegacyBehaviorAndReusesCachedMap() {
        val douyin = uiModule("com.ss.aweme", title = "Douyin Helper", summary = "抖音 视频工具")
        val wechat = uiModule("com.tencent.mm", title = "WeChat Tweaks", summary = "微信 助手")
        val modules = listOf(douyin, wechat)
        val byPackage = CountingMap(modules.associateBy { it.packageName })

        // Single-word, multi-word, Unicode-space, and blank inputs match legacy matchesText results.
        for (query in listOf("douyin", "douyin 抖音", " \u3000抖音\t视频 ", "   ", "")) {
            val expected = if (query.trim().isEmpty()) 0 else modules.count { it.matchesText(query.trim()) }
            assertEquals("query=<$query>", expected, countKeywordMatches(modules, query))
        }

        val snapshot =
            buildIgnoredModulesSnapshot(
                modules = modules,
                byPackage = byPackage,
                ignored = setOf("com.ss.aweme", "com.removed.mod"),
                keywords = listOf("douyin", " \u3000抖音\t视频 ", "   "),
                draft = "wechat 微信",
            )
        assertEquals(
            listOf(
                IgnoredModuleItem("com.ss.aweme", "Douyin Helper"),
                IgnoredModuleItem("com.removed.mod", "com.removed.mod"),
            ),
            snapshot.items,
        )
        assertEquals(
            listOf(
                IgnoredKeywordItem("douyin", 1),
                IgnoredKeywordItem(" \u3000抖音\t视频 ", 1),
                IgnoredKeywordItem("   ", 0),
            ),
            snapshot.keywords,
        )
        assertEquals(1, snapshot.keywordMatchCount)
        assertEquals(0, byPackage.keySetReads)
        assertEquals(2, byPackage.lookups)

        // Blank draft yields null match count without scanning modules.
        val countingModules = CountingList(modules)
        val blankDraft =
            buildIgnoredModulesSnapshot(
                modules = countingModules,
                byPackage = byPackage,
                ignored = emptySet(),
                keywords = emptyList(),
                draft = "   ",
            )
        assertNull(blankDraft.keywordMatchCount)
        assertEquals(0, countingModules.reads)

        // Cached keyword counts produce identical snapshots with 0 catalog scans on full cache hits.
        val cachedCounts =
            mapOf(
                normalizeKeywordCacheKey("douyin") to 1,
                normalizeKeywordCacheKey(" \u3000抖音\t视频 ") to 1,
                normalizeKeywordCacheKey("   ") to 0,
                normalizeKeywordCacheKey("wechat 微信") to 1,
            )
        val cachedSnapshot =
            buildIgnoredModulesSnapshot(
                modules = countingModules,
                byPackage = byPackage,
                ignored = setOf("com.ss.aweme", "com.removed.mod"),
                keywords = listOf("douyin", " \u3000抖音\t视频 ", "   "),
                draft = "wechat\u3000微信",
                cachedKeywordCounts = cachedCounts,
            )
        assertEquals(snapshot, cachedSnapshot)
        assertEquals(0, countingModules.reads)

        // Partial cache hit scans only the uncached keyword once.
        val partialCached =
            buildIgnoredModulesSnapshot(
                modules = countingModules,
                byPackage = byPackage,
                ignored = emptySet(),
                keywords = listOf("douyin", "wechat"),
                draft = "wechat",
                cachedKeywordCounts = mapOf(normalizeKeywordCacheKey("douyin") to 1),
            )
        assertEquals(
            listOf(
                IgnoredKeywordItem("douyin", 1),
                IgnoredKeywordItem("wechat", 1),
            ),
            partialCached.keywords,
        )
        assertEquals(1, partialCached.keywordMatchCount)
        assertEquals(modules.size, countingModules.reads)

        // Null modules keeps matchCount and draftCount null even if cachedKeywordCounts is populated.
        val nullModulesSnapshot =
            buildIgnoredModulesSnapshot(
                modules = null,
                byPackage = byPackage,
                ignored = emptySet(),
                keywords = listOf("douyin"),
                draft = "wechat",
                cachedKeywordCounts = cachedCounts,
            )
        assertEquals(listOf(IgnoredKeywordItem("douyin", null)), nullModulesSnapshot.keywords)
        assertNull(nullModulesSnapshot.keywordMatchCount)
    }

    @Test
    fun favouritesBadgeResolutionScalesWithFavouriteCountNotCatalogSize() {
        val catalog = List(500) { i -> uiModule("dev.example.mod$i", title = "Mod $i") }
        val byPackage = CountingMap(catalog.associateBy { it.packageName })
        val installed =
            listOf(
                uiInstalled("dev.example.mod1", code = 2),
                uiInstalled("dev.example.renamed", code = 3),
                uiInstalled("dev.example.mod400", code = 4),
            )
        val links = mapOf("dev.example.renamed" to "dev.example.mod2")
        val favourites = listOf("dev.example.mod1", "dev.example.mod2", "dev.example.missing")
        val hidden = HiddenModules(packages = setOf("dev.example.mod2"))

        val visible = buildFavouriteModules(favourites, byPackage, hidden)
        assertEquals(listOf("dev.example.mod1"), visible.map { it.packageName })

        val lookupsBeforeBadges = byPackage.lookups
        val resolved = resolveFavouriteInstalledCopies(favourites, byPackage, installed, links)
        val badgeLookups = byPackage.lookups - lookupsBeforeBadges
        val legacyCopies = InstalledCopies.build(installed, links)
        val legacyExpected =
            favourites
                .filter { it in byPackage }
                .mapNotNull { repo -> legacyCopies.forRepo(repo)?.let { repo to it } }
                .toMap()

        assertEquals(legacyExpected, resolved)
        assertEquals(setOf("dev.example.mod1", "dev.example.mod2"), resolved.keys)
        assertEquals(0, byPackage.keySetReads)
        assertEquals(favourites.size, badgeLookups)
    }

    @Test
    fun authorShelfFiltersAndSortsOnceAndLinkUpdatesAvoidCatalogRescan() {
        val older = uiModule("dev.a.old", contributor = "Alice", latestTime = "2026-01-01T00:00:00Z")
        val newer = uiModule("dev.a.new", contributor = "alice", latestTime = "2026-03-01T00:00:00Z")
        val unpublished = uiModule("dev.a.unpub", contributor = "ALICE", latest = null, latestTime = null)
        val other = uiModule("dev.b.other", contributor = "Bob", latestTime = "2026-04-01T00:00:00Z")
        val catalog = CountingList(listOf(older, unpublished, other, newer))

        val shelf = buildAuthorShelf(catalog, "Alice")
        assertEquals(listOf(newer, older, unpublished), shelf)

        val readsAfterShelf = catalog.reads
        val hidden = HiddenModules(packages = setOf(older.packageName))
        val visible = shelf.filterNot(hidden::hides)
        assertEquals(listOf(newer, unpublished), visible)
        assertEquals(readsAfterShelf, catalog.reads)

        val byPackage = listOf(older, newer, unpublished, other).associateBy { it.packageName }
        val installed = listOf(uiInstalled("dev.a.renamed"))
        val linkedPackages = repoPackagesOf(installed, byPackage, mapOf("dev.a.renamed" to "dev.a.new"))
        assertEquals(setOf("dev.a.new"), linkedPackages)
        assertEquals(readsAfterShelf, catalog.reads)
    }

    @Test
    fun skippedItemsFlowCoalescesOffloadsCancelsSupersededAndReusesCachedMap() =
        runTest {
            val dispatcher = QueuedDispatcher()
            val modA = uiModule("dev.example.a", title = "Alpha", latest = "2-2.0", latestBeta = "3-3.0-beta")
            val modB = uiModule("dev.example.b", title = "Beta", latest = "5-5.0")
            val cachedMap = CountingMap(listOf(modA, modB).associateBy { it.packageName })

            val byPackageFlow = MutableStateFlow<Map<String, Module>>(cachedMap)
            val skippedFlow = MutableStateFlow(mapOf("dev.example.b" to SkippedVersion("4-4.0")))
            val ignoredFlow = MutableStateFlow(setOf("dev.example.a"))
            val linksFlow = MutableStateFlow<Map<String, String>>(emptyMap())
            val preReleasesFlow = MutableStateFlow<Set<String>>(emptySet())
            val emitted = mutableListOf<List<SkippedItem>>()

            backgroundScope.launch {
                skippedItemsFlow(
                    byPackage = byPackageFlow,
                    skippedUpdates = skippedFlow,
                    ignoredUpdates = ignoredFlow,
                    links = linksFlow,
                    preReleaseModules = preReleasesFlow,
                    dispatcher = dispatcher,
                ).collect { emitted += it }
            }
            runCurrent()
            // Zero main-thread map lookups before the background dispatcher runs.
            assertEquals(0, cachedMap.lookups)
            assertEquals(1, dispatcher.pendingCount)

            // Updating preferences before the first background pass cancels the superseded rebuild.
            preReleasesFlow.value = setOf("dev.example.a")
            linksFlow.value = mapOf("dev.example.alias" to "dev.example.b")
            runCurrent()
            assertEquals(0, cachedMap.lookups)

            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(1, emitted.size)
            assertEquals(
                buildSkippedItems(
                    byPackage = cachedMap,
                    skipped = skippedFlow.value,
                    ignored = ignoredFlow.value,
                    links = linksFlow.value,
                    preReleases = preReleasesFlow.value,
                ),
                emitted.single(),
            )
            assertEquals(listOf("Alpha", "Beta"), emitted.single().map { it.title })
            assertEquals("3.0-beta", emitted.single().first().latestVersion)
            assertEquals(0, cachedMap.keySetReads)
        }

    @Test
    fun benchmark2000ModulesAnd50KeywordsConfirmsZeroMainThreadScans() =
        runTest {
            val rawCatalog =
                List(2_000) { i ->
                    uiModule(
                        packageName = "dev.example.mod$i",
                        title = "Module $i",
                        summary = if (i % 7 == 0) "networking tools helper" else "utility extension",
                        contributor = if (i % 20 == 0) "AuthorA" else "AuthorB",
                        latestTime = "2026-01-${(i % 28 + 1).toString().padStart(2, '0')}T00:00:00Z",
                    )
                }
            val keywords = List(50) { k -> "tools helper $k" }
            val ignored = setOf("dev.example.mod0", "dev.example.mod10", "dev.example.mod20")
            val draft = "networking helper"

            // Baseline: synchronous main-thread associateBy + O(K * N) matchesText regex splits.
            val baselineStartNs = System.nanoTime()
            val baselineMap = rawCatalog.associateBy { it.packageName }
            val baselineItems = ignored.map { IgnoredModuleItem(it, baselineMap[it]?.title ?: it) }
            val baselineKeywords =
                keywords.map { kw ->
                    IgnoredKeywordItem(kw, rawCatalog.count { it.matchesText(kw.trim()) })
                }
            val baselineDraft = rawCatalog.count { it.matchesText(draft.trim()) }
            val baselineNs = System.nanoTime() - baselineStartNs

            // Post-fix: cached map + pre-split terms offloaded to background dispatcher -> 0 main-thread reads.
            val countingCatalog = CountingList(rawCatalog)
            val dispatcher = QueuedDispatcher()
            var postFixSnapshot: IgnoredModulesSnapshot? = null

            val postFixMainStartNs = System.nanoTime()
            val job =
                launch {
                    val cachedMap = withContext(dispatcher) { countingCatalog.associateBy { it.packageName } }
                    postFixSnapshot =
                        withContext(dispatcher) {
                            buildIgnoredModulesSnapshot(
                                modules = countingCatalog,
                                byPackage = cachedMap,
                                ignored = ignored,
                                keywords = keywords,
                                draft = draft,
                            )
                        }
                }
            runCurrent()
            val postFixMainNs = System.nanoTime() - postFixMainStartNs

            assertEquals(0, countingCatalog.reads)
            assertTrue("Expected queued background work", dispatcher.pendingCount > 0)

            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            job.join()

            val snapshot = postFixSnapshot!!
            assertEquals(baselineItems, snapshot.items)
            assertEquals(baselineKeywords, snapshot.keywords)
            assertEquals(baselineDraft, snapshot.keywordMatchCount)
            println(
                "ViewModelScanBenchmark (2000 modules, 50 keywords): baselineSync=${baselineNs / 1_000}us, " +
                    "postFixMainThread=${postFixMainNs / 1_000}us, mainReads=0",
            )
        }

    private class CountingMap<K, V>(
        private val delegate: Map<K, V>,
    ) : Map<K, V> by delegate {
        var lookups = 0
        var keySetReads = 0

        override fun get(key: K): V? {
            lookups++
            return delegate[key]
        }

        override fun containsKey(key: K): Boolean {
            lookups++
            return delegate.containsKey(key)
        }

        override val keys: Set<K>
            get() {
                keySetReads++
                return delegate.keys
            }
    }

    @Test
    fun resolveUserErrorMapsDownloadMirrorAndTransportErrorsWithoutLeakingRawMessages() {
        val fallback = R.string.detail_download_failed
        assertEquals(LocalizedError(R.string.error_network), UnknownHostException("no dns").resolveUserError(fallback))
        assertEquals(LocalizedError(R.string.error_timeout), SocketTimeoutException("timed out").resolveUserError(fallback))
        assertEquals(LocalizedError(R.string.error_timeout), InterruptedIOException("timeout").resolveUserError(fallback))
        assertEquals(LocalizedError(R.string.error_http, listOf(502)), HttpStatusException(502).resolveUserError(fallback))
        assertEquals(
            LocalizedError(R.string.error_download_unexpected_html),
            UnexpectedContentTypeException("text/html; charset=utf-8").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_unexpected_html),
            IOException("Unexpected HTML response").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_invalid_apk),
            IOException("Invalid APK payload").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_incomplete),
            IOException("Incomplete download: 10 of 100 bytes").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_incomplete),
            IOException("Downloaded size 10 does not match 100").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_invalid_url),
            CleartextNotPermittedException().resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_invalid_url),
            IOException("Invalid download URL").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_invalid_url),
            IOException("No download URL available").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.error_download_empty_response),
            IOException("Empty response").resolveUserError(fallback),
        )
        assertEquals(
            LocalizedError(R.string.download_cancelled),
            IOException("Download cancelled").resolveUserError(fallback),
        )
        assertEquals(LocalizedError(R.string.error_network), IOException("raw socket error").resolveUserError(fallback))
        assertEquals(LocalizedError(fallback), IllegalStateException("internal raw detail").resolveUserError(fallback))
    }

    private fun fakeLazyListItemInfo(
        index: Int,
        key: Any,
        offset: Int,
        size: Int,
    ): LazyListItemInfo =
        object : LazyListItemInfo {
            override val index: Int = index
            override val key: Any = key
            override val offset: Int = offset
            override val size: Int = size
        }

    private fun fakeLazyListLayoutInfo(
        items: List<LazyListItemInfo>,
        beforeContentPadding: Int = 0,
    ): LazyListLayoutInfo =
        object : LazyListLayoutInfo {
            override val visibleItemsInfo: List<LazyListItemInfo> = items
            override val viewportStartOffset: Int = -beforeContentPadding
            override val viewportEndOffset: Int = 2000
            override val totalItemsCount: Int = items.size
            override val beforeContentPadding: Int = beforeContentPadding
        }
}
