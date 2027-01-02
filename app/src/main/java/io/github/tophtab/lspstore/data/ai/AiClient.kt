package io.github.tophtab.lspstore.data.ai

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import io.github.tophtab.lspstore.data.remote.JSON_MEDIA_TYPE
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createStorageJson
import io.github.tophtab.lspstore.data.remote.executeCancellable
import io.github.tophtab.lspstore.data.webdav.AndroidWebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.CredentialStore
import io.github.tophtab.lspstore.data.webdav.decryptSecret
import io.github.tophtab.lspstore.data.webdav.encryptSecret
import io.github.tophtab.lspstore.data.webdav.isLegacyPlaintextSecret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.cancellation.CancellationException

/**
 * Where the AI settings live: a SharedPreferences file, edited from the
 * AI settings page. The API key is encrypted at rest via [CredentialStore]
 * and never leaves the device except to the configured endpoint.
 */
class AiConfigStore internal constructor(
    private val prefsProvider: () -> SharedPreferences,
    scope: CoroutineScope? = null,
    private val credentials: CredentialStore = AndroidWebDavCredentialStore(),
) {
    constructor(
        context: Context,
        scope: CoroutineScope? = null,
        credentials: CredentialStore = AndroidWebDavCredentialStore(),
    ) : this(
        prefsProvider = { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) },
        scope = scope,
        credentials = credentials,
    )

    private val prefs by lazy { prefsProvider() }
    private val configState = MutableStateFlow(DEFAULT_CONFIG)
    val configFlow: StateFlow<Config> = configState.asStateFlow()

    init {
        scope?.launch(Dispatchers.IO) {
            configState.compareAndSet(DEFAULT_CONFIG, readConfig())
        }
    }

    data class Config(
        val baseUrl: String,
        val model: String,
        val key: String,
        val enabled: Boolean = true,
    ) {
        val configured: Boolean get() = baseUrl.isNotBlank() && key.isNotBlank()
        val ready: Boolean get() = enabled && configured
    }

    private fun readConfig(): Config {
        val rawKey = prefs.getString(KEY_KEY, null).orEmpty().trim()
        val key =
            if (isLegacyPlaintextSecret(rawKey)) {
                runCatching { credentials.encryptSecret(rawKey) }
                    .onSuccess { encrypted -> prefs.edit { putString(KEY_KEY, encrypted) } }
                rawKey
            } else {
                credentials.decryptSecret(rawKey)
            }
        val enabled =
            if (prefs.contains(KEY_ENABLED)) {
                prefs.getBoolean(KEY_ENABLED, false)
            } else {
                key.isNotBlank()
            }
        return Config(
            baseUrl = prefs.getString(KEY_BASE, null)?.takeIf { it.isNotBlank() }?.let(::normalizeBaseUrl) ?: DEFAULT_BASE,
            model = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL,
            key = key,
            enabled = enabled,
        )
    }

    fun load(): Config = readConfig().also { configState.value = it }

    fun setEnabled(enabled: Boolean) {
        val updated = readConfig().copy(enabled = enabled)
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
        configState.value = updated
    }

    fun save(config: Config) {
        val normalized =
            Config(
                baseUrl = normalizeBaseUrl(config.baseUrl),
                model = config.model.trim(),
                key = config.key.trim(),
                enabled = config.enabled,
            )
        val storedKey = credentials.encryptSecret(normalized.key)
        prefs.edit {
            putString(KEY_BASE, normalized.baseUrl)
            putString(KEY_MODEL, normalized.model)
            putString(KEY_KEY, storedKey)
            putBoolean(KEY_ENABLED, normalized.enabled)
        }
        configState.value = normalized
    }

    companion object {
        const val PREFS = "starry_ai"
        const val KEY_KEY = "ds_key"
        const val KEY_MODEL = "ds_model"
        const val KEY_BASE = "ds_base"
        const val KEY_ENABLED = "ds_enabled"
        const val DEFAULT_BASE = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-chat"
        private val DEFAULT_CONFIG = Config(baseUrl = DEFAULT_BASE, model = DEFAULT_MODEL, key = "", enabled = false)

        /**
         * Fills in the scheme a user omitted: a bare host such as
         * `api.deepseek.com/v1` becomes `https://api.deepseek.com/v1`. An explicit
         * `http://` or `https://` is kept as written so plaintext LAN proxies keep
         * working; any other scheme is left for the URL check to reject.
         */
        internal fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return trimmed
            val withScheme =
                when {
                    trimmed.startsWith("//") -> "https:$trimmed"
                    "://" in trimmed -> trimmed
                    else -> "https://$trimmed"
                }
            return withScheme.trimEnd('/')
        }
    }
}

enum class AiErrorReason {
    DISABLED,
    NOT_CONFIGURED,
    INVALID_BASE_URL,
    EMPTY_RESPONSE,
    UNAUTHORIZED,
    PAYMENT_REQUIRED,
    RATE_LIMITED,
    HTTP_STATUS,
    NETWORK,
}

class AiException(
    val reason: AiErrorReason,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : Exception(statusCode?.let { "${reason.name} ($it)" } ?: reason.name, cause)

@Serializable
private data class ChatMessage(
    val role: String,
    val content: String,
)

@Serializable
private data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.3,
    @kotlinx.serialization.SerialName("max_tokens") val maxTokens: Int = 1200,
    val stream: Boolean = false,
)

@Serializable
private data class ChatResponse(
    val choices: List<Choice> = emptyList(),
) {
    @Serializable
    data class Choice(
        val message: ChatMessage? = null,
    )
}

@Serializable
private data class ModelListResponse(
    val data: List<Model> = emptyList(),
) {
    @Serializable
    data class Model(
        val id: String = "",
    )
}

/** OpenAI-compatible chat completions (DeepSeek by default; any compatible host works). */
class AiClient internal constructor(
    private val loadConfig: suspend () -> AiConfigStore.Config,
    private val client: OkHttpClient,
    private val json: Json = createStorageJson(),
) {
    constructor(
        store: AiConfigStore,
        baseOkHttpClient: OkHttpClient? = null,
        json: Json = createStorageJson(),
    ) : this(
        loadConfig = { withContext(Dispatchers.IO) { store.load() } },
        client = createAiHttpClient(baseOkHttpClient),
        json = json,
    )

    suspend fun currentModel(): String = loadConfig().model

    suspend fun chat(
        system: String,
        user: String,
        maxTokens: Int = 1200,
    ): String {
        val config = loadConfig()
        if (!config.enabled) throw AiException(AiErrorReason.DISABLED)
        if (!config.configured) throw AiException(AiErrorReason.NOT_CONFIGURED)
        val body =
            json.encodeToString(
                ChatRequest.serializer(),
                ChatRequest(
                    model = config.model,
                    messages = listOf(ChatMessage("system", system), ChatMessage("user", user)),
                    maxTokens = maxTokens,
                ),
            )
        val request =
            Request
                .Builder()
                .url(endpoint(config.baseUrl, "chat/completions"))
                .header("Authorization", "Bearer ${config.key}")
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        val text = send(request)
        val content =
            runCatching { json.decodeFromString(ChatResponse.serializer(), text) }
                .getOrNull()
                ?.choices
                ?.firstOrNull()
                ?.message
                ?.content
                ?.trim()
        if (content.isNullOrBlank()) throw AiException(AiErrorReason.EMPTY_RESPONSE)
        return content
    }

    /** Lists the models the configured endpoint offers for chat completions. */
    suspend fun listModels(
        baseUrl: String,
        key: String,
    ): List<String> {
        val request =
            Request
                .Builder()
                .url(endpoint(baseUrl, "models"))
                .header("Authorization", "Bearer $key")
                .get()
                .build()
        val text = send(request)
        return runCatching { json.decodeFromString(ModelListResponse.serializer(), text) }
            .getOrNull()
            ?.data
            ?.map { it.id.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()
    }

    private fun endpoint(
        baseUrl: String,
        path: String,
    ): String {
        val root =
            AiConfigStore
                .normalizeBaseUrl(baseUrl)
                .removeSuffix("/chat/completions")
                .removeSuffix("/models")
                .trimEnd('/')
        val url = "$root/$path"
        if (url.toHttpUrlOrNull() == null) throw AiException(AiErrorReason.INVALID_BASE_URL)
        return url
    }

    private suspend fun send(request: Request): String {
        val (statusCode, text) =
            try {
                client.executeCancellable(request) { response ->
                    response.code to response.body?.string().orEmpty()
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "AI request failed", e) }
                throw AiException(AiErrorReason.NETWORK, cause = e)
            }
        if (statusCode !in 200..299) {
            runCatching { Log.w(TAG, "AI HTTP $statusCode: ${text.take(160)}") }
            val reason =
                when (statusCode) {
                    401 -> AiErrorReason.UNAUTHORIZED
                    402 -> AiErrorReason.PAYMENT_REQUIRED
                    429 -> AiErrorReason.RATE_LIMITED
                    else -> AiErrorReason.HTTP_STATUS
                }
            throw AiException(reason, statusCode = statusCode)
        }
        return text
    }

    private companion object {
        const val TAG = "AiClient"
    }
}
