package io.github.tophtab.lspstore.data.install

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.sha256Hex
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class DownloadStatus { RUNNING, COMPLETED, FAILED, CANCELLED }

/**
 * True once the transfer reached an outcome. Waiting code must treat these as the
 * only statuses it can finish on; every other status means "not there yet".
 */
internal val DownloadStatus.isTerminal: Boolean
    get() = this == DownloadStatus.COMPLETED ||
        this == DownloadStatus.FAILED ||
        this == DownloadStatus.CANCELLED

data class DownloadTask(
    val key: String,
    val downloaded: Long = 0,
    val total: Long = 0,
    val status: DownloadStatus = DownloadStatus.RUNNING,
    val file: File? = null,
    val error: String? = null,
)

/**
 * Resumable APK downloader. Uses HTTP Range so an interrupted download can
 * continue when the server supports it (assets.lsposed.org and GitHub both do
 * usually); otherwise it restarts from zero.
 *
 * Partial files are never discarded just because a transfer failed: a dropped
 * connection, a mirror switch or even process death leaves the bytes on disk,
 * and the next attempt resumes from them. [fetchResumable] handles transient
 * failures on its own, waiting briefly for the network to return.
 */
class DownloadManager(
    private val context: Context,
    private val exporter: ApkExportStore,
    baseOkHttpClient: OkHttpClient? = null,
) {
    private val client = (baseOkHttpClient?.newBuilder() ?: OkHttpClient.Builder())
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val retry = DownloadRetry(network = AndroidNetworkMonitor(context))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Copies into the download folder, tracked so [clearAll] can wait for them. */
    private val exports = ConcurrentHashMap<String, Job>()
    private val taskStore = DownloadTaskStore()
    val tasks = taskStore.tasks

    /** Incremented when stored APK files change so UI storage counters stay current. */
    private val _storageRevision = MutableStateFlow(0L)
    val storageRevision = _storageRevision.asStateFlow()

    /** Private working copies of the APKs; the exported ones live in the download folder. */
    private val workingDir: File
        get() = File(context.cacheDir, "apk")

    fun keyOf(asset: ReleaseAsset): String = assetCacheKey(asset)

    /** An unsuccessful installer attempt must be able to fetch a fresh copy. */
    suspend fun invalidate(key: String) = withContext(Dispatchers.IO) {
        if (!isAssetCacheKey(key)) return@withContext
        val exporting = exports[key]
        exporting?.cancel()
        exporting?.join()
        val removed = deleteKeyFilesOffLock(
            key = key,
            canDeleteLocked = { !isKeyBusyLocked(key) },
            onScheduledLocked = { taskStore.remove(key) },
        )
        if (removed) {
            exporter.delete(key)
            notifyStorageChanged()
        }
    }

    /**
     * Deletes the private working copy for [key] when no active download,
     * export, or install still references it.
     */
    suspend fun deleteWorkingCopy(
        key: String,
        pendingKeys: suspend () -> Set<String> = { emptySet() },
        activeKeys: () -> Set<String> = { emptySet() },
    ) = withContext(Dispatchers.IO) {
        if (!isAssetCacheKey(key)) return@withContext
        if (tasks.value[key]?.status?.isTerminal != false) {
            jobs[key]?.join()
        }
        exports[key]?.join()
        val pending = pendingKeys()
        val removed = deleteKeyFilesOffLock(
            key = key,
            canDeleteLocked = { key !in pending && key !in activeKeys() && !isKeyBusyLocked(key) },
            onScheduledLocked = { taskStore.remove(key) },
        )
        if (removed) notifyStorageChanged()
    }

    /**
     * Applies [retentionWeeks] to both exported APKs and idle private working
     * copies, leaving active transfers, in-flight exports, and pending installs
     * untouched.
     */
    suspend fun deleteExpired(
        retentionWeeks: suspend () -> Int,
        pendingKeys: suspend () -> Set<String> = { emptySet() },
        activeKeys: () -> Set<String> = { emptySet() },
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        exporter.deleteExpired(nowMillis)
        val weeks = DownloadRetention.normalize(retentionWeeks())
        if (weeks != DownloadRetention.FOREVER) {
            exports.values.toList().forEach { it.join() }
            jobs.entries.toList().forEach { (key, job) ->
                if (tasks.value[key]?.status?.isTerminal != false) job.join()
            }
            val pending = pendingKeys()
            val files = workingDir.listFiles().orEmpty()
            for (file in files) {
                if (!file.isFile) continue
                if (!DownloadRetention.isExpired(file.lastModified(), weeks, nowMillis)) continue
                val key = workingApkKey(file.name)
                if (key == null) {
                    runCatching { file.delete() }
                } else {
                    deleteKeyFilesOffLock(
                        key = key,
                        canDeleteLocked = {
                            key !in pending && key !in activeKeys() && !isKeyBusyLocked(key)
                        },
                        onScheduledLocked = {
                            if (tasks.value[key]?.status?.isTerminal != false) {
                                taskStore.remove(key)
                            }
                        },
                    )
                }
            }
        }
        notifyStorageChanged()
    }

    /**
     * Atomic with respect to other callers: the RUNNING check and the job
     * creation are one step, so two install chains cannot both open a writer for
     * the same target file.
     */
    @Synchronized
    fun start(asset: ReleaseAsset): String {
        val key = keyOf(asset)
        val existing = tasks.value[key]
        if (existing?.status == DownloadStatus.RUNNING) return key
        if (existing?.status == DownloadStatus.COMPLETED && existing.file?.exists() == true) {
            // The export may not have run yet (process death right after the
            // transfer finished); it is idempotent, so retry it here.
            exportCompleted(key, asset, existing.file)
            return key
        }
        // A previously failed or interrupted transfer keeps its partial file;
        // launchDownload resumes from whatever is on disk.
        launchDownload(key, asset)
        return key
    }

    @Synchronized
    fun cancel(key: String) {
        val task = tasks.value[key] ?: return
        // A finished transfer is shared by whoever asked for it; cancelling one
        // consumer must not delete an APK another install chain is about to use.
        if (task.status == DownloadStatus.COMPLETED) return
        val running = jobs[key]
        running?.cancel()
        taskStore.cancel(key)
        // Wait for the writer coroutine to close its file handle before deleting
        // the working copy; if a fresh transfer starts for the same key first,
        // leave the new transfer's file untouched.
        val file = task.file
        if (file != null) {
            scope.launch {
                running?.join()
                val deleted = deleteKeyFilesOffLock(
                    key = key,
                    canDeleteLocked = {
                        tasks.value[key]?.status == DownloadStatus.CANCELLED && !isKeyBusyLocked(key)
                    },
                )
                if (deleted) notifyStorageChanged()
            }
        }
    }

    suspend fun downloadBlocking(
        asset: ReleaseAsset,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): File {
        val key = start(asset)
        return await(key, onProgress)
    }

    private suspend fun await(key: String, onProgress: (Long, Long) -> Unit): File {
        // Waiting for a terminal status is not enough: a cleared task
        // (Settings > clear downloaded APKs calls clearAll) disappears from
        // the map for good, and waiting for an outcome that can never arrive
        // would park the install chain forever. A missing task therefore ends
        // the wait as a cancellation. Forwarding progress inline on the same
        // collector guarantees no late callback can fire after await() exits.
        val task = tasks
            .map { it[key] }
            .distinctUntilChanged()
            .first { current ->
                if (current != null) onProgress(current.downloaded, current.total)
                current == null || current.status.isTerminal
            }
        if (task == null) throw IOException("Download cancelled")
        return when (task.status) {
            DownloadStatus.COMPLETED -> task.file ?: throw IOException("missing file")
            DownloadStatus.CANCELLED -> throw IOException("Download cancelled")
            else -> throw IOException(task.error ?: "Download failed")
        }
    }

    private fun launchDownload(key: String, asset: ReleaseAsset) {
        // Keep the cancelled writer reachable until it has closed the file. A
        // restart right after a cancel must not open a second writer on it.
        val previousJob = jobs[key]
        val target = targetFile(key, asset)
        val existingBytes = if (previousJob == null && target.exists()) target.length() else 0L
        // A file that already covers the asset is a finished transfer whose
        // completion could not be recorded (process death right after the last
        // write). There is nothing left to ask the network for.
        val complete = previousJob == null && asset.size > 0L && existingBytes == asset.size

        val attempt = taskStore.begin(
            DownloadTask(
                key = key,
                downloaded = existingBytes,
                total = if (complete) existingBytes else asset.size,
                status = if (complete) DownloadStatus.COMPLETED else DownloadStatus.RUNNING,
                file = target,
                error = null,
            ),
        )
        if (complete) {
            exportCompleted(key, asset, target)
            return
        }

        DownloadService.start(context)

        // Register before starting so a fast completion cannot leave a finished
        // job in the map, and cancel can always find the new transfer.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                previousJob?.join()
                val urls = listOfNotNull(
                    asset.downloadUrl.takeIf { it.isNotBlank() },
                    asset.fallbackUrl?.takeIf { it.isNotBlank() },
                ).distinct()
                var lastError: Throwable? = null
                for ((index, url) in urls.withIndex()) {
                    if (index > 0) {
                        // Discard partial bytes from a different mirror/origin
                        // before trying the fallback so slices are never mixed.
                        runCatching { target.delete() }
                    }
                    try {
                        // Continue from whatever an earlier attempt on this URL
                        // wrote, so a retry costs only the bytes in flight.
                        val offset = if (target.exists()) target.length() else 0L
                        val serverSize = fetchResumable(
                            client = client,
                            url = url,
                            target = target,
                            resumeFrom = offset,
                            expectedSize = asset.size,
                            onProgress = { downloaded, total ->
                                taskStore.progress(attempt, downloaded, if (total > 0) total else asset.size)
                            },
                            retry = retry,
                        )
                        // The server's own total wins over the index metadata, which
                        // can be stale after an asset is re-uploaded under the same URL.
                        val expectedSize = if (serverSize > 0) serverSize else asset.size
                        if (expectedSize > 0 && target.length() != expectedSize) {
                            // Do not let a fallback URL resume onto a mismatched or
                            // truncated payload from the previous URL.
                            val actualLength = target.length()
                            runCatching { target.delete() }
                            throw IOException(
                                "Downloaded size $actualLength does not match $expectedSize",
                            )
                        }
                        if (!taskStore.complete(attempt, target)) return@launch
                        notifyStorageChanged()
                        // Best effort and off the critical path: the install uses
                        // the private file, so a failed export never blocks it.
                        exportCompleted(key, asset, target)
                        return@launch
                    } catch (t: Throwable) {
                        lastError = t
                        if (t is kotlinx.coroutines.CancellationException) throw t
                    }
                }
                throw lastError ?: IOException("No download URL available")
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) {
                    // Cancelled: the caller that cancelled decides whether the
                    // partial file stays for a later attempt.
                    return@launch
                }
                taskStore.fail(attempt, t.message ?: "Download failed")
                notifyStorageChanged()
            } finally {
                val self = coroutineContext[Job]
                if (self != null) jobs.remove(key, self) else jobs.remove(key)
            }
        }
        jobs[key] = job
        job.start()
    }

    private fun targetFile(key: String, asset: ReleaseAsset): File {
        val dir = workingDir.apply { mkdirs() }
        val safeName = asset.name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(SAFE_FILE_CHARS, "_")
            .take(80)
            .ifBlank { "module.apk" }
        return File(dir, "$key-$safeName")
    }

    /**
     * Publishes a finished transfer in the download folder. Runs on the download
     * scope so the caller (install chain) never waits for the copy, and is
     * idempotent for the same asset identity.
     */
    private fun exportCompleted(key: String, asset: ReleaseAsset, file: File?) {
        if (file == null || !file.exists()) return
        exports.computeIfAbsent(key) {
            // Register before starting: zero retention can finish immediately,
            // and must not leave a completed job blocking a later re-export.
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    exporter.export(file, exportedApkName(key, asset))
                    notifyStorageChanged()
                } finally {
                    if (self != null) exports.remove(key, self) else exports.remove(key)
                }
            }
        }.start()
    }

    /**
     * Space used by both copies: the private working files and the exported
     * APKs in the download folder. The Settings entry clears both.
     */
    suspend fun downloadedBytes(): Long = withContext(Dispatchers.IO) {
        val working = workingDir.listFiles()
            ?.filter { it.isFile }
            ?.sumOf { it.length() }
            ?: 0L
        working + exporter.exportedBytes()
    }

    /** Cancels every download still in flight, keeping the tasks list for history. */
    @Synchronized
    fun cancelAllActive() {
        tasks.value.keys.toList().forEach { key ->
            val task = tasks.value[key] ?: return@forEach
            if (!task.status.isTerminal) {
                jobs[key]?.cancel()
                taskStore.cancel(key)
            }
        }
    }

    /**
     * Cancels transfers, removes the private working files and deletes the
     * APKs this app exported to the download folder. Waits for in-flight exports
     * so none of them can publish a file after the cleanup query ran.
     */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val runningDownloads = jobs.entries.toList()
        runningDownloads.forEach { (_, job) -> job.cancel() }
        // Socket cancellation wakes blocked reads; joining also waits for their
        // file handles to close before files and exported copies are removed.
        runningDownloads.forEach { (_, job) -> job.join() }
        val runningExports = exports.entries.toList()
        runningExports.forEach { (_, job) -> job.cancel() }
        runningExports.forEach { (_, job) -> job.join() }
        synchronized(this@DownloadManager) {
            runningDownloads.forEach { (key, job) -> jobs.remove(key, job) }
            runningExports.forEach { (key, job) -> exports.remove(key, job) }
            val activeKeys = busyKeysLocked()
            if (activeKeys.isEmpty()) {
                taskStore.clear()
            } else {
                tasks.value.keys.filterNot { it in activeKeys }.forEach { taskStore.remove(it) }
            }
        }
        val files = workingDir.listFiles().orEmpty()
        for (file in files) {
            val key = if (file.isFile) workingApkKey(file.name) else null
            if (key == null) {
                runCatching { file.deleteRecursively() }
            } else {
                deleteKeyFilesOffLock(
                    key = key,
                    canDeleteLocked = { !isKeyBusyLocked(key) },
                    onScheduledLocked = { taskStore.remove(key) },
                )
            }
        }
        exporter.deleteAll()
        notifyStorageChanged()
    }

    /**
     * Performs working-file deletion on [Dispatchers.IO] without holding
     * `synchronized(this)` across disk I/O, while blocking any concurrent
     * `start(asset)` for the same [key] until deletion finishes via [jobs].
     */
    private suspend fun deleteKeyFilesOffLock(
        key: String,
        canDeleteLocked: () -> Boolean,
        onScheduledLocked: () -> Unit = {},
    ): Boolean {
        val cleanupJob = scope.launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) {
                try {
                    invalidateCachedDownload(workingDir, key)
                } finally {
                    val self = coroutineContext[Job]
                    if (self != null) jobs.remove(key, self) else jobs.remove(key)
                }
            }
        }
        val scheduled = synchronized(this@DownloadManager) {
            if (!canDeleteLocked()) {
                false
            } else {
                jobs[key] = cleanupJob
                onScheduledLocked()
                true
            }
        }
        if (!scheduled) {
            cleanupJob.cancel()
            return false
        }
        cleanupJob.start()
        cleanupJob.join()
        return true
    }

    private fun isKeyBusyLocked(key: String): Boolean =
        jobs.containsKey(key) ||
            exports.containsKey(key) ||
            tasks.value[key]?.status?.isTerminal == false

    private fun busyKeysLocked(): Set<String> = buildSet {
        addAll(jobs.keys)
        addAll(exports.keys)
        tasks.value.forEach { (key, task) ->
            if (!task.status.isTerminal) add(key)
        }
    }

    private fun notifyStorageChanged() {
        _storageRevision.update { it + 1L }
    }
}

private val SAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")

/**
 * Cache key for an asset. The file name alone is not unique: many modules ship
 * assets called app-release.apk, and one module can reuse a name across releases.
 * Hash the download identity so two different APKs can never share a task or file.
 */
internal fun assetCacheKey(asset: ReleaseAsset): String {
    val identity = buildString {
        append(asset.downloadUrl)
        append('|')
        append(asset.fallbackUrl.orEmpty())
        append('|')
        append(asset.name)
        append('|')
        append(asset.size)
    }
    return sha256Hex(identity, byteCount = 8)
}

private val ASSET_CACHE_KEY = Regex("[0-9a-f]{16}")

/**
 * Whether [key] has the shape [assetCacheKey] produces. Deletions match file
 * names by the key, so anything else is refused before a file is touched.
 */
internal fun isAssetCacheKey(key: String): Boolean = ASSET_CACHE_KEY.matches(key)

/** Also works after process death, when there is no in-memory task. */
internal fun invalidateCachedDownload(directory: File, key: String) {
    if (!isAssetCacheKey(key)) return
    directory.listFiles()?.filter { it.isFile && it.name.startsWith("$key-") }
        ?.forEach { it.delete() }
}

/** Extracts the 16-hex asset cache key prefix from a working APK file name, or null. */
internal fun workingApkKey(fileName: String): String? {
    val dash = fileName.indexOf('-')
    if (dash != 16) return null
    val key = fileName.substring(0, dash)
    return key.takeIf(::isAssetCacheKey)
}

/**
 * Deletes expired private working APKs in [directory], skipping any file whose
 * cache key is in [protectedKeys]. Returns the cache keys of removed files.
 */
internal fun pruneWorkingDownloads(
    directory: File,
    weeks: Int,
    nowMillis: Long,
    protectedKeys: Set<String> = emptySet(),
): Set<String> {
    val retention = DownloadRetention.normalize(weeks)
    if (retention == DownloadRetention.FOREVER) return emptySet()
    val files = directory.listFiles() ?: return emptySet()
    val removedKeys = mutableSetOf<String>()
    for (file in files) {
        if (!file.isFile) continue
        val key = workingApkKey(file.name)
        if (key != null && key in protectedKeys) continue
        if (!DownloadRetention.isExpired(file.lastModified(), retention, nowMillis)) continue
        if (file.delete() && key != null) {
            removedKeys += key
        }
    }
    return removedKeys
}
