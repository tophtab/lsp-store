package io.github.tophtab.lspstore.data.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.tophtab.lspstore.LspStoreApp
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan.WorkAction
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one [io.github.tophtab.lspstore.domain.usecase.BackgroundUpdateCheck] on
 * the schedule [UpdateScheduler] enqueued.
 *
 * WorkManager instantiates this by class name from its own manifest-declared
 * components, so no `AndroidManifest.xml` entry is needed.
 */
class UpdateCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val container = (applicationContext as LspStoreApp).container
            val outcome = container.backgroundUpdateCheck.run()
            when (BackgroundUpdatePlan.workAction(outcome, runAttemptCount, MAX_ATTEMPTS)) {
                WorkAction.SUCCESS, WorkAction.SKIP_CYCLE -> {
                    Result.success()
                }

                // The index or the installed scan could not be refreshed (offline,
                // mirror down): retry with backoff instead of reporting success.
                WorkAction.RETRY -> {
                    Result.retry()
                }

                WorkAction.NOTIFY_ROOT_UNAVAILABLE -> {
                    container.updateNotifier.notifyAutoUpdateRootUnavailable()
                    // Returning Result.failure() on a PeriodicWorkRequest moves it
                    // into a terminal FAILED state and cancels future cycles; report
                    // success so WorkManager keeps the schedule for the next period.
                    Result.success()
                }

                WorkAction.NOTIFY_SHIZUKU_UNAVAILABLE -> {
                    container.updateNotifier.notifyAutoUpdateShizukuUnavailable()
                    Result.success()
                }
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
