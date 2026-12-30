package io.github.tophtab.lspstore.data.webdav

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.tophtab.lspstore.LspStoreApp
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one [WebDavSyncCoordinator.sync] on the schedule
 * [WebDavSyncScheduler] enqueued.
 *
 * A pending conflict, a terminal server problem and a successful transfer all
 * finish the work: retrying cannot change any of them. Only errors classified
 * as retryable (network, timeout, 429, 5xx) ask WorkManager for another attempt.
 */
class WebDavSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val container = (applicationContext as LspStoreApp).container
            val result = container.webDavSyncCoordinator.sync()
            if (result.isRetryable) {
                // Return success once retries run out so PeriodicWorkRequest stays scheduled.
                if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
            } else {
                // Uploaded, downloaded, unchanged, a pending conflict and every
                // terminal problem finish the work: a retry cannot change them.
                Result.success()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
        }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}
