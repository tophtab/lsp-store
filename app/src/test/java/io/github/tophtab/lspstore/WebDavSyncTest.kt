package io.github.tophtab.lspstore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.work.NetworkType
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.webdav.AndroidWebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.OkHttpWebDavClient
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
import io.github.tophtab.lspstore.di.applyRestoredSettingsEffects
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

class WebDavSyncTest {
    private class FakeCredentials : WebDavCredentialStore {
        var password: String? = "app-password"
        var encrypted = "encrypted"
        var encryptError: Exception? = null
        val encryptThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val decryptThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun encrypt(plaintext: String): String {
            encryptThreads += Thread.currentThread().name
            encryptError?.let { throw it }
            return "encrypted:$plaintext".also { encrypted = it }
        }

        override fun decrypt(stored: String): String? {
            decryptThreads += Thread.currentThread().name
            return password
        }
    }

    private class FakeSettings {
        var config = WebDavSettings("https://dav.example.com/dav/", "user", hasPassword = true, autoSync = true, intervalHours = 6)
        var settingsBackup = SettingsBackup()
        var state = WebDavSyncState(configFingerprint = WebDavEndpoint.fingerprint(config.serverUrl, config.username))
        var cipher = "cipher"
        var restores = 0
        var syncStateWrites = 0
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
                        syncStateWrites++
                        Unit
                    }

                    "saveWebDavConfig" -> {
                        lastSavedConfig = args.toList()
                        val serverUrl = args[0] as String
                        val username = args[1] as String
                        val encryptedPassword = args[2] as String?
                        val fingerprint = args[3] as String
                        val previousFingerprint = state.configFingerprint
                        if (encryptedPassword != null) {
                            cipher = encryptedPassword
                        } else if (previousFingerprint != fingerprint || serverUrl.isBlank()) {
                            cipher = ""
                        }
                        config =
                            config.copy(
                                serverUrl = serverUrl,
                                username = username,
                                hasPassword = cipher.isNotBlank(),
                            )
                        if (previousFingerprint != fingerprint) {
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
        var honorIfNoneMatch = true
        var notModifiedEtag: String? = null
        var returnEtagOnWrite = true
        var onRead: () -> Unit = {}
        var onReadSuspend: (suspend () -> Unit)? = null
        var onWrite: () -> Unit = {}
        var reads = 0
        var creates = 0
        var replacements = 0
        var lastIfNoneMatch: String? = null
        var lastIfMatch: String? = null

        override suspend fun read(ifNoneMatch: String?): WebDavRead {
            reads++
            lastIfNoneMatch = ifNoneMatch
            onRead()
            onReadSuspend?.invoke()
            readProblem?.let { throw WebDavException(it) }
            val current = backup ?: return WebDavRead.Missing
            if (honorIfNoneMatch && !ifNoneMatch.isNullOrBlank() && ifNoneMatch == etag) {
                return WebDavRead.NotModified(notModifiedEtag)
            }
            return WebDavRead.Found(current, etag)
        }

        override suspend fun create(body: String): String? {
            creates++
            writeProblem?.let { throw WebDavException(it) }
            backup = WebDavBackup.decode(body)
            etag = if (returnEtagOnWrite) "etag-created-$creates" else null
            onWrite()
            return etag
        }

        override suspend fun replace(
            body: String,
            etag: String,
        ): String? {
            replacements++
            lastIfMatch = etag
            if (etag.isBlank()) throw WebDavException(WebDavProblem.SERVER)
            writeProblem?.let { throw WebDavException(it) }
            if (this.etag != null && etag != this.etag) throw WebDavException(WebDavProblem.CONFLICT)
            backup = WebDavBackup.decode(body)
            this.etag = if (returnEtagOnWrite) "etag-replaced-$replacements" else null
            onWrite()
            return this.etag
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
    fun `conditional get handles 304 unchanged, local upload, missing put etag, and 200 fallback`() =
        runBlocking {
            // 304 unchanged sync preserves or refreshes baselineEtag without writes or restores
            val h1 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-1")
                    remote.notModifiedEtag = "etag-1-refreshed"
                }
            assertEquals(WebDavSyncResult.Unchanged, h1.coordinator.sync())
            assertEquals("etag-1", h1.remote.lastIfNoneMatch)
            assertEquals("etag-1-refreshed", h1.settings.state.baselineEtag)
            assertEquals(0, h1.remote.creates + h1.remote.replacements + h1.settings.restores)

            // 304 with local-only edit uploads using effective ETag and stores new PUT ETag
            val h2 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-1")
                    library.current = LibraryBackup(favourites = listOf("com.example.local"))
                }
            assertEquals(WebDavSyncResult.Uploaded, h2.coordinator.sync())
            assertEquals("etag-1", h2.remote.lastIfNoneMatch)
            assertEquals("etag-1", h2.remote.lastIfMatch)
            assertEquals("etag-replaced-1", h2.settings.state.baselineEtag)

            // PUT without ETag clears baselineEtag so next sync runs unconditional GET to refresh it
            val h3 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-1")
                    remote.returnEtagOnWrite = false
                    library.current = LibraryBackup(favourites = listOf("com.example.no-etag"))
                }
            assertEquals(WebDavSyncResult.Uploaded, h3.coordinator.sync())
            assertEquals("", h3.settings.state.baselineEtag)
            h3.remote.etag = "etag-after-refresh"
            assertEquals(WebDavSyncResult.Unchanged, h3.coordinator.sync())
            assertNull(h3.remote.lastIfNoneMatch)
            assertEquals("etag-after-refresh", h3.settings.state.baselineEtag)

            // Server ignoring If-None-Match and returning 200 falls back to Found
            val h4 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-1")
                    remote.honorIfNoneMatch = false
                }
            assertEquals(WebDavSyncResult.Unchanged, h4.coordinator.sync())
            assertEquals("etag-1", h4.remote.lastIfNoneMatch)
            assertEquals("etag-1", h4.settings.state.baselineEtag)

            // Found(etag = null) still refuses upload with SERVER instead of calling create()
            val h5 =
                Harness().apply {
                    commonBaseline()
                    remote.etag = null
                    library.current = LibraryBackup(favourites = listOf("com.example.edited"))
                }
            assertEquals(WebDavSyncResult.Error(WebDavProblem.SERVER), h5.coordinator.sync())
            assertEquals(0, h5.remote.creates)

            // Password-only edit keeps baselineEtag; endpoint change clears it
            val h6 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-keep")
                }
            assertNull(h6.coordinator.configure("https://dav.example.com/dav/", "user", "new-pass"))
            assertEquals("etag-keep", h6.settings.state.baselineEtag)
            assertNull(h6.coordinator.configure("https://other.example.com/dav/", "user", "new-pass"))
            assertEquals("", h6.settings.state.baselineEtag)

            // Conflict resolution always performs unconditional GET
            val h7 =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(baselineEtag = "etag-1", conflictPending = true)
                    remote.etag = "etag-1"
                }
            assertEquals(WebDavSyncResult.Downloaded, h7.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD))
            assertNull(h7.remote.lastIfNoneMatch)
            assertEquals("etag-1", h7.settings.state.baselineEtag)
        }

    @Test
    fun `conditional sync transfers zero response body bytes on unchanged multi-megabyte backup`() =
        runBlocking {
            val largeLibrary =
                LibraryBackup(
                    favourites = List(40_000) { index -> "io.github.example.module.package.entry.$index" },
                )
            val bodyBytesSent = AtomicLong(0L)
            var storedBody: ByteArray? = null
            var storedEtag: String? = null

            LoopbackHttpServer { exchange ->
                when (exchange.requestMethod) {
                    "MKCOL" -> {
                        exchange.respond(201)
                    }

                    "PUT" -> {
                        storedBody = exchange.requestBody.use { it.readBytes() }
                        val etag = "\"v1\""
                        storedEtag = etag
                        exchange.respond(201, headers = mapOf("ETag" to etag))
                    }

                    "GET" -> {
                        val payload = storedBody
                        val etag = storedEtag
                        if (payload == null) {
                            exchange.respond(404)
                        } else if (etag != null && exchange.requestHeaders.getFirst("If-None-Match") == etag) {
                            exchange.respond(304, headers = mapOf("ETag" to etag))
                        } else {
                            bodyBytesSent.addAndGet(payload.size.toLong())
                            exchange.respond(
                                status = 200,
                                body = payload,
                                contentType = "application/json",
                                headers = if (etag != null) mapOf("ETag" to etag) else emptyMap(),
                            )
                        }
                    }

                    else -> {
                        exchange.respond(405)
                    }
                }
            }.use { server ->
                val http = createWebDavHttpClient()
                try {
                    val settings = FakeSettings()
                    settings.config = settings.config.copy(serverUrl = server.url("/dav/"))
                    val library = FakeLibrary().apply { current = largeLibrary }
                    val coordinator =
                        WebDavSyncCoordinator(
                            settings = settings.repository,
                            library = library.repository,
                            credentials = FakeCredentials(),
                            clientFactory = { endpoint -> OkHttpWebDavClient(endpoint, http, allowHttp = true) },
                            clock = { 1_000L },
                        )

                    // Initial sync uploads the multi-megabyte backup and persists the ETag.
                    assertEquals(WebDavSyncResult.Uploaded, coordinator.sync())
                    val payloadSize = storedBody!!.size
                    assertTrue("Expected multi-megabyte payload, got $payloadSize", payloadSize > 1_500_000)
                    assertEquals("\"v1\"", settings.state.baselineEtag)
                    assertEquals(0L, bodyBytesSent.get())

                    // Unchanged conditional sync gets 304 and transfers zero response body bytes.
                    assertEquals(WebDavSyncResult.Unchanged, coordinator.sync())
                    assertEquals(0L, bodyBytesSent.get())

                    // Without baselineEtag, an unconditional sync downloads the full multi-megabyte body.
                    settings.state = settings.state.copy(baselineEtag = "")
                    assertEquals(WebDavSyncResult.Unchanged, coordinator.sync())
                    assertEquals(payloadSize.toLong(), bodyBytesSent.get())
                    assertEquals("\"v1\"", settings.state.baselineEtag)

                    // Subsequent conditional sync is back to zero response body bytes.
                    bodyBytesSent.set(0L)
                    assertEquals(WebDavSyncResult.Unchanged, coordinator.sync())
                    assertEquals(0L, bodyBytesSent.get())
                } finally {
                    http.dispatcher.executorService.shutdown()
                    http.connectionPool.evictAll()
                }
            }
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

    private fun newNamedDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatches = AtomicInteger(0)
        val executionThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatches.incrementAndGet()
            delegate.dispatch(context) {
                executionThreads += Thread.currentThread().name
                block.run()
            }
        }
    }

    @Test
    fun `coordinator configure sync and resolveConflict offload crypto hashing and side effects off main thread`() =
        runBlocking {
            val mainDispatcher = newNamedDispatcher("webdav-main")
            val ioDispatcher = newNamedDispatcher("webdav-io")
            val rawDefaultDispatcher = newNamedDispatcher("webdav-default")
            val defaultDispatcher = CountingDispatcher(rawDefaultDispatcher)
            try {
                val settings = FakeSettings()
                val library = FakeLibrary()
                val remote = FakeRemote()
                val credentials = FakeCredentials()
                val effectThreads = Collections.synchronizedList(mutableListOf<String>())
                val coordinator =
                    WebDavSyncCoordinator(
                        settings = settings.repository,
                        library = library.repository,
                        credentials = credentials,
                        clientFactory = { remote },
                        applyRestoredSettings = { _, _ ->
                            effectThreads += Thread.currentThread().name
                        },
                        clock = { 1_000L },
                        ioDispatcher = ioDispatcher,
                        defaultDispatcher = defaultDispatcher,
                    )

                withContext(mainDispatcher) {
                    // 1. configure(): encrypt on ioDispatcher, contentHash on defaultDispatcher
                    assertNull(coordinator.configure("https://dav.example.com/dav/", "user", "secret-pass"))
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    assertEquals(1, credentials.encryptThreads.size)
                    assertTrue(credentials.encryptThreads.all { it.startsWith("webdav-io") })
                    val dispatchesAfterConfigure = defaultDispatcher.dispatches.get()
                    assertTrue(dispatchesAfterConfigure > 0)

                    // 2. sync() upload: decrypt on ioDispatcher, contentHash + encode on defaultDispatcher
                    assertEquals(WebDavSyncResult.Uploaded, coordinator.sync())
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    assertEquals(1, credentials.decryptThreads.size)
                    assertTrue(credentials.decryptThreads.all { it.startsWith("webdav-io") })
                    val dispatchesAfterUpload = defaultDispatcher.dispatches.get()
                    assertTrue(dispatchesAfterUpload > dispatchesAfterConfigure)

                    // 3. sync() download: decrypt + applyRestoredSettings on ioDispatcher, hashes on defaultDispatcher
                    remote.backup =
                        remote.backup!!.copy(
                            library = LibraryBackup(favourites = listOf("com.example.cloud")),
                            settings = SettingsBackup(themeMode = ThemeMode.DARK),
                        )
                    remote.etag = "etag-remote-2"
                    assertEquals(WebDavSyncResult.Downloaded, coordinator.sync())
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    assertEquals(1, effectThreads.size)
                    assertTrue(effectThreads.all { it.startsWith("webdav-io") })
                    val dispatchesAfterDownload = defaultDispatcher.dispatches.get()
                    assertTrue(dispatchesAfterDownload > dispatchesAfterUpload)

                    // 4. resolveConflict(USE_DEVICE): decrypt on ioDispatcher, hash + encode on defaultDispatcher
                    settings.state = settings.state.copy(conflictPending = true)
                    assertEquals(WebDavSyncResult.Uploaded, coordinator.resolveConflict(WebDavConflictChoice.USE_DEVICE))
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    val dispatchesAfterUseDevice = defaultDispatcher.dispatches.get()
                    assertTrue(dispatchesAfterUseDevice > dispatchesAfterDownload)

                    // 5. resolveConflict(USE_CLOUD): decrypt + applyRestoredSettings on ioDispatcher, hash on defaultDispatcher
                    settings.state = settings.state.copy(conflictPending = true)
                    assertEquals(WebDavSyncResult.Downloaded, coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD))
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    assertTrue(defaultDispatcher.dispatches.get() > dispatchesAfterUseDevice)
                }

                assertTrue(credentials.encryptThreads.all { it.startsWith("webdav-io") })
                assertTrue(credentials.decryptThreads.all { it.startsWith("webdav-io") })
                assertEquals(2, effectThreads.size)
                assertTrue(effectThreads.all { it.startsWith("webdav-io") })
                assertTrue(defaultDispatcher.executionThreads.isNotEmpty())
                assertTrue(defaultDispatcher.executionThreads.all { it.startsWith("webdav-default") })
            } finally {
                mainDispatcher.close()
                ioDispatcher.close()
                rawDefaultDispatcher.close()
            }
        }

    @Test
    fun `credential store scheduler and restored settings effects run off main thread`() =
        runBlocking {
            val mainDispatcher = newNamedDispatcher("webdav-main")
            val ioDispatcher = newNamedDispatcher("webdav-io")
            try {
                // AndroidWebDavCredentialStore suspend wrappers run key load & cipher on ioDispatcher.
                val keyLoadThreads = Collections.synchronizedList(mutableListOf<String>())
                val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store =
                    AndroidWebDavCredentialStore(
                        loadSecretKey = {
                            keyLoadThreads += Thread.currentThread().name
                            aesKey
                        },
                        ioDispatcher = ioDispatcher,
                    )
                withContext(mainDispatcher) {
                    val encrypted = store.encryptAsync("top-secret")
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                    assertEquals("top-secret", store.decryptAsync(encrypted))
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                }
                assertEquals(1, keyLoadThreads.size)
                assertTrue(keyLoadThreads.all { it.startsWith("webdav-io") })

                // WebDavSyncScheduler.sync runs WorkManager enqueue/cancel on ioDispatcher.
                val scheduleThreads = Collections.synchronizedList(mutableListOf<String>())
                var scheduledWorkName: String? = null
                withContext(mainDispatcher) {
                    WebDavSyncScheduler.sync(
                        context = allocateRecordingContext(),
                        enabled = true,
                        intervalHours = 6,
                        reset = true,
                        ioDispatcher = ioDispatcher,
                    ) { _, workName, enabled, reset, buildRequest ->
                        scheduleThreads += Thread.currentThread().name
                        scheduledWorkName = workName
                        assertTrue(enabled)
                        assertTrue(reset)
                        assertEquals(TimeUnit.HOURS.toMillis(6), buildRequest().workSpec.intervalDuration)
                    }
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                }
                assertEquals(1, scheduleThreads.size)
                assertTrue(scheduleThreads.all { it.startsWith("webdav-io") })
                assertEquals(WebDavSyncScheduler.WORK_NAME, scheduledWorkName)

                // applyRestoredSettingsEffects runs PackageManager, WorkManager and cleanup on ioDispatcher.
                val restoredThreads = Collections.synchronizedList(mutableListOf<String>())
                var observedReset = false
                withContext(mainDispatcher) {
                    applyRestoredSettingsEffects(
                        previous = SettingsBackup(backgroundCheck = false, checkIntervalHours = 24),
                        backup = SettingsBackup(hideLauncherIcon = true, backgroundCheck = true, checkIntervalHours = 12, downloadRetentionWeeks = 2),
                        readUpdateMode = { UpdateMode.NOTIFY },
                        setLauncherHidden = { hidden ->
                            restoredThreads += Thread.currentThread().name
                            assertTrue(hidden)
                        },
                        syncUpdateSchedule = { _, intervalHours, _, reset ->
                            restoredThreads += Thread.currentThread().name
                            assertEquals(12, intervalHours)
                            observedReset = reset
                        },
                        syncDownloadCleanup = { weeks ->
                            restoredThreads += Thread.currentThread().name
                            assertEquals(2, weeks)
                        },
                        cleanupExpiredDownloads = {
                            restoredThreads += Thread.currentThread().name
                        },
                        ioDispatcher = ioDispatcher,
                    )
                    assertTrue(Thread.currentThread().name.startsWith("webdav-main"))
                }
                assertTrue(observedReset)
                assertEquals(4, restoredThreads.size)
                assertTrue(restoredThreads.all { it.startsWith("webdav-io") })
            } finally {
                mainDispatcher.close()
                ioDispatcher.close()
            }
        }

    private fun inMemorySettingsRepository(): SettingsRepositoryImpl {
        val mutex = Mutex()
        val state = MutableStateFlow(emptyPreferences())
        val dataStore =
            object : DataStore<Preferences> {
                override val data: Flow<Preferences> = state

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = mutex.withLock { transform(state.value.toMutablePreferences()).also { state.value = it } }
            }
        return SettingsRepositoryImpl(
            dataStore = dataStore,
            readLegacyStarry = { false },
            writeLegacyStarry = {},
            credentials = FakeCredentials(),
        )
    }

    @Test
    fun `restore preserves device-local onboarding and install mode while syncing portable background check`() =
        runBlocking {
            // Non-privileged device keeps SYSTEM + onboardingComplete = true and resolves to NOTIFY.
            val systemRepo = inMemorySettingsRepository()
            systemRepo.setOnboardingComplete(true)
            systemRepo.setInstallMode(InstallMode.SYSTEM)
            systemRepo.setUpdateMode(UpdateMode.OFF)

            val remotePrivileged =
                SettingsBackup(
                    onboardingComplete = false,
                    rootInstall = true,
                    installMode = InstallMode.ROOT,
                    themeMode = ThemeMode.DARK,
                    backgroundCheck = true,
                    checkIntervalHours = 12,
                    wifiOnly = true,
                    autoUpdateRoot = true,
                )
            val expectedHash = WebDavBackup.settingsHash(systemRepo.backupSnapshot())
            assertTrue(systemRepo.restoreBackupIfUnchanged(remotePrivileged, expectedHash))
            assertTrue(systemRepo.onboardingComplete.first())
            assertEquals(InstallMode.SYSTEM, systemRepo.installMode.first())
            assertEquals(UpdateMode.NOTIFY, systemRepo.updateMode.first())
            assertEquals(ThemeMode.DARK, systemRepo.themeMode.first())
            assertEquals(12, systemRepo.checkIntervalHours.first())
            assertTrue(systemRepo.wifiOnly.first())

            // Privileged device keeps AUTO_ROOT when remote enables backgroundCheck, and clears it when disabled.
            val rootRepo = inMemorySettingsRepository()
            rootRepo.setOnboardingComplete(true)
            rootRepo.setInstallMode(InstallMode.ROOT)
            rootRepo.setUpdateMode(UpdateMode.AUTO_ROOT)

            rootRepo.restoreBackup(
                SettingsBackup(
                    onboardingComplete = false,
                    installMode = InstallMode.SYSTEM,
                    backgroundCheck = true,
                    autoUpdateRoot = false,
                ),
            )
            assertTrue(rootRepo.onboardingComplete.first())
            assertEquals(InstallMode.ROOT, rootRepo.installMode.first())
            assertEquals(UpdateMode.AUTO_ROOT, rootRepo.updateMode.first())

            rootRepo.restoreBackup(SettingsBackup(backgroundCheck = false))
            assertEquals(InstallMode.ROOT, rootRepo.installMode.first())
            assertEquals(UpdateMode.OFF, rootRepo.updateMode.first())

            // Re-enabling backgroundCheck remotely does not resurrect cleared AUTO_UPDATE_ROOT.
            rootRepo.restoreBackup(SettingsBackup(backgroundCheck = true))
            assertEquals(UpdateMode.NOTIFY, rootRepo.updateMode.first())
        }

    @Test
    fun `heterogeneous root and system devices sync without conflict and schedule effective local update mode`() =
        runBlocking {
            val remote = FakeRemote()
            val credentials = FakeCredentials()

            val rootSettings = inMemorySettingsRepository()
            rootSettings.setOnboardingComplete(true)
            rootSettings.setInstallMode(InstallMode.ROOT)
            rootSettings.setUpdateMode(UpdateMode.AUTO_ROOT)
            rootSettings.setThemeMode(ThemeMode.DARK)
            rootSettings.setCheckIntervalHours(12)
            rootSettings.setWifiOnly(true)
            val rootLibrary = FakeLibrary()
            val rootCoordinator =
                WebDavSyncCoordinator(
                    settings = rootSettings,
                    library = rootLibrary.repository,
                    credentials = credentials,
                    clientFactory = { remote },
                    clock = { 1_000L },
                )
            assertNull(rootCoordinator.configure("https://dav.example.com/dav/", "user", "app-password"))
            assertEquals(WebDavSyncResult.Uploaded, rootCoordinator.sync())

            val systemSettings = inMemorySettingsRepository()
            systemSettings.setOnboardingComplete(true)
            systemSettings.setInstallMode(InstallMode.SYSTEM)
            systemSettings.setUpdateMode(UpdateMode.NOTIFY)
            systemSettings.setThemeMode(ThemeMode.DARK)
            systemSettings.setCheckIntervalHours(12)
            systemSettings.setWifiOnly(true)
            val systemLibrary = FakeLibrary()
            val systemCoordinator =
                WebDavSyncCoordinator(
                    settings = systemSettings,
                    library = systemLibrary.repository,
                    credentials = credentials,
                    clientFactory = { remote },
                    clock = { 2_000L },
                )
            assertNull(systemCoordinator.configure("https://dav.example.com/dav/", "user", "app-password"))
            assertEquals(WebDavSyncResult.Unchanged, systemCoordinator.sync())
            assertEquals(0, remote.replacements)
            assertFalse(systemSettings.webDavSyncState.first().conflictPending)

            // applyRestoredSettingsEffects schedules effective local UpdateMode, never remote AUTO_ROOT on a SYSTEM device.
            val scheduledModes = mutableListOf<UpdateMode>()
            applyRestoredSettingsEffects(
                previous = SettingsBackup(backgroundCheck = false, checkIntervalHours = 24),
                backup =
                    SettingsBackup(
                        installMode = InstallMode.ROOT,
                        rootInstall = true,
                        backgroundCheck = true,
                        autoUpdateRoot = true,
                        checkIntervalHours = 12,
                        wifiOnly = true,
                    ),
                readUpdateMode = { systemSettings.updateMode.first() },
                setLauncherHidden = {},
                syncUpdateSchedule = { mode, _, _, _ -> scheduledModes += mode },
                syncDownloadCleanup = {},
                cleanupExpiredDownloads = {},
            )
            assertEquals(listOf(UpdateMode.NOTIFY), scheduledModes)
        }

    @Test
    fun `configure completes immediately during blocked sync preempts it and allows immediate sync with new config`() =
        runBlocking {
            val settings = FakeSettings()
            val library = FakeLibrary()
            val credentials = FakeCredentials()
            val oldRemote = FakeRemote()
            val newRemote = FakeRemote()
            val requestedUrls = Collections.synchronizedList(mutableListOf<String>())
            val readEntered = CompletableDeferred<Unit>()
            val oldReadCancelled = CompletableDeferred<Unit>()

            oldRemote.onReadSuspend = {
                readEntered.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                } catch (cancellation: CancellationException) {
                    oldReadCancelled.complete(Unit)
                    throw cancellation
                }
            }

            val coordinator =
                WebDavSyncCoordinator(
                    settings = settings.repository,
                    library = library.repository,
                    credentials = credentials,
                    clientFactory = { endpoint ->
                        requestedUrls += endpoint.baseUrl
                        if (endpoint.baseUrl.contains("new.example.com")) newRemote else oldRemote
                    },
                    clock = { 1_000L },
                )

            val inFlightSync = async { coordinator.sync() }
            withTimeout(2_000L) { readEntered.await() }

            // configure() must not block on the hung remote read.
            val configureResult =
                withTimeout(2_000L) {
                    coordinator.configure("https://new.example.com/dav/", "new-user", "new-pass")
                }
            assertNull(configureResult)

            // The blocked read is cancelled promptly and the preempted sync returns a non-retryable result.
            withTimeout(2_000L) { oldReadCancelled.await() }
            val firstSyncResult = withTimeout(2_000L) { inFlightSync.await() }
            assertEquals(WebDavSyncResult.Unchanged, firstSyncResult)
            assertFalse(firstSyncResult.isRetryable)

            // A subsequent sync immediately uses the new configuration and succeeds.
            val secondSyncResult = withTimeout(2_000L) { coordinator.sync() }
            assertEquals(WebDavSyncResult.Uploaded, secondSyncResult)
            assertEquals(1, newRemote.creates)
            assertEquals(
                listOf("https://dav.example.com/dav/", "https://new.example.com/dav/"),
                requestedUrls,
            )
            assertEquals("https://new.example.com/dav/", settings.config.serverUrl)
            assertEquals(
                WebDavEndpoint.fingerprint("https://new.example.com/dav/", "new-user"),
                settings.state.configFingerprint,
            )
        }

    @Test
    fun `stale sync and conflict resolution discard restores errors and state updates after concurrent configure`() =
        runBlocking {
            // 1. Stale download() after read finishes must not restore old backup or write sync state.
            val hDownload = Harness().apply { baselineHere() }
            hDownload.remote.backup =
                hDownload.localBackup().copy(
                    library = LibraryBackup(favourites = listOf("com.example.stale-remote")),
                    settings = SettingsBackup(themeMode = ThemeMode.DARK),
                )
            hDownload.remote.onReadSuspend = {
                withContext(NonCancellable) {
                    assertNull(hDownload.coordinator.configure("https://other.example.com/dav/", "user", "new-pass"))
                }
            }
            val downloadResult = hDownload.coordinator.sync()
            assertEquals(WebDavSyncResult.Unchanged, downloadResult)
            assertFalse(downloadResult.isRetryable)
            assertEquals(0, hDownload.settings.restores)
            assertEquals(0, hDownload.library.restores)
            assertEquals(0, hDownload.settings.syncStateWrites)
            assertNull(hDownload.effects)
            assertEquals(ThemeMode.SYSTEM, hDownload.settings.settingsBackup.themeMode)
            assertEquals(listOf("com.example.a"), hDownload.library.current.favourites)
            assertEquals("", hDownload.settings.state.baselineHash)

            // 2. Stale read error must not record lastError onto the new configuration.
            val hError = Harness().apply { commonBaseline() }
            hError.remote.readProblem = WebDavProblem.AUTHENTICATION
            hError.remote.onReadSuspend = {
                withContext(NonCancellable) {
                    assertNull(hError.coordinator.configure("https://other.example.com/dav/", "user", "new-pass"))
                }
            }
            val errorResult = hError.coordinator.sync()
            assertEquals(WebDavSyncResult.Unchanged, errorResult)
            assertFalse(errorResult.isRetryable)
            assertEquals(0, hError.settings.syncStateWrites)
            assertEquals("", hError.settings.state.lastError)

            // 3. Stale resolveConflict(USE_CLOUD) must not restore old backup or write conflict/baseline state.
            val hConflict =
                Harness().apply {
                    commonBaseline()
                    settings.state = settings.state.copy(conflictPending = true)
                    remote.backup =
                        localBackup().copy(
                            library = LibraryBackup(favourites = listOf("com.example.stale-cloud")),
                            settings = SettingsBackup(themeMode = ThemeMode.DARK),
                        )
                }
            hConflict.remote.onReadSuspend = {
                withContext(NonCancellable) {
                    assertNull(hConflict.coordinator.configure("https://other.example.com/dav/", "user", "new-pass"))
                }
            }
            val conflictResult = hConflict.coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD)
            assertEquals(WebDavSyncResult.Unchanged, conflictResult)
            assertFalse(conflictResult.isRetryable)
            assertEquals(0, hConflict.settings.restores)
            assertEquals(0, hConflict.library.restores)
            assertEquals(0, hConflict.settings.syncStateWrites)
            assertNull(hConflict.effects)
            assertFalse(hConflict.settings.state.conflictPending)
            assertEquals(listOf("com.example.a"), hConflict.library.current.favourites)
        }

    @Test
    fun `external caller cancellation propagates CancellationException and releases sync lock`() =
        runBlocking {
            val h = Harness().apply { baselineHere() }
            val readEntered = CompletableDeferred<Unit>()
            h.remote.onReadSuspend = {
                readEntered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }

            val syncJob = async { h.coordinator.sync() }
            withTimeout(2_000L) { readEntered.await() }
            syncJob.cancel()

            val thrown =
                try {
                    syncJob.await()
                    null
                } catch (cancellation: CancellationException) {
                    cancellation
                }
            assertNotNull("Expected CancellationException when caller cancels sync", thrown)

            // Coordinator remains usable after external cancellation.
            h.remote.onReadSuspend = null
            assertEquals(WebDavSyncResult.Uploaded, withTimeout(2_000L) { h.coordinator.sync() })
        }

    @Test
    fun `failed configure validation or encryption does not cancel active sync or bump generation`() =
        runBlocking {
            val h = Harness().apply { baselineHere() }
            val readEntered = CompletableDeferred<Unit>()
            val releaseRead = CompletableDeferred<Unit>()
            var readCancelled = false
            h.remote.onReadSuspend = {
                readEntered.complete(Unit)
                try {
                    releaseRead.await()
                } catch (cancellation: CancellationException) {
                    readCancelled = true
                    throw cancellation
                }
            }

            val syncJob = async { h.coordinator.sync() }
            withTimeout(2_000L) { readEntered.await() }

            // Invalid URL fails validation without cancelling active sync.
            assertEquals(
                WebDavProblem.INVALID_CONFIG,
                withTimeout(2_000L) { h.coordinator.configure("http://dav.example.com/dav/", "user", "pass") },
            )

            // Credential encryption failure fails without cancelling active sync.
            h.credentials.encryptError = IllegalStateException("keystore unavailable")
            assertEquals(
                WebDavProblem.CREDENTIALS,
                withTimeout(2_000L) { h.coordinator.configure("https://other.example.com/dav/", "user", "pass") },
            )
            h.credentials.encryptError = null

            assertFalse(readCancelled)
            assertTrue(syncJob.isActive)

            // Releasing the read lets the active sync finish normally and commit its baseline.
            releaseRead.complete(Unit)
            assertEquals(WebDavSyncResult.Uploaded, withTimeout(2_000L) { syncJob.await() })
            assertEquals(h.localHash(), h.settings.state.baselineHash)
            assertEquals(1, h.settings.syncStateWrites)
        }
}
