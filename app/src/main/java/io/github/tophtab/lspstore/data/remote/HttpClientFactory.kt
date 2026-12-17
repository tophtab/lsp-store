package io.github.tophtab.lspstore.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.headers
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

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
fun createSharedOkHttpClient(): OkHttpClient = OkHttpClient.Builder().build()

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

fun createHttpClient(json: Json, baseOkHttpClient: OkHttpClient? = null): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    expectSuccess = true

    install(ContentNegotiation) {
        json(json)
    }

    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }

    defaultRequest {
        headers {
            append(HttpHeaders.UserAgent, USER_AGENT)
            append(HttpHeaders.Accept, "application/json")
        }
    }
}

/**
 * Translation endpoints are not the module repository: no JSON Accept, no app
 * User-Agent. komi gives translation its own client for the same reason, so the
 * public Google endpoint sees a plain form request.
 */
fun createTranslationHttpClient(
    json: Json = createJson(),
    baseOkHttpClient: OkHttpClient? = null,
): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    expectSuccess = true

    // The other providers still decode JSON through ContentNegotiation; Google
    // reads its own body as text so the form request stays untouched.
    install(ContentNegotiation) {
        json(json)
    }

    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 60_000
        socketTimeoutMillis = 60_000
    }
}

/** Ranged APK probing: never throws on 4xx/5xx, short timeouts, no JSON. */
fun createProbeHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    expectSuccess = false

    install(HttpTimeout) {
        connectTimeoutMillis = 8_000
        requestTimeoutMillis = 15_000
        socketTimeoutMillis = 15_000
    }

    defaultRequest {
        headers {
            append(HttpHeaders.UserAgent, USER_AGENT)
            append(HttpHeaders.Accept, "*/*")
        }
    }
}

/**
 * WebDAV transport: the caller decides every status code and sends its own
 * Authorization header. This client therefore keeps `expectSuccess` off, has
 * no JSON content negotiation and no default `Accept`, so a 404 is data ("no
 * remote file yet") rather than an exception and no accept header confuses a
 * WebDAV server.
 */
fun createWebDavHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    expectSuccess = false
    // Requests attach Basic Authorization manually; never forward credentials
    // automatically across redirects (cross-host or HTTPS downgrade).
    followRedirects = false

    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }
}

/** OpenAI-compatible AI transport: long read budget for streaming-free completions. */
fun createAiHttpClient(baseOkHttpClient: OkHttpClient? = null): HttpClient = HttpClient(OkHttp) {
    engine { useSharedPool(baseOkHttpClient) }
    expectSuccess = false

    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 120_000
        socketTimeoutMillis = 120_000
    }
}

private const val USER_AGENT = "LSPStore/0.1 (+https://modules.lsposed.org/)"
