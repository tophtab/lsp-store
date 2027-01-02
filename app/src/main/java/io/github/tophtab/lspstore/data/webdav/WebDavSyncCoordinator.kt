package io.github.tophtab.lspstore.data.webdav

import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** Runtime bookkeeping for WebDAV sync. */
data class WebDavSyncState(
    val configFingerprint: String = "",
    val configLocalHash: String = "",
    val baselineHash: String = "",
    val baselineEtag: String = "",
    val lastSuccessAt: Long = 0L,
    /** Stable [WebDavProblem] name of the last failure; blank means no error. */
    val lastError: String = "",
    val conflictPending: Boolean = false,
)

/** Outcome of one sync run. */
sealed interface WebDavSyncResult {
    val isRetryable: Boolean get() = this is Error && problem.isRetryable

    data object Uploaded : WebDavSyncResult

    data object Downloaded : WebDavSyncResult

    data object Unchanged : WebDavSyncResult

    data object Conflict : WebDavSyncResult

    data class Error(
        val problem: WebDavProblem,
    ) : WebDavSyncResult
}

/** Which side wins when both changed since the last sync. */
enum class WebDavConflictChoice { USE_DEVICE, USE_CLOUD }

/**
 * The one WebDAV coordinator: [syncMutex] serializes remote sync and
 * conflict-resolution cycles so two triggers never interleave a
 * read/modify/write cycle, while [stateMutex] guards short local state/config
 * operations (never held across network I/O). Saving a new configuration
 * increments [configGeneration] and preemptively cancels any in-flight remote
 * sync so the settings screen never blocks on a slow or unreachable server, and
 * stale results are discarded before writing local state or restoring data.
 *
 * Change detection is three-way. [WebDavSyncState.baselineHash] is the content
 * both sides agreed on after the last successful transfer; the local and remote
 * hashes are compared against it. A one-sided change is transferred whole,
 * including deletions, because the payload replaces the other side rather than
 * merging into it. A two-sided change is never merged: the conflict stays
 * pending until the user explicitly picks a side.
 *
 * The initial connection uses [WebDavSyncState.configLocalHash], the device
 * content at the moment the endpoint was saved. A fresh phone whose defaults
 * match an existing remote downloads it; a device that edited something after
 * configuring a different remote gets a conflict instead of overwriting it.
 */
class WebDavSyncCoordinator(
    private val settings: SettingsRepository,
    private val library: LibraryRepository,
    private val credentials: WebDavCredentialStore,
    private val clientFactory: (WebDavEndpoint) -> WebDavClient,
    /** Applies the non-DataStore side effects of restored settings. */
    private val applyRestoredSettings: suspend (previous: SettingsBackup, restored: SettingsBackup) -> Unit = { _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Serializes remote sync and conflict-resolution cycles. Always acquired before [stateMutex]. */
    private val syncMutex = Mutex()

    /** Guards local config/state/generation/active-job transitions; never held across network I/O. */
    private val stateMutex = Mutex()

    private var configGeneration = 0L
    private var activeSync: ActiveSync? = null

    private class ActiveSync(
        val job: CompletableJob,
    ) {
        @Volatile
        var preempted = false
    }

    private data class SyncSnapshot(
        val generation: Long,
        val config: WebDavSettings,
        val state: WebDavSyncState,
        val encryptedPassword: String,
    )

    private class PreemptedByConfigChangeException : CancellationException("WebDAV configuration changed")

    /**
     * Saves the connection. Returns null on success or the stable problem to
     * report. An unchanged endpoint identity (a password-only edit) keeps the
     * anchor and baseline; any other endpoint change starts from the current
     * device content and clears the old bookkeeping.
     */
    suspend fun configure(
        serverUrl: String,
        username: String,
        password: String,
    ): WebDavProblem? =
        withContext(ioDispatcher) {
            val trimmedUrl = serverUrl.trim()
            val normalizedUrl =
                if (trimmedUrl.isEmpty()) {
                    ""
                } else {
                    try {
                        WebDavEndpoint.normalize(trimmedUrl)
                    } catch (error: WebDavException) {
                        return@withContext error.problem
                    }
                }
            val trimmedUsername = username.trim()
            val encrypted =
                if (password.isBlank()) {
                    null
                } else {
                    try {
                        credentials.encrypt(password)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        return@withContext WebDavProblem.CREDENTIALS
                    }
                }
            stateMutex.withLock {
                val local = captureBackup()
                val localHash = withContext(defaultDispatcher) { local.contentHash() }
                settings.saveWebDavConfig(
                    serverUrl = normalizedUrl,
                    username = trimmedUsername,
                    encryptedPassword = encrypted,
                    configFingerprint = WebDavEndpoint.fingerprint(normalizedUrl, trimmedUsername),
                    configLocalHash = localHash,
                )
                configGeneration++
                activeSync?.let { current ->
                    current.preempted = true
                    current.job.cancel(PreemptedByConfigChangeException())
                }
                activeSync = null
            }
            null
        }

    suspend fun sync(): WebDavSyncResult = runSerializedSync { snapshot -> syncLocked(snapshot) }

    suspend fun resolveConflict(choice: WebDavConflictChoice): WebDavSyncResult = runSerializedSync { snapshot -> resolveLocked(snapshot, choice) }

    private suspend fun runSerializedSync(
        operation: suspend (SyncSnapshot) -> WebDavSyncResult,
    ): WebDavSyncResult =
        withContext(ioDispatcher) {
            syncMutex.withLock {
                val active = ActiveSync(Job(parent = currentCoroutineContext()[Job]))
                try {
                    val snapshot =
                        stateMutex.withLock {
                            activeSync = active
                            SyncSnapshot(
                                generation = configGeneration,
                                config = settings.webDavSettings.first(),
                                state = settings.webDavSyncState.first(),
                                encryptedPassword = settings.webDavEncryptedPassword.first(),
                            )
                        }
                    withContext(active.job) {
                        operation(snapshot)
                    }
                } catch (cancellation: CancellationException) {
                    if (active.preempted && currentCoroutineContext().isActive) {
                        WebDavSyncResult.Unchanged
                    } else {
                        throw cancellation
                    }
                } finally {
                    withContext(NonCancellable) {
                        stateMutex.withLock {
                            if (activeSync === active) {
                                activeSync = null
                            }
                        }
                    }
                    active.job.complete()
                }
            }
        }

    private suspend fun syncLocked(snapshot: SyncSnapshot): WebDavSyncResult {
        val generation = snapshot.generation
        val config = snapshot.config
        if (!config.isConfigured) return WebDavSyncResult.Error(WebDavProblem.INVALID_CONFIG)
        val state = snapshot.state
        if (state.conflictPending) return WebDavSyncResult.Conflict

        val client =
            try {
                clientFor(config, snapshot.encryptedPassword)
            } catch (error: WebDavException) {
                return recordedError(generation, state, error.problem, keepConflict = false)
            }
        val local = captureBackup()
        val localHash = withContext(defaultDispatcher) { local.contentHash() }
        val ifNoneMatch = state.baselineEtag.takeIf { state.baselineHash.isNotBlank() && it.isNotBlank() }
        return withRemoteRead(client, generation, state, keepConflict = false, ifNoneMatch = ifNoneMatch) { remote ->
            when (remote) {
                WebDavRead.Missing -> syncMissing(client, generation, local, localHash, state)
                is WebDavRead.Found -> syncFound(client, generation, local, localHash, state, remote)
                is WebDavRead.NotModified -> syncNotModified(client, generation, local, localHash, state, remote)
            }
        }
    }

    private suspend fun syncMissing(
        client: WebDavClient,
        generation: Long,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
    ): WebDavSyncResult {
        // A file that disappeared after a baseline existed was deleted by
        // someone else: recreate it only after the user resolves the conflict.
        if (state.baselineHash.isNotBlank()) return conflict(generation, state)
        return upload(client, generation, local, localHash, state, WebDavRead.Missing)
    }

    private suspend fun syncNotModified(
        client: WebDavClient,
        generation: Long,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
        remote: WebDavRead.NotModified,
    ): WebDavSyncResult {
        val effectiveEtag = remote.etag?.takeIf { it.isNotBlank() } ?: state.baselineEtag
        if (localHash == state.baselineHash) {
            return succeed(generation, state, state.baselineHash, effectiveEtag, WebDavSyncResult.Unchanged)
        }
        return upload(client, generation, local, localHash, state, WebDavRead.NotModified(effectiveEtag))
    }

    private suspend fun syncFound(
        client: WebDavClient,
        generation: Long,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
        remote: WebDavRead.Found,
    ): WebDavSyncResult {
        val remoteHash = withContext(defaultDispatcher) { remote.backup.contentHash() }
        val remoteEtag = remote.etag.orEmpty()
        if (state.baselineHash.isBlank()) {
            return when {
                localHash == remoteHash -> succeed(generation, state, localHash, remoteEtag, WebDavSyncResult.Unchanged)

                localHash == state.configLocalHash -> download(generation, local, state, remote, remoteHash)

                // The device changed after the connection was saved and the
                // remote holds something else: never overwrite either side.
                else -> conflict(generation, state)
            }
        }
        val localChanged = localHash != state.baselineHash
        val remoteChanged = remoteHash != state.baselineHash
        return when {
            !localChanged && !remoteChanged -> succeed(generation, state, state.baselineHash, remoteEtag, WebDavSyncResult.Unchanged)
            localChanged && !remoteChanged -> upload(client, generation, local, localHash, state, remote)
            !localChanged && remoteChanged -> download(generation, local, state, remote, remoteHash)
            localHash == remoteHash -> succeed(generation, state, localHash, remoteEtag, WebDavSyncResult.Unchanged)
            else -> conflict(generation, state)
        }
    }

    private suspend fun upload(
        client: WebDavClient,
        generation: Long,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
        remote: WebDavRead,
    ): WebDavSyncResult {
        val body = withContext(defaultDispatcher) { WebDavBackup.encode(local) }
        return try {
            val newEtag =
                when (remote) {
                    WebDavRead.Missing -> client.create(body)
                    is WebDavRead.Found -> client.replace(body, remote.etag.orEmpty())
                    is WebDavRead.NotModified -> client.replace(body, remote.etag?.takeIf { it.isNotBlank() } ?: state.baselineEtag)
                }
            // The baseline is the snapshot that was uploaded, not whatever the
            // device holds now: edits made during the PUT stay pending and
            // upload on the next run.
            succeed(generation, state, localHash, newEtag.orEmpty(), WebDavSyncResult.Uploaded)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: WebDavException) {
            // A concurrent writer at the server keeps the conflict pending;
            // everything else is an ordinary error the next run can retry.
            if (error.problem == WebDavProblem.CONFLICT) {
                conflict(generation, state)
            } else {
                recordedError(generation, state, error.problem, keepConflict = false)
            }
        }
    }

    private suspend fun download(
        generation: Long,
        local: WebDavBackup,
        state: WebDavSyncState,
        remote: WebDavRead.Found,
        remoteHash: String,
    ): WebDavSyncResult {
        val restoredSettings = remote.backup.settings.normalized()
        val expectedSettingsHash = withContext(defaultDispatcher) { WebDavBackup.settingsHash(local.settings) }
        val expectedLibraryHash = withContext(defaultDispatcher) { WebDavBackup.libraryHash(local.library) }
        return stateMutex.withLock {
            if (configGeneration != generation) return@withLock WebDavSyncResult.Unchanged
            // Both guards run against the snapshot captured before the GET. A
            // local change in between must not be overwritten by the download.
            val settingsApplied =
                settings.restoreBackupIfUnchanged(
                    restoredSettings,
                    expectedSettingsHash,
                )
            if (!settingsApplied) return@withLock conflictLocked(state)
            val libraryApplied =
                library.restoreIfUnchanged(
                    remote.backup.library,
                    expectedLibraryHash,
                )
            if (!libraryApplied) {
                // Roll back settings so a concurrent library edit never leaves
                // cloud settings paired with local library data.
                val restoredSettingsHash = withContext(defaultDispatcher) { WebDavBackup.settingsHash(restoredSettings) }
                settings.restoreBackupIfUnchanged(
                    local.settings,
                    restoredSettingsHash,
                )
                return@withLock conflictLocked(state)
            }
            runCatchingCancellable { applyRestoredSettings(local.settings, restoredSettings) }
            succeedLocked(state, remoteHash, remote.etag.orEmpty(), WebDavSyncResult.Downloaded)
        }
    }

    private suspend fun resolveLocked(
        snapshot: SyncSnapshot,
        choice: WebDavConflictChoice,
    ): WebDavSyncResult {
        val generation = snapshot.generation
        val config = snapshot.config
        if (!config.isConfigured) return WebDavSyncResult.Error(WebDavProblem.INVALID_CONFIG)
        val state = snapshot.state
        if (!state.conflictPending) return WebDavSyncResult.Unchanged
        val client =
            try {
                clientFor(config, snapshot.encryptedPassword)
            } catch (error: WebDavException) {
                return recordedError(generation, state, error.problem, keepConflict = true)
            }

        return when (choice) {
            WebDavConflictChoice.USE_DEVICE -> useDevice(client, generation, state)
            WebDavConflictChoice.USE_CLOUD -> useCloud(client, generation, state)
        }
    }

    private suspend fun useDevice(
        client: WebDavClient,
        generation: Long,
        state: WebDavSyncState,
    ): WebDavSyncResult {
        val local = captureBackup()
        val localHash = withContext(defaultDispatcher) { local.contentHash() }
        return withRemoteRead(client, generation, state, keepConflict = true) { remote ->
            upload(client, generation, local, localHash, state, remote)
        }
    }

    private suspend fun useCloud(
        client: WebDavClient,
        generation: Long,
        state: WebDavSyncState,
    ): WebDavSyncResult =
        withRemoteRead(client, generation, state, keepConflict = true) { remote ->
            if (remote !is WebDavRead.Found) return@withRemoteRead conflict(generation, state)
            val restoredSettings = remote.backup.settings.normalized()
            val remoteHash = withContext(defaultDispatcher) { remote.backup.contentHash() }
            stateMutex.withLock {
                if (configGeneration != generation) return@withLock WebDavSyncResult.Unchanged
                val previousSettings = settings.backupSnapshot()
                settings.restoreBackup(restoredSettings)
                library.restore(remote.backup.library, LibraryRestoreMode.REPLACE)
                runCatchingCancellable { applyRestoredSettings(previousSettings, restoredSettings) }
                succeedLocked(state, remoteHash, remote.etag.orEmpty(), WebDavSyncResult.Downloaded)
            }
        }

    private suspend inline fun withRemoteRead(
        client: WebDavClient,
        generation: Long,
        state: WebDavSyncState,
        keepConflict: Boolean,
        ifNoneMatch: String? = null,
        block: (WebDavRead) -> WebDavSyncResult,
    ): WebDavSyncResult {
        val remote =
            try {
                client.read(ifNoneMatch)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: WebDavException) {
                return recordedError(generation, state, error.problem, keepConflict)
            }
        return block(remote)
    }

    private fun clientFor(
        config: WebDavSettings,
        encryptedPassword: String,
    ): WebDavClient {
        val password =
            credentials.decrypt(encryptedPassword)
                ?: throw WebDavException(WebDavProblem.CREDENTIALS)
        return clientFactory(WebDavEndpoint(config.serverUrl, config.username, password))
    }

    private suspend fun captureBackup(): WebDavBackup =
        WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = clock(),
            library = library.snapshot(),
            settings = settings.backupSnapshot(),
        )

    private suspend fun succeed(
        generation: Long,
        state: WebDavSyncState,
        baselineHash: String,
        baselineEtag: String,
        result: WebDavSyncResult,
    ): WebDavSyncResult =
        stateMutex.withLock {
            if (configGeneration != generation) return@withLock WebDavSyncResult.Unchanged
            succeedLocked(state, baselineHash, baselineEtag, result)
        }

    private suspend fun succeedLocked(
        state: WebDavSyncState,
        baselineHash: String,
        baselineEtag: String,
        result: WebDavSyncResult,
    ): WebDavSyncResult {
        settings.setWebDavSyncState(
            state.copy(
                baselineHash = baselineHash,
                baselineEtag = baselineEtag,
                lastSuccessAt = clock(),
                lastError = "",
                conflictPending = false,
            ),
        )
        return result
    }

    private suspend fun conflict(
        generation: Long,
        state: WebDavSyncState,
    ): WebDavSyncResult =
        stateMutex.withLock {
            if (configGeneration != generation) return@withLock WebDavSyncResult.Unchanged
            conflictLocked(state)
        }

    private suspend fun conflictLocked(state: WebDavSyncState): WebDavSyncResult {
        settings.setWebDavSyncState(state.copy(conflictPending = true))
        return WebDavSyncResult.Conflict
    }

    private suspend fun recordedError(
        generation: Long,
        state: WebDavSyncState,
        problem: WebDavProblem,
        keepConflict: Boolean,
    ): WebDavSyncResult =
        stateMutex.withLock {
            if (configGeneration != generation) return@withLock WebDavSyncResult.Unchanged
            settings.setWebDavSyncState(
                state.copy(
                    lastError = problem.name,
                    conflictPending = state.conflictPending || keepConflict,
                ),
            )
            WebDavSyncResult.Error(problem)
        }
}
