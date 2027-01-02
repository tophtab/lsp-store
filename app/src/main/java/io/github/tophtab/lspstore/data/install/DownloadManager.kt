package io.github.tophtab.lspstore.data.install

import android.content.Context
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.CleartextNotPermittedException
import io.github.tophtab.lspstore.data.remote.DownloadMirrorState
import io.github.tophtab.lspstore.data.remote.requireHttps
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.sha256Hex
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class DownloadStatus { RUNNING, COMPLETED, FAILED, CANCELLED }

/**
 * True once the transfer reached an outcome. Waiting code must treat these as the
 * only statuses it can finish on; every other status means "not there yet".
 */
internal val DownloadStatus.isTerminal: Boolean
    get() =
        this == DownloadStatus.COMPLETED ||
            this == DownloadStatus.FAILED ||
            this == DownloadStatus.CANCELLED

data class DownloadTask(
    val key: String,
    val downloaded: Long = 0,
    val total: Long = 0,
    val status: DownloadStatus = DownloadStatus.RUNNING,
    val file: File? = null,
    val error: String? = null,
    val errorCause: Throwable? = null,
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
    baseOkHttpClient: () -> OkHttpClient? = { null },
    private val mirrorState: DownloadMirrorState = DownloadMirrorState(),
) {
    internal val client: OkHttpClient by lazy {
        (baseOkHttpClient()?.newBuilder() ?: OkHttpClient.Builder())
            .cache(null)
            .followSslRedirects(false)
            .requireHttps()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val networkMonitor: NetworkMonitor by lazy { AndroidNetworkMonitor(context) }
    private val retry: DownloadRetry by lazy { DownloadRetry(network = networkMonitor) }
    private val fallbackRetry: DownloadRetry by lazy { DownloadRetry(maxAttempts = 2, network = networkMonitor) }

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
    suspend fun invalidate(key: String) =
        withContext(Dispatchers.IO) {
            if (!isAssetCacheKey(key)) return@withContext
            if (tasks.value[key]?.status?.isTerminal != false) {
                jobs[key]?.join()
            }
            val exporting = exports[key]
            exporting?.cancel()
            exporting?.join()
            val removed =
                deleteKeyFilesOffLock(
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
        val removed =
            deleteKeyFilesOffLock(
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
            val expiredUnkeyed = mutableListOf<File>()
            val expiredKeyed = linkedMapOf<String, MutableList<File>>()
            forEachExpiredWorkingFile(workingDir, weeks, nowMillis) { file, key ->
                if (key == null) {
                    expiredUnkeyed += file
                } else {
                    expiredKeyed.getOrPut(key) { mutableListOf() } += file
                }
            }
            expiredUnkeyed.forEach { runCatching { it.delete() } }
            expiredKeyed.forEach { (key, keyFiles) ->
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
                    files = keyFiles,
                )
            }
        }
        notifyStorageChanged()
    }

    /**
     * Atomic with respect to other callers: the RUNNING check and the job
     * creation are one step, so two install chains cannot both open a writer for
     * the same target file.
     */
    fun start(
        asset: ReleaseAsset,
        useForegroundService: Boolean = true,
    ): String {
        val key = keyOf(asset)
        var completedTask: DownloadTask? = null
        val initialJob =
            synchronized(this@DownloadManager) {
                val existing = tasks.value[key]
                when (existing?.status) {
                    DownloadStatus.RUNNING -> {
                        return key
                    }

                    DownloadStatus.COMPLETED -> {
                        completedTask = existing
                        null
                    }

                    else -> {
                        launchDownloadLocked(key, asset, useForegroundService)
                    }
                }
            }
        if (initialJob != null) {
            initialJob.start()
            return key
        }

        val completed = completedTask ?: return key
        val existingFile = completed.file
        if (existingFile != null && existingFile.exists()) {
            // The export may not have run yet (process death right after the
            // transfer finished); it is idempotent, so retry it here.
            exportCompleted(key, asset, existingFile)
            return key
        }

        var refreshedFile: File? = null
        val retryJob =
            synchronized(this@DownloadManager) {
                val current = tasks.value[key]
                when {
                    current?.status == DownloadStatus.RUNNING -> {
                        return key
                    }

                    current?.status == DownloadStatus.COMPLETED && current !== completed -> {
                        refreshedFile = current.file
                        null
                    }

                    else -> {
                        launchDownloadLocked(key, asset, useForegroundService)
                    }
                }
            }
        if (retryJob != null) {
            retryJob.start()
        } else {
            exportCompleted(key, asset, refreshedFile)
        }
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
        if (file != null || running != null) {
            scope.launch {
                running?.join()
                val deleted =
                    deleteKeyFilesOffLock(
                        key = key,
                        canDeleteLocked = {
                            tasks.value[key]?.status == DownloadStatus.CANCELLED && !isKeyBusyLocked(key)
                        },
                    )
                if (deleted) notifyStorageChanged()
            }
        }
    }

    internal suspend fun download(
        asset: ReleaseAsset,
        useForegroundService: Boolean = true,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): DownloadTask? {
        val key = withContext(Dispatchers.IO) { start(asset, useForegroundService) }
        return tasks
            .map { it[key] }
            .distinctUntilChanged()
            .first { current ->
                if (current != null) onProgress(current.downloaded, current.total)
                current == null || current.status.isTerminal
            }
    }

    suspend fun downloadBlocking(
        asset: ReleaseAsset,
        useForegroundService: Boolean = true,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): File {
        val task = download(asset, useForegroundService, onProgress) ?: throw IOException("Download cancelled")
        return when (task.status) {
            DownloadStatus.COMPLETED -> task.file ?: throw IOException("missing file")
            DownloadStatus.CANCELLED -> throw IOException("Download cancelled")
            else -> throw task.errorCause ?: IOException(task.error ?: "Download failed")
        }
    }

    private fun launchDownloadLocked(
        key: String,
        asset: ReleaseAsset,
        useForegroundService: Boolean,
    ): Job {
        // Keep the cancelled writer reachable until it has closed the file. A
        // restart right after a cancel must not open a second writer on it.
        val previousJob = jobs[key]
        val attempt =
            taskStore.begin(
                DownloadTask(
                    key = key,
                    downloaded = 0L,
                    total = asset.size,
                    status = DownloadStatus.RUNNING,
                    file = null,
                    error = null,
                ),
            )

        // Register before starting so a fast completion cannot leave a finished
        // job in the map, and cancel can always find the new transfer.
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    previousJob?.join()
                    ensureActive()
                    val target = targetFile(key, asset)
                    val existingBytes = if (target.exists()) target.length() else 0L
                    // A file that already covers the asset is a finished transfer whose
                    // completion could not be recorded (process death right after the last
                    // write). There is nothing left to ask the network for.
                    val complete = asset.size > 0L && existingBytes == asset.size
                    if (complete) {
                        if (!taskStore.complete(attempt, target)) return@launch
                        exportCompleted(key, asset, target)
                        return@launch
                    }
                    if (existingBytes > 0L) {
                        taskStore.progress(attempt, existingBytes, asset.size)
                    }
                    ensureActive()
                    if (useForegroundService) DownloadService.start(context)
                    mirrorState.awaitLoaded()
                    val urls = mirrorState.resolveAssetUrls(asset)
                    var lastError: Throwable? = null
                    for ((index, url) in urls.withIndex()) {
                        if (url.toHttpUrlOrNull()?.isHttps != true) {
                            lastError = CleartextNotPermittedException()
                            mirrorState.markUrlFailed(url)
                            continue
                        }
                        if (index > 0) {
                            // Discard partial bytes from a different mirror/origin
                            // before trying the fallback so slices are never mixed.
                            runCatching { target.delete() }
                        }
                        try {
                            // Continue from whatever an earlier attempt on this URL
                            // wrote, so a retry costs only the bytes in flight.
                            val offset = if (target.exists()) target.length() else 0L
                            val serverSize =
                                fetchResumable(
                                    client = client,
                                    url = url,
                                    target = target,
                                    resumeFrom = offset,
                                    expectedSize = asset.size,
                                    onProgress = { downloaded, total ->
                                        taskStore.progress(attempt, downloaded, if (total > 0) total else asset.size)
                                    },
                                    retry = if (index < urls.lastIndex) fallbackRetry else retry,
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
                            mirrorState.markUrlFailed(url)
                        }
                    }
                    throw lastError ?: IOException("No download URL available")
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) {
                        // Cancelled: the caller that cancelled decides whether the
                        // partial file stays for a later attempt.
                        return@launch
                    }
                    taskStore.fail(attempt, t.toUserMessage(context, R.string.detail_download_failed), t)
                    notifyStorageChanged()
                } finally {
                    val self = coroutineContext[Job]
                    if (self != null) jobs.remove(key, self) else jobs.remove(key)
                }
            }
        jobs[key] = job
        return job
    }

    private fun targetFile(
        key: String,
        asset: ReleaseAsset,
    ): File {
        val dir = workingDir.apply { mkdirs() }
        return File(dir, "$key-${sanitizeApkFileName(asset.name, fallback = "module.apk")}")
    }

    /**
     * Publishes a finished transfer in the download folder. Runs on the download
     * scope so the caller (install chain) never waits for the copy, and is
     * idempotent for the same asset identity.
     */
    private fun exportCompleted(
        key: String,
        asset: ReleaseAsset,
        file: File?,
    ) {
        if (file == null) return
        exports
            .computeIfAbsent(key) {
                // Register before starting: zero retention can finish immediately,
                // and must not leave a completed job blocking a later re-export.
                scope.launch(start = CoroutineStart.LAZY) {
                    val self = coroutineContext[Job]
                    try {
                        if (!file.exists()) return@launch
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
    suspend fun downloadedBytes(): Long =
        withContext(Dispatchers.IO) {
            val working =
                workingDir
                    .listFiles()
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
    suspend fun clearAll() =
        withContext(Dispatchers.IO) {
            val runningDownloads =
                synchronized(this@DownloadManager) {
                    val active = jobs.entries.toList()
                    active.forEach { (key, job) ->
                        job.cancel()
                        if (tasks.value[key]?.status?.isTerminal == false) {
                            taskStore.cancel(key)
                        }
                    }
                    active
                }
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
                    tasks.value.keys
                        .filterNot { it in activeKeys }
                        .forEach { taskStore.remove(it) }
                }
            }
            val groups = groupWorkingFiles(workingDir)
            groups.unkeyed.forEach { runCatching { it.deleteRecursively() } }
            groups.keyed.forEach { (key, keyFiles) ->
                deleteKeyFilesOffLock(
                    key = key,
                    canDeleteLocked = { !isKeyBusyLocked(key) },
                    onScheduledLocked = { taskStore.remove(key) },
                    files = keyFiles,
                )
            }
            exporter.deleteAll()
            notifyStorageChanged()
        }

    /**
     * Deletes working files without holding `synchronized(this)` across disk I/O,
     * while blocking any concurrent `start(asset)` for the same [key] via a lightweight
     * [CompletableDeferred] gate stored in [jobs].
     */
    private fun deleteKeyFilesOffLock(
        key: String,
        canDeleteLocked: () -> Boolean,
        onScheduledLocked: () -> Unit = {},
        files: List<File>? = null,
    ): Boolean {
        val gate = CompletableDeferred<Unit>()
        val scheduled =
            synchronized(this@DownloadManager) {
                if (!canDeleteLocked()) {
                    false
                } else {
                    jobs[key] = gate
                    onScheduledLocked()
                    true
                }
            }
        if (!scheduled) return false
        try {
            if (files != null) {
                files.forEach { runCatching { it.delete() } }
            } else {
                invalidateCachedDownload(workingDir, key)
            }
        } finally {
            jobs.remove(key, gate)
            gate.complete(Unit)
        }
        return true
    }

    private fun isKeyBusyLocked(key: String): Boolean =
        jobs.containsKey(key) ||
            exports.containsKey(key) ||
            tasks.value[key]?.status?.isTerminal == false

    private fun busyKeysLocked(): Set<String> =
        buildSet {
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

internal data class DownloadAttempt(
    val key: String,
    val generation: Long,
)

/** Keep exact bytes privately; publish progress at most once per 100 ms per task. */
internal class DownloadTaskStore(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Entry(
        val attempt: DownloadAttempt,
        var latest: DownloadTask,
        var publishedAt: Long,
    )

    private val entries = mutableMapOf<String, Entry>()
    private val state = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    val tasks = state.asStateFlow()
    private var generation = 0L

    @Synchronized
    fun begin(task: DownloadTask): DownloadAttempt {
        val attempt = DownloadAttempt(task.key, ++generation)
        val entry = Entry(attempt, task, clock())
        entries[task.key] = entry
        publish(entry)
        return attempt
    }

    @Synchronized
    fun progress(
        attempt: DownloadAttempt,
        downloaded: Long,
        total: Long,
    ) {
        val entry = running(attempt) ?: return
        entry.latest = entry.latest.copy(downloaded = downloaded, total = total)
        if (clock() - entry.publishedAt >= 100L) publish(entry)
    }

    @Synchronized
    fun cancel(key: String): DownloadTask? {
        val entry = entries[key]?.takeIf { it.latest.status != DownloadStatus.COMPLETED } ?: return null
        entry.latest = entry.latest.copy(status = DownloadStatus.CANCELLED)
        publish(entry)
        return entry.latest
    }

    @Synchronized
    fun complete(
        attempt: DownloadAttempt,
        file: File,
    ): Boolean {
        val entry = running(attempt) ?: return false
        entry.latest =
            entry.latest.copy(
                status = DownloadStatus.COMPLETED,
                file = file,
                downloaded = file.length(),
                total = file.length(),
            )
        publish(entry)
        return true
    }

    @Synchronized
    fun fail(
        attempt: DownloadAttempt,
        error: String,
        cause: Throwable? = null,
    ) {
        val entry = running(attempt) ?: return
        entry.latest = entry.latest.copy(status = DownloadStatus.FAILED, error = error, errorCause = cause)
        publish(entry)
    }

    @Synchronized
    fun remove(key: String) {
        entries.remove(key)
        state.value = state.value - key
    }

    @Synchronized
    fun clear() {
        entries.clear()
        state.value = emptyMap()
    }

    private fun running(attempt: DownloadAttempt): Entry? =
        entries[attempt.key]?.takeIf {
            it.attempt == attempt && it.latest.status == DownloadStatus.RUNNING
        }

    private fun publish(entry: Entry) {
        entry.publishedAt = clock()
        state.value = state.value + (entry.attempt.key to entry.latest)
    }
}

private val SAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")

internal fun sanitizeApkFileName(
    raw: String,
    fallback: String,
): String =
    raw
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(SAFE_FILE_CHARS, "_")
        .take(80)
        .ifBlank { fallback }

/**
 * Cache key for an asset. The file name alone is not unique: many modules ship
 * assets called app-release.apk, and one module can reuse a name across releases.
 * Hash the download identity so two different APKs can never share a task or file.
 */
internal fun assetCacheKey(asset: ReleaseAsset): String = sha256Hex("${asset.downloadUrl}|${asset.fallbackUrl.orEmpty()}|${asset.name}|${asset.size}", byteCount = 8)

private val ASSET_CACHE_KEY = Regex("[0-9a-f]{16}")

/**
 * Whether [key] has the shape [assetCacheKey] produces. Deletions match file
 * names by the key, so anything else is refused before a file is touched.
 */
internal fun isAssetCacheKey(key: String): Boolean = ASSET_CACHE_KEY.matches(key)

/** Also works after process death, when there is no in-memory task. */
internal fun invalidateCachedDownload(
    directory: File,
    key: String,
) {
    if (!isAssetCacheKey(key)) return
    directory
        .listFiles()
        ?.filter { it.isFile && it.name.startsWith("$key-") }
        ?.forEach { it.delete() }
}

/** Extracts the 16-hex asset cache key prefix from a working APK file name, or null. */
internal fun workingApkKey(fileName: String): String? {
    val dash = fileName.indexOf('-')
    if (dash != 16) return null
    return fileName.substring(0, dash).takeIf(::isAssetCacheKey)
}

internal data class WorkingFileGroups(
    val unkeyed: List<File>,
    val keyed: Map<String, List<File>>,
)

/** Partitions a single directory listing into unkeyed entries and files grouped by cache key. */
internal fun groupWorkingFiles(directory: File): WorkingFileGroups {
    val unkeyed = mutableListOf<File>()
    val keyed = linkedMapOf<String, MutableList<File>>()
    for (file in directory.listFiles().orEmpty()) {
        val key = if (file.isFile) workingApkKey(file.name) else null
        if (key == null) unkeyed += file else keyed.getOrPut(key) { mutableListOf() } += file
    }
    return WorkingFileGroups(unkeyed, keyed)
}

internal inline fun forEachExpiredWorkingFile(
    directory: File,
    weeks: Int,
    nowMillis: Long,
    action: (file: File, key: String?) -> Unit,
) {
    val retention = DownloadRetention.normalize(weeks)
    if (retention == DownloadRetention.FOREVER) return
    for (file in directory.listFiles().orEmpty()) {
        if (!file.isFile) continue
        if (!DownloadRetention.isExpired(file.lastModified(), retention, nowMillis)) continue
        action(file, workingApkKey(file.name))
    }
}
