package io.github.tophtab.lspstore.data.webdav

import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
 * The one WebDAV coordinator: every manual, launch, worker, configuration and
 * conflict-resolution call takes the same lock, so two triggers can never
 * interleave a read/modify/write cycle.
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
    private val mutex = Mutex()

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
            mutex.withLock { configureLocked(serverUrl, username, password) }
        }

    suspend fun sync(): WebDavSyncResult =
        withContext(ioDispatcher) {
            mutex.withLock { syncLocked() }
        }

    suspend fun resolveConflict(choice: WebDavConflictChoice): WebDavSyncResult =
        withContext(ioDispatcher) {
            mutex.withLock { resolveLocked(choice) }
        }

    private suspend fun configureLocked(
        serverUrl: String,
        username: String,
        password: String,
    ): WebDavProblem? {
        val trimmedUrl = serverUrl.trim()
        val normalizedUrl =
            if (trimmedUrl.isEmpty()) {
                ""
            } else {
                try {
                    WebDavEndpoint.normalize(trimmedUrl)
                } catch (error: WebDavException) {
                    return error.problem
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
                    return WebDavProblem.CREDENTIALS
                }
            }
        val local = captureBackup()
        val localHash = withContext(defaultDispatcher) { local.contentHash() }
        settings.saveWebDavConfig(
            serverUrl = normalizedUrl,
            username = trimmedUsername,
            encryptedPassword = encrypted,
            configFingerprint = WebDavEndpoint.fingerprint(normalizedUrl, trimmedUsername),
            configLocalHash = localHash,
        )
        return null
    }

    private suspend fun syncLocked(): WebDavSyncResult {
        val config = settings.webDavSettings.first()
        if (!config.isConfigured) return WebDavSyncResult.Error(WebDavProblem.INVALID_CONFIG)
        val state = settings.webDavSyncState.first()
        if (state.conflictPending) return WebDavSyncResult.Conflict

        val client =
            try {
                clientFor(config)
            } catch (error: WebDavException) {
                return recordedError(state, error.problem, keepConflict = false)
            }
        val local = captureBackup()
        val localHash = withContext(defaultDispatcher) { local.contentHash() }
        val ifNoneMatch = state.baselineEtag.takeIf { state.baselineHash.isNotBlank() && it.isNotBlank() }
        return withRemoteRead(client, state, keepConflict = false, ifNoneMatch = ifNoneMatch) { remote ->
            when (remote) {
                WebDavRead.Missing -> syncMissing(client, local, localHash, state)
                is WebDavRead.Found -> syncFound(client, local, localHash, state, remote)
                is WebDavRead.NotModified -> syncNotModified(client, local, localHash, state, remote)
            }
        }
    }

    private suspend fun syncMissing(
        client: WebDavClient,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
    ): WebDavSyncResult {
        // A file that disappeared after a baseline existed was deleted by
        // someone else: recreate it only after the user resolves the conflict.
        if (state.baselineHash.isNotBlank()) return conflict(state)
        return upload(client, local, localHash, state, WebDavRead.Missing)
    }

    private suspend fun syncNotModified(
        client: WebDavClient,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
        remote: WebDavRead.NotModified,
    ): WebDavSyncResult {
        val effectiveEtag = remote.etag?.takeIf { it.isNotBlank() } ?: state.baselineEtag
        if (localHash == state.baselineHash) {
            return succeed(state, state.baselineHash, effectiveEtag, WebDavSyncResult.Unchanged)
        }
        return upload(client, local, localHash, state, WebDavRead.NotModified(effectiveEtag))
    }

    private suspend fun syncFound(
        client: WebDavClient,
        local: WebDavBackup,
        localHash: String,
        state: WebDavSyncState,
        remote: WebDavRead.Found,
    ): WebDavSyncResult {
        val remoteHash = withContext(defaultDispatcher) { remote.backup.contentHash() }
        val remoteEtag = remote.etag.orEmpty()
        if (state.baselineHash.isBlank()) {
            return when {
                localHash == remoteHash -> succeed(state, localHash, remoteEtag, WebDavSyncResult.Unchanged)

                localHash == state.configLocalHash -> download(local, state, remote, remoteHash)

                // The device changed after the connection was saved and the
                // remote holds something else: never overwrite either side.
                else -> conflict(state)
            }
        }
        val localChanged = localHash != state.baselineHash
        val remoteChanged = remoteHash != state.baselineHash
        return when {
            !localChanged && !remoteChanged -> succeed(state, state.baselineHash, remoteEtag, WebDavSyncResult.Unchanged)
            localChanged && !remoteChanged -> upload(client, local, localHash, state, remote)
            !localChanged && remoteChanged -> download(local, state, remote, remoteHash)
            localHash == remoteHash -> succeed(state, localHash, remoteEtag, WebDavSyncResult.Unchanged)
            else -> conflict(state)
        }
    }

    private suspend fun upload(
        client: WebDavClient,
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
            succeed(state, localHash, newEtag.orEmpty(), WebDavSyncResult.Uploaded)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: WebDavException) {
            // A concurrent writer at the server keeps the conflict pending;
            // everything else is an ordinary error the next run can retry.
            if (error.problem == WebDavProblem.CONFLICT) {
                conflict(state)
            } else {
                recordedError(state, error.problem, keepConflict = false)
            }
        }
    }

    private suspend fun download(
        local: WebDavBackup,
        state: WebDavSyncState,
        remote: WebDavRead.Found,
        remoteHash: String,
    ): WebDavSyncResult {
        val restoredSettings = remote.backup.settings.normalized()
        val expectedSettingsHash = withContext(defaultDispatcher) { WebDavBackup.settingsHash(local.settings) }
        // Both guards run against the snapshot captured before the GET. A
        // local change in between must not be overwritten by the download.
        val settingsApplied =
            settings.restoreBackupIfUnchanged(
                restoredSettings,
                expectedSettingsHash,
            )
        if (!settingsApplied) return conflict(state)
        val expectedLibraryHash = withContext(defaultDispatcher) { WebDavBackup.libraryHash(local.library) }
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
            return conflict(state)
        }
        runCatchingCancellable { applyRestoredSettings(local.settings, restoredSettings) }
        return succeed(state, remoteHash, remote.etag.orEmpty(), WebDavSyncResult.Downloaded)
    }

    private suspend fun resolveLocked(choice: WebDavConflictChoice): WebDavSyncResult {
        val config = settings.webDavSettings.first()
        if (!config.isConfigured) return WebDavSyncResult.Error(WebDavProblem.INVALID_CONFIG)
        val state = settings.webDavSyncState.first()
        if (!state.conflictPending) return WebDavSyncResult.Unchanged
        val client =
            try {
                clientFor(config)
            } catch (error: WebDavException) {
                return recordedError(state, error.problem, keepConflict = true)
            }

        return when (choice) {
            WebDavConflictChoice.USE_DEVICE -> useDevice(client, state)
            WebDavConflictChoice.USE_CLOUD -> useCloud(client, state)
        }
    }

    private suspend fun useDevice(
        client: WebDavClient,
        state: WebDavSyncState,
    ): WebDavSyncResult {
        val local = captureBackup()
        val localHash = withContext(defaultDispatcher) { local.contentHash() }
        return withRemoteRead(client, state, keepConflict = true) { remote ->
            upload(client, local, localHash, state, remote)
        }
    }

    private suspend fun useCloud(
        client: WebDavClient,
        state: WebDavSyncState,
    ): WebDavSyncResult =
        withRemoteRead(client, state, keepConflict = true) { remote ->
            if (remote !is WebDavRead.Found) return@withRemoteRead conflict(state)
            val previousSettings = settings.backupSnapshot()
            val restoredSettings = remote.backup.settings.normalized()
            settings.restoreBackup(restoredSettings)
            library.restore(remote.backup.library, LibraryRestoreMode.REPLACE)
            runCatchingCancellable { applyRestoredSettings(previousSettings, restoredSettings) }
            val remoteHash = withContext(defaultDispatcher) { remote.backup.contentHash() }
            succeed(state, remoteHash, remote.etag.orEmpty(), WebDavSyncResult.Downloaded)
        }

    private suspend inline fun withRemoteRead(
        client: WebDavClient,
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
                return recordedError(state, error.problem, keepConflict)
            }
        return block(remote)
    }

    private suspend fun clientFor(config: WebDavSettings): WebDavClient {
        val cipher = settings.webDavEncryptedPassword.first()
        val password =
            credentials.decrypt(cipher)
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

    private suspend fun conflict(state: WebDavSyncState): WebDavSyncResult {
        settings.setWebDavSyncState(state.copy(conflictPending = true))
        return WebDavSyncResult.Conflict
    }

    private suspend fun recordedError(
        state: WebDavSyncState,
        problem: WebDavProblem,
        keepConflict: Boolean,
    ): WebDavSyncResult {
        settings.setWebDavSyncState(
            state.copy(
                lastError = problem.name,
                conflictPending = state.conflictPending || keepConflict,
            ),
        )
        return WebDavSyncResult.Error(problem)
    }
}
