package io.github.tophtab.lspstore

import android.app.AppOpsManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.tophtab.lspstore.data.device.AutostartStatus

/**
 * MIUI/HyperOS treats only an explicit allow as autostart on. An untouched
 * switch reads MODE_DEFAULT, which earlier counted as on and skipped both the
 * root repair and the manual warning.
 */
class AutostartStatusTest {

    @Test
    fun onlyAnExplicitAllowCountsAsEnabled() {
        assertTrue(AutostartStatus.allowsAutostart(AppOpsManager.MODE_ALLOWED))
    }

    @Test
    fun untouchedAndDeniedSwitchesCountAsDisabled() {
        assertFalse(AutostartStatus.allowsAutostart(AppOpsManager.MODE_DEFAULT))
        assertFalse(AutostartStatus.allowsAutostart(AppOpsManager.MODE_IGNORED))
    }

    @Test
    fun unreadableSwitchCountsAsDisabled() {
        assertFalse(AutostartStatus.allowsAutostart(null))
        assertFalse(AutostartStatus.allowsAutostart(AppOpsManager.MODE_ERRORED))
    }
}
