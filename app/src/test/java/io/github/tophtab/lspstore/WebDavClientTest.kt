package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpExchange
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.remote.executeCancellable
import io.github.tophtab.lspstore.data.webdav.OkHttpWebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavEndpoint
import io.github.tophtab.lspstore.data.webdav.WebDavException
import io.github.tophtab.lspstore.data.webdav.WebDavProblem
import io.github.tophtab.lspstore.data.webdav.WebDavRead
import io.github.tophtab.lspstore.domain.model.ThemeMode
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

class WebDavClientTest {
    private lateinit var server: LoopbackHttpServer
    private lateinit var http: OkHttpClient
    private val requests = Collections.synchronizedList(mutableListOf<Recorded>())
    private var handler: (HttpExchange, ByteArray) -> Unit = { exchange, _ ->
        exchange.respond(404)
    }

    private data class Recorded(
        val method: String,
        val path: String,
        val authorization: String?,
        val contentType: String?,
        val ifNoneMatch: String?,
        val ifMatch: String?,
        val body: ByteArray,
    )

    @Before
    fun setUp() {
        server =
            LoopbackHttpServer { exchange ->
                val body = exchange.requestBody.use { it.readBytes() }
                requests +=
                    Recorded(
                        method = exchange.requestMethod,
                        path = exchange.requestURI.path,
                        authorization = exchange.requestHeaders.getFirst("Authorization"),
                        contentType = exchange.requestHeaders.getFirst("Content-Type"),
                        ifNoneMatch = exchange.requestHeaders.getFirst("If-None-Match"),
                        ifMatch = exchange.requestHeaders.getFirst("If-Match"),
                        body = body,
                    )
                handler(exchange, body)
            }
        http = createWebDavHttpClient()
    }

    @After
    fun tearDown() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
        server.close()
    }

    private fun client(basePath: String = "/dav/"): WebDavClient =
        OkHttpWebDavClient(
            endpoint = WebDavEndpoint(server.url(basePath), "user", "app-password"),
            httpClient = http,
            allowHttp = true,
        )

    private fun backup() =
        WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = 1_700_000_000_000L,
            library =
                LibraryBackup(
                    schemaVersion = LibraryBackup.SCHEMA_VERSION,
                    favourites = listOf("com.example.a"),
                ),
            settings = SettingsBackup(themeMode = ThemeMode.DARK),
        )

    @Test
    fun `read sends basic auth to the fixed file path and parses the document`() {
        val expected = backup()
        handler = { exchange, _ ->
            exchange.respond(
                status = 200,
                body = WebDavBackup.encode(expected).toByteArray(),
                headers = mapOf("ETag" to "\"v1\""),
            )
        }

        val found = runBlocking { client().read() } as WebDavRead.Found

        assertEquals(expected, found.backup)
        assertEquals("\"v1\"", found.etag)
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("/dav/LSP-Store/lsp-store-backup.json", request.path)
        assertEquals(Credentials.basic("user", "app-password", Charsets.UTF_8), request.authorization)
    }

    @Test
    fun `missing file reads as missing and a missing etag stays null`() {
        handler = { exchange, _ -> exchange.respond(404) }
        assertEquals(WebDavRead.Missing, runBlocking { client().read() })

        handler = { exchange, _ ->
            exchange.respond(200, WebDavBackup.encode(backup()).toByteArray())
        }
        val found = runBlocking { client().read() } as WebDavRead.Found
        assertNull(found.etag)
    }

    @Test
    fun `create accepts 201 204 and 405 on MKCOL then puts when absent`() =
        runBlocking {
            for (mkcolStatus in listOf(201, 204, 405)) {
                requests.clear()
                handler = { exchange, _ ->
                    when (exchange.requestMethod) {
                        "MKCOL" -> exchange.respond(mkcolStatus)
                        "PUT" -> exchange.respond(201)
                        else -> exchange.respond(405)
                    }
                }
                client().create(WebDavBackup.encode(backup()))
                assertEquals(listOf("MKCOL", "PUT"), requests.map { it.method })
                assertEquals("/dav/LSP-Store/", requests[0].path)
                assertTrue(requests[0].body.isEmpty())
                assertNull(requests[0].contentType)
                assertEquals("/dav/LSP-Store/lsp-store-backup.json", requests[1].path)
                assertEquals("*", requests[1].ifNoneMatch)
                assertEquals(backup(), WebDavBackup.decode(requests[1].body.toString(Charsets.UTF_8)))
            }
        }

    @Test
    fun `replace uses if-match and refuses without an etag`() {
        handler = { exchange, _ ->
            when (exchange.requestMethod) {
                "PUT" -> exchange.respond(204)
                else -> exchange.respond(200)
            }
        }

        runBlocking { client().replace(WebDavBackup.encode(backup()), "\"v1\"") }
        assertEquals("\"v1\"", requests.single().ifMatch)
        assertNull(requests.single().ifNoneMatch)

        requests.clear()
        val error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().replace(WebDavBackup.encode(backup()), " ") }
            }
        assertEquals(WebDavProblem.SERVER, error.problem)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `status codes map to stable problems`() {
        val cases =
            listOf(
                401 to WebDavProblem.AUTHENTICATION,
                403 to WebDavProblem.AUTHENTICATION,
                429 to WebDavProblem.RETRYABLE,
                500 to WebDavProblem.RETRYABLE,
                503 to WebDavProblem.RETRYABLE,
                413 to WebDavProblem.QUOTA,
                507 to WebDavProblem.QUOTA,
                400 to WebDavProblem.SERVER,
            )

        cases.forEach { (status, problem) ->
            handler = { exchange, _ -> exchange.respond(status) }
            val error =
                assertThrows("status $status", WebDavException::class.java) {
                    runBlocking { client().read() }
                }
            assertEquals("status $status", problem, error.problem)
        }
    }

    @Test
    fun `a precondition failure on replace is a conflict`() {
        handler = { exchange, _ -> exchange.respond(412) }

        val error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().replace(WebDavBackup.encode(backup()), "\"v1\"") }
            }
        assertEquals(WebDavProblem.CONFLICT, error.problem)
    }

    @Test
    fun `a missing parent on mkcol is reported as configuration`() {
        handler = { exchange, _ ->
            when (exchange.requestMethod) {
                "MKCOL" -> exchange.respond(409)
                else -> exchange.respond(201)
            }
        }

        val error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().create(WebDavBackup.encode(backup())) }
            }
        assertEquals(WebDavProblem.PARENT_MISSING, error.problem)
        assertEquals(listOf("MKCOL"), requests.map { it.method })
    }

    @Test
    fun `a document above the cap is rejected before decoding`() {
        handler = { exchange, _ ->
            exchange.sendResponseHeaders(200, 0)
            runCatching {
                exchange.responseBody.use {
                    it.write(ByteArray(WebDavBackup.MAX_BODY_BYTES + 1))
                }
            }
        }

        val error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().read() }
            }
        assertEquals(WebDavProblem.TOO_LARGE, error.problem)
    }

    @Test
    fun `malformed and future documents are terminal`() {
        handler = { exchange, _ -> exchange.respond(200, "not a backup".toByteArray()) }
        var error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().read() }
            }
        assertEquals(WebDavProblem.MALFORMED, error.problem)

        handler = { exchange, _ ->
            exchange.respond(
                200,
                WebDavBackup
                    .encode(backup().copy(schemaVersion = WebDavBackup.SCHEMA_VERSION + 1))
                    .toByteArray(),
            )
        }
        error =
            assertThrows(WebDavException::class.java) {
                runBlocking { client().read() }
            }
        assertEquals(WebDavProblem.UNSUPPORTED_VERSION, error.problem)
    }

    @Test
    fun `only https roots without credentials query or fragment are accepted`() {
        listOf(
            "http://host/dav/",
            "https://user@host/dav/",
            "https://host/dav/?x=1",
            "https://host/dav/#fragment",
            "not a url",
        ).forEach { raw ->
            val error =
                assertThrows("url $raw", WebDavException::class.java) {
                    WebDavEndpoint.normalize(raw)
                }
            assertEquals("url $raw", WebDavProblem.INVALID_CONFIG, error.problem)
        }

        assertEquals("https://host/dav/", WebDavEndpoint.normalize("https://host/dav"))
        assertEquals("https://host/dav/", WebDavEndpoint.normalize("  https://host/dav/  "))
        assertEquals(
            WebDavEndpoint.fingerprint("https://host/dav/", "user"),
            WebDavEndpoint.fingerprint("https://host/dav/", "user"),
        )
    }

    @Test
    fun `conditional read sends if-none-match and handles 304 without reading a body`() =
        runBlocking {
            handler = { exchange, _ ->
                exchange.respond(status = 304, headers = mapOf("ETag" to " \"v2\" "))
            }
            assertEquals(WebDavRead.NotModified("\"v2\""), client().read("\"v1\""))
            assertEquals("\"v1\"", requests.single().ifNoneMatch)

            requests.clear()
            handler = { exchange, _ -> exchange.respond(status = 304) }
            assertEquals(WebDavRead.NotModified(null), client().read(" \"v2\" "))
            assertEquals("\"v2\"", requests.single().ifNoneMatch)

            // Unexpected 304 on unconditional GET (null or blank ifNoneMatch) is a server error.
            for (tag in listOf(null, "   ")) {
                requests.clear()
                handler = { exchange, _ -> exchange.respond(status = 304) }
                val error =
                    assertThrows(WebDavException::class.java) {
                        runBlocking { client().read(tag) }
                    }
                assertEquals(WebDavProblem.SERVER, error.problem)
                assertNull(requests.single().ifNoneMatch)
            }
        }

    @Test
    fun `create and replace return trimmed etag or null when omitted`() =
        runBlocking {
            handler = { exchange, _ ->
                when (exchange.requestMethod) {
                    "MKCOL" -> exchange.respond(201)
                    "PUT" -> exchange.respond(201, headers = mapOf("ETag" to " \"created-1\" "))
                    else -> exchange.respond(405)
                }
            }
            assertEquals("\"created-1\"", client().create(WebDavBackup.encode(backup())))

            handler = { exchange, _ ->
                exchange.respond(204, headers = mapOf("ETag" to "\"replaced-2\""))
            }
            assertEquals("\"replaced-2\"", client().replace(WebDavBackup.encode(backup()), "\"created-1\""))

            handler = { exchange, _ -> exchange.respond(200) }
            assertNull(client().replace(WebDavBackup.encode(backup()), "\"replaced-2\""))
        }

    @Test
    fun `shared-pool client blocks redirects`() =
        runBlocking {
            val targetHit = AtomicBoolean(false)
            LoopbackHttpServer { ex ->
                targetHit.set(true)
                ex.respond(200)
            }.use { target ->
                handler = { exchange, _ ->
                    exchange.respond(302, headers = mapOf("Location" to target.url("/steal")))
                }
                val pooled = createWebDavHttpClient(createSharedOkHttpClient())
                val status =
                    pooled.executeCancellable(
                        Request
                            .Builder()
                            .url(server.url("/dav/"))
                            .header("Authorization", "Basic dXNlcjpwYXNz")
                            .get()
                            .build(),
                    ) { it.code }
                assertEquals(302, status)
                assertFalse(targetHit.get())
            }
        }
}
