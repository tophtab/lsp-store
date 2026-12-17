package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.webdav.KtorWebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavEndpoint
import io.github.tophtab.lspstore.data.webdav.WebDavException
import io.github.tophtab.lspstore.data.webdav.WebDavProblem
import io.github.tophtab.lspstore.data.webdav.WebDavRead
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Transport behaviour against a real HTTP server: fixed paths, Basic auth,
 * conditional writes and every status mapping the coordinator depends on.
 * `allowHttp` exists only because the JDK fixture cannot serve TLS.
 */
class WebDavClientTest {

    private lateinit var server: HttpServer
    private lateinit var http: HttpClient
    private val requests = Collections.synchronizedList(mutableListOf<Recorded>())
    private var handler: (HttpExchange, ByteArray) -> Unit = { exchange, _ ->
        exchange.respond(404)
    }

    private data class Recorded(
        val method: String,
        val path: String,
        val authorization: String?,
        val ifNoneMatch: String?,
        val ifMatch: String?,
        val body: ByteArray,
    )

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.use { it.readBytes() }
            requests += Recorded(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                authorization = exchange.requestHeaders.getFirst("Authorization"),
                ifNoneMatch = exchange.requestHeaders.getFirst("If-None-Match"),
                ifMatch = exchange.requestHeaders.getFirst("If-Match"),
                body = body,
            )
            runCatching { handler(exchange, body) }
                .onFailure { runCatching { exchange.close() } }
        }
        server.start()
        http = createWebDavHttpClient()
    }

    @After
    fun tearDown() {
        http.close()
        server.stop(0)
    }

    private fun client(basePath: String = "/dav/"): WebDavClient = KtorWebDavClient(
        endpoint = WebDavEndpoint(
            baseUrl = "http://127.0.0.1:${server.address.port}$basePath",
            username = "user",
            password = "app-password",
        ),
        httpClient = http,
        allowHttp = true,
    )

    private fun backup() = WebDavBackup(
        schemaVersion = WebDavBackup.SCHEMA_VERSION,
        exportedAt = 1_700_000_000_000L,
        library = LibraryBackup(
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
    fun `create makes only the app collection then puts when absent`() {
        handler = { exchange, _ ->
            when (exchange.requestMethod) {
                "MKCOL" -> exchange.respond(201)
                "PUT" -> exchange.respond(201)
                else -> exchange.respond(405)
            }
        }

        runBlocking { client().create(WebDavBackup.encode(backup())) }

        assertEquals(listOf("MKCOL", "PUT"), requests.map { it.method })
        assertEquals("/dav/LSP-Store/", requests[0].path)
        assertEquals("/dav/LSP-Store/lsp-store-backup.json", requests[1].path)
        assertEquals("*", requests[1].ifNoneMatch)
        assertEquals(backup(), WebDavBackup.decode(requests[1].body.toString(Charsets.UTF_8)))
    }

    @Test
    fun `an existing collection answering 405 does not fail the create`() {
        handler = { exchange, _ ->
            when (exchange.requestMethod) {
                "MKCOL" -> exchange.respond(405)
                "PUT" -> exchange.respond(201)
                else -> exchange.respond(405)
            }
        }

        runBlocking { client().create(WebDavBackup.encode(backup())) }

        assertEquals(listOf("MKCOL", "PUT"), requests.map { it.method })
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
        val error = assertThrows(WebDavException::class.java) {
            runBlocking { client().replace(WebDavBackup.encode(backup()), " ") }
        }
        assertEquals(WebDavProblem.SERVER, error.problem)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `status codes map to stable problems`() {
        val cases = listOf(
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
            val error = assertThrows("status $status", WebDavException::class.java) {
                runBlocking { client().read() }
            }
            assertEquals("status $status", problem, error.problem)
        }
    }

    @Test
    fun `a precondition failure on replace is a conflict`() {
        handler = { exchange, _ -> exchange.respond(412) }

        val error = assertThrows(WebDavException::class.java) {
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

        val error = assertThrows(WebDavException::class.java) {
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

        val error = assertThrows(WebDavException::class.java) {
            runBlocking { client().read() }
        }
        assertEquals(WebDavProblem.TOO_LARGE, error.problem)
    }

    @Test
    fun `malformed and future documents are terminal`() {
        handler = { exchange, _ -> exchange.respond(200, "not a backup".toByteArray()) }
        var error = assertThrows(WebDavException::class.java) {
            runBlocking { client().read() }
        }
        assertEquals(WebDavProblem.MALFORMED, error.problem)

        handler = { exchange, _ ->
            exchange.respond(
                200,
                WebDavBackup.encode(backup().copy(schemaVersion = WebDavBackup.SCHEMA_VERSION + 1))
                    .toByteArray(),
            )
        }
        error = assertThrows(WebDavException::class.java) {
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
            val error = assertThrows("url $raw", WebDavException::class.java) {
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
    fun `create accepts 204 No Content on MKCOL and shared-pool client blocks redirects`() = runBlocking {
        handler = { exchange, _ ->
            exchange.respond(if (exchange.requestMethod == "MKCOL") 204 else 201)
        }
        client().create("{}")

        val targetHit = AtomicBoolean(false)
        val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> targetHit.set(true); ex.respond(200) }
            start()
        }
        handler = { exchange, _ ->
            exchange.respond(302, headers = mapOf("Location" to "http://127.0.0.1:${target.address.port}/steal"))
        }
        val pooled = createWebDavHttpClient(createSharedOkHttpClient())
        try {
            val response = pooled.get("http://127.0.0.1:${server.address.port}/dav/") {
                header(HttpHeaders.Authorization, "Basic dXNlcjpwYXNz")
            }
            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse(targetHit.get())
        } finally {
            pooled.close()
            target.stop(0)
        }
    }

    private fun HttpExchange.respond(
        status: Int,
        body: ByteArray = ByteArray(0),
        headers: Map<String, String> = emptyMap(),
    ) {
        headers.forEach { (name, value) -> responseHeaders.add(name, value) }
        if (body.isEmpty()) {
            sendResponseHeaders(status, -1)
            responseBody.close()
        } else {
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(status, body.size.toLong())
            responseBody.use { it.write(body) }
        }
    }
}
