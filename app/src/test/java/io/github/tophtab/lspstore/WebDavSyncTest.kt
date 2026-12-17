package io.github.tophtab.lspstore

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
import io.github.tophtab.lspstore.data.webdav.WebDavSyncOutcome
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import kotlin.coroutines.cancellation.CancellationException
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
import java.lang.reflect.Proxy

/**
 * Three-way change detection around [WebDavSyncCoordinator].
 *
 * The fakes are narrow proxies over the real repository interfaces: only the
 * methods the coordinator may call are implemented, and every other call fails
 * loudly, so an accidental new dependency shows up as a test failure.
 */
class WebDavSyncTest {

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    private class FakeCredentials : WebDavCredentialStore {
        var password: String? = "app-password"
        var encrypted = "encrypted"

        override fun encrypt(password: String): String {
            encrypted = "encrypted:$password"
            return encrypted
        }

        override fun decrypt(stored: String): String? = password
    }

    private inner class FakeSettings {
        var config = WebDavSettings(
            serverUrl = "https://dav.example.com/dav/",
            username = "user",
            hasPassword = true,
            autoSync = true,
            intervalHours = 6,
        )
        var settingsBackup = SettingsBackup()
        var state = WebDavSyncState(
            configFingerprint = WebDavEndpoint.fingerprint(config.serverUrl, config.username),
        )
        var cipher = "cipher"
        var restores = 0

        val repository: SettingsRepository = proxy(SettingsRepository::class.java) { name, args ->
            when (name) {
                "getWebDavSettings" -> flowOf(config)
                "getWebDavSyncState" -> flowOf(state)
                "getWebDavEncryptedPassword" -> flowOf(cipher)
                "backupSnapshot" -> settingsBackup
                "restoreBackupIfUnchanged" -> {
                    val backup = args[0] as SettingsBackup
                    val expected = args[1] as String
                    if (WebDavBackup.settingsHash(settingsBackup) != expected) {
                        false
                    } else {
                        settingsBackup = backup
                        restores++
                        true
                    }
                }

                "restoreBackup" -> {
                    settingsBackup = args[0] as SettingsBackup
                    restores++
                    Unit
                }

                "setWebDavSyncState" -> state = args[0] as WebDavSyncState
                "saveWebDavConfig" -> {
                    val serverUrl = args[0] as String
                    val username = args[1] as String
                    val encrypted = args[2] as String?
                    val fingerprint = args[3] as String
                    val localHash = args[4] as String
                    config = config.copy(
                        serverUrl = serverUrl,
                        username = username,
                        hasPassword = encrypted != null || config.hasPassword,
                    )
                    if (encrypted != null) cipher = encrypted
                    if (state.configFingerprint != fingerprint) {
                        state = state.copy(
                            configFingerprint = fingerprint,
                            configLocalHash = localHash,
                            baselineHash = "",
                            lastError = "",
                            lastSuccessAt = 0L,
                            conflictPending = false,
                        )
                    }
                    Unit
                }

                "toString" -> "FakeSettings"
                else -> error("Unexpected settings operation: $name")
            }
        }
    }

    private inner class FakeLibrary {
        var current = LibraryBackup(favourites = listOf("com.example.a"))
        var restores = 0

        val repository: LibraryRepository = proxy(LibraryRepository::class.java) { name, args ->
            when (name) {
                "snapshot" -> current.copy(exportedAt = 1_000L)
                "restoreIfUnchanged" -> {
                    val backup = args[0] as LibraryBackup
                    val expected = args[1] as String
                    if (WebDavBackup.libraryHash(current) != expected) {
                        false
                    } else {
                        current = backup.portable()
                        restores++
                        true
                    }
                }

                "restore" -> {
                    current = (args[0] as LibraryBackup).portable()
                    restores++
                    Unit
                }

                "toString" -> "FakeLibrary"
                else -> error("Unexpected library operation: $name")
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
        var lastUploaded: WebDavBackup? = null

        override suspend fun read(): WebDavRead {
            reads++
            onRead()
            readProblem?.let { throw WebDavException(it) }
            val current = backup ?: return WebDavRead.Missing
            return WebDavRead.Found(current, etag)
        }

        override suspend fun create(body: String) {
            creates++
            writeProblem?.let { throw WebDavException(it) }
            val written = WebDavBackup.decode(body)
            backup = written
            etag = "etag-created-$creates"
            lastUploaded = written
            onWrite()
        }

        override suspend fun replace(body: String, etag: String) {
            replacements++
            if (etag.isBlank()) throw WebDavException(WebDavProblem.SERVER)
            writeProblem?.let { throw WebDavException(it) }
            if (this.etag != null && etag != this.etag) throw WebDavException(WebDavProblem.CONFLICT)
            val written = WebDavBackup.decode(body)
            backup = written
            this.etag = "etag-replaced-$replacements"
            lastUploaded = written
            onWrite()
        }
    }

    private inner class Harness {
        val settings = FakeSettings()
        val library = FakeLibrary()
        val remote = FakeRemote()
        val credentials = FakeCredentials()
        var previousEffects: SettingsBackup? = null
        var effects: SettingsBackup? = null
        var now = 1_000L

        val coordinator = WebDavSyncCoordinator(
            settings = settings.repository,
            library = library.repository,
            credentials = credentials,
            clientFactory = { remote },
            applyRestoredSettings = { previous, restored ->
                previousEffects = previous
                effects = restored
            },
            clock = { now },
        )

        fun localBackup(): WebDavBackup = WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = 0L,
            library = library.current.copy(exportedAt = 0L),
            settings = settings.settingsBackup,
        )

        fun localHash(): String = localBackup().contentHash()

        fun baselineHere() {
            settings.state = settings.state.copy(configLocalHash = localHash())
        }

        fun commonBaseline() {
            settings.state = settings.state.copy(
                configLocalHash = localHash(),
                baselineHash = localHash(),
            )
            remote.backup = localBackup()
        }
    }

    @Test
    fun `first sync creates the remote from the device`() = runBlocking {
        val harness = Harness()
        harness.baselineHere()

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.UPLOADED, result.outcome)
        assertEquals(1, harness.remote.creates)
        assertEquals(harness.localHash(), harness.settings.state.baselineHash)
        assertEquals(1_000L, harness.settings.state.lastSuccessAt)
        assertEquals("", harness.settings.state.lastError)
        assertFalse(harness.settings.state.conflictPending)
    }

    @Test
    fun `an unchanged fresh device downloads the existing remote`() = runBlocking {
        val harness = Harness()
        harness.baselineHere()
        val remoteBackup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
            settings = SettingsBackup(themeMode = ThemeMode.DARK),
        )
        harness.remote.backup = remoteBackup

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.DOWNLOADED, result.outcome)
        assertEquals(listOf("com.example.remote"), harness.library.current.favourites)
        assertEquals(ThemeMode.DARK, harness.settings.settingsBackup.themeMode)
        assertEquals(remoteBackup.contentHash(), harness.settings.state.baselineHash)
        assertEquals(ThemeMode.SYSTEM, harness.previousEffects?.themeMode)
        assertNotNull(harness.effects)
        assertEquals(0, harness.remote.creates)
        assertEquals(0, harness.remote.replacements)
    }

    @Test
    fun `a device changed after configuration and a different remote conflict`() = runBlocking {
        val harness = Harness()
        harness.settings.state = harness.settings.state.copy(configLocalHash = "stale-anchor")
        harness.remote.backup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
        )

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
        assertEquals(0, harness.remote.replacements)
        assertEquals(0, harness.settings.restores)
        assertEquals(listOf("com.example.a"), harness.library.current.favourites)
    }

    @Test
    fun `an unchanged pair needs no transfer`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.UNCHANGED, result.outcome)
        assertEquals(0, harness.remote.creates)
        assertEquals(0, harness.remote.replacements)
        assertEquals(0, harness.settings.restores)
        assertEquals(1_000L, harness.settings.state.lastSuccessAt)
    }

    @Test
    fun `a device-only change uploads the whole snapshot including deletions`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = emptyList())
        val changed = harness.localHash()

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.UPLOADED, result.outcome)
        assertEquals(1, harness.remote.replacements)
        assertEquals(emptyList<String>(), harness.remote.backup!!.library.favourites)
        assertEquals(changed, harness.settings.state.baselineHash)
    }

    @Test
    fun `a remote-only change replaces the local snapshot`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.a", "com.example.b"))
        harness.settings.state = harness.settings.state.copy(baselineHash = harness.localHash())
        harness.remote.backup = harness.localBackup().copy(
            library = LibraryBackup(favourites = emptyList()),
        )

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.DOWNLOADED, result.outcome)
        assertEquals(emptyList<String>(), harness.library.current.favourites)
        assertEquals(harness.remote.backup!!.contentHash(), harness.settings.state.baselineHash)
    }

    @Test
    fun `two differing changes conflict without touching either side`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.device"))
        harness.settings.settingsBackup = SettingsBackup(themeMode = ThemeMode.LIGHT)
        harness.remote.backup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
        )
        val remoteBefore = harness.remote.backup

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
        assertEquals(remoteBefore, harness.remote.backup)
        assertEquals(listOf("com.example.device"), harness.library.current.favourites)
        assertEquals(ThemeMode.LIGHT, harness.settings.settingsBackup.themeMode)
        assertEquals(0, harness.remote.replacements)
        assertEquals(0, harness.settings.restores)
    }

    @Test
    fun `identical changes on both sides just move the baseline`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.a", "com.example.b"))
        harness.remote.backup = harness.localBackup()
        val changed = harness.localHash()
        assertNotEquals(harness.settings.state.baselineHash, changed)

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.UNCHANGED, result.outcome)
        assertEquals(changed, harness.settings.state.baselineHash)
        assertEquals(0, harness.remote.replacements)
    }

    @Test
    fun `a remote that disappeared after a baseline is a conflict`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.remote.backup = null

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
        assertEquals(0, harness.remote.creates)
    }

    @Test
    fun `a 412 while uploading keeps the conflict pending`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.changed"))
        harness.remote.writeProblem = WebDavProblem.CONFLICT

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
    }

    @Test
    fun `an authentication failure is recorded without a conflict`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.remote.readProblem = WebDavProblem.AUTHENTICATION

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.ERROR, result.outcome)
        assertEquals(WebDavProblem.AUTHENTICATION, result.error)
        assertEquals("AUTHENTICATION", harness.settings.state.lastError)
        assertFalse(harness.settings.state.conflictPending)
        assertEquals(0L, harness.settings.state.lastSuccessAt)
    }

    @Test
    fun `a local edit during the guarded download stops with a conflict`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.settings.settingsBackup = SettingsBackup(themeMode = ThemeMode.DARK)
        harness.commonBaseline()
        harness.remote.backup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
            settings = SettingsBackup(themeMode = ThemeMode.LIGHT),
        )
        harness.remote.onRead = {
            harness.library.current = LibraryBackup(favourites = listOf("com.example.local-edit"))
        }

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
        assertEquals(listOf("com.example.local-edit"), harness.library.current.favourites)
        // Remote settings that landed before the library check failed must be rolled back
        // so the device never ends up in a half-cloud, half-local split state.
        assertEquals(ThemeMode.DARK, harness.settings.settingsBackup.themeMode)
        assertNull(harness.effects)
    }

    @Test
    fun `a pending conflict blocks ordinary syncs without a request`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.settings.state = harness.settings.state.copy(conflictPending = true)

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertEquals(0, harness.remote.reads)
    }

    @Test
    fun `edits made during the upload stay pending for the next run`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.first"))
        val uploaded = harness.localHash()
        harness.remote.onWrite = {
            harness.library.current = LibraryBackup(favourites = listOf("com.example.second"))
        }

        val first = harness.coordinator.sync()
        assertEquals(WebDavSyncOutcome.UPLOADED, first.outcome)
        assertEquals(uploaded, harness.settings.state.baselineHash)
        assertNotEquals(harness.localHash(), harness.settings.state.baselineHash)

        harness.remote.onWrite = {}
        val second = harness.coordinator.sync()
        assertEquals(WebDavSyncOutcome.UPLOADED, second.outcome)
        assertEquals(listOf("com.example.second"), harness.remote.backup!!.library.favourites)
    }

    @Test
    fun `use device replaces the remote with the current device`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.settings.state = harness.settings.state.copy(conflictPending = true)
        harness.library.current = LibraryBackup(favourites = listOf("com.example.device"))
        harness.remote.backup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
        )

        val result = harness.coordinator.resolveConflict(WebDavConflictChoice.USE_DEVICE)

        assertEquals(WebDavSyncOutcome.UPLOADED, result.outcome)
        assertEquals(listOf("com.example.device"), harness.remote.backup!!.library.favourites)
        assertEquals(harness.localHash(), harness.settings.state.baselineHash)
        assertFalse(harness.settings.state.conflictPending)
    }

    @Test
    fun `use cloud replaces both local stores`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.settings.state = harness.settings.state.copy(conflictPending = true)
        val remoteBackup = harness.localBackup().copy(
            library = LibraryBackup(favourites = listOf("com.example.remote")),
            settings = SettingsBackup(themeMode = ThemeMode.LIGHT),
        )
        harness.remote.backup = remoteBackup

        val result = harness.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD)

        assertEquals(WebDavSyncOutcome.DOWNLOADED, result.outcome)
        assertEquals(listOf("com.example.remote"), harness.library.current.favourites)
        assertEquals(ThemeMode.LIGHT, harness.settings.settingsBackup.themeMode)
        assertEquals(remoteBackup.contentHash(), harness.settings.state.baselineHash)
        assertFalse(harness.settings.state.conflictPending)
        assertEquals(ThemeMode.SYSTEM, harness.previousEffects?.themeMode)
        assertNotNull(harness.effects)
    }

    @Test
    fun `use cloud cannot win when the remote disappeared`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.settings.state = harness.settings.state.copy(conflictPending = true)
        harness.remote.backup = null

        val result = harness.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD)

        assertEquals(WebDavSyncOutcome.CONFLICT, result.outcome)
        assertTrue(harness.settings.state.conflictPending)
        assertEquals(0, harness.settings.restores)
    }

    @Test
    fun `configuration rejects a non-https url before storing it`() = runBlocking {
        val harness = Harness()
        val problem = harness.coordinator.configure(
            serverUrl = "http://dav.example.com/dav/",
            username = "user",
            password = "app-password",
        )

        assertEquals(WebDavProblem.INVALID_CONFIG, problem)
        assertEquals(
            WebDavEndpoint.fingerprint("https://dav.example.com/dav/", "user"),
            harness.settings.state.configFingerprint,
        )
    }

    @Test
    fun `configuration keeps the anchor for a password-only edit`() = runBlocking {
        val harness = Harness()
        harness.baselineHere()
        harness.library.current = LibraryBackup(favourites = listOf("com.example.changed"))
        val anchor = harness.settings.state.configLocalHash
        val baseline = harness.settings.state.baselineHash

        val problem = harness.coordinator.configure(
            serverUrl = "https://dav.example.com/dav/",
            username = "user",
            password = "new-password",
        )

        assertNull(problem)
        assertEquals(anchor, harness.settings.state.configLocalHash)
        assertEquals(baseline, harness.settings.state.baselineHash)
        assertEquals("new-password", harness.credentials.encrypted.removePrefix("encrypted:"))
    }

    @Test
    fun `configuration resets the anchor when the endpoint changes`() = runBlocking {
        val harness = Harness()
        harness.baselineHere()
        harness.settings.state = harness.settings.state.copy(baselineHash = "old-baseline")
        val currentHash = harness.localHash()

        val problem = harness.coordinator.configure(
            serverUrl = "https://other.example.com/dav/",
            username = "user",
            password = "",
        )

        assertNull(problem)
        assertEquals(currentHash, harness.settings.state.configLocalHash)
        assertEquals("", harness.settings.state.baselineHash)
    }

    @Test
    fun `a decryption failure is terminal and keeps configuration intact`() = runBlocking {
        val harness = Harness()
        harness.commonBaseline()
        harness.credentials.password = null

        val result = harness.coordinator.sync()

        assertEquals(WebDavSyncOutcome.ERROR, result.outcome)
        assertEquals(WebDavProblem.CREDENTIALS, result.error)
        assertEquals(0, harness.remote.reads)
        assertEquals("CREDENTIALS", harness.settings.state.lastError)
    }

    @Test
    fun `use cloud normalizes remote settings and propagates cancellation`() = runBlocking {
        val harness = Harness()
        val rawSettings = SettingsBackup(
            rootInstall = false,
            backgroundCheck = true,
            autoUpdateRoot = true,
            maxConcurrentDownloads = 99,
            downloadRetentionWeeks = 999,
            checkIntervalHours = 0,
            exploreCooldownDays = -5,
            translation = TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "  https://libre.example/  ",
                libreKey = "  secret  ",
            ),
        )
        harness.remote.backup = WebDavBackup(library = LibraryBackup(), settings = rawSettings)
        harness.settings.state = harness.settings.state.copy(conflictPending = true)

        val result = harness.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD)
        val expected = rawSettings.normalized()
        assertEquals(WebDavSyncOutcome.DOWNLOADED, result.outcome)
        assertEquals(expected, harness.settings.settingsBackup)
        assertEquals(expected, harness.effects)
        assertEquals(UpdateMode.NOTIFY, harness.settings.settingsBackup.updateMode)

        harness.settings.state = harness.settings.state.copy(conflictPending = true)
        val cancelling = WebDavSyncCoordinator(
            settings = harness.settings.repository,
            library = harness.library.repository,
            credentials = harness.credentials,
            clientFactory = { harness.remote },
            applyRestoredSettings = { _, _ -> throw CancellationException("cancelled") },
        )
        assertThrows(CancellationException::class.java) {
            runBlocking { cancelling.resolveConflict(WebDavConflictChoice.USE_CLOUD) }
        }
        Unit
    }
}
