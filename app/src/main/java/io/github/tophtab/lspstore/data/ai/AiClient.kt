package io.github.tophtab.lspstore.data.ai

import android.content.Context
import androidx.core.content.edit
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createStorageJson
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * Where the AI settings live: a plain SharedPreferences file, edited from the
 * AI settings page. The key never leaves the device except to the configured
 * endpoint.
 */
class AiConfigStore(
    context: Context,
    scope: CoroutineScope? = null,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
    @Volatile private var dirty = false
    private val _config = MutableStateFlow(DEFAULT_CONFIG)
    val configFlow: StateFlow<Config> = _config.asStateFlow()

    init {
        scope?.launch(Dispatchers.IO) {
            val stored = readConfig()
            synchronized(this@AiConfigStore) {
                if (!dirty) _config.value = stored
            }
        }
    }

    data class Config(val baseUrl: String, val model: String, val key: String) {
        val ready: Boolean get() = key.isNotBlank()
        val maskedKey: String get() = if (key.length <= 10) "••••" else key.take(5) + "••••" + key.takeLast(4)
    }

    private fun readConfig(): Config = Config(
        baseUrl = prefs.getString(KEY_BASE, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE,
        model = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL,
        key = prefs.getString(KEY_KEY, null).orEmpty().trim(),
    )

    fun load(): Config = readConfig().also {
        synchronized(this) {
            dirty = true
            _config.value = it
        }
    }

    fun save(config: Config) {
        val normalized = Config(
            baseUrl = config.baseUrl.trim().trimEnd('/'),
            model = config.model.trim(),
            key = config.key.trim(),
        )
        prefs.edit {
            putString(KEY_BASE, normalized.baseUrl)
            putString(KEY_MODEL, normalized.model)
            putString(KEY_KEY, normalized.key)
        }
        synchronized(this) {
            dirty = true
            _config.value = normalized
        }
    }

    companion object {
        const val PREFS = "starry_ai"
        const val KEY_KEY = "ds_key"
        const val KEY_MODEL = "ds_model"
        const val KEY_BASE = "ds_base"
        const val DEFAULT_BASE = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-chat"
        private val DEFAULT_CONFIG = Config(baseUrl = DEFAULT_BASE, model = DEFAULT_MODEL, key = "")
    }
}

class AiException(message: String) : Exception(message)

@Serializable
private data class ChatMessage(val role: String, val content: String)

@Serializable
private data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.3,
    @kotlinx.serialization.SerialName("max_tokens") val maxTokens: Int = 1200,
    val stream: Boolean = false,
)

@Serializable
private data class ChatResponse(val choices: List<Choice> = emptyList()) {
    @Serializable
    data class Choice(val message: ChatMessage? = null)
}

/** OpenAI-compatible chat completions (DeepSeek by default; any compatible host works). */
class AiClient internal constructor(
    private val loadConfig: suspend () -> AiConfigStore.Config,
    private val client: HttpClient,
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

    suspend fun chat(system: String, user: String, maxTokens: Int = 1200): String {
        val config = loadConfig()
        if (!config.ready) throw AiException(NOT_CONFIGURED)
        val body = json.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(
                model = config.model,
                messages = listOf(ChatMessage("system", system), ChatMessage("user", user)),
                maxTokens = maxTokens,
            ),
        )
        val url = config.baseUrl.trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" }
        val (status, text) = try {
            val response = client.post(url) {
                header(HttpHeaders.Authorization, "Bearer ${config.key}")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            response.status to response.bodyAsText()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (e: Exception) {
            throw AiException("连不上 AI 服务：${e.message ?: e.javaClass.simpleName}")
        }
        if (!status.isSuccess()) {
            val hint = when (status.value) {
                401 -> "Key 无效或已过期"
                402 -> "账户余额不足"
                429 -> "请求太频繁，稍后再试"
                else -> "HTTP ${status.value}"
            }
            throw AiException("AI 服务出错（$hint）：${text.take(160)}")
        }
        val content = runCatching { json.decodeFromString(ChatResponse.serializer(), text) }
            .getOrNull()?.choices?.firstOrNull()?.message?.content?.trim()
        if (content.isNullOrBlank()) throw AiException("AI 没有返回内容")
        return content
    }

    companion object {
        const val NOT_CONFIGURED = "还没配置 AI：请到 设置 → AI 设置 填写 API Key"
    }
}
