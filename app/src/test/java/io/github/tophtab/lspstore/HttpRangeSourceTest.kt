package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.probe.HttpRangeSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class HttpRangeSourceTest {
    private data class Reply(
        val status: Int = 206,
        val body: ByteArray = byteArrayOf(1, 2, 3, 4),
        val range: String? = "bytes 10-13/100",
        val length: Long = body.size.toLong(), // 0 selects chunked transport.
        val beforeBody: () -> Unit = {},
    )

    private fun server(reply: Reply) = LoopbackHttpServer(threaded = true) { exchange ->
        reply.range?.let { exchange.responseHeaders.add("Content-Range", it) }
        exchange.sendResponseHeaders(reply.status, reply.length)
        reply.beforeBody()
        exchange.responseBody.use { it.write(reply.body) }
    }

    private fun client(timeoutMs: Long = 2000) = HttpClient(OkHttp) {
        install(HttpTimeout) {
            connectTimeoutMillis = 1000
            socketTimeoutMillis = timeoutMs
            requestTimeoutMillis = timeoutMs
        }
    }

    @Test
    fun `valid fixed and chunked 206 bodies return exactly the requested interval`() = runBlocking {
        client().use { client ->
            for (length in listOf(4L, 0L)) {
                server(Reply(length = length)).use { srv ->
                    assertArrayEquals(byteArrayOf(1, 2, 3, 4), HttpRangeSource(client).read(srv.url("/app.apk"), 10, 13))
                }
            }
        }
    }

    @Test
    fun `missing malformed shifted and impossible content ranges are rejected`() = runBlocking {
        client().use { client ->
            for (range in listOf(null, "garbage", "bytes 0-3/100", "bytes 10-12/100", "bytes 10-13/13", "bytes 10-13/999999999999999999999")) {
                server(Reply(range = range)).use { srv ->
                    assertNull("range=$range", HttpRangeSource(client).read(srv.url("/app.apk"), 10, 13))
                }
            }
        }
    }

    @Test
    fun `short and oversized bodies are rejected including a large chunked response`() = runBlocking {
        client().use { client ->
            val replies = listOf(
                Reply(body = ByteArray(5)),
                Reply(body = ByteArray(4 * 1024 * 1024), length = 0),
                Reply(body = byteArrayOf(1, 2), length = 0),
            )
            for (reply in replies) server(reply).use { srv ->
                assertNull(HttpRangeSource(client).read(srv.url("/app.apk"), 10, 13))
            }
        }
    }

    @Test
    fun `ignored ranges accept only an exact bounded whole file`() = runBlocking {
        client().use { client ->
            server(Reply(status = 200, range = null)).use { srv ->
                val url = srv.url("/app.apk")
                val source = HttpRangeSource(client)
                assertArrayEquals(byteArrayOf(1, 2, 3, 4), source.read(url, 0, 3))
                assertNull(source.read(url, 0, 1))
                assertNull(source.read(url, 10, 13))
                assertNull(source.read(url, -1, 3))
                assertNull(source.read(url, 3, 2))
                assertNull(source.read(url, 0, 8L * 1024 * 1024))
            }
        }
    }

    @Test
    fun `a stalled response times out and returns a probe miss`() = runBlocking {
        val release = CountDownLatch(1)
        server(Reply(beforeBody = { release.await(5, TimeUnit.SECONDS) })).use { srv ->
            try {
                client(200).use { client ->
                    assertNull(withTimeout(3000) { HttpRangeSource(client).read(srv.url("/app.apk"), 10, 13) })
                }
            } finally { release.countDown() }
        }
    }

    @Test
    fun `parent cancellation is propagated while reading a stalled body`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        server(Reply(beforeBody = { entered.countDown(); release.await(5, TimeUnit.SECONDS) })).use { srv ->
            try {
                client().use { client ->
                    val read = async(Dispatchers.IO) { HttpRangeSource(client).read(srv.url("/app.apk"), 10, 13) }
                    assertTrue(entered.await(2, TimeUnit.SECONDS))
                    read.cancelAndJoin()
                    assertThrows(CancellationException::class.java) { runBlocking { read.await() } }
                    Unit
                }
            } finally { release.countDown() }
        }
    }
}
