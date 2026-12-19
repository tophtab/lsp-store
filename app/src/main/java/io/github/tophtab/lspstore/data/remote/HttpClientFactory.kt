package io.github.tophtab.lspstore.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.headers
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File

fun createJson(): Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    coerceInputValues = true
}

/** Shared compact JSON configuration for local storage and OpenAI-compatible payloads. */
fun createStorageJson(): Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/** Single shared base client so all Ktor engines, downloads and Coil reuse one pool and dispatcher. */
fun createSharedOkHttpClient(cacheDir: File? = null): OkHttpClient = OkHttpClient.Builder()
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 8 })
    .apply {
        if (cacheDir != null) {
            cache(Cache(File(cacheDir, "http_cache"), HTTP_CACHE_BYTES))
        }
    }
    .build()

private const val HTTP_CACHE_BYTES = 16L * 1024L * 1024L

/**
 * Reuses [base]'s connection pool and dispatcher while letting Ktor's own
 * redirect plugin decide whether redirects are followed (critical for WebDAV,
 * which disables redirects so Basic credentials cannot leak across hosts).
 */
internal fun OkHttpConfig.useSharedPool(base: OkHttpClient?) {
    if (base != null) {
        preconfigured = base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

private fun baseHttpClient(
    baseOkHttpClient: OkHttpClient?,
    expectSuccess: Boolean,
    connectMs: Long = 15_000,
    readMs: Long = 30_000,
    configure: HttpClientConfig<OkHttpConfig>.() -> Unit = {},
): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    this.expectSuccess = expectSuccess
    install(HttpTimeout) {
        connectTimeoutMillis = connectMs
        requestTimeoutMillis = readMs
        socketTimeoutMillis = readMs
    }
    configure()
}

fun createHttpClient(json: Json, baseOkHttpClient: OkHttpClient? = null): HttpClient =
    baseHttpClient(baseOkHttpClient, expectSuccess = true) {
        install(ContentNegotiation) { json(json) }
        defaultRequest {
            headers {
                append(HttpHeaders.UserAgent, USER_AGENT)
                append(HttpHeaders.Accept, "application/json")
            }
        }
    }

/** Translation transport: no JSON Accept or app User-Agent so Google's form endpoint works as expected. */
fun createTranslationHttpClient(
    json: Json = createJson(),
    baseOkHttpClient: OkHttpClient? = null,
): HttpClient = baseHttpClient(baseOkHttpClient, expectSuccess = true, readMs = 60_000) {
    install(ContentNegotiation) { json(json) }
}

/** Ranged APK probing: never throws on 4xx/5xx, short timeouts, no JSON. */
fun createProbeHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient =
    baseHttpClient(baseOkHttpClient, expectSuccess = false, connectMs = 8_000, readMs = 15_000) {
        defaultRequest {
            headers {
                append(HttpHeaders.UserAgent, USER_AGENT)
                append(HttpHeaders.Accept, "*/*")
            }
        }
    }

/** WebDAV transport: caller-driven status codes and no automatic redirects (protects Basic auth). */
fun createWebDavHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient =
    baseHttpClient(baseOkHttpClient, expectSuccess = false) {
        followRedirects = false
    }

/** OpenAI-compatible AI transport: long read budget for streaming-free completions. */
fun createAiHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient =
    baseHttpClient(baseOkHttpClient, expectSuccess = false, readMs = 120_000)

private const val USER_AGENT = "LSPStore/0.1 (+https://modules.lsposed.org/)"
