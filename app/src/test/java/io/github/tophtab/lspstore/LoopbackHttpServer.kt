package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal class LoopbackHttpServer(
    threaded: Boolean = false,
    handler: (HttpExchange) -> Unit,
) : AutoCloseable {
    private val executor: ExecutorService? =
        if (threaded) {
            Executors.newCachedThreadPool { r -> Thread(r, "test-http").apply { isDaemon = true } }
        } else {
            null
        }
    private val server: HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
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

internal class LoopbackHttpsServer(
    handler: (HttpExchange) -> Unit,
) : AutoCloseable {
    private val server: HttpsServer =
        HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(LoopbackTls.sslContext)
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

    fun url(path: String = "/"): String = "https://127.0.0.1:$port$path"

    fun trustOn(client: OkHttpClient): OkHttpClient =
        client
            .newBuilder()
            .sslSocketFactory(LoopbackTls.sslContext.socketFactory, LoopbackTls.trustManager)
            .build()

    override fun close() {
        server.stop(0)
    }
}

private object LoopbackTls {
    private val bundle: Pair<SSLContext, X509TrustManager> by lazy {
        val keystoreFile = File.createTempFile("lspstore-loopback-", ".p12").apply { delete() }
        try {
            val password = "changeit"
            val keytool =
                File(System.getProperty("java.home"), "bin/keytool")
                    .takeIf { it.exists() }
                    ?.absolutePath ?: "keytool"
            val process =
                ProcessBuilder(
                    keytool,
                    "-genkeypair",
                    "-alias",
                    "loopback",
                    "-keyalg",
                    "RSA",
                    "-keysize",
                    "2048",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    keystoreFile.absolutePath,
                    "-storepass",
                    password,
                    "-keypass",
                    password,
                    "-dname",
                    "CN=127.0.0.1",
                    "-ext",
                    "SAN=ip:127.0.0.1",
                    "-validity",
                    "1",
                ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "keytool failed: $output" }

            val keyStore =
                KeyStore.getInstance("PKCS12").apply {
                    keystoreFile.inputStream().use { load(it, password.toCharArray()) }
                }
            val kmf =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                    init(keyStore, password.toCharArray())
                }
            val tmf =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                    init(keyStore)
                }
            val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val sslContext =
                SSLContext.getInstance("TLS").apply {
                    init(kmf.keyManagers, arrayOf(trustManager), null)
                }
            sslContext to trustManager
        } finally {
            keystoreFile.delete()
        }
    }

    val sslContext: SSLContext get() = bundle.first
    val trustManager: X509TrustManager get() = bundle.second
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

internal fun HttpExchange.respondTruncated(
    status: Int,
    body: ByteArray,
    advertisedLength: Long = body.size.toLong(),
    contentType: String? = null,
    headers: Map<String, String> = emptyMap(),
    beforeBody: () -> Unit = {},
) {
    contentType?.let { responseHeaders.add("Content-Type", it) }
    headers.forEach { (k, v) -> responseHeaders.add(k, v) }
    responseHeaders.add("Connection", "close")
    sendResponseHeaders(status, advertisedLength)
    responseBody.flush()
    beforeBody()
    if (body.isNotEmpty()) {
        responseBody.write(body)
        responseBody.flush()
    }
}
