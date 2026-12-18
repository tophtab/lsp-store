package io.github.tophtab.lspstore.data.webdav

import android.content.Context
import androidx.work.PeriodicWorkRequest
import io.github.tophtab.lspstore.data.update.buildHourlyPeriodicRequest
import io.github.tophtab.lspstore.data.update.syncPeriodicWork
import io.github.tophtab.lspstore.domain.model.WebDavSettings

/** Owns the single periodic WebDAV sync. */
object WebDavSyncScheduler {

    const val WORK_NAME = "webdav_app_sync"

    const val DEFAULT_INTERVAL_HOURS = WebDavSettings.DEFAULT_INTERVAL_HOURS
    const val MIN_INTERVAL_HOURS = WebDavSettings.MIN_INTERVAL_HOURS
    const val MAX_INTERVAL_HOURS = WebDavSettings.MAX_INTERVAL_HOURS

    fun parseIntervalHours(raw: String): Int? =
        raw.trim().toIntOrNull()?.takeIf { it in MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS }

    internal fun buildWorkRequest(intervalHours: Int): PeriodicWorkRequest =
        buildHourlyPeriodicRequest<WebDavSyncWorker>(intervalHours, MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)

    fun sync(context: Context, enabled: Boolean, intervalHours: Int, reset: Boolean) =
        syncPeriodicWork(context, WORK_NAME, enabled = enabled, reset = reset) {
            buildWorkRequest(intervalHours)
        }
}
