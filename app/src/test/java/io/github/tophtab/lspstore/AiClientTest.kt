package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createProbeHttpClient
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

class AiClientTest {
    @get:Rule val tempFolder = TemporaryFolder()

    @Test
    fun cacheFileForPreventsPathTraversal() {
        val dir = tempFolder.newFolder("starry_ai")
        val traversal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "../../etc/passwd")
        val slash = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.ANALYZE, "com.a/../../evil")
        val normal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")

        assertEquals(dir.canonicalFile, traversal.canonicalFile.parentFile)
        assertEquals(dir.canonicalFile, slash.canonicalFile.parentFile)
        assertFalse(".." in traversal.name || '/' in traversal.name)
        assertNotEquals(traversal.name, normal.name)
    }

    @Test
    fun readCachedAnswerRunsCacheDirResolutionAndReadOffCallerThread() = runBlocking {
        val callerThread = Thread.currentThread()
        val dir = tempFolder.newFolder("starry_ai_io")
        val file = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")
        file.writeText("expected-hash\nCached explanation")

        var resolveThread: Thread? = null
        val answer = ModuleAiService.readCachedAnswerOnIo(
            resolveDir = {
                resolveThread = Thread.currentThread()
                dir
            },
            kind = ModuleAiService.Kind.EXPLAIN,
            packageName = "com.example.module",
            expectedHash = "expected-hash",
        )
        assertEquals("Cached explanation", answer)
        assertNotEquals(callerThread, resolveThread)

        val mismatch = ModuleAiService.readCachedAnswerOnIo(
            resolveDir = { dir },
            kind = ModuleAiService.Kind.EXPLAIN,
            packageName = "com.example.module",
            expectedHash = "wrong-hash",
        )
        assertEquals(null, mismatch)
    }

    @Test
    fun listModelsReadsOpenAiShapeAndUsesDraftEndpoint() = runBlocking {
        val paths = mutableListOf<String>()
        var authorization: String? = null
        LoopbackHttpServer { exchange ->
            paths += exchange.requestURI.path
            authorization = exchange.requestHeaders.getFirst("Authorization")
            exchange.respondText(
                200,
                """{"object":"list","data":[{"id":"deepseek-chat","object":"model","created":1700000000,"owned_by":"proxy","context_length":1000000},{"id":"deepseek-reasoner"},{"id":"deepseek-chat"}]}""",
            )
        }.use { server ->
            val http = createAiHttpClient(createSharedOkHttpClient())
            try {
                val client = AiClient(
                    loadConfig = { AiConfigStore.Config("http://127.0.0.1:${server.port}/v1", "test", "unused") },
                    client = http,
                )
                val models = client.listModels("http://127.0.0.1:${server.port}/v1/", "sk-draft")
                val fromModelsPath = client.listModels("http://127.0.0.1:${server.port}/v1/models", "sk-draft")
                assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), models)
                assertEquals(models, fromModelsPath)
                assertEquals(listOf("/v1/models", "/v1/models"), paths)
                assertEquals("Bearer sk-draft", authorization)
                val ex = assertThrows(AiException::class.java) {
                    runBlocking { client.listModels("not a url", "sk-draft") }
                }
                assertTrue(ex.message.orEmpty().isNotBlank())
            } finally {
                http.dispatcher.executorService.shutdown()
                http.connectionPool.evictAll()
            }
        }
    }

    @Test
    fun schemeLessBaseUrlDefaultsToHttps() {
        assertEquals("https://api.deepseek.com/v1", AiConfigStore.normalizeBaseUrl(" api.deepseek.com/v1/ "))
        assertEquals("https://api.deepseek.com", AiConfigStore.normalizeBaseUrl("api.deepseek.com"))
        assertEquals("https://proxy.example.com/v1", AiConfigStore.normalizeBaseUrl("https://proxy.example.com/v1/"))
        assertEquals("http://192.168.1.10:8080/v1", AiConfigStore.normalizeBaseUrl("http://192.168.1.10:8080/v1"))
        assertEquals("https://host/v1", AiConfigStore.normalizeBaseUrl("//host/v1"))
        assertEquals("", AiConfigStore.normalizeBaseUrl("   "))
    }

    @Test
    fun disabledConfigIsNotReadyAndBlocksChat() {
        val disabled = AiConfigStore.Config("https://api.example.com/v1", "gpt-5", "sk-test", enabled = false)
        assertTrue(disabled.configured)
        assertFalse(disabled.ready)

        val http = createAiHttpClient(createSharedOkHttpClient())
        try {
            val client = AiClient(loadConfig = { disabled }, client = http)
            val ex = assertThrows(AiException::class.java) {
                runBlocking { client.chat("sys", "user") }
            }
            assertEquals(AiClient.DISABLED, ex.message)
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun streamReadFailureIsWrappedInAiException() = runBlocking {
        val socket = ServerSocket(0)
        val server = Thread {
            runCatching {
                socket.accept().use { conn ->
                    conn.getInputStream().read(ByteArray(4096))
                    conn.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: 1000\r\nConnection: close\r\n\r\n{\"choices\":").toByteArray(),
                        )
                        flush()
                    }
                }
            }
        }.apply { start() }
        val http = createAiHttpClient(createSharedOkHttpClient())
        try {
            val client = AiClient(
                loadConfig = { AiConfigStore.Config("http://127.0.0.1:${socket.localPort}", "test", "sk-test") },
                client = http,
            )
            val ex = assertThrows(AiException::class.java) { runBlocking { client.chat("sys", "user") } }
            assertTrue(ex.message.orEmpty().isNotBlank())
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
            socket.close()
            server.join(2_000)
        }
    }

    @Test
    fun httpClientsBlockSslDowngradesWhilePreservingHttpsRedirectsAndLanHttpAi() = runBlocking {
        val shared = createSharedOkHttpClient()
        val repo = createHttpClient(shared)
        val probe = createProbeHttpClient(shared)
        val translation = createTranslationHttpClient(shared)
        val ai = createAiHttpClient(shared)
        try {
            assertFalse(shared.followSslRedirects)
            assertFalse(repo.followSslRedirects)
            assertFalse(probe.followSslRedirects)
            assertFalse(translation.followSslRedirects)
            assertFalse(ai.followSslRedirects)
            assertTrue(repo.followRedirects)
            assertTrue(probe.followRedirects)
            assertFalse(translation.followRedirects)
            assertFalse(ai.followRedirects)

            val httpHits = AtomicInteger(0)
            LoopbackHttpServer { ex ->
                httpHits.incrementAndGet()
                ex.respondText(200, """{"ok":true}""")
            }.use { httpServer ->
                assertThrows(IOException::class.java) {
                    repo.newCall(Request.Builder().url(httpServer.url("/index.json")).build()).execute().close()
                }
                assertEquals(0, httpHits.get())

                lateinit var httpsServer: LoopbackHttpsServer
                httpsServer = LoopbackHttpsServer { ex ->
                    when (ex.requestURI.path) {
                        "/downgrade" -> ex.respond(302, headers = mapOf("Location" to httpServer.url("/target")))
                        "/v1/models" -> ex.respond(307, headers = mapOf("Location" to httpServer.url("/v1/models")))
                        "/redirect" -> ex.respond(302, headers = mapOf("Location" to httpsServer.url("/final")))
                        "/final" -> ex.respondText(200, """{"ok":true}""")
                        else -> ex.respond(404)
                    }
                }
                httpsServer.use {
                    val trustedRepo = httpsServer.trustOn(repo)
                    val downgradeResponse = trustedRepo.newCall(
                        Request.Builder().url(httpsServer.url("/downgrade")).build(),
                    ).execute()
                    downgradeResponse.use { assertEquals(302, it.code) }
                    assertEquals(0, httpHits.get())

                    val okResponse = trustedRepo.newCall(
                        Request.Builder().url(httpsServer.url("/redirect")).build(),
                    ).execute()
                    okResponse.use { assertEquals(200, it.code) }

                    val aiClient = AiClient(
                        loadConfig = { AiConfigStore.Config(httpsServer.url("/v1"), "test", "sk-secret") },
                        client = httpsServer.trustOn(ai),
                    )
                    assertThrows(AiException::class.java) {
                        runBlocking { aiClient.listModels(httpsServer.url("/v1"), "sk-secret") }
                    }
                    assertEquals(0, httpHits.get())
                }
            }
        } finally {
            shared.dispatcher.executorService.shutdown()
            shared.connectionPool.evictAll()
        }
    }
}
