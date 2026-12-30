package io.github.tophtab.lspstore

import androidx.work.NetworkType
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.webdav.WebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavConflictChoice
import io.github.tophtab.lspstore.data.webdav.WebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.WebDavEndpoint
import io.github.tophtab.lspstore.data.webdav.WebDavException
import io.github.tophtab.lspstore.data.webdav.WebDavProblem
import io.github.tophtab.lspstore.data.webdav.WebDavRead
import io.github.tophtab.lspstore.data.webdav.WebDavSyncCoordinator
import io.github.tophtab.lspstore.data.webdav.WebDavSyncResult
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

class WebDavSyncTest {
    private class FakeCredentials : WebDavCredentialStore {
        var password: String? = "app-password"
        var encrypted = "encrypted"

        override fun encrypt(plaintext: String): String = "encrypted:$plaintext".also { encrypted = it }

        override fun decrypt(stored: String): String? = password
    }

    private class FakeSettings {
        var config = WebDavSettings("https://dav.example.com/dav/", "user", hasPassword = true, autoSync = true, intervalHours = 6)
        var settingsBackup = SettingsBackup()
        var state = WebDavSyncState(configFingerprint = WebDavEndpoint.fingerprint(config.serverUrl, config.username))
        var cipher = "cipher"
        var restores = 0
        var lastSavedConfig: List<Any?>? = null

        val repository: SettingsRepository =
            strictProxy(SettingsRepository::class.java) { name, args ->
                when (name) {
                    "getWebDavSettings" -> {
                        flowOf(config)
                    }

                    "getWebDavSyncState" -> {
                        flowOf(state)
                    }

                    "getWebDavEncryptedPassword" -> {
                        flowOf(cipher)
                    }

                    "backupSnapshot" -> {
                        settingsBackup
                    }

                    "restoreBackupIfUnchanged" -> {
                        if (WebDavBackup.settingsHash(settingsBackup) != args[1] as String) {
                            false
                        } else {
                            settingsBackup = args[0] as SettingsBackup
                            restores++
                            true
                        }
                    }

                    "restoreBackup" -> {
                        settingsBackup = args[0] as SettingsBackup
                        restores++
                        Unit
                    }

                    "setWebDavSyncState" -> {
                        state = args[0] as WebDavSyncState
                        Unit
                    }

                    "saveWebDavConfig" -> {
                        lastSavedConfig = args.toList()
                        val fingerprint = args[3] as String
                        if (state.configFingerprint != fingerprint) {
                            state = WebDavSyncState(configFingerprint = fingerprint, configLocalHash = args[4] as String)
                        }
                        Unit
                    }

                    else -> {
                        error("Unexpected settings operation: $name")
                    }
                }
            }
    }

    private class FakeLibrary {
        var current = LibraryBackup(favourites = listOf("com.example.a"))
        var restores = 0

        val repository: LibraryRepository =
            strictProxy(LibraryRepository::class.java) { name, args ->
                when (name) {
                    "snapshot" -> {
                        current.copy(exportedAt = 1_000L)
                    }

                    "restoreIfUnchanged" -> {
                        if (WebDavBackup.libraryHash(current) != args[1] as String) {
                            false
                        } else {
                            current = (args[0] as LibraryBackup).portable()
                            restores++
                            true
                        }
                    }

                    "restore" -> {
                        current = (args[0] as LibraryBackup).portable()
                        restores++
                        Unit
                    }

                    else -> {
                        error("Unexpected library operation: $name")
                    }
                }
            }
    }

    private class FakeRemote : WebDavClient {
        var backup: WebDavBackup? = null
        var etag: String? = "etag-1"
        var readProblem: WebDavProblem? = null
        var writeProblem: WebDavProblem? = null
        var onRead: () -> Unit = {}
        var onWrite: () -> Unit = {}
        var reads = 0
        var creates = 0
        var replacements = 0

        override suspend fun read(): WebDavRead {
            reads++
            onRead()
            readProblem?.let { throw WebDavException(it) }
            return backup?.let { WebDavRead.Found(it, etag) } ?: WebDavRead.Missing
        }

        override suspend fun create(body: String) {
            creates++
            writeProblem?.let { throw WebDavException(it) }
            backup = WebDavBackup.decode(body)
            etag = "etag-created-$creates"
            onWrite()
        }

        override suspend fun replace(
            body: String,
            etag: String,
        ) {
            replacements++
            if (etag.isBlank()) throw WebDavException(WebDavProblem.SERVER)
            writeProblem?.let { throw WebDavException(it) }
            if (this.etag != null && etag != this.etag) throw WebDavException(WebDavProblem.CONFLICT)
            backup = WebDavBackup.decode(body)
            this.etag = "etag-replaced-$replacements"
            onWrite()
        }
    }

    private class Harness {
        val settings = FakeSettings()
        val library = FakeLibrary()
        val remote = FakeRemote()
        val credentials = FakeCredentials()
        var previousEffects: SettingsBackup? = null
        var effects: SettingsBackup? = null

        val coordinator =
            WebDavSyncCoordinator(
                settings = settings.repository,
                library = library.repository,
                credentials = credentials,
                clientFactory = { remote },
                applyRestoredSettings = { prev, restored ->
                    previousEffects = prev
                    effects = restored
                },
                clock = { 1_000L },
            )

        fun localBackup() = WebDavBackup(WebDavBackup.SCHEMA_VERSION, 0L, library.current.copy(exportedAt = 0L), settings.settingsBackup)

        fun localHash() = localBackup().contentHash()

        fun baselineHere() {
            settings.state = settings.state.copy(configLocalHash = localHash())
        }

        fun commonBaseline() {
            settings.state = settings.state.copy(configLocalHash = localHash(), baselineHash = localHash())
            remote.backup = localBackup()
        }
    }

    @Test
    fun `first sync creates remote or downloads into unchanged fresh device`() =
        runBlocking {
            val h1 = Harness().apply { baselineHere() }
            assertEquals(WebDavSyncResult.Uploaded, h1.coordinator.sync())
            assertEquals(1, h1.remote.creates)
            assertEquals(h1.localHash(), h1.settings.state.baselineHash)
            assertEquals(1_000L, h1.settings.state.lastSuccessAt)
            assertFalse(h1.settings.state.conflictPending)

            val h2 = Harness().apply { baselineHere() }
            val remoteBackup =
                h2.localBackup().copy(
                    library = LibraryBackup(favourites = listOf("com.example.remote")),
                    settings = SettingsBackup(themeMode = ThemeMode.DARK),
                )
            h2.remote.backup = remoteBackup
            assertEquals(WebDavSyncResult.Downloaded, h2.coordinator.sync())
            assertEquals(listOf("com.example.remote"), h2.library.current.favourites)
            assertEquals(ThemeMode.DARK, h2.settings.settingsBackup.themeMode)
            assertEquals(remoteBackup.contentHash(), h2.settings.state.baselineHash)
            assertEquals(ThemeMode.SYSTEM, h2.previousEffects?.themeMode)
            assertNotNull(h2.effects)
        }

    @Test
    fun `three-way sync handles unchanged upload download and identical edits`() =
        runBlocking {
            // Unchanged
            val h1 = Harness().apply { commonBaseline() }
            assertEquals(WebDavSyncResult.Unchanged, h1.coordinator.sync())
            assertEquals(0, h1.remote.creates + h1.remote.replacements + h1.settings.restores)

            // Device-only deletion uploads whole snapshot
            val h2 =
                Harness().apply {
                    commonBaseline()
                    library.current = LibraryBackup(favourites = emptyList())
                }
            val changed = h2.localHash()
            assertEquals(WebDavSyncResult.Uploaded, h2.coordinator.sync())
            assertEquals(1, h2.remote.replacements)
            assertEquals(
                emptyList<String>(),
                h2.remote.backup!!
                    .library.favourites,
            )
            assertEquals(changed, h2.settings.state.baselineHash)

            // Remote-only change replaces local
            val h3 = Harness().apply { commonBaseline() }
            h3.remote.backup = h3.localBackup().copy(library = LibraryBackup(favourites = emptyList()))
            assertEquals(WebDavSyncResult.Downloaded, h3.coordinator.sync())
            assertEquals(emptyList<String>(), h3.library.current.favourites)

            // Identical changes on both sides advance baseline without transfer
            val h4 = Harness().apply { commonBaseline() }
            h4.library.current = LibraryBackup(favourites = listOf("com.example.a", "com.example.b"))
            h4.remote.backup = h4.localBackup()
            assertEquals(WebDavSyncResult.Unchanged, h4.coordinator.sync())
            assertEquals(h4.localHash(), h4.settings.state.baselineHash)
            assertEquals(0, h4.remote.replacements)
        }

    @Test
    fun `conflict triggers leave both sides intact and pending conflicts block sync`() =
        runBlocking {
            val scenarios =
                listOf<Harness.() -> Unit>(
                    // Changed after config + different remote
                    {
                        settings.state = settings.state.copy(configLocalHash = "stale-anchor")
                        remote.backup = localBackup().copy(library = LibraryBackup(favourites = listOf("com.example.remote")))
                    },
                    // Diverging local + remote edits
                    {
                        commonBaseline()
                        library.current = LibraryBackup(favourites = listOf("com.example.device"))
                        remote.backup = localBackup().copy(library = LibraryBackup(favourites = listOf("com.example.remote")))
                    },
                    // Remote disappeared after baseline
                    {
                        commonBaseline()
                        remote.backup = null
                    },
                    // 412 precondition failed during upload
                    {
                        commonBaseline()
                        library.current = LibraryBackup(favourites = listOf("com.example.changed"))
                        remote.writeProblem = WebDavProblem.CONFLICT
                    },
                    // Pending conflict already set
                    {
                        commonBaseline()
                        settings.state = settings.state.copy(conflictPending = true)
                    },
                )
            for (setup in scenarios) {
                val h = Harness().apply(setup)
                assertEquals(WebDavSyncResult.Conflict, h.coordinator.sync())
                assertTrue(h.settings.state.conflictPending)
                assertEquals(0, h.settings.restores)
            }
        }

    @Test
    fun `guarded download rolls back settings on concurrent library edit and upload keeps post-snapshot edits`() =
        runBlocking {
            val h1 =
                Harness().apply {
                    settings.settingsBackup = SettingsBackup(themeMode = ThemeMode.DARK)
                    commonBaseline()
                    remote.backup =
                        localBackup().copy(
                            library = LibraryBackup(favourites = listOf("com.example.remote")),
                            settings = SettingsBackup(themeMode = ThemeMode.LIGHT),
                        )
                    remote.onRead = { library.current = LibraryBackup(favourites = listOf("com.example.local-edit")) }
                }
            assertEquals(WebDavSyncResult.Conflict, h1.coordinator.sync())
            assertEquals(ThemeMode.DARK, h1.settings.settingsBackup.themeMode)
            assertEquals(listOf("com.example.local-edit"), h1.library.current.favourites)
            assertNull(h1.effects)

            val h2 =
                Harness().apply {
                    commonBaseline()
                    library.current = LibraryBackup(favourites = listOf("com.example.first"))
                }
            val uploadedHash = h2.localHash()
            h2.remote.onWrite = { h2.library.current = LibraryBackup(favourites = listOf("com.example.second")) }
            assertEquals(WebDavSyncResult.Uploaded, h2.coordinator.sync())
            assertEquals(uploadedHash, h2.settings.state.baselineHash)
            assertNotEquals(h2.localHash(), h2.settings.state.baselineHash)
            h2.remote.onWrite = {}
            assertEquals(WebDavSyncResult.Uploaded, h2.coordinator.sync())
            assertEquals(
                listOf("com.example.second"),
                h2.remote.backup!!
                    .library.favourites,
            )
        }

    @Test
    fun `conflict resolution supports use device use cloud normalization and missing remote`() =
        runBlocking {
            // Use device
            val h1 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(conflictPending = true)
                    library.current = LibraryBackup(favourites = listOf("com.example.device"))
                    remote.backup = localBackup().copy(library = LibraryBackup(favourites = listOf("com.example.remote")))
                }
            assertEquals(WebDavSyncResult.Uploaded, h1.coordinator.resolveConflict(WebDavConflictChoice.USE_DEVICE))
            assertEquals(
                listOf("com.example.device"),
                h1.remote.backup!!
                    .library.favourites,
            )
            assertFalse(h1.settings.state.conflictPending)

            // Use cloud normalizes settings and propagates cancellation
            val h2 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(conflictPending = true)
                    val raw = SettingsBackup(rootInstall = false, backgroundCheck = true, autoUpdateRoot = true, maxConcurrentDownloads = 99)
                    remote.backup = WebDavBackup(library = LibraryBackup(favourites = listOf("com.example.remote")), settings = raw)
                }
            assertEquals(WebDavSyncResult.Downloaded, h2.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD))
            assertEquals(listOf("com.example.remote"), h2.library.current.favourites)
            assertEquals(UpdateMode.NOTIFY, h2.settings.settingsBackup.updateMode)
            assertEquals(h2.settings.settingsBackup, h2.effects)
            assertFalse(h2.settings.state.conflictPending)

            // Cancellation propagates from applyRestoredSettings
            h2.settings.state = h2.settings.state.copy(conflictPending = true)
            val cancelling = WebDavSyncCoordinator(h2.settings.repository, h2.library.repository, h2.credentials, { h2.remote }, { _, _ -> throw CancellationException("cancelled") })
            assertThrows(CancellationException::class.java) { runBlocking { cancelling.resolveConflict(WebDavConflictChoice.USE_CLOUD) } }

            // Vanished remote cannot win Use cloud
            val h3 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(conflictPending = true)
                    remote.backup = null
                }
            assertEquals(WebDavSyncResult.Conflict, h3.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD))
            assertTrue(h3.settings.state.conflictPending)
        }

    @Test
    fun `configuration validation anchor preservation and error recording`() =
        runBlocking {
            val h = Harness().apply { baselineHere() }
            assertEquals(WebDavProblem.INVALID_CONFIG, h.coordinator.configure("http://dav.example.com/dav/", "user", "app-password"))
            assertNull(h.settings.lastSavedConfig)

            // Password-only edit keeps fingerprint & anchor
            val anchor = h.settings.state.configLocalHash
            assertNull(h.coordinator.configure("https://dav.example.com/dav/", "user", "new-password"))
            assertEquals(anchor, h.settings.state.configLocalHash)
            assertEquals("new-password", h.credentials.encrypted.removePrefix("encrypted:"))

            // Endpoint change resets baseline & records new anchor
            h.settings.state = h.settings.state.copy(baselineHash = "old")
            assertNull(h.coordinator.configure("https://other.example.com/dav/", "user", ""))
            assertEquals(h.localHash(), h.settings.state.configLocalHash)
            assertEquals("", h.settings.state.baselineHash)

            // Auth and credential errors record lastError without conflict
            val hAuth =
                Harness().apply {
                    commonBaseline()
                    remote.readProblem = WebDavProblem.AUTHENTICATION
                }
            assertEquals(WebDavSyncResult.Error(WebDavProblem.AUTHENTICATION), hAuth.coordinator.sync())
            assertEquals("AUTHENTICATION", hAuth.settings.state.lastError)
            assertFalse(hAuth.settings.state.conflictPending)

            val hCred =
                Harness().apply {
                    commonBaseline()
                    credentials.password = null
                }
            assertEquals(WebDavSyncResult.Error(WebDavProblem.CREDENTIALS), hCred.coordinator.sync())
            assertEquals(0, hCred.remote.reads)
            assertEquals("CREDENTIALS", hCred.settings.state.lastError)
        }

    @Test
    fun `webdav scheduler parses bounds and delays first run by interval`() {
        listOf("1" to 1, "6" to 6, "168" to 168, "720" to 720, "007" to 7, " 12 " to 12).forEach { (raw, exp) ->
            assertEquals(exp, WebDavSyncScheduler.parseIntervalHours(raw))
        }
        listOf("", "   ", "0", "-5", "1.5", "12h").forEach {
            assertNull(it, WebDavSyncScheduler.parseIntervalHours(it))
        }
        val req = WebDavSyncScheduler.buildWorkRequest(6)
        assertEquals(TimeUnit.HOURS.toMillis(6), req.workSpec.intervalDuration)
        assertEquals(TimeUnit.HOURS.toMillis(6), req.workSpec.initialDelay)
        assertEquals(NetworkType.CONNECTED, req.workSpec.constraints.requiredNetworkType)
        val large = WebDavSyncScheduler.buildWorkRequest(999)
        assertEquals(TimeUnit.HOURS.toMillis(999), large.workSpec.intervalDuration)
        val clampedLow = WebDavSyncScheduler.buildWorkRequest(0)
        assertEquals(TimeUnit.HOURS.toMillis(WebDavSettings.MIN_INTERVAL_HOURS.toLong()), clampedLow.workSpec.intervalDuration)
    }
}
