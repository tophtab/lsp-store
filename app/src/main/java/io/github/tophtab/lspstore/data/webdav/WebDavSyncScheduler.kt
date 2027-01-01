package io.github.tophtab.lspstore.data.webdav

import android.content.Context
import androidx.work.PeriodicWorkRequest
import io.github.tophtab.lspstore.data.update.buildHourlyPeriodicRequest
import io.github.tophtab.lspstore.data.update.syncPeriodicWork
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Owns the single periodic WebDAV sync. */
object WebDavSyncScheduler {
    const val WORK_NAME = "webdav_app_sync"

    const val DEFAULT_INTERVAL_HOURS = WebDavSettings.DEFAULT_INTERVAL_HOURS
    const val MIN_INTERVAL_HOURS = WebDavSettings.MIN_INTERVAL_HOURS

    fun parseIntervalHours(raw: String): Int? = raw.trim().toIntOrNull()?.takeIf { it >= MIN_INTERVAL_HOURS }

    internal fun buildWorkRequest(intervalHours: Int): PeriodicWorkRequest = buildHourlyPeriodicRequest<WebDavSyncWorker>(intervalHours, MIN_INTERVAL_HOURS)

    suspend fun sync(
        context: Context,
        enabled: Boolean,
        intervalHours: Int,
        reset: Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) = sync(
        context = context,
        enabled = enabled,
        intervalHours = intervalHours,
        reset = reset,
        ioDispatcher = ioDispatcher,
        enqueue = ::syncPeriodicWork,
    )

    internal suspend fun sync(
        context: Context,
        enabled: Boolean,
        intervalHours: Int,
        reset: Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        enqueue: suspend (Context, String, Boolean, Boolean, () -> PeriodicWorkRequest) -> Unit,
    ) = withContext(ioDispatcher) {
        enqueue(context, WORK_NAME, enabled, reset) {
            buildWorkRequest(intervalHours)
        }
    }
}
