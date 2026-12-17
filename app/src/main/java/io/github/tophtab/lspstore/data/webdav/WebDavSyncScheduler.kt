package io.github.tophtab.lspstore.data.webdav

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import java.util.concurrent.TimeUnit

/**
 * Owns the single periodic WebDAV sync.
 *
 * Same structure as [io.github.tophtab.lspstore.data.update.UpdateScheduler]:
 * WorkManager persists the request, re-enqueues it through its own boot
 * receiver and applies the constraints, so no manifest entry or custom boot
 * receiver is needed. The interval is a whole number of hours, which also keeps
 * it inside WorkManager's 15-minute minimum.
 */
object WebDavSyncScheduler {

    const val WORK_NAME = "webdav_app_sync"

    const val DEFAULT_INTERVAL_HOURS = WebDavSettings.DEFAULT_INTERVAL_HOURS
    const val MIN_INTERVAL_HOURS = WebDavSettings.MIN_INTERVAL_HOURS
    const val MAX_INTERVAL_HOURS = WebDavSettings.MAX_INTERVAL_HOURS

    /** A custom interval typed in settings, or null for anything outside 1..168. */
    fun parseIntervalHours(raw: String): Int? =
        raw.trim().toIntOrNull()?.takeIf { it in MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS }

    /**
     * Builds the periodic sync request. Setting an initial delay equal to the
     * interval ensures creating or resetting the schedule waits one full cycle
     * instead of firing immediately right after a settings change or launch.
     */
    internal fun buildWorkRequest(intervalHours: Int): PeriodicWorkRequest {
        val clamped = intervalHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS).toLong()
        return PeriodicWorkRequestBuilder<WebDavSyncWorker>(clamped, TimeUnit.HOURS)
            .setInitialDelay(clamped, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
    }

    /**
     * Enables, retunes or cancels the periodic sync. [reset] false keeps the
     * schedule WorkManager already holds (process launch); true restarts the
     * cycle after a settings change.
     */
    fun sync(
        context: Context,
        enabled: Boolean,
        intervalHours: Int,
        reset: Boolean,
    ) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = buildWorkRequest(intervalHours)
        workManager.enqueueUniquePeriodicWork(
            WORK_NAME,
            if (reset) {
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
            } else {
                ExistingPeriodicWorkPolicy.KEEP
            },
            request,
        )
    }
}
