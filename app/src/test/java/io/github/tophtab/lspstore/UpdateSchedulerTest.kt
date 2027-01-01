package io.github.tophtab.lspstore

import androidx.work.NetworkType
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.UpdateMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Custom background-check intervals are whole hours inside the same 1..168
 * range the settings repository clamps to, and the presets stay inside it.
 */
class UpdateSchedulerTest {
    @Test
    fun updateModeMappingAndShouldSchedule() {
        assertEquals(listOf(false, true, true), UpdateMode.entries.map { it.backgroundCheck })
        assertEquals(listOf(false, false, true), UpdateMode.entries.map { it.autoUpdateRoot })
        assertFalse(UpdateScheduler.shouldSchedule(UpdateMode.OFF))
        assertTrue(UpdateScheduler.shouldSchedule(UpdateMode.NOTIFY))
        assertTrue(UpdateScheduler.shouldSchedule(UpdateMode.AUTO_ROOT))

        // (installMode, backgroundCheck, autoUpdateRoot) -> expected UpdateMode
        val table =
            listOf(
                Triple(InstallMode.ROOT, false, true) to UpdateMode.AUTO_ROOT,
                Triple(InstallMode.ROOT, true, true) to UpdateMode.AUTO_ROOT,
                Triple(InstallMode.SYSTEM, true, true) to UpdateMode.NOTIFY,
                Triple(InstallMode.SYSTEM, false, true) to UpdateMode.OFF,
                Triple(InstallMode.ROOT, true, false) to UpdateMode.NOTIFY,
                Triple(InstallMode.SYSTEM, true, false) to UpdateMode.NOTIFY,
                Triple(InstallMode.ROOT, false, false) to UpdateMode.OFF,
                Triple(InstallMode.SYSTEM, false, false) to UpdateMode.OFF,
            )
        for ((flags, expected) in table) {
            assertEquals("$flags", expected, UpdateMode.fromStored(flags.first, flags.second, flags.third))
        }
        assertEquals(
            UpdateMode.AUTO_ROOT,
            UpdateMode.fromStored(
                installMode = InstallMode.SHIZUKU,
                backgroundCheck = false,
                autoUpdateRoot = true,
            ),
        )
        assertEquals(
            UpdateMode.NOTIFY,
            UpdateMode.fromStored(
                installMode = InstallMode.SYSTEM,
                backgroundCheck = true,
                autoUpdateRoot = true,
            ),
        )
    }

    @Test
    fun customIntervalsAcceptWholeHoursInRange() {
        assertEquals(1, UpdateScheduler.parseIntervalHours("1"))
        assertEquals(36, UpdateScheduler.parseIntervalHours("36"))
        assertEquals(168, UpdateScheduler.parseIntervalHours("168"))
        assertEquals(7, UpdateScheduler.parseIntervalHours("007"))
        assertEquals(12, UpdateScheduler.parseIntervalHours(" 12 "))
    }

    @Test
    fun customIntervalsRejectOutOfRangeAndMalformedInput() {
        listOf("", "   ", "0", "169", "-5", "1.5", "12h", "999").forEach {
            assertNull(it, UpdateScheduler.parseIntervalHours(it))
        }
    }

    @Test
    fun presetsAreDistinctAndInsideTheCustomRange() {
        val presets = UpdateScheduler.INTERVAL_OPTIONS
        assertEquals(presets.sorted(), presets)
        assertEquals(presets.distinct(), presets)
        presets.forEach {
            assertEquals(
                it,
                UpdateScheduler.parseIntervalHours(it.toString()),
            )
        }
    }

    @Test
    fun periodicRequestWaitsFullIntervalBeforeFirstRun() {
        val request = UpdateScheduler.buildWorkRequest(intervalHours = 72, wifiOnly = true)
        val expectedMillis = TimeUnit.HOURS.toMillis(72)

        assertEquals(expectedMillis, request.workSpec.intervalDuration)
        assertEquals(expectedMillis, request.workSpec.initialDelay)
        assertEquals(NetworkType.UNMETERED, request.workSpec.constraints.requiredNetworkType)
        assertTrue(request.workSpec.constraints.requiresBatteryNotLow())

        val metered = UpdateScheduler.buildWorkRequest(intervalHours = 999, wifiOnly = false)
        val maxMillis = TimeUnit.HOURS.toMillis(UpdateScheduler.MAX_INTERVAL_HOURS.toLong())
        assertEquals(maxMillis, metered.workSpec.intervalDuration)
        assertEquals(maxMillis, metered.workSpec.initialDelay)
        assertEquals(NetworkType.CONNECTED, metered.workSpec.constraints.requiredNetworkType)
    }

    @Test
    fun scheduleChangedIgnoresUnrelatedAndNotifyAutoSwitches() {
        assertFalse(
            UpdateScheduler.scheduleChanged(
                previousMode = UpdateMode.AUTO_ROOT,
                previousIntervalHours = 72,
                previousWifiOnly = true,
                nextMode = UpdateMode.AUTO_ROOT,
                nextIntervalHours = 72,
                nextWifiOnly = true,
            ),
        )
        assertFalse(
            UpdateScheduler.scheduleChanged(
                previousMode = UpdateMode.NOTIFY,
                previousIntervalHours = 72,
                previousWifiOnly = false,
                nextMode = UpdateMode.AUTO_ROOT,
                nextIntervalHours = 72,
                nextWifiOnly = false,
            ),
        )
        assertTrue(
            UpdateScheduler.scheduleChanged(
                previousMode = UpdateMode.OFF,
                previousIntervalHours = 72,
                previousWifiOnly = false,
                nextMode = UpdateMode.AUTO_ROOT,
                nextIntervalHours = 72,
                nextWifiOnly = false,
            ),
        )
        assertTrue(
            UpdateScheduler.scheduleChanged(
                previousMode = UpdateMode.AUTO_ROOT,
                previousIntervalHours = 72,
                previousWifiOnly = false,
                nextMode = UpdateMode.AUTO_ROOT,
                nextIntervalHours = 24,
                nextWifiOnly = false,
            ),
        )
        assertTrue(
            UpdateScheduler.scheduleChanged(
                previousMode = UpdateMode.AUTO_ROOT,
                previousIntervalHours = 72,
                previousWifiOnly = false,
                nextMode = UpdateMode.AUTO_ROOT,
                nextIntervalHours = 72,
                nextWifiOnly = true,
            ),
        )
    }
}
