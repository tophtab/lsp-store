package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.ui.components.IGNORE_HOLD_MILLIS
import io.github.tophtab.lspstore.ui.components.IgnoreHoldCoordinator
import io.github.tophtab.lspstore.ui.components.IgnoreHoldGesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IgnoreHoldTest {
    private class Card(
        platformLongPressMillis: Long = 500L,
    ) {
        var opened = 0
        var ignored = 0
        var readyFeedback = 0
        var rejectFeedback = 0
        val gesture =
            IgnoreHoldGesture(
                platformLongPressMillis = platformLongPressMillis,
                onOpen = { opened++ },
                onIgnore = { ignored++ },
                onReady = { readyFeedback++ },
                onReject = { rejectFeedback++ },
            )

        fun press(
            coordinator: IgnoreHoldCoordinator,
            pointerId: Long,
            atMillis: Long = 0L,
        ) {
            gesture.press(atMillis)
            if (!coordinator.claim(gesture, pointerId)) gesture.cancel()
        }

        fun release(
            atMillis: Long = 2_000L,
            insideCard: Boolean = true,
        ) {
            gesture.release(atMillis, insideCard)
            // Surface also dispatches onClick; captured/cancelled holds must swallow it.
            gesture.open()
        }
    }

    @Test
    fun tapCaptureAndCommitThresholds() {
        // Short tap (< 400ms) opens; 400..499ms cancels & swallows; 500ms commits.
        data class Case(
            val duration: Long,
            val opened: Int,
            val ignored: Int,
            val ready: Int,
        )
        listOf(
            Case(120L, opened = 1, ignored = 0, ready = 0),
            Case(399L, opened = 1, ignored = 0, ready = 0),
            Case(400L, opened = 0, ignored = 0, ready = 0),
            Case(499L, opened = 0, ignored = 0, ready = 0),
            Case(500L, opened = 0, ignored = 1, ready = 1),
        ).forEach { (ms, expOpen, expIgnore, expReady) ->
            val card = Card()
            card.gesture.press(10_000L)
            card.release(10_000L + ms)
            assertEquals("open@$ms", expOpen, card.opened)
            assertEquals("ignore@$ms", expIgnore, card.ignored)
            assertEquals("ready@$ms", expReady, card.readyFeedback)
            assertFalse(card.gesture.isPressed)
        }

        // Accessibility click without pointer works, and re-enables after finish().
        val a11y = Card(platformLongPressMillis = 250L)
        a11y.gesture.open()
        assertEquals(1, a11y.opened)
        a11y.gesture.press(0L)
        a11y.release(400L)
        assertEquals(1, a11y.opened)
        a11y.gesture.finish()
        a11y.gesture.open()
        assertEquals(2, a11y.opened)

        // Capture starts at min(platformLongPressMillis, 400ms).
        listOf(250L to 250L, 3_000L to 400L).forEach { (platform, expected) ->
            val c = Card(platformLongPressMillis = platform)
            c.gesture.press(0L)
            c.gesture.advance(expected - 1)
            assertFalse(c.gesture.captured)
            c.gesture.advance(expected)
            assertTrue(c.gesture.captured)
            assertFalse(c.gesture.isReady)
            c.release(expected + 1)
            assertEquals(0, c.opened)
            assertEquals(0, c.ignored)
        }

        // Holding past deadline arms and vibrates once; double release commits once.
        val held = Card()
        held.gesture.press(0L)
        held.gesture.advance(IGNORE_HOLD_MILLIS)
        held.gesture.advance(4_000L)
        assertTrue(held.gesture.isReady)
        assertEquals(1, held.readyFeedback)
        assertEquals(0, held.ignored)
        held.release(4_001L)
        held.release(4_002L)
        assertEquals(1, held.ignored)
        assertEquals(0, held.opened)
    }

    @Test
    fun pointerLeaveMultitouchInterruptionAndReset() {
        // Moving outside after ready rejects once and cannot re-arm; outside up also rejects.
        val leave = Card()
        leave.gesture.press(0L)
        leave.gesture.advance(IGNORE_HOLD_MILLIS)
        leave.gesture.updatePointer(1_710L, insideCard = false)
        leave.gesture.updatePointer(1_720L, insideCard = false)
        leave.gesture.updatePointer(1_730L, insideCard = true)
        leave.release(2_000L)
        assertEquals(1, leave.rejectFeedback)
        assertEquals(0, leave.ignored)
        assertTrue(leave.gesture.captured)

        val outsideUp = Card()
        outsideUp.gesture.press(0L)
        outsideUp.gesture.advance(IGNORE_HOLD_MILLIS)
        outsideUp.release(1_701L, insideCard = false)
        assertEquals(1, outsideUp.rejectFeedback)
        assertEquals(0, outsideUp.ignored)

        // Leave before ready cancels without reject feedback.
        val earlyLeave = Card(platformLongPressMillis = 250L)
        earlyLeave.gesture.press(0L)
        earlyLeave.gesture.advance(250L)
        earlyLeave.gesture.updatePointer(400L, insideCard = false)
        earlyLeave.gesture.updatePointer(1_800L, insideCard = true)
        earlyLeave.release(2_000L)
        assertTrue(earlyLeave.gesture.captured)
        assertEquals(0, earlyLeave.rejectFeedback)
        assertEquals(0, earlyLeave.ignored)

        // Second finger & scroll interruption: before capture does not capture; after ready stays captured.
        data class Interruption(
            val readyFirst: Boolean,
            val otherPointers: Boolean,
            val interrupted: Boolean,
            val expectCaptured: Boolean,
        )
        listOf(
            Interruption(readyFirst = false, otherPointers = true, interrupted = false, expectCaptured = false),
            Interruption(readyFirst = true, otherPointers = true, interrupted = false, expectCaptured = true),
            Interruption(readyFirst = false, otherPointers = false, interrupted = true, expectCaptured = false),
            Interruption(readyFirst = true, otherPointers = false, interrupted = true, expectCaptured = true),
        ).forEach { case ->
            val c = Card()
            c.gesture.press(0L)
            if (case.readyFirst) c.gesture.advance(IGNORE_HOLD_MILLIS)
            c.gesture.updatePointer(
                if (case.readyFirst) 1_800L else 100L,
                insideCard = true,
                hasOtherPointers = case.otherPointers,
                interrupted = case.interrupted,
            )
            c.gesture.advance(2_000L)
            c.release(2_001L)
            assertEquals(case.expectCaptured, c.gesture.captured)
            assertEquals(0, c.ignored)
            assertEquals(0, c.opened)
            assertEquals(0, c.rejectFeedback)
        }

        // Second finger on deadline & disposal cancel; subsequent press works normally.
        val onDeadline = Card()
        onDeadline.gesture.press(0L)
        onDeadline.gesture.updatePointer(IGNORE_HOLD_MILLIS, insideCard = true, hasOtherPointers = true)
        onDeadline.release(1_800L)
        assertEquals(0, onDeadline.readyFeedback)
        assertEquals(0, onDeadline.ignored)

        val disposed = Card()
        disposed.gesture.press(0L)
        disposed.gesture.advance(IGNORE_HOLD_MILLIS)
        disposed.gesture.cancel(movedOutside = true)
        disposed.release(2_000L)
        assertEquals(0, disposed.ignored)
        disposed.gesture.press(3_000L)
        disposed.release(3_100L)
        assertEquals(1, disposed.opened)
        disposed.gesture.press(4_000L)
        disposed.release(4_000L + IGNORE_HOLD_MILLIS)
        assertEquals(1, disposed.ignored)
    }

    @Test
    fun coordinatorMultitouchAcrossHitPathsAndDraining() {
        // Second finger on another card cancels ready card and keeps coordinator captured.
        val c1 = IgnoreHoldCoordinator()
        val first = Card()
        val second = Card()
        c1.observePointers(setOf(1L), setOf(1L))
        first.press(c1, 1L)
        first.gesture.advance(IGNORE_HOLD_MILLIS)
        c1.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        second.press(c1, 2L, 1_800L)
        first.release()
        second.release(4_000L)
        assertEquals(0, first.ignored + second.ignored + first.opened + second.opened)
        assertFalse(first.gesture.isReady)
        assertTrue(c1.captured)

        // Second finger before capture cancels without capturing; after capture stays captured.
        val c2 = IgnoreHoldCoordinator()
        val early = Card()
        c2.observePointers(setOf(1L), setOf(1L))
        early.press(c2, 1L)
        c2.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        c2.observePointers(setOf(1L), setOf(1L, 2L))
        early.gesture.advance(IGNORE_HOLD_MILLIS)
        early.release()
        assertFalse(c2.captured)
        assertEquals(0, early.ignored + early.opened)

        val c3 = IgnoreHoldCoordinator()
        val mid = Card(platformLongPressMillis = 250L)
        c3.observePointers(setOf(1L), setOf(1L))
        mid.press(c3, 1L)
        mid.gesture.advance(250L)
        c3.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        mid.gesture.advance(IGNORE_HOLD_MILLIS)
        mid.release()
        assertTrue(c3.captured)
        assertEquals(0, mid.readyFeedback + mid.ignored + mid.opened)

        // Lifting primary finger first keeps draining until final pass releases ownership.
        val c4 = IgnoreHoldCoordinator()
        val a = Card()
        val b = Card()
        c4.observePointers(setOf(1L), setOf(1L))
        a.press(c4, 1L)
        a.gesture.advance(IGNORE_HOLD_MILLIS)
        c4.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        c4.observePointers(setOf(2L), setOf(1L, 2L))
        a.release()
        c4.detach(a.gesture)
        a.gesture.finish()
        c4.observePointers(setOf(2L), setOf(2L))
        assertTrue(c4.captured && c4.consumesAtHost(2L))
        b.press(c4, 2L, 3_000L)
        b.release(5_000L)
        assertEquals(0, a.ignored + b.ignored + b.opened)
        c4.observePointers(emptySet(), setOf(2L))
        assertTrue(c4.captured && c4.consumesAtHost(1L) && c4.consumesAtHost(2L))
        c4.finish()
        assertFalse(c4.captured)
    }

    @Test
    fun coordinatorOwnershipDetachSyntheticCancelAndOutsideTouches() {
        // Card removed while captured blocks replacement claims; disposal before capture stays uncaptured.
        val c1 = IgnoreHoldCoordinator()
        val removed = Card()
        val replacement = Card()
        c1.observePointers(setOf(1L), setOf(1L))
        removed.press(c1, 1L)
        removed.gesture.advance(IGNORE_HOLD_MILLIS)
        c1.detach(removed.gesture)
        removed.gesture.finish()
        c1.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        replacement.press(c1, 2L, 2_000L)
        replacement.release(4_000L)
        assertTrue(c1.captured)
        assertEquals(0, removed.ignored + replacement.ignored + replacement.opened)

        val c2 = IgnoreHoldCoordinator()
        val preDetach = Card()
        c2.observePointers(setOf(1L), setOf(1L))
        preDetach.press(c2, 1L)
        c2.detach(preDetach.gesture)
        preDetach.release()
        assertFalse(c2.captured)

        // Valid hold stays owned through release and commits once; synthetic cancel prevents commit.
        val c3 = IgnoreHoldCoordinator()
        val valid = Card()
        c3.observePointers(setOf(1L), setOf(1L))
        valid.press(c3, 1L)
        valid.gesture.advance(IGNORE_HOLD_MILLIS)
        c3.observePointers(emptySet(), setOf(1L))
        assertTrue(c3.owns(valid.gesture) && c3.captured && !c3.consumesAtHost(1L))
        valid.release()
        valid.release(2_001L)
        assertEquals(1, valid.ignored)
        assertEquals(0, valid.opened)
        c3.finish()
        valid.gesture.finish()
        valid.gesture.open()
        assertEquals(1, valid.opened)

        val c4 = IgnoreHoldCoordinator()
        val cancelled = Card()
        c4.observePointers(setOf(1L), setOf(1L))
        cancelled.press(c4, 1L)
        cancelled.gesture.advance(IGNORE_HOLD_MILLIS)
        assertFalse(c4.consumesAtHost(1L))
        cancelled.gesture.updatePointer(1_800L, insideCard = true, interrupted = true)
        cancelled.release(1_800L)
        assertEquals(0, cancelled.ignored + cancelled.opened)
        c4.detach(cancelled.gesture)
        cancelled.gesture.finish()
        assertTrue(c4.consumesAtHost(1L))
        c4.finish()
        assertFalse(c4.consumesAtHost(1L))

        // Second finger down before press cannot start a hold; outside touches never capture.
        val c5 = IgnoreHoldCoordinator()
        c5.observePointers(setOf(1L), setOf(1L))
        c5.observePointers(setOf(1L, 2L), setOf(1L, 2L))
        val blocked = Card()
        blocked.press(c5, 2L)
        blocked.release()
        assertFalse(c5.captured)
        assertEquals(0, blocked.ignored + blocked.opened)
        c5.observePointers(emptySet(), setOf(1L, 2L))
        c5.finish()
        val tap = Card()
        c5.observePointers(setOf(3L), setOf(3L))
        tap.press(c5, 3L, 3_000L)
        tap.release(3_120L)
        assertEquals(1, tap.opened)
        assertEquals(0, tap.ignored)
    }
}
