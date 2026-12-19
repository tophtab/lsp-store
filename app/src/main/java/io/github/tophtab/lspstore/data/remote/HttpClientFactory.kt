package io.github.tophtab.lspstore.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Non-2xx HTTP status surfaced as an [IOException] for localized error mapping. */
class HttpStatusException(
    val statusCode: Int,
    message: String = "HTTP $statusCode",
) : IOException(message)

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

/** Single shared base client so API calls, downloads and Coil reuse one pool and dispatcher. */
fun createSharedOkHttpClient(cacheDir: File? = null): OkHttpClient = OkHttpClient.Builder()
    // Allow HTTP/2 multiplexing to fetch paginated index pages without hitting OkHttp's default 5/host cap.
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 24 })
    .apply {
        if (cacheDir != null) {
            cache(Cache(File(cacheDir, "http_cache"), HTTP_CACHE_BYTES))
        }
    }
    .build()

private fun derivedClient(
    base: OkHttpClient?,
    connectMs: Long = 15_000L,
    readMs: Long = 30_000L,
    keepCache: Boolean = false,
    configure: OkHttpClient.Builder.() -> Unit = {},
): OkHttpClient = (base?.newBuilder() ?: OkHttpClient.Builder())
    .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
    .readTimeout(readMs, TimeUnit.MILLISECONDS)
    .callTimeout(readMs, TimeUnit.MILLISECONDS)
    .apply {
        if (!keepCache) cache(null)
        configure()
    }
    .build()

private fun OkHttpClient.Builder.defaultHeaders(accept: String) = addInterceptor { chain ->
    val original = chain.request()
    val builder = original.newBuilder()
    if (original.header("User-Agent") == null) builder.header("User-Agent", USER_AGENT)
    if (original.header("Accept") == null) builder.header("Accept", accept)
    chain.proceed(builder.build())
}

/** Repository API transport: keeps the shared HTTP disk cache and sends JSON defaults. */
fun createHttpClient(baseOkHttpClient: OkHttpClient? = null): OkHttpClient =
    derivedClient(baseOkHttpClient, keepCache = true) {
        defaultHeaders("application/json")
    }

/** Translation transport: no JSON Accept or app User-Agent so Google's form endpoint works as expected. */
fun createTranslationHttpClient(baseOkHttpClient: OkHttpClient? = null): OkHttpClient =
    derivedClient(baseOkHttpClient, readMs = 60_000L)

/** Ranged APK probing: short timeouts, no disk cache, wildcard Accept. */
fun createProbeHttpClient(baseOkHttpClient: OkHttpClient? = null): OkHttpClient =
    derivedClient(baseOkHttpClient, connectMs = 8_000L, readMs = 15_000L) {
        defaultHeaders("*/*")
    }

/** WebDAV transport: no disk cache and no automatic redirects (protects Basic auth). */
fun createWebDavHttpClient(baseOkHttpClient: OkHttpClient? = null): OkHttpClient =
    derivedClient(baseOkHttpClient) {
        followRedirects(false)
        followSslRedirects(false)
    }

/** OpenAI-compatible AI transport: long read budget for streaming-free completions. */
fun createAiHttpClient(baseOkHttpClient: OkHttpClient? = null): OkHttpClient =
    derivedClient(baseOkHttpClient, readMs = 120_000L)

/**
 * Executes [request] on [Dispatchers.IO] and cancels the underlying OkHttp call
 * immediately when the coroutine is cancelled, unblocking stalled reads too.
 */
suspend fun <T> OkHttpClient.executeCancellable(
    request: Request,
    block: (Response) -> T,
): T = withContext(Dispatchers.IO) {
    val call = newCall(request)
    val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
        if (cause != null) call.cancel()
    }
    try {
        runInterruptible { call.execute().use(block) }
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        throw error
    } finally {
        cancelHandle?.dispose()
    }
}

internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val HTTP_CACHE_BYTES = 16L * 1024L * 1024L
private const val USER_AGENT = "LSPStore/0.1 (+https://modules.lsposed.org/)"
