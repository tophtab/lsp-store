package io.github.tophtab.lspstore.data.repository

import android.content.Context
import io.github.tophtab.lspstore.data.cache.writeJsonCache
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

interface InstallHistoryRepository {
    /** Recorded install/update entries, newest first. */
    val entries: Flow<List<InstallHistoryEntry>>

    /** Prepends [entry] and persists the bounded history locally. */
    suspend fun record(entry: InstallHistoryEntry)

    /** Removes every stored history entry. */
    suspend fun clear()
}

/**
 * Device-local install history persisted as one atomic JSON file.
 *
 * Deliberately excluded from WebDAV/library backup: install records describe
 * what happened on this device rather than portable user preferences.
 */
class InstallHistoryRepositoryImpl internal constructor(
    private val file: File,
    private val json: Json,
    private val maxEntries: Int = MAX_ENTRIES,
    private val writeDisk: suspend (suspend () -> Unit) -> Unit = { it() },
) : InstallHistoryRepository {
    constructor(context: Context, json: Json) : this(
        File(context.filesDir, "install_history.json"),
        json,
    )

    private val mutex = Mutex()
    private val persistMutex = Mutex()

    @Volatile
    private var loaded = false
    private var mutationSeq = 0L
    private var persistedSeq = 0L
    private val _entries = MutableStateFlow<List<InstallHistoryEntry>>(emptyList())

    override val entries: Flow<List<InstallHistoryEntry>> =
        flow {
            ensureLoaded()
            emitAll(_entries)
        }

    override suspend fun record(entry: InstallHistoryEntry) {
        val targetSeq =
            mutex.withLock {
                loadLocked()
                val updated = (listOf(entry) + _entries.value).take(maxEntries)
                _entries.value = updated
                if (loaded) ++mutationSeq else null
            }
        if (targetSeq != null) persistUpTo(targetSeq)
    }

    override suspend fun clear() {
        val targetSeq =
            mutex.withLock {
                loaded = true
                _entries.value = emptyList()
                ++mutationSeq
            }
        persistUpTo(targetSeq)
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock { loadLocked() }
    }

    /** Caller must hold [mutex]. */
    private suspend fun loadLocked() {
        if (loaded) return
        val restored =
            withContext(Dispatchers.IO) {
                if (!file.exists()) {
                    emptyList()
                } else {
                    try {
                        json
                            .decodeFromString(InstallHistoryStore.serializer(), file.readText())
                            .entries
                            .take(maxEntries)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: SerializationException) {
                        emptyList()
                    } catch (_: IllegalArgumentException) {
                        emptyList()
                    } catch (_: IOException) {
                        // Transient read error: keep loaded = false so record() cannot clobber disk history.
                        null
                    }
                }
            } ?: return
        val pending = _entries.value
        _entries.value =
            if (pending.isEmpty()) {
                restored
            } else {
                val existingIds = restored.mapTo(HashSet()) { it.id }
                (pending.filter { it.id !in existingIds } + restored).take(maxEntries)
            }
        loaded = true
    }

    private suspend fun persistUpTo(targetSeq: Long) {
        persistMutex.withLock {
            val snapshot =
                mutex.withLock {
                    if (persistedSeq >= targetSeq || !loaded) return@withLock null
                    mutationSeq to _entries.value
                } ?: return
            val (seq, entries) = snapshot
            if (entries.isEmpty()) {
                withContext(Dispatchers.IO) { runCatchingCancellable { file.delete() } }
            } else {
                writeEntries(entries)
            }
            mutex.withLock {
                if (seq > persistedSeq) persistedSeq = seq
            }
        }
    }

    private suspend fun writeEntries(entries: List<InstallHistoryEntry>) {
        writeDisk {
            writeJsonCache(
                file,
                json,
                InstallHistoryStore.serializer(),
                InstallHistoryStore(entries = entries),
            )
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
    }
}

@Serializable
private data class InstallHistoryStore(
    val entries: List<InstallHistoryEntry> = emptyList(),
)
