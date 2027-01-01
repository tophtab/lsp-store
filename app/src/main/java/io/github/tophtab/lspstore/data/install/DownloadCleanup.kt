package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.tophtab.lspstore.LspStoreApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** Retention of downloaded APKs (both exported copies and idle private working copies). */
object DownloadRetention {
    const val FOREVER = -1
    const val DEFAULT_WEEKS = FOREVER
    val WEEK_OPTIONS: List<Int> = listOf(0, 1, 2, 4, FOREVER)

    fun normalize(weeks: Int): Int = weeks.takeIf { it in WEEK_OPTIONS } ?: DEFAULT_WEEKS

    /** Providers with no timestamp keep their files unless retention is zero. */
    internal fun isExpired(
        storedAtMillis: Long,
        weeks: Int,
        nowMillis: Long,
    ): Boolean =
        when (val retention = normalize(weeks)) {
            FOREVER -> {
                false
            }

            0 -> {
                true
            }

            else -> {
                storedAtMillis > 0L && nowMillis >= storedAtMillis &&
                    nowMillis - storedAtMillis >= retention * WEEK_MILLIS
            }
        }

    private const val WEEK_MILLIS = 7L * 24 * 60 * 60 * 1_000
}

/** Cleans the download folder daily, even when the store UI is closed. */
object DownloadCleanupScheduler {
    private const val WORK_NAME = "lspstore_download_cleanup"

    suspend fun sync(
        context: Context,
        weeks: Int,
    ) = withContext(Dispatchers.IO) {
        val workManager = WorkManager.getInstance(context)
        if (DownloadRetention.normalize(weeks) == DownloadRetention.FOREVER) {
            workManager.cancelUniqueWork(WORK_NAME)
            return@withContext
        }
        workManager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DownloadCleanupWorker>(1, TimeUnit.DAYS).build(),
        )
    }
}

class DownloadCleanupWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val container = (applicationContext as LspStoreApp).container
            container.cleanupExpiredDownloads()
            Result.success()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            Log.w(TAG, "Download cleanup failed", error)
            Result.retry()
        }

    private companion object {
        const val TAG = "DownloadCleanupWorker"
    }
}
