package io.github.tophtab.lspstore.data.update

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.tophtab.lspstore.domain.model.UpdateMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal inline fun <reified W : ListenableWorker> buildHourlyPeriodicRequest(
    intervalHours: Int,
    minHours: Int,
    maxHours: Int? = null,
    wifiOnly: Boolean = false,
): PeriodicWorkRequest {
    val clamped = (if (maxHours != null) intervalHours.coerceIn(minHours, maxHours) else intervalHours.coerceAtLeast(minHours)).toLong()
    return PeriodicWorkRequestBuilder<W>(clamped, TimeUnit.HOURS)
        .setInitialDelay(clamped, TimeUnit.HOURS)
        .setConstraints(
            Constraints
                .Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build(),
        ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
        .build()
}

internal suspend fun syncPeriodicWork(
    context: Context,
    workName: String,
    enabled: Boolean,
    reset: Boolean,
    request: () -> PeriodicWorkRequest,
) = withContext(Dispatchers.IO) {
    val workManager = WorkManager.getInstance(context)
    if (!enabled) {
        workManager.cancelUniqueWork(workName)
        return@withContext
    }
    val policy = if (reset) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
    workManager.enqueueUniquePeriodicWork(workName, policy, request())
}

/**
 * Owns the single periodic background check.
 *
 * WorkManager is the only scheduler: it persists the request, re-enqueues it
 * after a reboot through its own boot receiver, and applies the network and
 * battery constraints. Nothing here needs a custom `BootReceiver` or a
 * `RECEIVE_BOOT_COMPLETED` permission.
 */
object UpdateScheduler {
    const val WORK_NAME = "lspstore_update_check"
    const val DEFAULT_INTERVAL_HOURS = 24

    /** Bounds of a custom interval; the repository clamps stored values to them. */
    const val MIN_INTERVAL_HOURS = 1
    const val MAX_INTERVAL_HOURS = 168

    /**
     * Presets the settings picker offers, in hours (1, 3 and 7 days).
     * A stored interval may also be any other hour inside
     * [MIN_INTERVAL_HOURS]..[MAX_INTERVAL_HOURS].
     */
    val INTERVAL_OPTIONS: List<Int> = listOf(24, 72, 168)

    /**
     * A custom interval typed in settings: a whole number of hours inside
     * [MIN_INTERVAL_HOURS]..[MAX_INTERVAL_HOURS], or null for anything else.
     */
    fun parseIntervalHours(raw: String): Int? = raw.trim().toIntOrNull()?.takeIf { it in MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS }

    fun clampIntervalHours(intervalHours: Int): Int = intervalHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)

    /**
     * The periodic check runs for every mode except [UpdateMode.OFF]; the mode
     * itself is read by the worker, so notify and auto install share one cycle.
     */
    fun shouldSchedule(mode: UpdateMode): Boolean = mode != UpdateMode.OFF

    /**
     * Whether moving from the previous update settings to the next ones changes
     * the WorkManager job (enabled state, interval or network constraint).
     * Switching between [UpdateMode.NOTIFY] and [UpdateMode.AUTO_ROOT] leaves
     * the running cycle intact, because the worker reads the mode when it fires.
     */
    fun scheduleChanged(
        previousMode: UpdateMode,
        previousIntervalHours: Int,
        previousWifiOnly: Boolean,
        nextMode: UpdateMode,
        nextIntervalHours: Int,
        nextWifiOnly: Boolean,
    ): Boolean =
        shouldSchedule(previousMode) != shouldSchedule(nextMode) ||
            clampIntervalHours(previousIntervalHours) != clampIntervalHours(nextIntervalHours) ||
            previousWifiOnly != nextWifiOnly

    internal fun buildWorkRequest(
        intervalHours: Int,
        wifiOnly: Boolean,
    ): PeriodicWorkRequest =
        buildHourlyPeriodicRequest<UpdateCheckWorker>(
            intervalHours,
            MIN_INTERVAL_HOURS,
            MAX_INTERVAL_HOURS,
            wifiOnly,
        )

    suspend fun sync(
        context: Context,
        mode: UpdateMode,
        intervalHours: Int,
        wifiOnly: Boolean,
        reset: Boolean,
    ) = syncPeriodicWork(context, WORK_NAME, enabled = shouldSchedule(mode), reset = reset) {
        buildWorkRequest(intervalHours, wifiOnly)
    }
}
