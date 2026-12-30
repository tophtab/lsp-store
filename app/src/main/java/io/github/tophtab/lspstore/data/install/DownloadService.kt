package io.github.tophtab.lspstore.data.install

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import io.github.tophtab.lspstore.LspStoreApp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.formatByteSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Keeps APK downloads alive while the app is in the background and shows their
 * progress. Downloads themselves already run in the app process (see
 * [DownloadManager]); this service only keeps that process from being frozen and
 * gives the user a single place to see and cancel active downloads.
 *
 * If the platform refuses a background start, [start] silently does nothing and
 * downloads still work as long as the app process lives.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: DownloadManager
    private var observing = false
    private var lastStartId = -1
    private val notificationThrottle = DownloadNotificationThrottle()

    override fun onCreate() {
        super.onCreate()
        manager = (application as LspStoreApp).container.downloadManager
        ensureChannel()
        Log.d(TAG, "created")
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL_ALL) {
            (application as LspStoreApp).container.installTaskRegistry.cancelAll()
            manager.cancelAllActive()
            if (!observing || activeTasks().isEmpty()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }

        val initial = activeTasks()
        Log.d(TAG, "onStartCommand active=${initial.size}")
        // Every startForegroundService() call must be paired with startForeground()
        // before stopping or returning, even if the transfer already finished.
        if (!startForegroundCompat(buildNotification(initial))) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (initial.isEmpty()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        notificationThrottle.shouldPublish(initial)

        if (!observing) {
            observing = true
            scope.launch {
                manager.tasks.collect { tasks ->
                    val active = tasks.values.filter { !it.status.isTerminal }
                    if (active.isEmpty()) {
                        Log.d(TAG, "all downloads finished, stopping")
                        ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelfResult(lastStartId)
                        return@collect
                    }
                    if (notificationThrottle.shouldPublish(active)) {
                        runCatching {
                            NotificationManagerCompat
                                .from(this@DownloadService)
                                .notify(NOTIFICATION_ID, buildNotification(active))
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        Log.w(TAG, "foreground service timeout fgsType=$fgsType")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun activeTasks(): List<DownloadTask> =
        manager.tasks.value.values
            .filter { !it.status.isTerminal }

    private fun startForegroundCompat(notification: Notification): Boolean =
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }.isSuccess

    private fun buildNotification(tasks: List<DownloadTask>): Notification {
        val count = tasks.size.coerceAtLeast(1)
        val downloaded = tasks.sumOf { it.downloaded }
        val total = tasks.sumOf { it.total }
        val text =
            if (total > 0) {
                getString(
                    R.string.download_notification_text,
                    formatByteSize(downloaded, emptyValue = "0 KB"),
                    formatByteSize(total, emptyValue = "0 KB"),
                )
            } else {
                getString(R.string.download_notification_unknown)
            }
        val cancelAll =
            PendingIntent.getService(
                this,
                1,
                Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL_ALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val progressMax = if (total > 0L) PROGRESS_SCALE else 0
        val progressCurrent =
            if (total > 0L) {
                ((downloaded.coerceIn(0L, total).toDouble() / total.toDouble()) * PROGRESS_SCALE)
                    .toInt()
                    .coerceIn(0, PROGRESS_SCALE)
            } else {
                0
            }
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(resources.getQuantityString(R.plurals.download_notification_title, count, count))
            .setContentText(text)
            .setProgress(progressMax, progressCurrent, total <= 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.action_cancel_all), cancelAll)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.download_channel_desc)
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val TAG = "DownloadService"
        const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2002
        private const val PROGRESS_SCALE = 1000
        const val ACTION_CANCEL_ALL = "io.github.tophtab.lspstore.action.CANCEL_ALL_DOWNLOADS"

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            // minSdk is 29, so startForegroundService is always available.
            runCatching { context.startForegroundService(intent) }
        }
    }
}

/** Progress is limited to 1 Hz; membership/status changes are immediate. */
internal class DownloadNotificationThrottle(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var phases: Map<String, DownloadStatus>? = null
    private var publishedAt = 0L

    fun shouldPublish(tasks: List<DownloadTask>): Boolean {
        val previous = phases
        val now = clock()
        if (previous != null && previous.size == tasks.size &&
            tasks.all { previous[it.key] == it.status } && now - publishedAt < 1000L
        ) {
            return false
        }
        phases = tasks.associate { it.key to it.status }
        publishedAt = now
        return true
    }
}
