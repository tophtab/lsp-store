package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * WebDAV intervals are whole hours inside the same 1..168 range the settings
 * repository clamps to; the scheduler aliases the model's bounds.
 */
class WebDavSchedulerTest {

    @Test
    fun intervalsAcceptWholeHoursInRange() {
        assertEquals(1, WebDavSyncScheduler.parseIntervalHours("1"))
        assertEquals(6, WebDavSyncScheduler.parseIntervalHours("6"))
        assertEquals(168, WebDavSyncScheduler.parseIntervalHours("168"))
        assertEquals(7, WebDavSyncScheduler.parseIntervalHours("007"))
        assertEquals(12, WebDavSyncScheduler.parseIntervalHours(" 12 "))
    }

    @Test
    fun intervalsRejectOutOfRangeAndMalformedInput() {
        listOf("", "   ", "0", "169", "-5", "1.5", "12h", "999").forEach {
            assertNull(it, WebDavSyncScheduler.parseIntervalHours(it))
        }
    }

    @Test
    fun schedulerBoundsMatchTheModelDefaults() {
        assertEquals(WebDavSettings.DEFAULT_INTERVAL_HOURS, WebDavSyncScheduler.DEFAULT_INTERVAL_HOURS)
        assertEquals(WebDavSettings.MIN_INTERVAL_HOURS, WebDavSyncScheduler.MIN_INTERVAL_HOURS)
        assertEquals(WebDavSettings.MAX_INTERVAL_HOURS, WebDavSyncScheduler.MAX_INTERVAL_HOURS)
        assertEquals(6, WebDavSettings.DEFAULT_INTERVAL_HOURS)
    }
}
