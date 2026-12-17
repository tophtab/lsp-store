package io.github.tophtab.lspstore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.sun.net.httpserver.HttpServer
import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepositoryImpl
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepositoryImpl
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.translation.ContentLanguage
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.webdav.WebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavConflictChoice
import io.github.tophtab.lspstore.data.webdav.WebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.WebDavEndpoint
import io.github.tophtab.lspstore.data.webdav.WebDavRead
import io.github.tophtab.lspstore.data.webdav.WebDavSyncCoordinator
import io.github.tophtab.lspstore.data.webdav.WebDavSyncOutcome
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.takeFrom
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Regression tests for PR 2: data layer, WebDAV sync, AI transport/caching,
 * shared OkHttp pool, bounded translation cache, and Flow deduplication.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DataSyncAiOptimizationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun moduleRepositoryGetIndexInvalidatesTtlCacheOnMirrorSourceSwitch() = runBlocking {
        val json = createJson()
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val path = exchange.requestURI.path
                val body = if (path == "/modules.json") {
                    """[{"name":"backup-mod"}]"""
                } else {
                    """{"page":1,"pageCount":1,"total":1,"modules":[{"name":"official-mod"}]}"""
                }
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                exchange.close()
            }
            start()
        }
        val mirror = MirrorState()
        val client = createHttpClient(json).apply {
            plugin(HttpSend).intercept { request ->
                val path = request.url.build().encodedPath
                requests += path
                request.url.takeFrom("http://127.0.0.1:${server.address.port}$path")
                execute(request)
            }
        }
        try {
            val repo = ModuleRepositoryImpl(
                tempFolder.newFile(),
                LsposedRepoApi(client, mirror),
                json,
                clock = { 1_000_000L },
            )
            // First non-forced fetch uses official paginated index.
            assertEquals(listOf("official-mod"), repo.getIndex(force = false).map { it.packageName })
            // Same source within TTL hits memory cache without network.
            assertEquals(listOf("official-mod"), repo.getIndex(force = false).map { it.packageName })
            assertEquals(1, requests.size)

            // Switching to backup mirror must NOT return cached official index even within TTL.
            mirror.preferred = "https://backup.modules.lsposed.org/"
            assertEquals(listOf("backup-mod"), repo.getIndex(force = false).map { it.packageName })
            assertEquals(2, requests.size)

            // Switching back to official must fetch official again.
            mirror.preferred = ""
            assertEquals(listOf("official-mod"), repo.getIndex(force = false).map { it.packageName })
            assertEquals(3, requests.size)
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test
    fun webDavUseCloudNormalizesSettingsAndRethrowsCancellation() = runBlocking<Unit> {
        val rawRemoteSettings = SettingsBackup(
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
        val remoteBackup = WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = 2_000L,
            library = LibraryBackup(schemaVersion = LibraryBackup.SCHEMA_VERSION),
            settings = rawRemoteSettings,
        )
        var savedSettings: SettingsBackup? = null
        var appliedSettings: SettingsBackup? = null
        var syncState = WebDavSyncState(
            configFingerprint = WebDavEndpoint.fingerprint("https://dav.example/dav/", "u"),
            conflictPending = true,
        )

        @Suppress("UNCHECKED_CAST")
        val settingsRepo = Proxy.newProxyInstance(
            SettingsRepository::class.java.classLoader,
            arrayOf(SettingsRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getWebDavSettings" -> flowOf(
                    WebDavSettings(
                        serverUrl = "https://dav.example/dav/",
                        username = "u",
                        hasPassword = true,
                    ),
                )
                "getWebDavSyncState" -> flowOf(syncState)
                "getWebDavEncryptedPassword" -> flowOf("cipher")
                "backupSnapshot" -> SettingsBackup()
                "restoreBackup" -> {
                    savedSettings = args[0] as SettingsBackup
                    Unit
                }
                "setWebDavSyncState" -> {
                    syncState = args[0] as WebDavSyncState
                    Unit
                }
                else -> error("Unexpected SettingsRepository call: ${method.name}")
            }
        } as SettingsRepository

        @Suppress("UNCHECKED_CAST")
        val libraryRepo = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "restore" -> Unit
                else -> error("Unexpected LibraryRepository call: ${method.name}")
            }
        } as LibraryRepository

        val creds = object : WebDavCredentialStore {
            override fun encrypt(password: String): String = password
            override fun decrypt(stored: String): String = "pw"
        }
        val fakeClient = object : WebDavClient {
            override suspend fun read(): WebDavRead = WebDavRead.Found(remoteBackup, "\"etag-1\"")
            override suspend fun create(body: String) = Unit
            override suspend fun replace(body: String, etag: String) = Unit
        }

        val coordinator = WebDavSyncCoordinator(
            settings = settingsRepo,
            library = libraryRepo,
            credentials = creds,
            clientFactory = { fakeClient },
            applyRestoredSettings = { _, restored -> appliedSettings = restored },
            clock = { 5_000L },
        )

        val result = coordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD)
        assertEquals(WebDavSyncOutcome.DOWNLOADED, result.outcome)
        val expected = rawRemoteSettings.normalized()
        assertEquals(expected, savedSettings)
        assertEquals(expected, appliedSettings)
        val restored = requireNotNull(savedSettings)
        assertEquals(UpdateMode.NOTIFY, restored.updateMode)
        assertEquals(5, restored.maxConcurrentDownloads)
        assertEquals(-1, restored.downloadRetentionWeeks)
        assertEquals(1, restored.checkIntervalHours)
        assertEquals(1, restored.exploreCooldownDays)

        // Cancellation inside applyRestoredSettings must propagate instead of being swallowed.
        syncState = syncState.copy(conflictPending = true)
        val cancellingCoordinator = WebDavSyncCoordinator(
            settings = settingsRepo,
            library = libraryRepo,
            credentials = creds,
            clientFactory = { fakeClient },
            applyRestoredSettings = { _, _ -> throw CancellationException("cancelled") },
        )
        assertThrows(CancellationException::class.java) {
            runBlocking { cancellingCoordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD) }
        }
    }

    @Test
    fun moduleAiCacheFilePreventsPathTraversal() {
        val dir = tempFolder.newFolder("starry_ai")
        val traversal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "../../etc/passwd")
        val slash = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.ANALYZE, "com.a/../../evil")
        val normal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")

        assertEquals(dir.canonicalFile, traversal.canonicalFile.parentFile)
        assertEquals(dir.canonicalFile, slash.canonicalFile.parentFile)
        assertEquals(dir.canonicalFile, normal.canonicalFile.parentFile)
        assertFalse(traversal.name.contains(".."))
        assertFalse(traversal.name.contains('/'))
        assertNotEquals(traversal.name, normal.name)
    }

    @Test
    fun aiClientWrapsStreamBodyReadErrorsIntoAiException() = runBlocking {
        // Raw ServerSocket sends valid 200 headers with Content-Length: 1000 then closes immediately.
        val socket = ServerSocket(0)
        val serverThread = Thread {
            runCatching {
                socket.accept().use { conn ->
                    val input = conn.getInputStream()
                    val buf = ByteArray(4096)
                    input.read(buf)
                    val out = conn.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: 1000\r\n" +
                            "Connection: close\r\n\r\n" +
                            "{\"choices\":").toByteArray(),
                    )
                    out.flush()
                }
            }
        }.apply { start() }

        val shared = createSharedOkHttpClient()
        val http = createAiHttpClient(shared)
        try {
            val aiClient = AiClient(
                loadConfig = {
                    AiConfigStore.Config(
                        baseUrl = "http://127.0.0.1:${socket.localPort}",
                        model = "test-model",
                        key = "sk-test-key",
                    )
                },
                client = http,
            )
            val ex = assertThrows(AiException::class.java) {
                runBlocking { aiClient.chat("sys", "user") }
            }
            assertTrue(ex.message.orEmpty().isNotBlank())
        } finally {
            http.close()
            socket.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun sharedOkHttpPoolKeepsWebDavRedirectBlockingIntact() = runBlocking {
        val redirectedTargetHit = AtomicBoolean(false)
        val targetServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val davServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        targetServer.createContext("/") { exchange ->
            redirectedTargetHit.set(true)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        davServer.createContext("/") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${targetServer.address.port}/steal")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        targetServer.start()
        davServer.start()
        val shared = createSharedOkHttpClient()
        val client = createWebDavHttpClient(shared)
        try {
            val response = client.get("http://127.0.0.1:${davServer.address.port}/dav/") {
                header(HttpHeaders.Authorization, "Basic dXNlcjpwYXNz")
            }
            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse("Shared-pool WebDAV client must not follow redirects", redirectedTargetHit.get())
        } finally {
            client.close()
            davServer.stop(0)
            targetServer.stop(0)
        }
    }

    @Test
    fun settingsRepositoryDeduplicatesUnrelatedWritesAndDefersLegacyStarryWrite() = runTest {
        val store = InMemoryPreferencesDataStore()
        val legacyStarryWrites = mutableListOf<Boolean>()
        val repo = SettingsRepositoryImpl(
            dataStore = store,
            readLegacyStarry = { false },
            writeLegacyStarry = { legacyStarryWrites += it },
        )

        val themeModes = mutableListOf<ThemeMode>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.themeMode.collect { themeModes += it }
        }

        // Unrelated setting writes must not cause themeMode to re-emit.
        repo.setRootInstall(true)
        repo.setAmoled(false)
        repo.setPreferredMirror("https://mirror.example/")
        repo.setMaxConcurrentDownloads(4)
        assertEquals(listOf(ThemeMode.SYSTEM), themeModes)

        repo.setThemeMode(ThemeMode.DARK)
        assertEquals(listOf(ThemeMode.SYSTEM, ThemeMode.DARK), themeModes)
        job.cancel()

        // Guarded restore with a mismatched hash must NOT write legacy starry prefs.
        val appliedWrongHash = repo.restoreBackupIfUnchanged(
            backup = SettingsBackup(themePalette = ThemePalette.STARRY),
            expectedHash = "wrong-hash",
        )
        assertFalse(appliedWrongHash)
        assertTrue(legacyStarryWrites.isEmpty())

        // Unconditional restore normalizes values and syncs legacy starry pref once after commit.
        repo.restoreBackup(
            SettingsBackup(
                themePalette = ThemePalette.STARRY,
                maxConcurrentDownloads = 99,
                checkIntervalHours = 0,
            ),
        )
        assertEquals(listOf(true), legacyStarryWrites)
        assertEquals(5, repo.maxConcurrentDownloads.first())
        assertEquals(1, repo.checkIntervalHours.first())
    }

    @Test
    fun translationRepositoryEnforcesCharBudgetLruEviction() = runBlocking {
        val calls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/translate") { exchange ->
            val n = calls.incrementAndGet()
            // Always returns a 10-char translation string.
            val text = "res-${n.toString().padStart(6, '0')}"
            val body = """{"translatedText":"$text"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val settingsFlow = MutableStateFlow(
            TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "http://127.0.0.1:${server.address.port}",
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val settingsRepo = Proxy.newProxyInstance(
            SettingsRepository::class.java.classLoader,
            arrayOf(SettingsRepository::class.java),
        ) { _, method, _ ->
            if (method.name == "getTranslationSettings") settingsFlow
            else error("Unexpected call: ${method.name}")
        } as SettingsRepository

        val client = createTranslationHttpClient()
        try {
            // Budget fits at most two 10-char results (maxChars = 20).
            val repo = TranslationRepository(
                client = client,
                settingsRepository = settingsRepo,
                maxCacheEntries = 100,
                maxCacheChars = 20,
            )
            val first = repo.translate("one").getOrThrow()
            val second = repo.translate("two").getOrThrow()
            assertEquals(2, calls.get())

            // Touch "one" so "two" becomes the LRU entry.
            assertEquals(first, repo.translate("one").getOrThrow())
            assertEquals(2, calls.get())

            // Adding "three" pushes total to 30 > 20, evicting LRU ("two").
            repo.translate("three").getOrThrow()
            assertEquals(3, calls.get())

            // "one" is still cached, while "two" must be re-fetched.
            assertEquals(first, repo.translate("one").getOrThrow())
            assertEquals(3, calls.get())
            assertNotEquals(second, repo.translate("two").getOrThrow())
            assertEquals(4, calls.get())
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test
    fun contentLanguageSinglePassDetectionMatchesExactSemantics() {
        // Repeated single stopword must not qualify as 4 distinct English indicators.
        assertEquals(null, ContentLanguage.detect("the the the the the"))
        // Mixed-case distinct stopwords qualify without needing lowercase preprocessing.
        assertEquals("en", ContentLanguage.detect("THE module FOR you WITH install"))
        // Han takes priority over Kana.
        assertEquals("zh", ContentLanguage.detect("漢字漢字漢字ひらがなひらがな"))
        assertEquals("ja", ContentLanguage.detect("これはテストのための説明です。"))
        assertEquals("ko", ContentLanguage.detect("이 모듈은 시스템 아이콘을 변경합니다."))
        assertEquals("ru", ContentLanguage.detect("Этот модуль изменяет значки в строке состояния."))
        assertEquals("ar", ContentLanguage.detect("هذا الوحدة تغير أيقونات شريط الحالة."))
    }

    @Test
    fun installHistoryTransientIoErrorDoesNotClobberDisk() = runTest {
        val dirInsteadOfFile = tempFolder.newFolder("history_as_dir")
        val repo = InstallHistoryRepositoryImpl(dirInsteadOfFile, createJson())

        // Reading a directory throws IOException; repo degrades to empty without marking loaded.
        assertTrue(repo.entries.first().isEmpty())

        val entry = InstallHistoryEntry(
            id = "id-1",
            repoPackageName = "io.example.mod",
            packageName = "io.example.mod",
            title = "Mod",
            action = InstallAction.INSTALL,
            source = InstallSource.MANUAL,
            succeeded = true,
            versionCode = 1L,
            versionName = "1.0",
            timestamp = 1_000L,
        )
        // Recording while initial load failed keeps the entry in memory without trying to replace disk.
        repo.record(entry)
        assertEquals(listOf("id-1"), repo.entries.first().map { it.id })
        assertTrue(dirInsteadOfFile.isDirectory)
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value.toMutablePreferences())
                state.value = updated
                updated
            }
    }
}
