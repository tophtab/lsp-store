package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.probe.HttpRangeSource
import io.github.tophtab.lspstore.data.remote.createProbeHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HttpRangeSourceTest {
    private data class Reply(
        val status: Int = 206,
        val body: ByteArray = byteArrayOf(1, 2, 3, 4),
        val range: String? = "bytes 10-13/100",
        val length: Long = body.size.toLong(), // 0 selects chunked transport.
        val beforeBody: () -> Unit = {},
    )

    private fun server(reply: Reply) =
        LoopbackHttpServer(threaded = true) { exchange ->
            reply.range?.let { exchange.responseHeaders.add("Content-Range", it) }
            exchange.sendResponseHeaders(reply.status, reply.length)
            reply.beforeBody()
            exchange.responseBody.use { it.write(reply.body) }
        }

    private fun client(timeoutMs: Long = 2000) =
        OkHttpClient
            .Builder()
            .connectTimeout(1000, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

    @Test
    fun `valid fixed and chunked 206 bodies return exactly the requested interval`() =
        runBlocking {
            val client = client()
            for (length in listOf(4L, 0L)) {
                server(Reply(length = length)).use { srv ->
                    assertArrayEquals(byteArrayOf(1, 2, 3, 4), HttpRangeSource(client, allowHttp = true).read(srv.url("/app.apk"), 10, 13))
                }
            }
        }

    @Test
    fun `missing malformed shifted and impossible content ranges are rejected`() =
        runBlocking {
            val client = client()
            for (range in listOf(null, "garbage", "bytes 0-3/100", "bytes 10-12/100", "bytes 10-13/13", "bytes 10-13/999999999999999999999")) {
                server(Reply(range = range)).use { srv ->
                    assertNull("range=$range", HttpRangeSource(client, allowHttp = true).read(srv.url("/app.apk"), 10, 13))
                }
            }
        }

    @Test
    fun `short and oversized bodies are rejected including a large chunked response`() =
        runBlocking {
            val client = client()
            val replies =
                listOf(
                    Reply(body = ByteArray(5)),
                    Reply(body = ByteArray(4 * 1024 * 1024), length = 0),
                    Reply(body = byteArrayOf(1, 2), length = 0),
                )
            for (reply in replies) {
                server(reply).use { srv ->
                    assertNull(HttpRangeSource(client, allowHttp = true).read(srv.url("/app.apk"), 10, 13))
                }
            }
        }

    @Test
    fun `ignored ranges accept only an exact bounded whole file`() =
        runBlocking {
            val client = client()
            server(Reply(status = 200, range = null)).use { srv ->
                val url = srv.url("/app.apk")
                val source = HttpRangeSource(client, allowHttp = true)
                assertArrayEquals(byteArrayOf(1, 2, 3, 4), source.read(url, 0, 3))
                assertNull(source.read(url, 0, 1))
                assertNull(source.read(url, 10, 13))
                assertNull(source.read(url, -1, 3))
                assertNull(source.read(url, 3, 2))
                assertNull(source.read(url, 0, 8L * 1024 * 1024))
            }
        }

    @Test
    fun `a stalled response times out and returns a probe miss`() =
        runBlocking {
            val release = CountDownLatch(1)
            server(Reply(beforeBody = { release.await(5, TimeUnit.SECONDS) })).use { srv ->
                try {
                    val client = client(200)
                    assertNull(withTimeout(3000) { HttpRangeSource(client, allowHttp = true).read(srv.url("/app.apk"), 10, 13) })
                } finally {
                    release.countDown()
                }
            }
        }

    @Test
    fun `parent cancellation is propagated while reading a stalled body`() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            server(
                Reply(beforeBody = {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }),
            ).use { srv ->
                try {
                    val client = client()
                    val read = async(Dispatchers.IO) { HttpRangeSource(client, allowHttp = true).read(srv.url("/app.apk"), 10, 13) }
                    assertTrue(entered.await(2, TimeUnit.SECONDS))
                    read.cancelAndJoin()
                    assertThrows(CancellationException::class.java) { runBlocking { read.await() } }
                    Unit
                } finally {
                    release.countDown()
                }
            }
        }

    @Test
    fun `cleartext urls and ssl downgrade redirects are rejected while https redirects succeed`() =
        runBlocking {
            val httpHits = AtomicInteger(0)
            LoopbackHttpServer { ex ->
                httpHits.incrementAndGet()
                ex.respond(206, byteArrayOf(1, 2, 3, 4), headers = mapOf("Content-Range" to "bytes 10-13/100"))
            }.use { httpServer ->
                val probeClient = createProbeHttpClient()
                assertFalse(probeClient.followSslRedirects)
                assertEquals(4_000, probeClient.connectTimeoutMillis)
                assertEquals(8_000, probeClient.readTimeoutMillis)
                assertEquals(8_000, probeClient.callTimeoutMillis)
                assertNull(HttpRangeSource(probeClient).read(httpServer.url("/app.apk"), 10, 13))
                assertEquals(0, httpHits.get())

                lateinit var httpsServer: LoopbackHttpsServer
                httpsServer =
                    LoopbackHttpsServer { ex ->
                        when (ex.requestURI.path) {
                            "/downgrade" -> ex.respond(302, headers = mapOf("Location" to httpServer.url("/app.apk")))
                            "/cdn" -> ex.respond(302, headers = mapOf("Location" to httpsServer.url("/app.apk")))
                            "/app.apk" -> ex.respond(206, byteArrayOf(1, 2, 3, 4), headers = mapOf("Content-Range" to "bytes 10-13/100"))
                            else -> ex.respond(404)
                        }
                    }
                httpsServer.use {
                    val trustedProbe = httpsServer.trustOn(probeClient)
                    try {
                        val source = HttpRangeSource(trustedProbe)
                        assertNull(source.read(httpsServer.url("/downgrade"), 10, 13))
                        assertEquals(0, httpHits.get())
                        assertArrayEquals(byteArrayOf(1, 2, 3, 4), source.read(httpsServer.url("/cdn"), 10, 13))
                    } finally {
                        trustedProbe.dispatcher.executorService.shutdown()
                        trustedProbe.connectionPool.evictAll()
                    }
                }
            }
        }
}
