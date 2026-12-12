package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.ui.screens.library.PinnedHistoryHeader
import io.github.tophtab.lspstore.ui.screens.library.VisibleHistorySlot
import io.github.tophtab.lspstore.ui.screens.library.computePinnedHistoryHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PinnedHistoryHeaderTest {

    @Test
    fun notPinnedWhenExpandedItemHeaderIsStillOnScreen() {
        val slots = listOf(
            VisibleHistorySlot(id = "a", index = 0, visualTop = 12, size = 1200),
            VisibleHistorySlot(id = "b", index = 1, visualTop = 1240, size = 200),
        )
        assertNull(computePinnedHistoryHeader(slots, setOf("a"), headerHeightPx = 180))
    }

    @Test
    fun pinnedFlushAtTopWhileExpandedBodyRemainsBelowHeaderHeight() {
        val slots = listOf(
            VisibleHistorySlot(id = "a", index = 0, visualTop = -400, size = 1200),
            VisibleHistorySlot(id = "b", index = 1, visualTop = 830, size = 200),
        )
        assertEquals(
            PinnedHistoryHeader(id = "a", index = 0, translationY = 0),
            computePinnedHistoryHeader(slots, setOf("a"), headerHeightPx = 180),
        )
    }

    @Test
    fun smoothlyPushesOffTopAsBottomOfExpandedItemApproachesViewportTop() {
        val slots = listOf(
            VisibleHistorySlot(id = "a", index = 0, visualTop = -1100, size = 1200),
            VisibleHistorySlot(id = "b", index = 1, visualTop = 130, size = 200),
        )
        assertEquals(
            PinnedHistoryHeader(id = "a", index = 0, translationY = -80),
            computePinnedHistoryHeader(slots, setOf("a"), headerHeightPx = 180),
        )
    }

    @Test
    fun disappearsOnceExpandedItemHasScrolledCompletelyPastTop() {
        val slots = listOf(
            VisibleHistorySlot(id = "a", index = 0, visualTop = -1200, size = 1200),
            VisibleHistorySlot(id = "b", index = 1, visualTop = 30, size = 200),
        )
        assertNull(computePinnedHistoryHeader(slots, setOf("a"), headerHeightPx = 180))
    }

    @Test
    fun ignoresCollapsedItemEvenWhenScrolledPartiallyPastTop() {
        val slots = listOf(
            VisibleHistorySlot(id = "a", index = 0, visualTop = -50, size = 200),
            VisibleHistorySlot(id = "b", index = 1, visualTop = 180, size = 200),
        )
        assertNull(computePinnedHistoryHeader(slots, setOf("b"), headerHeightPx = 180))
    }
}
