package io.github.tophtab.lspstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.tophtab.lspstore.domain.model.UpdateMode

/** The three states and the only interpretation of the two legacy booleans. */
class UpdateModeTest {

    @Test
    fun onlyAutoRootInstallsSilently() {
        assertEquals(listOf(false, true, true), UpdateMode.entries.map { it.backgroundCheck })
        assertEquals(listOf(false, false, true), UpdateMode.entries.map { it.autoUpdateRoot })
        assertFalse(UpdateMode.OFF.backgroundCheck)
        assertTrue(UpdateMode.NOTIFY.backgroundCheck)
        assertTrue(UpdateMode.AUTO_ROOT.autoUpdateRoot)
    }

    @Test
    fun autoRootWinsOverAStaleBackgroundFlag() {
        assertEquals(
            UpdateMode.AUTO_ROOT,
            UpdateMode.fromStored(rootInstall = true, backgroundCheck = false, autoUpdateRoot = true),
        )
        assertEquals(
            UpdateMode.AUTO_ROOT,
            UpdateMode.fromStored(rootInstall = true, backgroundCheck = true, autoUpdateRoot = true),
        )
    }

    @Test
    fun withoutRootAutoInstallDegradesToNotify() {
        assertEquals(
            UpdateMode.NOTIFY,
            UpdateMode.fromStored(rootInstall = false, backgroundCheck = true, autoUpdateRoot = true),
        )
        assertEquals(
            UpdateMode.OFF,
            UpdateMode.fromStored(rootInstall = false, backgroundCheck = false, autoUpdateRoot = true),
        )
    }

    @Test
    fun backgroundOnlyIsNotifyAndNeitherIsOff() {
        assertEquals(
            UpdateMode.NOTIFY,
            UpdateMode.fromStored(rootInstall = true, backgroundCheck = true, autoUpdateRoot = false),
        )
        assertEquals(
            UpdateMode.NOTIFY,
            UpdateMode.fromStored(rootInstall = false, backgroundCheck = true, autoUpdateRoot = false),
        )
        assertEquals(
            UpdateMode.OFF,
            UpdateMode.fromStored(rootInstall = true, backgroundCheck = false, autoUpdateRoot = false),
        )
    }
}
