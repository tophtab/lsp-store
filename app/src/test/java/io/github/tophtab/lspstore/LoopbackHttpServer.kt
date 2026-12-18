package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal class LoopbackHttpServer(
    threaded: Boolean = false,
    handler: (HttpExchange) -> Unit,
) : AutoCloseable {
    private val executor: ExecutorService? = if (threaded) {
        Executors.newCachedThreadPool { r -> Thread(r, "test-http").apply { isDaemon = true } }
    } else {
        null
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        if (this@LoopbackHttpServer.executor != null) this.executor = this@LoopbackHttpServer.executor
        createContext("/") { exchange ->
            try {
                handler(exchange)
            } catch (_: Exception) {
                // Socket close / client cancellation.
            } finally {
                exchange.close()
            }
        }
        start()
    }

    val port: Int get() = server.address.port
    fun url(path: String = "/"): String = "http://127.0.0.1:$port$path"

    override fun close() {
        server.stop(0)
        executor?.shutdownNow()
    }
}

internal fun HttpExchange.respond(
    status: Int,
    body: ByteArray = ByteArray(0),
    contentType: String? = null,
    headers: Map<String, String> = emptyMap(),
) {
    contentType?.let { responseHeaders.add("Content-Type", it) }
    headers.forEach { (k, v) -> responseHeaders.add(k, v) }
    sendResponseHeaders(status, if (body.isEmpty()) -1L else body.size.toLong())
    if (body.isNotEmpty()) responseBody.use { it.write(body) }
}

internal fun HttpExchange.respondText(
    status: Int,
    body: String,
    contentType: String = "application/json",
    headers: Map<String, String> = emptyMap(),
) = respond(status, body.toByteArray(Charsets.UTF_8), contentType, headers)
