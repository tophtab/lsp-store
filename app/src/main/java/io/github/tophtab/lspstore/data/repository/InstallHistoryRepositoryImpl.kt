package io.github.tophtab.lspstore.data.repository

import android.content.Context
import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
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
) : InstallHistoryRepository {
    constructor(context: Context, json: Json) : this(
        File(context.filesDir, "install_history.json"),
        json,
    )

    private val mutex = Mutex()
    @Volatile
    private var loaded = false
    private val _entries = MutableStateFlow<List<InstallHistoryEntry>>(emptyList())

    override val entries: Flow<List<InstallHistoryEntry>> = flow {
        ensureLoaded()
        emitAll(_entries)
    }

    override suspend fun record(entry: InstallHistoryEntry) {
        mutex.withLock {
            loadLocked()
            val updated = (listOf(entry) + _entries.value).take(maxEntries)
            _entries.value = updated
            if (loaded) {
                writeLocked(updated)
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            loaded = true
            _entries.value = emptyList()
            withContext(Dispatchers.IO) { runCatchingCancellable { file.delete() } }
        }
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock { loadLocked() }
    }

    private sealed interface LoadOutcome {
        data class Success(val entries: List<InstallHistoryEntry>) : LoadOutcome
        data object TransientError : LoadOutcome
    }

    /** Caller must hold [mutex]. */
    private suspend fun loadLocked() {
        if (loaded) return
        val outcome = withContext(Dispatchers.IO) {
            if (!file.exists()) {
                LoadOutcome.Success(emptyList())
            } else {
                try {
                    val entries = json.decodeFromString(InstallHistoryStore.serializer(), file.readText())
                        .entries
                        .take(maxEntries)
                    LoadOutcome.Success(entries)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: SerializationException) {
                    LoadOutcome.Success(emptyList())
                } catch (_: IllegalArgumentException) {
                    LoadOutcome.Success(emptyList())
                } catch (_: IOException) {
                    // Transient read error: do not mark loaded so record() cannot clobber disk history.
                    LoadOutcome.TransientError
                }
            }
        }
        if (outcome is LoadOutcome.Success) {
            val pending = _entries.value
            _entries.value = if (pending.isEmpty()) {
                outcome.entries
            } else {
                val existingIds = outcome.entries.mapTo(HashSet()) { it.id }
                (pending.filter { it.id !in existingIds } + outcome.entries).take(maxEntries)
            }
            loaded = true
        }
    }

    /** Caller must hold [mutex]. */
    private suspend fun writeLocked(entries: List<InstallHistoryEntry>) {
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val payload = json.encodeToString(
                    InstallHistoryStore.serializer(),
                    InstallHistoryStore(entries = entries),
                )
                writeCacheAtomically(file, payload)
            }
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
