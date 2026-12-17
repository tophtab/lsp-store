package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpServer
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.Mirror
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.MirrorTester
import io.github.tophtab.lspstore.data.remote.RepoEndpoint
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.webdav.KtorWebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavEndpoint
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for WebDAV/backup normalization & security and
 * AI/translation/mirror cancellation & caching fixes.
 */
class WebDavAiTranslationFixesTest {

    @Test
    fun settingsBackupNormalizedStabilizesContentHashAcrossOutOfRangeInputs() {
        val raw = SettingsBackup(
            rootInstall = false,
            maxConcurrentDownloads = 99,
            downloadRetentionWeeks = 999,
            backgroundCheck = true,
            autoUpdateRoot = true,
            checkIntervalHours = 0,
            exploreCooldownDays = -5,
            translation = TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "  https://libre.example/  ",
                libreKey = "  secret  ",
            ),
        )
        val normalized = raw.normalized()

        assertEquals(5, normalized.maxConcurrentDownloads)
        assertEquals(-1, normalized.downloadRetentionWeeks)
        assertEquals(UpdateMode.NOTIFY, normalized.updateMode)
        assertTrue(normalized.backgroundCheck)
        assertFalse(normalized.autoUpdateRoot)
        assertEquals(1, normalized.checkIntervalHours)
        assertEquals(1, normalized.exploreCooldownDays)
        assertEquals("https://libre.example/", normalized.translation.libreUrl)
        assertEquals("secret", normalized.translation.libreKey)

        assertEquals(
            WebDavBackup.settingsHash(raw),
            WebDavBackup.settingsHash(normalized),
        )
        assertEquals(
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = raw)),
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = normalized)),
        )
    }

    @Test
    fun libraryBackupPortableSanitizesDelimitersDeduplicatesAndCapsLists() {
        val dirty = LibraryBackup(
            favourites = listOf("com.a\ncom.b", " com.a ", "", "com.c"),
            recentlyViewed = (1..40).map { "com.recent.$it" },
            searchHistory = (1..25).map { "query-$it" },
            ignoredUpdates = listOf("com.dup", "com.dup", "com.ok"),
            links = mapOf("bad=key" to "com.repo", "com.inst" to "com.repo", "" to "com.empty"),
        )

        val portable = dirty.portable()
        assertEquals(listOf("com.a", "com.b", "com.c"), portable.favourites)
        assertEquals(30, portable.recentlyViewed.size)
        assertEquals(15, portable.searchHistory.size)
        assertEquals(listOf("com.dup", "com.ok"), portable.ignoredUpdates)
        assertEquals(mapOf("com.inst" to "com.repo"), portable.links)
        assertEquals(portable, portable.portable())
    }

    @Test
    fun webDavHttpClientDoesNotFollowRedirectsWithBasicAuth() = runBlocking {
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
        val client = createWebDavHttpClient()
        try {
            val response = client.get("http://127.0.0.1:${davServer.address.port}/dav/") {
                header(HttpHeaders.Authorization, "Basic dXNlcjpwYXNz")
            }
            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse("WebDAV client must not follow redirects", redirectedTargetHit.get())
        } finally {
            client.close()
            davServer.stop(0)
            targetServer.stop(0)
        }
    }

    @Test
    fun webDavCreateCollectionAccepts204NoContent() = runBlocking<Unit> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val status = if (exchange.requestMethod == "MKCOL") 204 else 201
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        server.start()
        val http = createWebDavHttpClient()
        try {
            val endpoint = WebDavEndpoint(
                baseUrl = "http://127.0.0.1:${server.address.port}/root/",
                username = "u",
                password = "p",
            )
            val client = KtorWebDavClient(endpoint, http, allowHttp = true)
            client.create("{}")
        } finally {
            http.close()
            server.stop(0)
        }
    }

    @Test
    fun mirrorStateAwaitsInitialLoadBeforeProceeding() = runBlocking {
        val state = MirrorState(initiallyLoaded = false)
        val completed = AtomicBoolean(false)
        val waiter = launch(Dispatchers.Default) {
            state.awaitLoaded()
            completed.set(true)
        }
        delay(30)
        assertFalse(completed.get())

        state.preferred = "https://backup.modules.lsposed.org/"
        waiter.join()
        assertTrue(completed.get())
        assertTrue(state.prefersFullIndex())
    }

    @Test
    fun mirrorTesterRethrowsCancellationException() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val client = createHttpClient(Json { ignoreUnknownKeys = true })
        try {
            val tester = MirrorTester(client)
            val mirror = Mirror(
                name = "Test",
                host = "http://127.0.0.1:${server.address.port}/",
                endpoints = setOf(RepoEndpoint.LIST),
            )
            val deferred = async(Dispatchers.Default) {
                tester.test(mirror)
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            deferred.cancel()
            val thrown = runCatching { deferred.await() }.exceptionOrNull()
            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
        } finally {
            release.countDown()
            client.close()
            server.stop(0)
        }
    }

    @Test
    fun translationRepositoryRethrowsCancellationAndSeparatesLibreUrlCache() = runBlocking {
        val calls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/a") { exchange ->
            val n = calls.incrementAndGet()
            val body = """{"translatedText":"from-a-$n"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/b") { exchange ->
            val n = calls.incrementAndGet()
            val body = """{"translatedText":"from-b-$n"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        val slowStarted = CountDownLatch(1)
        val slowRelease = CountDownLatch(1)
        server.createContext("/slow") { exchange ->
            slowStarted.countDown()
            slowRelease.await(5, TimeUnit.SECONDS)
            val body = """{"translatedText":"slow"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val base = "http://127.0.0.1:${server.address.port}"
        val settingsFlow = MutableStateFlow(
            TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "$base/a",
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
            val repo = TranslationRepository(client, settingsRepo)
            val first = repo.translate("Hello world").getOrThrow()
            assertEquals("from-a-1", first)
            assertEquals("from-a-1", repo.translate("Hello world").getOrThrow())
            assertEquals(1, calls.get())

            settingsFlow.value = TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "$base/b",
            )
            val second = repo.translate("Hello world").getOrThrow()
            assertEquals("from-b-2", second)
            assertEquals(2, calls.get())

            settingsFlow.value = TranslationSettings(
                provider = TranslationProvider.LIBRE_TRANSLATE,
                libreUrl = "$base/slow",
            )
            val deferred = async(Dispatchers.Default) {
                repo.translate("Cancel me")
            }
            assertTrue(slowStarted.await(2, TimeUnit.SECONDS))
            deferred.cancel()
            val thrown = runCatching { deferred.await() }.exceptionOrNull()
            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
        } finally {
            slowRelease.countDown()
            client.close()
            server.stop(0)
        }
    }
}
