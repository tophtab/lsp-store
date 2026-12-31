package io.github.tophtab.lspstore.data.install

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import io.github.tophtab.lspstore.data.probe.KeyedMutex
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Publishes finished downloads in `Download/LSP_Store` by default, or in the
 * folder the user picked with the system folder picker.
 *
 * The default goes through MediaStore, so the app needs no storage permission:
 * on Android 10+ it may write and later delete the entries it created. A picked
 * folder is a document tree whose read/write grant the caller persists, and the
 * writes go through DocumentsContract, which also covers an SD card or a cloud
 * provider. The working copy stays in the private cache because resumable
 * transfers and FileProvider both need a real [File].
 *
 * Entries are identified by the identity hash in their name (see
 * [exportedApkName]), so [deleteAll] never touches files another app or the
 * user put in the same folder.
 */
class ApkExportStore(
    private val context: Context,
    /** Document tree URI of the chosen folder; blank keeps the default. */
    private val location: suspend () -> String,
    private val retentionWeeks: suspend () -> Int,
) {
    private val resolver get() = context.contentResolver

    /**
     * Allows concurrent exports and per-key deletes while keeping bulk cleanups
     * exclusive until active exports finish publishing their documents.
     */
    private val operationGate = ExportOperationGate()

    /** Serializes export and delete operations targeting the same asset key. */
    private val keyLocks = KeyedMutex<String>()

    /** Copies [source] into the download folder unless that name already exists. */
    suspend fun export(
        source: File,
        displayName: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            // The installer reads the private working copy, so zero retention
            // can skip exporting entirely without interrupting an installation.
            if (DownloadRetention.normalize(retentionWeeks()) == 0) return@withContext true
            val lockKey = exportedApkKey(displayName)
            operationGate.withShared {
                keyLocks.withLock(lockKey) {
                    if (DownloadRetention.normalize(retentionWeeks()) == 0) return@withLock true
                    val tree = treeUri()
                    runCatchingCancellable {
                        if (tree != null) {
                            exportToTree(tree, source, displayName)
                        } else {
                            exportToMediaStore(source, displayName)
                        }
                    }.onFailure {
                        Log.w(TAG, "Could not export ${source.name}: ${it.message}")
                    }.getOrDefault(false)
                }
            }
        }

    /** Bytes occupied by the APKs this app exported and that still exist. */
    suspend fun exportedBytes(): Long =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                entriesFor(treeUri())
                    .filter { OWN_EXPORTED_APK_NAME.containsMatchIn(it.name) }
                    .sumOf { it.size }
            }.getOrDefault(0L)
        }

    /** Deletes every APK this app exported; other files in the folder stay. */
    suspend fun deleteAll() =
        withContext(Dispatchers.IO) {
            operationGate.withExclusive {
                deleteMatchingLocked { OWN_EXPORTED_APK_NAME.containsMatchIn(it.name) }
            }
        }

    suspend fun delete(key: String) {
        if (!isAssetCacheKey(key)) return
        withContext(Dispatchers.IO) {
            operationGate.withShared {
                keyLocks.withLock(key) {
                    deleteMatchingLocked {
                        OWN_EXPORTED_APK_NAME.containsMatchIn(it.name) && it.name.substringBeforeLast('.').endsWith("-$key")
                    }
                }
            }
        }
    }

    /** Applies the current policy to existing exports, including older app versions. */
    suspend fun deleteExpired(nowMillis: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            if (DownloadRetention.normalize(retentionWeeks()) == DownloadRetention.FOREVER) return@withContext
            operationGate.withExclusive {
                val weeks = DownloadRetention.normalize(retentionWeeks())
                if (weeks == DownloadRetention.FOREVER) return@withExclusive
                deleteMatchingLocked { shouldDeleteExportedApk(it.name, it.storedAtMillis, weeks, nowMillis) }
            }
        }

    private suspend fun deleteMatchingLocked(matches: (StoredEntry) -> Boolean) {
        val tree = treeUri()
        runCatchingCancellable {
            entriesFor(tree).filter(matches).forEach { entry ->
                runCatchingCancellable { deleteEntry(tree, entry) }
            }
        }
    }

    private fun entriesFor(tree: Uri?): List<StoredEntry> = if (tree != null) treeEntries(tree) else mediaStoreEntries()

    private fun deleteEntry(
        tree: Uri?,
        entry: StoredEntry,
    ) {
        if (tree != null) {
            DocumentsContract.deleteDocument(
                resolver,
                DocumentsContract.buildDocumentUriUsingTree(tree, entry.id),
            )
        } else {
            resolver.delete(
                ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, entry.id.toLong()),
                null,
                null,
            )
        }
    }

    /**
     * Readable path of the picked folder for the settings row, or null while
     * the default is in use. Primary-storage picks know their real path
     * (`Download/LSP_Store`); other providers only expose a display name.
     */
    suspend fun locationLabel(): String? =
        withContext(Dispatchers.IO) {
            val tree = treeUri() ?: return@withContext null
            val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            if (id != null && id.startsWith("primary:")) {
                val path = id.substringAfter(':').trim('/')
                if (path.isNotEmpty()) return@withContext path
            }
            treeDisplayName(tree) ?: id?.substringAfter(':')?.takeIf { it.isNotBlank() }
        }

    private suspend fun treeUri(): Uri? = location().takeIf { it.isNotBlank() }?.toUri()

    private suspend fun exportToMediaStore(
        source: File,
        displayName: String,
    ): Boolean {
        if (existsInMediaStore(displayName)) return true
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, APK_MIME_TYPE)
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_DIR)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        try {
            copyToUri(uri, source, displayName)
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) <= 0) {
                throw IllegalStateException("could not publish $displayName")
            }
            return true
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    private suspend fun exportToTree(
        tree: Uri,
        source: File,
        displayName: String,
    ): Boolean {
        if (treeEntries(tree).any { it.name == displayName }) return true
        val document =
            DocumentsContract.createDocument(
                resolver,
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                APK_MIME_TYPE,
                displayName,
            ) ?: return false
        try {
            copyToUri(document, source, displayName)
            return true
        } catch (error: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw error
        }
    }

    private suspend fun copyToUri(
        uri: Uri,
        source: File,
        displayName: String,
    ) {
        val output =
            resolver.openOutputStream(uri)
                ?: throw IllegalStateException("no output stream for $displayName")
        output.use { out ->
            source.inputStream().use { input ->
                copyStreamCancellable(input, out)
            }
        }
    }

    private fun existsInMediaStore(displayName: String): Boolean =
        runCatching {
            resolver
                .query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
                        "${MediaStore.MediaColumns.IS_PENDING}=0",
                    arrayOf("$RELATIVE_DIR/", displayName),
                    null,
                )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)

    /** Published entries in `Download/LSP_Store`, excluding incomplete writes. */
    private fun mediaStoreEntries(): List<StoredEntry> =
        runCatching {
            resolver
                .query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_ADDED,
                    ),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.IS_PENDING}=0",
                    arrayOf("$RELATIVE_DIR/"),
                    null,
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                StoredEntry(
                                    id = cursor.getLong(idColumn).toString(),
                                    name = cursor.getString(nameColumn) ?: continue,
                                    size = cursor.getLong(sizeColumn),
                                    storedAtMillis = cursor.getLong(dateColumn) * 1_000L,
                                ),
                            )
                        }
                    }
                }.orEmpty()
        }.getOrDefault(emptyList())

    /** Direct children of the picked folder. */
    private fun treeEntries(tree: Uri): List<StoredEntry> =
        runCatching {
            resolver
                .query(
                    DocumentsContract.buildChildDocumentsUriUsingTree(
                        tree,
                        DocumentsContract.getTreeDocumentId(tree),
                    ),
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_SIZE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    val dateColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    buildList {
                        while (cursor.moveToNext()) {
                            val id = cursor.getString(idColumn) ?: continue
                            add(
                                StoredEntry(
                                    id = id,
                                    name = cursor.getString(nameColumn) ?: continue,
                                    size =
                                        if (cursor.isNull(sizeColumn)) {
                                            0L
                                        } else {
                                            cursor.getLong(sizeColumn).coerceAtLeast(0L)
                                        },
                                    storedAtMillis =
                                        if (dateColumn < 0 || cursor.isNull(dateColumn)) {
                                            0L
                                        } else {
                                            cursor.getLong(dateColumn)
                                        },
                                ),
                            )
                        }
                    }
                }.orEmpty()
        }.getOrDefault(emptyList())

    private fun treeDisplayName(tree: Uri): String? =
        runCatching {
            resolver
                .query(
                    DocumentsContract.buildDocumentUriUsingTree(
                        tree,
                        DocumentsContract.getTreeDocumentId(tree),
                    ),
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
                }
        }.getOrNull()

    /** [id] is a MediaStore row id or a document id, depending on the location. */
    private data class StoredEntry(
        val id: String,
        val name: String,
        val size: Long,
        val storedAtMillis: Long,
    )

    private companion object {
        const val TAG = "ApkExportStore"
        const val RELATIVE_DIR = "Download/LSP_Store"
    }
}

/**
 * Shared-exclusive gate for export store operations. Up to [permits] shared
 * operations (exports and per-key deletes) run concurrently, while exclusive
 * bulk cleanups drain all permits in FIFO order and release every acquired
 * permit if cancelled mid-wait.
 */
internal class ExportOperationGate(
    private val permits: Int = MAX_CONCURRENT_SHARED_OPS,
) {
    private val exclusiveMutex = Mutex()
    private val semaphore = Semaphore(permits)

    suspend fun <T> withShared(block: suspend () -> T): T {
        semaphore.acquire()
        try {
            return block()
        } finally {
            semaphore.release()
        }
    }

    suspend fun <T> withExclusive(block: suspend () -> T): T =
        exclusiveMutex.withLock {
            var acquired = 0
            try {
                repeat(permits) {
                    semaphore.acquire()
                    acquired++
                }
                block()
            } finally {
                repeat(acquired) {
                    semaphore.release()
                }
            }
        }

    companion object {
        /** Covers [DownloadSlots.MAX_LIMIT] concurrent exports plus headroom for deletes. */
        const val MAX_CONCURRENT_SHARED_OPS = 8
    }
}

internal const val EXPORT_COPY_BUFFER_BYTES = 64 * 1024

internal suspend fun copyStreamCancellable(
    input: InputStream,
    output: OutputStream,
    bufferSize: Int = EXPORT_COPY_BUFFER_BYTES,
): Long {
    val buffer = ByteArray(bufferSize)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read < 0) break
        currentCoroutineContext().ensureActive()
        output.write(buffer, 0, read)
        total += read
    }
    return total
}

/** Matches the identity suffix appended to downloads exported by this store. */
internal val OWN_EXPORTED_APK_NAME = Regex("-([0-9a-f]{16})\\.[A-Za-z0-9]+$")

/** Extracts the 16-hex asset key from an exported APK name, falling back to [displayName]. */
internal fun exportedApkKey(displayName: String): String = OWN_EXPORTED_APK_NAME.find(displayName)?.groupValues?.get(1) ?: displayName

internal fun shouldDeleteExportedApk(
    name: String,
    storedAtMillis: Long,
    weeks: Int,
    nowMillis: Long,
): Boolean = OWN_EXPORTED_APK_NAME.containsMatchIn(name) && DownloadRetention.isExpired(storedAtMillis, weeks, nowMillis)

private val GENERIC_NAMES =
    setOf(
        "app",
        "app-release",
        "apprelease",
        "app-debug",
        "appdebug",
        "release",
        "debug",
        "module",
        "app-release-unsigned",
        "app-release-signed",
    )

/** Name for the public copy in the download folder (`Wren-1a2b3c4d5e6f7a8b.apk`). */
internal fun exportedApkName(
    key: String,
    asset: ReleaseAsset,
): String {
    val baseName = asset.name.substringAfterLast('/').substringAfterLast('\\')
    val stem = baseName.substringBeforeLast('.', baseName)
    val isGeneric = GENERIC_NAMES.any { stem.equals(it, ignoreCase = true) }
    val candidate = (if (isGeneric) projectNameFrom(asset) else stem).orEmpty()
    val clean = sanitizeApkFileName(candidate.ifBlank { stem }, fallback = "module")
    val display = if (clean.endsWith(".apk", ignoreCase = true)) clean else "$clean.apk"
    val displayStem = display.substringBeforeLast('.', display)
    val ext = display.substringAfterLast('.', "")
    return if (ext.isBlank()) "$displayStem-$key" else "$displayStem-$key.$ext"
}

private fun projectNameFrom(asset: ReleaseAsset): String? {
    val url = asset.downloadUrl.ifBlank { asset.fallbackUrl.orEmpty() }
    val path = runCatching { java.net.URI(url).path }.getOrNull() ?: return null
    val segments = path.split('/').filter { it.isNotBlank() }
    if (segments.isEmpty()) return null
    val releaseIdx = segments.indexOfLast { it.equals("releases", ignoreCase = true) }
    if (releaseIdx >= 1) return segments[releaseIdx - 1]
    val aIdx = segments.indexOfFirst { it.equals("a", ignoreCase = true) }
    if (aIdx in 0 until segments.lastIndex) return segments[aIdx + 1]
    return segments.dropLast(1).lastOrNull { it.contains('.') }
}
