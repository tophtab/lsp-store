package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadRetry
import io.github.tophtab.lspstore.data.install.contentRangeStart
import io.github.tophtab.lspstore.data.install.contentRangeTotal
import io.github.tophtab.lspstore.data.install.fetchResumable
import io.github.tophtab.lspstore.data.install.resumeOffset
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The store resumes APK downloads with `Range`, both after an explicit pause and
 * after a transfer dies mid-stream. These tests cover the cases that used to end
 * in a bare "HTTP 416" error (a partial file that already covers the asset, a
 * server that refuses the range, a 206 for the wrong slice) and the retry path
 * that a dropped Wi-Fi connection now takes: the next request asks only for the
 * tail that never arrived.
 */
class ResumableFetchTest {
    private val client = OkHttpClient()

    private val payload = ByteArray(250) { (it % 251).toByte() }

    /** Retries without waiting; the policy's timing is tested separately. */
    private val fastRetry = DownloadRetry(sleep = {})

    private data class Response(
        val code: Int,
        val body: ByteArray? = null,
        val headers: Map<String, String> = emptyMap(),
        /** Advertise the full body but write only this many bytes, then close. */
        val truncateAt: Int? = null,
        /** Hold the body after flushing headers, simulating a stalled transfer. */
        val beforeBody: (() -> Unit)? = null,
    )

    /** Loopback HTTP server wrapper recording the `Range` header of every request. */
    private class TestServer(
        private val handler: (String?) -> Response,
    ) : AutoCloseable {
        val ranges = CopyOnWriteArrayList<String?>()
        private val server =
            LoopbackHttpServer(threaded = true) { exchange ->
                val range = exchange.requestHeaders.getFirst("Range")?.trim()
                ranges += range
                val response = handler(range)
                val body = response.body
                if (body != null && (response.truncateAt != null || response.beforeBody != null)) {
                    val slice = response.truncateAt?.let { body.copyOf(it.coerceAtMost(body.size)) } ?: body
                    exchange.respondTruncated(
                        status = response.code,
                        body = slice,
                        advertisedLength = body.size.toLong(),
                        headers = response.headers,
                        beforeBody = response.beforeBody ?: {},
                    )
                } else {
                    exchange.respond(
                        status = response.code,
                        body = body ?: ByteArray(0),
                        headers = response.headers,
                    )
                }
            }

        val url: String
            get() = server.url("/module.apk")

        override fun close() = server.close()
    }

    private fun tempFile(
        name: String,
        prefix: ByteArray = ByteArray(0),
    ): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "fetch-${System.nanoTime()}")
        dir.mkdirs()
        return File(dir, name).apply { writeBytes(prefix) }
    }

    private suspend fun download(
        server: TestServer,
        target: File,
        expectedSize: Long = payload.size.toLong(),
        retry: DownloadRetry = fastRetry,
    ): Pair<Long, List<Pair<Long, Long>>> {
        val progress = mutableListOf<Pair<Long, Long>>()
        val serverSize =
            fetchResumable(
                client = client,
                url = server.url,
                target = target,
                resumeFrom = target.length(),
                expectedSize = expectedSize,
                onProgress = { downloaded, total -> progress += downloaded to total },
                retry = retry,
                allowHttp = true,
            )
        return serverSize to progress
    }

    @Test
    fun resumesFromPartialFileWhenServerHonoursTheRange() =
        runBlocking {
            TestServer { range ->
                if (range == "bytes=100-") {
                    Response(
                        206,
                        payload.copyOfRange(100, payload.size),
                        mapOf("Content-Range" to "bytes 100-249/250"),
                    )
                } else {
                    Response(200, payload)
                }
            }.use { server ->
                val target = tempFile("resume.apk", payload.copyOfRange(0, 100))
                val (serverSize, progress) = download(server, target)

                assertArrayEquals(payload, target.readBytes())
                assertEquals(listOf<String?>("bytes=100-"), server.ranges)
                assertEquals(100L to 250L, progress.first())
                assertEquals(250L to 250L, progress.last())
                // The Content-Range total, not the size we passed in.
                assertEquals(250L, serverSize)
            }
        }

    @Test
    fun completePartialFileIsNotResumedWithAnEmptyRange() =
        runBlocking {
            TestServer { range ->
                if (range != null) {
                    Response(416, null, mapOf("Content-Range" to "bytes */250"))
                } else {
                    Response(200, payload)
                }
            }.use { server ->
                // A pause that landed after the last write leaves a file at full size.
                val target = tempFile("complete.apk", payload)
                download(server, target)

                assertArrayEquals(payload, target.readBytes())
                assertEquals(listOf<String?>(null), server.ranges)
            }
        }

    @Test
    fun invalidRangeResponsesFallBackToFreshRequest() =
        runBlocking {
            val badRangeReplies =
                listOf(
                    Response(416),
                    Response(206, payload, mapOf("Content-Range" to "bytes 0-249/250")),
                    Response(206, payload),
                )
            for ((index, badReply) in badRangeReplies.withIndex()) {
                TestServer { range -> if (range != null) badReply else Response(200, payload) }.use { server ->
                    val target = tempFile("fallback-$index.apk", payload.copyOfRange(0, 100))
                    download(server, target)
                    assertArrayEquals(payload, target.readBytes())
                    assertEquals(listOf("bytes=100-", null), server.ranges)
                }
            }
        }

    @Test
    fun ignoredRangeTruncatesThePartialFile() =
        runBlocking {
            TestServer { _ -> Response(200, payload) }.use { server ->
                val target = tempFile("ignored.apk", payload.copyOfRange(0, 100))
                val (serverSize, _) = download(server, target)

                assertArrayEquals(payload, target.readBytes())
                assertEquals(250L, serverSize)
            }
        }

    @Test
    fun droppedConnectionResumesUsingServerSizeEvenWhenTheIndexSizeIsStale() =
        runBlocking {
            TestServer { range ->
                if (range == "bytes=100-") {
                    Response(
                        206,
                        payload.copyOfRange(100, payload.size),
                        mapOf("Content-Range" to "bytes 100-249/250"),
                    )
                } else {
                    // The Wi-Fi drops after 100 of the 250 advertised bytes.
                    Response(200, payload, truncateAt = 100)
                }
            }.use { server ->
                val target = tempFile("dropped.apk")
                // The server's size must replace a stale index size before retrying,
                // otherwise the 100-byte partial file would incorrectly look complete.
                val (serverSize, progress) = download(server, target, expectedSize = 50L)

                assertArrayEquals(payload, target.readBytes())
                assertEquals(listOf(null, "bytes=100-"), server.ranges)
                // The retry reports the bytes already on disk instead of restarting
                // the progress bar at zero.
                assertTrue(progress.contains(100L to 250L))
                assertEquals(250L to 250L, progress.last())
                assertEquals(250L, serverSize)
            }
        }

    @Test
    fun cancellationStopsWritingAndDoesNotReportCompletion() =
        runBlocking {
            TestServer { Response(200, payload) }.use { server ->
                val target = tempFile("cancelled.apk")
                var completed = false
                val transfer =
                    launch(Dispatchers.IO) {
                        val transferContext = currentCoroutineContext()
                        fetchResumable(
                            client = client,
                            url = server.url,
                            target = target,
                            resumeFrom = 0L,
                            expectedSize = payload.size.toLong(),
                            onProgress = { _, _ -> transferContext.cancel() },
                            retry = fastRetry,
                            allowHttp = true,
                        )
                        completed = true
                    }
                transfer.join()

                assertTrue(transfer.isCancelled)
                assertEquals(false, completed)
                assertEquals(0L, target.length())
                assertEquals(1, server.ranges.size)
            }
        }

    @Test
    fun cancellationInterruptsAStalledResponseBody() =
        runBlocking {
            val releaseBody = CountDownLatch(1)
            val startedReading = CompletableDeferred<Unit>()
            TestServer {
                Response(200, payload, beforeBody = { releaseBody.await(5, TimeUnit.SECONDS) })
            }.use { server ->
                val target = tempFile("stalled.apk")
                val transfer =
                    launch(Dispatchers.IO) {
                        fetchResumable(
                            client = client,
                            url = server.url,
                            target = target,
                            resumeFrom = 0L,
                            expectedSize = payload.size.toLong(),
                            onProgress = { _, _ -> startedReading.complete(Unit) },
                            retry = fastRetry,
                            allowHttp = true,
                        )
                    }
                try {
                    withTimeout(2_000L) {
                        startedReading.await()
                        transfer.cancelAndJoin()
                    }
                    assertEquals(0L, target.length())
                    assertEquals(1, server.ranges.size)
                } finally {
                    transfer.cancel()
                    releaseBody.countDown()
                }
            }
        }

    @Test
    fun serverErrorIsRetried() =
        runBlocking {
            val calls = AtomicInteger()
            TestServer {
                if (calls.getAndIncrement() < 2) Response(503) else Response(200, payload)
            }.use { server ->
                val target = tempFile("retry.apk")
                download(server, target)

                assertArrayEquals(payload, target.readBytes())
                assertEquals(3, server.ranges.size)
            }
        }

    @Test
    fun clientErrorIsNotRetried() =
        runBlocking {
            TestServer { Response(404) }.use { server ->
                val target = tempFile("gone.apk")
                val error =
                    assertThrows(HttpStatusException::class.java) {
                        runBlocking { download(server, target) }
                    }

                assertEquals(404, error.statusCode)
                assertEquals(1, server.ranges.size)
            }
        }

    @Test
    fun retriesStopAtTheAttemptLimitAndKeepThePartialFile() =
        runBlocking {
            TestServer { range ->
                val start =
                    range
                        ?.substringAfter("bytes=")
                        ?.substringBefore('-')
                        ?.toIntOrNull() ?: 0
                if (start == 0) {
                    Response(200, payload, truncateAt = 100)
                } else {
                    // Each resume gets 25 more bytes and then the connection dies.
                    Response(
                        206,
                        payload.copyOfRange(start, payload.size),
                        mapOf("Content-Range" to "bytes $start-249/250"),
                        truncateAt = 25,
                    )
                }
            }.use { server ->
                val target = tempFile("exhausted.apk")
                assertThrows(IOException::class.java) {
                    runBlocking { download(server, target) }
                }

                // Four attempts: the initial one plus three retries.
                assertEquals(4, server.ranges.size)
                assertEquals(
                    listOf(null, "bytes=100-", "bytes=125-", "bytes=150-"),
                    server.ranges,
                )
                // The bytes are kept for the user's next attempt instead of being
                // thrown away, so that retry only fetches the missing tail.
                assertEquals(175L, target.length())
            }
        }

    @Test
    fun resumeOffsetRefusesFilesThatCoverTheAsset() {
        assertEquals(100L, resumeOffset(100, 250))
        assertEquals(0L, resumeOffset(250, 250))
        assertEquals(0L, resumeOffset(400, 250))
        assertEquals(0L, resumeOffset(0, 250))
        // Unknown size: keep resuming, the server decides.
        assertEquals(100L, resumeOffset(100, 0))
    }

    @Test
    fun contentRangeTotalParsesHeaders() {
        assertEquals(1000L, contentRangeTotal("bytes 100-999/1000"))
        assertEquals(200L, contentRangeTotal("BYTES 100-199/200"))
        assertEquals(1L, contentRangeTotal("bytes 0-0/1"))
        // Unsatisfiable ranges still carry the real total.
        assertEquals(1000L, contentRangeTotal("bytes */1000"))
        assertNull(contentRangeTotal(null))
        assertNull(contentRangeTotal(""))
    }

    @Test
    fun contentRangeStartParsesHeaders() {
        assertEquals(100L, contentRangeStart("bytes 100-999/1000"))
        assertEquals(100L, contentRangeStart("Bytes 100-199/200"))
        assertEquals(0L, contentRangeStart("bytes 0-0/1"))
        assertNull(contentRangeStart("bytes */1000"))
        assertNull(contentRangeStart(null))
        assertNull(contentRangeStart(""))
    }

    @Test
    fun htmlResponseFailsImmediatelyWithoutRetry() {
        val html = "<html><body>rate limited</body></html>".toByteArray()
        TestServer {
            Response(200, html, mapOf("Content-Type" to "text/html; charset=utf-8"))
        }.use { server ->
            val target = tempFile("html.apk")
            assertThrows(IOException::class.java) {
                runBlocking { download(server, target) }
            }
            assertEquals(1, server.ranges.size)
        }
    }

    @Test
    fun cleartextUrlIsRejectedImmediatelyWithoutContactingServer() {
        TestServer { Response(200, payload) }.use { server ->
            val target = tempFile("cleartext.apk")
            assertThrows(IOException::class.java) {
                runBlocking {
                    fetchResumable(
                        client = client,
                        url = server.url,
                        target = target,
                        resumeFrom = 0L,
                        expectedSize = payload.size.toLong(),
                        onProgress = { _, _ -> },
                        retry = fastRetry,
                    )
                }
            }
            assertEquals(0, server.ranges.size)
            assertEquals(0L, target.length())
        }
    }

    @Test
    fun httpsToHttpRedirectIsBlockedWhileHttpsToHttpsRedirectSucceeds() =
        runBlocking {
            val httpHits = AtomicInteger(0)
            LoopbackHttpServer { ex ->
                httpHits.incrementAndGet()
                ex.respond(200, payload)
            }.use { httpServer ->
                lateinit var httpsServer: LoopbackHttpsServer
                httpsServer =
                    LoopbackHttpsServer { ex ->
                        when (ex.requestURI.path) {
                            "/downgrade" -> ex.respond(302, headers = mapOf("Location" to httpServer.url("/asset.apk")))
                            "/cdn-redirect" -> ex.respond(302, headers = mapOf("Location" to httpsServer.url("/asset.apk")))
                            "/asset.apk" -> ex.respond(200, payload)
                            else -> ex.respond(404)
                        }
                    }
                httpsServer.use {
                    val downloadClient = httpsServer.trustOn(createSharedOkHttpClient())
                    try {
                        val downgradedTarget = tempFile("downgraded.apk")
                        val error =
                            assertThrows(HttpStatusException::class.java) {
                                runBlocking {
                                    fetchResumable(
                                        client = downloadClient,
                                        url = httpsServer.url("/downgrade"),
                                        target = downgradedTarget,
                                        resumeFrom = 0L,
                                        expectedSize = payload.size.toLong(),
                                        onProgress = { _, _ -> },
                                        retry = fastRetry,
                                    )
                                }
                            }
                        assertEquals(302, error.statusCode)
                        assertEquals(0, httpHits.get())

                        val okTarget = tempFile("redirected.apk")
                        val total =
                            fetchResumable(
                                client = downloadClient,
                                url = httpsServer.url("/cdn-redirect"),
                                target = okTarget,
                                resumeFrom = 0L,
                                expectedSize = payload.size.toLong(),
                                onProgress = { _, _ -> },
                                retry = fastRetry,
                            )
                        assertEquals(payload.size.toLong(), total)
                        assertArrayEquals(payload, okTarget.readBytes())
                    } finally {
                        downloadClient.dispatcher.executorService.shutdown()
                        downloadClient.connectionPool.evictAll()
                    }
                }
            }
        }
}
