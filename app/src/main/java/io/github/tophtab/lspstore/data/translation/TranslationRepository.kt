package io.github.tophtab.lspstore.data.translation

import io.github.tophtab.lspstore.data.probe.KeyedMutex
import io.github.tophtab.lspstore.data.remote.CleartextNotPermittedException
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import io.github.tophtab.lspstore.data.remote.JSON_MEDIA_TYPE
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.remote.executeCancellable
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.model.sha256Hex
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

class TranslationRepository(
    private val client: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val json: Json = createJson(),
    maxCacheEntries: Int = MAX_CACHE_ENTRIES,
    maxCacheChars: Int = MAX_CACHE_CHARS,
    private val allowHttp: Boolean = false,
) {
    private val cache = BoundedTextCache(maxEntries = maxCacheEntries, maxChars = maxCacheChars)
    private val inFlight = KeyedMutex<String>()

    suspend fun translate(text: String): Result<String> = translateCached("text", text) { settings, target -> translateWith(settings, text, target) }

    /**
     * Translates rendered README HTML. Markup is replaced by tokens before the
     * request and put back afterwards, so headings, links, images and code
     * blocks survive the trip through a provider that only understands text.
     */
    suspend fun translateHtml(html: String): Result<String> =
        translateCached("html", html) { settings, target ->
            val protected = HtmlTranslation.protect(html)
            val chunks = HtmlTranslation.chunks(protected.text, HTML_CHUNK_CHARS)
            val nonBlank = chunks.withIndex().filter { (_, chunk) -> chunk.isNotBlank() }
            val translatedChunks =
                when {
                    nonBlank.isEmpty() -> {
                        chunks
                    }

                    nonBlank.size == 1 -> {
                        val results = chunks.toMutableList()
                        val single = nonBlank.single()
                        results[single.index] = translateWith(settings, single.value, target)
                        results
                    }

                    settings.provider == TranslationProvider.DEEPL ||
                        settings.provider == TranslationProvider.MICROSOFT -> {
                        translateHtmlBatched(chunks, nonBlank, settings, target)
                    }

                    else -> {
                        coroutineScope {
                            val semaphore = Semaphore(MAX_CONCURRENT_CHUNKS)
                            chunks
                                .map { chunk ->
                                    if (chunk.isBlank()) {
                                        async { chunk }
                                    } else {
                                        async { semaphore.withPermit { translateWith(settings, chunk, target) } }
                                    }
                                }.awaitAll()
                        }
                    }
                }
            restoreChunks(chunks, translatedChunks, protected.tokens)
        }

    private fun restoreChunks(
        originalChunks: List<String>,
        translatedChunks: List<String>,
        tokens: List<String>,
    ): String {
        var nonBlankCount = 0
        var restoredTranslatedCount = 0
        val restored =
            originalChunks.indices.map { index ->
                val original = originalChunks[index]
                if (original.isBlank()) {
                    original
                } else {
                    nonBlankCount++
                    val candidate = HtmlTranslation.restoreChunk(translatedChunks[index], original, tokens)
                    if (candidate != null) {
                        restoredTranslatedCount++
                        candidate
                    } else {
                        HtmlTranslation.restoreChunk(original, original, tokens)
                            ?: error("Translation lost markup")
                    }
                }
            }
        if (nonBlankCount > 0 && restoredTranslatedCount == 0) {
            error("Translation lost markup")
        }
        return restored.joinToString("")
    }

    private suspend fun translateHtmlBatched(
        chunks: List<String>,
        nonBlank: List<IndexedValue<String>>,
        settings: TranslationSettings,
        target: String,
    ): List<String> {
        val batches =
            when (settings.provider) {
                TranslationProvider.DEEPL -> {
                    packBatches(nonBlank, DEEPL_MAX_BATCH_ITEMS, DEEPL_MAX_BATCH_BYTES) {
                        it.value.toByteArray(Charsets.UTF_8).size
                    }
                }

                TranslationProvider.MICROSOFT -> {
                    packBatches(nonBlank, MICROSOFT_MAX_BATCH_ITEMS, MICROSOFT_MAX_BATCH_CHARS) {
                        it.value.length
                    }
                }

                else -> {
                    error("Unsupported batch provider: ${settings.provider}")
                }
            }

        suspend fun translateBatch(texts: List<String>): List<String> =
            when (settings.provider) {
                TranslationProvider.DEEPL -> deeplBatch(texts, settings, target)
                TranslationProvider.MICROSOFT -> microsoftBatch(texts, settings, target)
            }

        val translatedBatches =
            if (batches.size == 1) {
                listOf(translateBatch(batches.single().map { it.value }))
            } else {
                coroutineScope {
                    val semaphore = Semaphore(MAX_CONCURRENT_CHUNKS)
                    batches
                        .map { batch ->
                            async {
                                semaphore.withPermit {
                                    translateBatch(batch.map { it.value })
                                }
                            }
                        }.awaitAll()
                }
            }

        val results = chunks.toMutableList()
        for (batchIndex in batches.indices) {
            val batch = batches[batchIndex]
            val translatedTexts = translatedBatches[batchIndex]
            for (itemIndex in batch.indices) {
                results[batch[itemIndex].index] = translatedTexts[itemIndex]
            }
        }
        return results
    }

    private suspend fun translateCached(
        kind: String,
        input: String,
        perform: suspend (TranslationSettings, String) -> String,
    ): Result<String> {
        if (input.isBlank()) return Result.success(input)
        val settings = settingsRepository.translationSettings.first()
        val configured =
            settings.isConfigured || (
                allowHttp &&
                    settings.provider == TranslationProvider.LIBRE_TRANSLATE &&
                    settings.libreUrl.trim().toHttpUrlOrNull() != null
            )
        if (!configured) {
            return Result.failure(IllegalStateException("Translation provider is not configured"))
        }
        val target = translationTarget(settings.provider)
        val cacheKey = sha256Hex("$kind|${providerCacheId(settings)}|$target|$input")
        cache.get(cacheKey)?.let { return Result.success(it) }
        return inFlight.withLock(cacheKey) {
            cache.get(cacheKey)?.let { return@withLock Result.success(it) }
            runCatchingCancellable {
                perform(settings, target).also { cache.put(cacheKey, it) }
            }
        }
    }

    private fun providerCacheId(settings: TranslationSettings): String =
        if (settings.provider == TranslationProvider.LIBRE_TRANSLATE) {
            "${settings.provider.name}:${settings.libreUrl.trim().ifBlank { DEFAULT_LIBRE_URL }.trimEnd('/')}"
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

    private suspend fun postForJson(request: Request): JsonElement =
        client.executeCancellable(request) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            json.parseToJsonElement(response.body?.string().orEmpty())
        }

    /**
     * komi posts the public endpoint as a form instead of putting the text in a
     * query string: same service, but long READMEs no longer hit URL limits and
     * the request leaves the app without the store's JSON headers.
     */
    private suspend fun google(
        text: String,
        target: String,
    ): String {
        val form =
            FormBody
                .Builder()
                .add("client", "gtx")
                .add("sl", "auto")
                .add("tl", target)
                .add("dt", "t")
                .add("q", text)
                .build()
        val root =
            postForJson(
                Request
                    .Builder()
                    .url("https://translate.googleapis.com/translate_a/single")
                    .post(form)
                    .build(),
            )
        val builder = StringBuilder()
        root.arrayOrEmpty().firstOrNull()?.arrayOrEmpty()?.forEach { part ->
            part
                .arrayOrEmpty()
                .firstOrNull()
                ?.stringOrNull()
                ?.let { builder.append(it) }
        }
        return builder.toString().ifBlank { error("Empty translation") }
    }

    private suspend fun libreTranslate(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String {
        val base =
            settings.libreUrl
                .trim()
                .ifBlank { DEFAULT_LIBRE_URL }
                .trimEnd('/')
        val parsedBase =
            base.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid LibreTranslate URL")
        if (!allowHttp && !parsedBase.isHttps) {
            throw CleartextNotPermittedException("LibreTranslate requires an HTTPS URL")
        }
        val payload =
            buildJsonObject {
                put("q", text)
                put("source", "auto")
                put("target", target)
                put("format", "text")
                if (settings.libreKey.isNotBlank()) put("api_key", settings.libreKey)
            }
        val response =
            postForJson(
                Request
                    .Builder()
                    .url("$base/translate")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            )
        return response.objectOrNull()?.get("translatedText")?.stringOrNull()
            ?: error("Empty translation")
    }

    private suspend fun deepl(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String = deeplBatch(listOf(text), settings, target).single()

    private suspend fun deeplBatch(
        texts: List<String>,
        settings: TranslationSettings,
        target: String,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        val endpoint =
            if (settings.deeplKey.endsWith(":fx")) {
                "https://api-free.deepl.com/v2/translate"
            } else {
                "https://api.deepl.com/v2/translate"
            }
        val payload =
            buildJsonObject {
                putJsonArray("text") { texts.forEach { add(it) } }
                put("target_lang", target)
            }
        val response =
            postForJson(
                Request
                    .Builder()
                    .url(endpoint)
                    .header("Authorization", "DeepL-Auth-Key ${settings.deeplKey}")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            )
        val translations =
            response
                .objectOrNull()
                ?.get("translations")
                ?.arrayOrEmpty()
                .orEmpty()
        if (translations.size != texts.size) error("Empty translation")
        return translations.map { item ->
            item
                .objectOrNull()
                ?.get("text")
                ?.stringOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: error("Empty translation")
        }
    }

    private suspend fun microsoft(
        text: String,
        settings: TranslationSettings,
        target: String,
    ): String = microsoftBatch(listOf(text), settings, target).single()

    private suspend fun microsoftBatch(
        texts: List<String>,
        settings: TranslationSettings,
        target: String,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        val endpoint =
            "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=$target"
        val payload =
            buildJsonArray {
                texts.forEach { text -> add(buildJsonObject { put("Text", text) }) }
            }
        val request =
            Request
                .Builder()
                .url(endpoint)
                .header("Ocp-Apim-Subscription-Key", settings.microsoftKey)
                .apply {
                    if (settings.microsoftRegion.isNotBlank()) {
                        header("Ocp-Apim-Subscription-Region", settings.microsoftRegion)
                    }
                }.post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        val response = postForJson(request)
        val items = response.arrayOrEmpty()
        if (items.size != texts.size) error("Empty translation")
        return items.map { item ->
            item
                .objectOrNull()
                ?.get("translations")
                ?.arrayOrEmpty()
                ?.firstOrNull()
                ?.objectOrNull()
                ?.get("text")
                ?.stringOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: error("Empty translation")
        }
    }

    private fun JsonElement.arrayOrEmpty(): List<JsonElement> = (this as? JsonArray).orEmpty()

    private fun JsonElement.objectOrNull(): Map<String, JsonElement>? = this as? JsonObject

    private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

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
        const val MAX_CONCURRENT_CHUNKS = 3

        // Official DeepL /v2/translate limits: 50 texts and 128 KiB request body.
        // Reserve headroom below 128 KiB for JSON structure and escaping overhead.
        const val DEEPL_MAX_BATCH_ITEMS = 50
        const val DEEPL_MAX_BATCH_BYTES = 96 * 1024

        // Official Microsoft Translator v3 /translate limits: 100 items and 50,000 chars.
        const val MICROSOFT_MAX_BATCH_ITEMS = 100
        const val MICROSOFT_MAX_BATCH_CHARS = 50_000
    }
}

/**
 * Packs [items] into consecutive batches bounded by [maxItems] and [maxWeight].
 * A single item whose weight exceeds [maxWeight] is placed in its own batch
 * rather than truncated.
 */
internal fun <T> packBatches(
    items: List<T>,
    maxItems: Int,
    maxWeight: Int,
    weightOf: (T) -> Int,
): List<List<T>> {
    require(maxItems > 0)
    require(maxWeight > 0)
    if (items.isEmpty()) return emptyList()
    val batches = mutableListOf<List<T>>()
    var current = mutableListOf<T>()
    var currentWeight = 0L
    for (item in items) {
        val weight = weightOf(item)
        if (current.isNotEmpty() && (current.size >= maxItems || currentWeight + weight > maxWeight)) {
            batches += current
            current = mutableListOf()
            currentWeight = 0L
        }
        current += item
        currentWeight += weight
    }
    if (current.isNotEmpty()) batches += current
    return batches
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
    fun put(
        key: String,
        value: String,
    ) {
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
internal fun translationLanguage(locale: Locale = Locale.getDefault()): String = locale.language.takeIf { it.isNotBlank() && it != "und" } ?: "en"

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
    val traditionalChinese =
        locale.script.equals("Hant", ignoreCase = true) ||
            (locale.script.isEmpty() && locale.country in TRADITIONAL_CHINESE_REGIONS)
    return when (provider) {
        TranslationProvider.DEEPL -> {
            when (language) {
                "en" -> if (locale.country == "GB") "EN-GB" else "EN-US"
                "pt" -> if (locale.country == "BR") "PT-BR" else "PT-PT"
                "zh" -> if (traditionalChinese) "ZH-HANT" else "ZH-HANS"
                "no", "nb" -> "NB"
                else -> language.uppercase()
            }
        }

        TranslationProvider.GOOGLE -> {
            when (language) {
                "zh" -> if (traditionalChinese) "zh-TW" else "zh-CN"
                else -> language
            }
        }

        TranslationProvider.MICROSOFT -> {
            when (language) {
                "zh" -> if (traditionalChinese) "zh-Hant" else "zh-Hans"
                else -> language
            }
        }

        TranslationProvider.LIBRE_TRANSLATE -> {
            language
        }
    }
}
