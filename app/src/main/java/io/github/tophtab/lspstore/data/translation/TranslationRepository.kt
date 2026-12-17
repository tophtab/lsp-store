package io.github.tophtab.lspstore.data.translation

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.contentType
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.sha256Hex
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

class TranslationRepository internal constructor(
    private val client: HttpClient,
    private val settingsRepository: SettingsRepository,
    maxCacheEntries: Int,
    maxCacheChars: Int,
) {
    constructor(
        client: HttpClient,
        settingsRepository: SettingsRepository,
    ) : this(client, settingsRepository, MAX_CACHE_ENTRIES, MAX_CACHE_CHARS)

    private val cache = BoundedTextCache(maxEntries = maxCacheEntries, maxChars = maxCacheChars)

    suspend fun translate(text: String): Result<String> {
        if (text.isBlank()) return Result.success(text)
        val settings = settingsRepository.translationSettings.first()
        if (!settings.isConfigured) {
            return Result.failure(IllegalStateException("Translation provider is not configured"))
        }

        val target = translationTarget(settings.provider)
        val cacheKey = sha256Hex("text|${providerCacheId(settings)}|$target|$text")
        cache.get(cacheKey)?.let { return Result.success(it) }

        return try {
            val result = translateWith(settings, text, target)
            cache.put(cacheKey, result)
            Result.success(result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Translates rendered README HTML. Markup is replaced by tokens before the
     * request and put back afterwards, so headings, links, images and code
     * blocks survive the trip through a provider that only understands text.
     */
    suspend fun translateHtml(html: String): Result<String> {
        if (html.isBlank()) return Result.success(html)
        val settings = settingsRepository.translationSettings.first()
        if (!settings.isConfigured) {
            return Result.failure(IllegalStateException("Translation provider is not configured"))
        }

        val target = translationTarget(settings.provider)
        val cacheKey = sha256Hex("html|${providerCacheId(settings)}|$target|$html")
        cache.get(cacheKey)?.let { return Result.success(it) }

        return try {
            val protected = HtmlTranslation.protect(html)
            val translated = buildString {
                HtmlTranslation.chunks(protected.text, HTML_CHUNK_CHARS)
                    .forEach { chunk ->
                        append(translateWith(settings, chunk, target))
                    }
            }
            val result = HtmlTranslation.restore(translated, protected.tokens)
                ?: error("Translation lost markup")
            cache.put(cacheKey, result)
            Result.success(result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun providerCacheId(settings: TranslationSettings): String =
        if (settings.provider == TranslationProvider.LIBRE_TRANSLATE) {
            "${settings.provider.name}:${settings.libreUrl.ifBlank { DEFAULT_LIBRE_URL }.trimEnd('/')}"
        } else {
            settings.provider.name
        }

    private suspend fun translateWith(
        settings: TranslationSettings,
        text: String,
        target: String,
    ): String =
        when (settings.provider) {
            TranslationProvider.GOOGLE -> google(text, target)
            TranslationProvider.LIBRE_TRANSLATE -> libreTranslate(text, settings, target)
            TranslationProvider.DEEPL -> deepl(text, settings, target)
            TranslationProvider.MICROSOFT -> microsoft(text, settings, target)
        }

    /**
     * komi posts the public endpoint as a form instead of putting the text in a
     * query string: same service, but long READMEs no longer hit URL limits and
     * the request leaves the app without the store's JSON headers.
     */
    private suspend fun google(text: String, target: String): String {
        val body = client.submitForm(
            url = "https://translate.googleapis.com/translate_a/single",
            formParameters = Parameters.build {
                append("client", "gtx")
                append("sl", "auto")
                append("tl", target)
                append("dt", "t")
                append("q", text)
            },
        ).bodyAsText()
        val root = Json.parseToJsonElement(body)
        val builder = StringBuilder()
        root.arrayOrEmpty().firstOrNull()?.arrayOrEmpty()?.forEach { part ->
            part.arrayOrEmpty().firstOrNull()?.stringOrNull()?.let { builder.append(it) }
        }
        return builder.toString().ifBlank { error("Empty translation") }
    }

    private suspend fun libreTranslate(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String {
        val base = settings.libreUrl.ifBlank { DEFAULT_LIBRE_URL }.trimEnd('/')
        val payload = buildJsonObject {
            put("q", text)
            put("source", "auto")
            put("target", target)
            put("format", "text")
            if (settings.libreKey.isNotBlank()) put("api_key", settings.libreKey)
        }
        val response = client.post("$base/translate") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.body<JsonElement>()
        return response.objectOrNull()?.get("translatedText")?.stringOrNull()
            ?: error("Empty translation")
    }

    private suspend fun deepl(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String {
        val endpoint = if (settings.deeplKey.endsWith(":fx")) {
            "https://api-free.deepl.com/v2/translate"
        } else {
            "https://api.deepl.com/v2/translate"
        }
        val payload = buildJsonObject {
            putJsonArray("text") { add(text) }
            put("target_lang", target)
        }
        val response = client.post(endpoint) {
            header(HttpHeaders.Authorization, "DeepL-Auth-Key ${settings.deeplKey}")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.body<JsonElement>()
        return response.objectOrNull()
            ?.get("translations")
            ?.arrayOrEmpty()
            ?.firstOrNull()
            ?.objectOrNull()
            ?.get("text")
            ?.stringOrNull()
            ?: error("Empty translation")
    }

    private suspend fun microsoft(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String {
        val endpoint =
            "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=$target"
        val payload = buildJsonArray {
            add(buildJsonObject { put("Text", text) })
        }
        val response = client.post(endpoint) {
            header("Ocp-Apim-Subscription-Key", settings.microsoftKey)
            if (settings.microsoftRegion.isNotBlank()) {
                header("Ocp-Apim-Subscription-Region", settings.microsoftRegion)
            }
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.body<JsonElement>()
        return response.arrayOrEmpty()
            .firstOrNull()
            ?.objectOrNull()
            ?.get("translations")
            ?.arrayOrEmpty()
            ?.firstOrNull()
            ?.objectOrNull()
            ?.get("text")
            ?.stringOrNull()
            ?: error("Empty translation")
    }

    private fun JsonElement.arrayOrEmpty(): List<JsonElement> =
        runCatching { jsonArray }.getOrNull().orEmpty()

    private fun JsonElement.objectOrNull(): Map<String, JsonElement>? =
        runCatching { jsonObject }.getOrNull()

    private fun JsonElement.stringOrNull(): String? =
        runCatching { jsonPrimitive }.getOrNull()?.let { primitive ->
            runCatching { primitive.content }.getOrNull()
        }

    private companion object {
        const val MAX_CACHE_ENTRIES = 256
        const val MAX_CACHE_CHARS = 512_000
        const val DEFAULT_LIBRE_URL = "https://translate.disroot.org"

        /**
         * A README loses most of its bytes to markup once the tags are
         * tokenised, so this is generous. Chunking mostly protects the public
         * Google form endpoint and the per-request limits of the other
         * providers.
         */
        const val HTML_CHUNK_CHARS = 3_500
    }
}

/**
 * Thread-safe LRU cache bounded by both entry count and total character length
 * so large translated READMEs cannot grow heap usage without limit.
 */
private class BoundedTextCache(
    private val maxEntries: Int,
    private val maxChars: Int,
) {
    private val entries = LinkedHashMap<String, String>(64, 0.75f, true)
    private var totalChars = 0

    @Synchronized
    fun get(key: String): String? = entries[key]

    @Synchronized
    fun put(key: String, value: String) {
        if (value.length > maxChars) return
        entries.remove(key)?.let { previous -> totalChars -= previous.length }
        entries[key] = value
        totalChars += value.length
        val iterator = entries.entries.iterator()
        while ((entries.size > maxEntries || totalChars > maxChars) && iterator.hasNext()) {
            val eldest = iterator.next()
            totalChars -= eldest.value.length
            iterator.remove()
        }
    }
}

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

/**
 * Base language code the page translates into, following the app language the
 * way Komi does. This is the value [ContentLanguage.detect] results are compared
 * with, so it deliberately drops the region and script spelling that only the
 * providers care about.
 */
internal fun translationLanguage(locale: Locale = Locale.getDefault()): String =
    locale.language.takeIf { it.isNotBlank() && it != "und" } ?: "en"

/**
 * Target language for [provider], following the app language the way Komi does.
 * LSP Store has no in-app language picker, so the app language is the system
 * language.
 *
 * Providers disagree on the spelling of the same language: DeepL wants `PT-BR`
 * and `ZH-HANS`, Microsoft wants `zh-Hant`, and LibreTranslate only knows
 * two-letter codes. Resolving that here is what lets the settings drop the
 * hand-typed language code.
 */
internal fun translationTarget(
    provider: TranslationProvider,
    locale: Locale = Locale.getDefault(),
): String {
    val language = translationLanguage(locale)
    val traditionalChinese = locale.country in TRADITIONAL_CHINESE_REGIONS
    return when (provider) {
        TranslationProvider.DEEPL -> when (language) {
            "en" -> if (locale.country == "GB") "EN-GB" else "EN-US"
            "pt" -> if (locale.country == "BR") "PT-BR" else "PT-PT"
            "zh" -> if (traditionalChinese) "ZH-HANT" else "ZH-HANS"
            "no", "nb" -> "NB"
            else -> language.uppercase()
        }
        TranslationProvider.GOOGLE -> when (language) {
            "zh" -> if (traditionalChinese) "zh-TW" else "zh-CN"
            else -> language
        }
        TranslationProvider.MICROSOFT -> when (language) {
            "zh" -> if (traditionalChinese) "zh-Hant" else "zh-Hans"
            else -> language
        }
        TranslationProvider.LIBRE_TRANSLATE -> language
    }
}
