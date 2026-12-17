package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.tophtab.lspstore.LspStoreApp
import kotlin.coroutines.cancellation.CancellationException

class DownloadCleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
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
