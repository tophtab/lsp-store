package io.github.tophtab.lspstore

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.ModuleInstallRun
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.ui.RefreshScrollGate
import io.github.tophtab.lspstore.ui.design.splitScaffoldPadding
import io.github.tophtab.lspstore.ui.screens.detail.AiBodyLine
import io.github.tophtab.lspstore.ui.screens.detail.AiBodySection
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import io.github.tophtab.lspstore.ui.screens.detail.isInstalledRelease
import io.github.tophtab.lspstore.ui.screens.detail.parseAiBody
import io.github.tophtab.lspstore.ui.screens.detail.releaseLine
import io.github.tophtab.lspstore.ui.screens.detail.withoutProgress
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUiState
import io.github.tophtab.lspstore.ui.screens.installed.withoutProgress
import io.github.tophtab.lspstore.ui.screens.library.PinnedHistoryHeader
import io.github.tophtab.lspstore.ui.screens.library.VisibleHistorySlot
import io.github.tophtab.lspstore.ui.screens.library.computePinnedHistoryHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiStateHelpersTest {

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
    fun pinnedHistoryHeaderTracksExpandedItemOffsetAndDisappearsPastTop() {
        fun slot(top: Int, size: Int = 1200) = listOf(VisibleHistorySlot("a", 0, top, size), VisibleHistorySlot("b", 1, top + size + 30, 200))
        assertNull(computePinnedHistoryHeader(slot(12), setOf("a"), 180))
        assertEquals(PinnedHistoryHeader("a", 0, 0), computePinnedHistoryHeader(slot(-400), setOf("a"), 180))
        assertEquals(PinnedHistoryHeader("a", 0, -80), computePinnedHistoryHeader(slot(-1100), setOf("a"), 180))
        assertNull(computePinnedHistoryHeader(slot(-1200), setOf("a"), 180))
        assertNull(computePinnedHistoryHeader(slot(-50, 200), setOf("b"), 180))
    }

    @Test
    fun progressStrippingIsolatesByteUpdatesOnInstalledAndDetailPages() = runTest {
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
        installedFull.value = installedFull.value.copy(rowStates = installedFull.value.rowStates + ("a" to installedFull.value.rowStates.getValue("a").copy(noticeVisible = false)))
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
        val raw = """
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
    fun splitScaffoldPaddingSeparatesBottomFromContainerInLtrAndRtl() {
        val raw = PaddingValues(start = 16.dp, top = 64.dp, end = 40.dp, bottom = 24.dp)
        val split = raw.splitScaffoldPadding()

        assertEquals(24.dp, split.bottomPadding)
        assertEquals(0.dp, split.containerPadding.calculateBottomPadding())
        assertEquals(64.dp, split.containerPadding.calculateTopPadding())
        assertEquals(16.dp, split.containerPadding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(40.dp, split.containerPadding.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(40.dp, split.containerPadding.calculateLeftPadding(LayoutDirection.Rtl))
        assertEquals(16.dp, split.containerPadding.calculateRightPadding(LayoutDirection.Rtl))

        val listPadding = split.scrollContentPadding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 32.dp)
        assertEquals(12.dp, listPadding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(4.dp, listPadding.calculateTopPadding())
        assertEquals(12.dp, listPadding.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(56.dp, listPadding.calculateBottomPadding())
    }
}
