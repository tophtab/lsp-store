package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.translation.ContentLanguage
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.translation.packBatches
import io.github.tophtab.lspstore.data.translation.translationLanguage
import io.github.tophtab.lspstore.data.translation.translationTarget
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

class TranslationLogicTest {
    @Test
    fun `content language detects scripts english stopwords html and translation necessity`() {
        assertEquals("zh", ContentLanguage.detect("把状态栏的电池图标换成圆形，并支持颜色自定义。"))
        assertEquals("ja", ContentLanguage.detect("これはテストです。モジュールの説明をここに書きます。"))
        assertEquals("ko", ContentLanguage.detect("이 모듈은 상태 표시줄의 아이콘을 변경합니다."))
        assertEquals("ru", ContentLanguage.detect("Этот модуль изменяет значки в строке состояния."))
        assertEquals("ar", ContentLanguage.detect("هذا الوحدة تغير أيقونات شريط الحالة."))
        assertEquals("ja", ContentLanguage.detect("日本語説明のテスト"))
        assertEquals("ja", ContentLanguage.detect("機能追加：通知領域表示設定変更対応のための修正"))
        assertEquals("ja", ContentLanguage.detect("漢字".repeat(10) + "のて" + "a".repeat(80)))
        assertEquals("zh", ContentLanguage.detect("这是我的の模块说明文档测试"))
        assertEquals("zh", ContentLanguage.detect("中文说明".repeat(20) + "のて"))
        assertTrue(ContentLanguage.needsTranslation("zh", "日本語説明のテスト"))

        assertEquals("en", ContentLanguage.detect("This module lets you use the installer and it will work for that app."))
        assertEquals("en", ContentLanguage.detect("THE module FOR you WITH install"))
        assertNull(ContentLanguage.detect("the the the the the"))
        assertNull(ContentLanguage.detect("Battery icon"))
        assertNull(ContentLanguage.detect("中" + "a".repeat(99)))
        assertNull(ContentLanguage.detect("中".repeat(15) + "a".repeat(85)))

        assertEquals("zh", ContentLanguage.detect(ContentLanguage.fromHtml("<p>这是一个中文说明</p><img src=\"p.png\" alt=\"p\">")))
        assertTrue(ContentLanguage.isLanguage("把状态栏的电池图标换成圆形。", "zh"))
        assertFalse(ContentLanguage.isLanguage("把状态栏的电池图标换成圆形。", "en"))
        assertFalse(ContentLanguage.isLanguage("Battery icon", "en"))

        assertFalse(ContentLanguage.needsTranslation("zh", "把状态栏的电池图标换成圆形。", ContentLanguage.fromHtml("<p>支持 Android 12 和更高版本。</p>"), null))
        assertTrue(
            ContentLanguage.needsTranslation(
                "zh",
                "把状态栏的电池图标换成圆形。",
                ContentLanguage.fromHtml("<p>This module replaces the battery icon and will work for that app.</p>"),
            ),
        )
        assertTrue(ContentLanguage.needsTranslation("en", "Battery icon"))
    }

    @Test
    fun `translation language and provider target spellings follow locale`() {
        val simplified = Locale.forLanguageTag("zh-CN")
        val traditional = Locale.forLanguageTag("zh-TW")
        val traditionalScriptOnly = Locale.forLanguageTag("zh-Hant")
        val und = Locale.forLanguageTag("und")

        assertEquals("zh", translationLanguage(traditional))
        assertEquals("en", translationLanguage(Locale.US))
        assertEquals("en", translationLanguage(und))

        assertEquals("ZH-HANS", translationTarget(TranslationProvider.DEEPL, simplified))
        assertEquals("ZH-HANT", translationTarget(TranslationProvider.DEEPL, traditional))
        assertEquals("ZH-HANT", translationTarget(TranslationProvider.DEEPL, traditionalScriptOnly))
        assertEquals("zh-CN", translationTarget(TranslationProvider.GOOGLE, simplified))
        assertEquals("zh-TW", translationTarget(TranslationProvider.GOOGLE, traditional))
        assertEquals("zh-TW", translationTarget(TranslationProvider.GOOGLE, traditionalScriptOnly))
        assertEquals("zh-Hans", translationTarget(TranslationProvider.MICROSOFT, simplified))
        assertEquals("zh-Hant", translationTarget(TranslationProvider.MICROSOFT, traditional))
        assertEquals("zh-Hant", translationTarget(TranslationProvider.MICROSOFT, traditionalScriptOnly))
        assertEquals("zh", translationTarget(TranslationProvider.LIBRE_TRANSLATE, traditional))

        assertEquals("EN-US", translationTarget(TranslationProvider.DEEPL, Locale.US))
        assertEquals("EN-GB", translationTarget(TranslationProvider.DEEPL, Locale.UK))
        assertEquals("PT-BR", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("pt-BR")))
        assertEquals("PT-PT", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("pt-PT")))
        assertEquals("NB", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("nb-NO")))
        assertEquals("EN-US", translationTarget(TranslationProvider.DEEPL, und))
        assertEquals("en", translationTarget(TranslationProvider.GOOGLE, und))
    }

    @Test
    fun `translation repository isolates libre url cache evicts by char budget and propagates cancellation`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val slowStarted = CountDownLatch(1)
            val slowRelease = CountDownLatch(1)
            LoopbackHttpServer { ex ->
                val text =
                    when (ex.requestURI.path) {
                        "/a/translate" -> {
                            "res-${calls.incrementAndGet().toString().padStart(6, '0')}"
                        }

                        "/b/translate" -> {
                            "alt-${calls.incrementAndGet().toString().padStart(6, '0')}"
                        }

                        else -> {
                            slowStarted.countDown()
                            slowRelease.await(5, TimeUnit.SECONDS)
                            "slow"
                        }
                    }
                ex.respondText(200, """{"translatedText":"$text"}""")
            }.use { server ->
                val settings = MutableStateFlow(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = server.url("/a")))
                val settingsRepo =
                    strictProxy(SettingsRepository::class.java) { name, _ ->
                        check(name == "getTranslationSettings") { "Unexpected $name" }
                        settings
                    }
                val client = OkHttpClient()
                try {
                    val repo =
                        TranslationRepository(
                            client,
                            settingsRepo,
                            maxCacheEntries = 100,
                            maxCacheChars = 20,
                            allowHttp = true,
                        )
                    val one = repo.translate("one").getOrThrow()
                    val two = repo.translate("two").getOrThrow()
                    assertEquals(2, calls.get())
                    assertEquals(one, repo.translate("one").getOrThrow())
                    assertEquals(2, calls.get())
                    repo.translate("three").getOrThrow() // evicts LRU ("two")
                    assertEquals(one, repo.translate("one").getOrThrow())
                    assertEquals(3, calls.get())
                    assertNotEquals(two, repo.translate("two").getOrThrow())
                    assertEquals(4, calls.get())

                    settings.value = TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = server.url("/b"))
                    assertTrue(repo.translate("one").getOrThrow().startsWith("alt-"))
                    assertEquals(5, calls.get())

                    // Whitespace-only trailing chunks from long HTML must not be sent to the provider.
                    val longText = "a".repeat(3_500) + "\n\n\n"
                    val callsBeforeHtml = calls.get()
                    assertTrue(repo.translateHtml(longText).isSuccess)
                    assertEquals(callsBeforeHtml + 1, calls.get())

                    settings.value = TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = server.url("/slow"))
                    val deferred = async(Dispatchers.Default) { repo.translate("cancel me") }
                    assertTrue(slowStarted.await(2, TimeUnit.SECONDS))
                    deferred.cancel()
                    assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
                } finally {
                    slowRelease.countDown()
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `libre translate enforces https in settings repository and client without leaking api key`() =
        runBlocking {
            assertTrue(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "").isConfigured)
            assertTrue(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "https://libre.example").isConfigured)
            assertFalse(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "http://libre.example").isConfigured)
            assertFalse(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "not-a-url").isConfigured)

            val httpHits = AtomicInteger(0)
            LoopbackHttpServer { ex ->
                httpHits.incrementAndGet()
                ex.respondText(200, """{"translatedText":"leaked"}""")
            }.use { httpServer ->
                val secretKey = "libre-secret-api-key"
                val settings =
                    MutableStateFlow(
                        TranslationSettings(
                            provider = TranslationProvider.LIBRE_TRANSLATE,
                            libreUrl = httpServer.url(),
                            libreKey = secretKey,
                        ),
                    )
                val settingsRepo =
                    strictProxy(SettingsRepository::class.java) { name, _ ->
                        check(name == "getTranslationSettings") { "Unexpected $name" }
                        settings
                    }
                val client = createTranslationHttpClient()
                assertFalse(client.followRedirects)
                assertFalse(client.followSslRedirects)
                assertThrows(IOException::class.java) {
                    client.newCall(Request.Builder().url(httpServer.url("/translate")).build()).execute().close()
                }
                try {
                    val repo = TranslationRepository(client, settingsRepo)
                    val result = repo.translate("hello")
                    assertTrue(result.isFailure)
                    assertEquals(0, httpHits.get())
                    assertFalse(
                        result
                            .exceptionOrNull()
                            ?.message
                            .orEmpty()
                            .contains(secretKey),
                    )

                    LoopbackHttpsServer { ex ->
                        ex.respond(307, headers = mapOf("Location" to httpServer.url("/translate")))
                    }.use { httpsServer ->
                        val trustedClient = httpsServer.trustOn(client)
                        settings.value =
                            TranslationSettings(
                                provider = TranslationProvider.LIBRE_TRANSLATE,
                                libreUrl = httpsServer.url(),
                                libreKey = secretKey,
                            )
                        val redirectRepo = TranslationRepository(trustedClient, settingsRepo)
                        val redirectResult = redirectRepo.translate("hello")
                        assertTrue(redirectResult.isFailure)
                        assertEquals(0, httpHits.get())
                    }
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `translateHtml parallelizes multi-chunk requests with bounded concurrency, preserves order, and cancels siblings on error`() =
        runBlocking {
            val inFlight = AtomicInteger(0)
            val peakInFlight = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val overlapBarrier = CountDownLatch(2)
            var failSecondChunk = false
            LoopbackHttpServer(threaded = true) { ex ->
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val active = inFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(active, ::maxOf)
                totalCalls.incrementAndGet()
                try {
                    overlapBarrier.countDown()
                    overlapBarrier.await(3, TimeUnit.SECONDS)
                    if (failSecondChunk && body.contains("CHUNK2")) {
                        ex.respondText(500, """{"error":"boom"}""")
                        return@LoopbackHttpServer
                    }
                    Thread.sleep(30)
                    val q =
                        kotlinx.serialization.json.Json
                            .parseToJsonElement(body)
                            .let { (it as kotlinx.serialization.json.JsonObject)["q"] }
                            ?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }
                            .orEmpty()
                    val responseJson =
                        kotlinx.serialization.json
                            .JsonObject(
                                mapOf("translatedText" to kotlinx.serialization.json.JsonPrimitive("[$q]")),
                            ).toString()
                    ex.respondText(200, responseJson)
                } finally {
                    inFlight.decrementAndGet()
                }
            }.use { server ->
                val settings =
                    MutableStateFlow(
                        TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = server.url()),
                    )
                val settingsRepo =
                    strictProxy(SettingsRepository::class.java) { name, _ ->
                        check(name == "getTranslationSettings") { "Unexpected $name" }
                        settings
                    }
                val client = OkHttpClient()
                try {
                    val repo = TranslationRepository(client, settingsRepo, allowHttp = true)
                    val html =
                        (1..4).joinToString("") { idx ->
                            "<p>CHUNK$idx " + "x".repeat(3_400) + "</p>\n"
                        } + "\n\n\n"
                    val translated = repo.translateHtml(html).getOrThrow()
                    assertEquals(4, totalCalls.get())
                    assertTrue("peak=${peakInFlight.get()}", peakInFlight.get() in 2..3)
                    assertTrue(translated.indexOf("CHUNK1") < translated.indexOf("CHUNK2"))
                    assertTrue(translated.indexOf("CHUNK2") < translated.indexOf("CHUNK3"))
                    assertTrue(translated.indexOf("CHUNK3") < translated.indexOf("CHUNK4"))
                    assertTrue(translated.contains("<p>") && translated.contains("</p>"))

                    failSecondChunk = true
                    val errHtml =
                        (1..4).joinToString("") { idx ->
                            "<p>ERR_CHUNK$idx " + "y".repeat(3_400) + "</p>\n"
                        }
                    assertTrue(repo.translateHtml(errHtml).isFailure)
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `packBatches enforces item count and weight limits while keeping oversized items whole`() {
        assertEquals(emptyList<List<String>>(), packBatches(emptyList<String>(), maxItems = 10, maxWeight = 100) { it.length })

        val hundredOne = List(101) { "a" }
        val byCount = packBatches(hundredOne, maxItems = 100, maxWeight = 50_000) { it.length }
        assertEquals(listOf(100, 1), byCount.map { it.size })

        val withOversized = listOf("aaa", "b".repeat(25), "cc", "dd")
        val byWeight = packBatches(withOversized, maxItems = 10, maxWeight = 10) { it.length }
        assertEquals(listOf(listOf("aaa"), listOf("b".repeat(25)), listOf("cc", "dd")), byWeight)
    }

    @Test
    fun `deepl batches multi-chunk html respects byte and item limits and rejects mismatched responses`() =
        runBlocking {
            val recordedBatches = Collections.synchronizedList(mutableListOf<List<String>>())
            var mode = "ok"
            val client =
                interceptedClient { req ->
                    assertEquals("https://api-free.deepl.com/v2/translate", req.url.toString())
                    assertEquals("DeepL-Auth-Key test-key:fx", req.header("Authorization"))
                    val body = readRequestBody(req)
                    val texts =
                        (Json.parseToJsonElement(body) as JsonObject)["text"]
                            .let { it as JsonArray }
                            .map { (it as JsonPrimitive).content }
                    recordedBatches += texts
                    val responsePayload =
                        when (mode) {
                            "short" -> {
                                buildJsonObject {
                                    putJsonArray("translations") {
                                        texts.dropLast(1).forEach { t -> add(buildJsonObject { put("text", "[$t]") }) }
                                    }
                                }
                            }

                            "empty_item" -> {
                                buildJsonObject {
                                    putJsonArray("translations") {
                                        texts.forEachIndexed { idx, t ->
                                            add(buildJsonObject { put("text", if (idx == 0) "" else "[$t]") })
                                        }
                                    }
                                }
                            }

                            else -> {
                                buildJsonObject {
                                    putJsonArray("translations") {
                                        texts.forEach { t -> add(buildJsonObject { put("text", "[$t]") }) }
                                    }
                                }
                            }
                        }
                    jsonResponse(req, responsePayload.toString())
                }
            val settings =
                MutableStateFlow(
                    TranslationSettings(provider = TranslationProvider.DEEPL, deeplKey = "test-key:fx"),
                )
            val settingsRepo =
                strictProxy(SettingsRepository::class.java) { name, _ ->
                    check(name == "getTranslationSettings") { "Unexpected $name" }
                    settings
                }
            try {
                val repo = TranslationRepository(client, settingsRepo)

                // 4 non-blank chunks + trailing blank chunk -> 1 batched POST, blank omitted, markup restored.
                val html =
                    (1..4).joinToString("") { idx ->
                        "<p>DL$idx <code>keep$idx</code> " + "x".repeat(3_400) + "</p>\n"
                    } + "\n\n\n"
                val translated = repo.translateHtml(html).getOrThrow()
                assertEquals(1, recordedBatches.size)
                assertEquals(4, recordedBatches.single().size)
                assertTrue(recordedBatches.single().none { it.isBlank() })
                assertTrue(translated.indexOf("DL1") < translated.indexOf("DL2"))
                assertTrue(translated.indexOf("DL3") < translated.indexOf("DL4"))
                assertTrue(translated.contains("<code>keep1</code>") && translated.contains("<code>keep4</code>"))

                // > 96 KiB UTF-8 payload (12 chunks * ~3,300 3-byte CJK chars ~= 119 KiB) -> split into >= 2 batches.
                recordedBatches.clear()
                val cjkHtml =
                    (1..12).joinToString("") { idx ->
                        "<p>C$idx " + "中".repeat(3_300) + "</p>\n"
                    }
                val translatedCjk = repo.translateHtml(cjkHtml).getOrThrow()
                assertTrue("batches=${recordedBatches.size}", recordedBatches.size >= 2)
                assertTrue(recordedBatches.all { batch -> batch.sumOf { it.toByteArray(Charsets.UTF_8).size } <= 96 * 1024 })
                assertTrue(translatedCjk.contains("C1 ") && translatedCjk.contains("C12 "))

                // > 50 items under 96 KiB (52 newline-terminated ~1,800-byte chunks) -> split by 50-item cap.
                recordedBatches.clear()
                val manyChunksHtml =
                    (1..52).joinToString("") { idx ->
                        "I$idx " + "a".repeat(1_800) + "\n"
                    }
                val translatedMany = repo.translateHtml(manyChunksHtml).getOrThrow()
                assertTrue("batches=${recordedBatches.size}", recordedBatches.size >= 2)
                assertTrue(recordedBatches.all { it.size <= 50 })
                assertTrue(translatedMany.contains("I1 ") && translatedMany.contains("I52 "))

                // Mismatched response count or empty element must fail.
                mode = "short"
                val shortHtml = (1..2).joinToString("") { idx -> "<p>SHORT$idx " + "s".repeat(3_400) + "</p>\n" }
                assertTrue(repo.translateHtml(shortHtml).isFailure)

                mode = "empty_item"
                val emptyItemHtml = (1..2).joinToString("") { idx -> "<p>EMPTY$idx " + "e".repeat(3_400) + "</p>\n" }
                assertTrue(repo.translateHtml(emptyItemHtml).isFailure)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }

    @Test
    fun `microsoft batches multi-chunk html respects char limit and rejects mismatched responses`() =
        runBlocking {
            val recordedBatches = Collections.synchronizedList(mutableListOf<List<String>>())
            var failMismatch = false
            val client =
                interceptedClient { req ->
                    assertTrue(req.url.toString().startsWith("https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to="))
                    assertEquals("ms-key", req.header("Ocp-Apim-Subscription-Key"))
                    assertEquals("westus2", req.header("Ocp-Apim-Subscription-Region"))
                    val body = readRequestBody(req)
                    val texts =
                        (Json.parseToJsonElement(body) as JsonArray)
                            .map { ((it as JsonObject)["Text"] as JsonPrimitive).content }
                    recordedBatches += texts
                    val responseTexts = if (failMismatch) texts.dropLast(1) else texts
                    val responsePayload =
                        buildJsonArray {
                            responseTexts.forEach { t ->
                                add(
                                    buildJsonObject {
                                        putJsonArray("translations") {
                                            add(buildJsonObject { put("text", "[$t]") })
                                        }
                                    },
                                )
                            }
                        }
                    jsonResponse(req, responsePayload.toString())
                }
            val settings =
                MutableStateFlow(
                    TranslationSettings(
                        provider = TranslationProvider.MICROSOFT,
                        microsoftKey = "ms-key",
                        microsoftRegion = "westus2",
                    ),
                )
            val settingsRepo =
                strictProxy(SettingsRepository::class.java) { name, _ ->
                    check(name == "getTranslationSettings") { "Unexpected $name" }
                    settings
                }
            try {
                val repo = TranslationRepository(client, settingsRepo)

                val html =
                    (1..4).joinToString("") { idx ->
                        "<p>MS$idx <a href=\"https://example.com/$idx\">link$idx</a> " + "m".repeat(3_400) + "</p>\n"
                    } + "\n\n\n"
                val translated = repo.translateHtml(html).getOrThrow()
                assertEquals(1, recordedBatches.size)
                assertEquals(4, recordedBatches.single().size)
                assertTrue(translated.indexOf("MS1") < translated.indexOf("MS4"))
                assertTrue(translated.contains("https://example.com/1") && translated.contains("https://example.com/4"))

                // 16 chunks * ~3,420 chars ~= 54,700 chars > 50,000 -> split into 2 batches.
                recordedBatches.clear()
                val longHtml =
                    (1..16).joinToString("") { idx ->
                        "<p>BIG$idx " + "z".repeat(3_400) + "</p>\n"
                    }
                val translatedLong = repo.translateHtml(longHtml).getOrThrow()
                assertEquals(2, recordedBatches.size)
                assertTrue(recordedBatches.all { batch -> batch.sumOf { it.length } <= 50_000 })
                assertTrue(translatedLong.contains("BIG1 ") && translatedLong.contains("BIG16 "))

                failMismatch = true
                val errHtml = (1..2).joinToString("") { idx -> "<p>MSERR$idx " + "q".repeat(3_400) + "</p>\n" }
                assertTrue(repo.translateHtml(errHtml).isFailure)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }

    @Test
    fun `translateCached deduplicates concurrent in-flight requests per cache key and retries after failure`() =
        runBlocking {
            val textCalls = AtomicInteger(0)
            val htmlCalls = AtomicInteger(0)
            val retryCalls = AtomicInteger(0)
            val textStarted = CountDownLatch(1)
            val textRelease = CountDownLatch(1)
            val htmlStarted = CountDownLatch(1)
            val htmlRelease = CountDownLatch(1)
            val parallelBarrier = CountDownLatch(2)
            val retryStarted = CountDownLatch(1)
            val retryRelease = CountDownLatch(1)

            val client =
                interceptedClient { req ->
                    val body = readRequestBody(req)
                    val texts =
                        (Json.parseToJsonElement(body) as JsonObject)["text"]
                            .let { it as JsonArray }
                            .map { (it as JsonPrimitive).contentOrNull.orEmpty() }
                    val first = texts.first()
                    when {
                        first == "same-text" -> {
                            val n = textCalls.incrementAndGet()
                            textStarted.countDown()
                            textRelease.await(3, TimeUnit.SECONDS)
                            deeplOkResponse(req, texts.map { "t$n:$it" })
                        }

                        first.contains("SAME_HTML") -> {
                            val n = htmlCalls.incrementAndGet()
                            htmlStarted.countDown()
                            htmlRelease.await(3, TimeUnit.SECONDS)
                            deeplOkResponse(req, texts.map { "h$n:$it" })
                        }

                        first == "distinct-a" || first == "distinct-b" -> {
                            parallelBarrier.countDown()
                            assertTrue(parallelBarrier.await(3, TimeUnit.SECONDS))
                            deeplOkResponse(req, texts.map { "ok:$it" })
                        }

                        first == "fail-then-succeed" -> {
                            val attempt = retryCalls.incrementAndGet()
                            if (attempt == 1) {
                                retryStarted.countDown()
                                retryRelease.await(3, TimeUnit.SECONDS)
                                jsonResponse(req, """{"message":"temporary"}""", code = 503)
                            } else {
                                deeplOkResponse(req, texts.map { "recovered:$it" })
                            }
                        }

                        else -> {
                            deeplOkResponse(req, texts)
                        }
                    }
                }
            val settings =
                MutableStateFlow(
                    TranslationSettings(provider = TranslationProvider.DEEPL, deeplKey = "test-key:fx"),
                )
            val settingsRepo =
                strictProxy(SettingsRepository::class.java) { name, _ ->
                    check(name == "getTranslationSettings") { "Unexpected $name" }
                    settings
                }
            try {
                val repo = TranslationRepository(client, settingsRepo)

                // Concurrent translate() with identical key -> 1 HTTP call.
                val t1 = async(Dispatchers.Default) { repo.translate("same-text") }
                assertTrue(textStarted.await(2, TimeUnit.SECONDS))
                val t2 = async(Dispatchers.Default) { repo.translate("same-text") }
                Thread.sleep(50)
                textRelease.countDown()
                val (r1, r2) = awaitAll(t1, t2)
                assertEquals("t1:same-text", r1.getOrThrow())
                assertEquals("t1:same-text", r2.getOrThrow())
                assertEquals(1, textCalls.get())

                // Concurrent translateHtml() with identical key -> 1 HTTP call.
                val html = "<p>SAME_HTML_1 " + "x".repeat(3_400) + "</p><p>SAME_HTML_2 " + "y".repeat(3_400) + "</p>"
                val h1 = async(Dispatchers.Default) { repo.translateHtml(html) }
                assertTrue(htmlStarted.await(2, TimeUnit.SECONDS))
                val h2 = async(Dispatchers.Default) { repo.translateHtml(html) }
                Thread.sleep(50)
                htmlRelease.countDown()
                val (hr1, hr2) = awaitAll(h1, h2)
                assertEquals(hr1.getOrThrow(), hr2.getOrThrow())
                assertEquals(1, htmlCalls.get())

                // Distinct cache keys still run concurrently.
                val (da, db) =
                    awaitAll(
                        async(Dispatchers.Default) { repo.translate("distinct-a").getOrThrow() },
                        async(Dispatchers.Default) { repo.translate("distinct-b").getOrThrow() },
                    )
                assertEquals("ok:distinct-a", da)
                assertEquals("ok:distinct-b", db)

                // First caller failure does not poison cache; waiting caller retries and succeeds.
                val f1 = async(Dispatchers.Default) { repo.translate("fail-then-succeed") }
                assertTrue(retryStarted.await(2, TimeUnit.SECONDS))
                val f2 = async(Dispatchers.Default) { repo.translate("fail-then-succeed") }
                Thread.sleep(50)
                retryRelease.countDown()
                val (fr1, fr2) = awaitAll(f1, f2)
                assertTrue(fr1.isFailure)
                assertEquals("recovered:fail-then-succeed", fr2.getOrThrow())
                assertEquals(2, retryCalls.get())
            } finally {
                textRelease.countDown()
                htmlRelease.countDown()
                retryRelease.countDown()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }

    @Test
    fun `translateHtml tolerates spaced placeholders and falls back per corrupted chunk`() =
        runBlocking {
            var mode = "partial_corrupt"
            val client =
                interceptedClient { req ->
                    val body = readRequestBody(req)
                    val texts =
                        (Json.parseToJsonElement(body) as JsonArray)
                            .map { ((it as JsonObject)["Text"] as JsonPrimitive).content }
                    val responseTexts =
                        texts.map { chunk ->
                            when (mode) {
                                "spaced" -> {
                                    chunk
                                        .replace("⟦", "⟦ ")
                                        .replace("⟧", " ⟧")
                                        .replace("Hello", "你好")
                                }

                                "partial_corrupt" -> {
                                    if (chunk.contains("CHUNK2")) {
                                        // Drop markup tokens only in chunk 2.
                                        chunk.replace(Regex("⟦\\d+⟧"), "")
                                    } else {
                                        chunk.replace("CHUNK", "TRANSLATED")
                                    }
                                }

                                else -> {
                                    chunk.replace(Regex("⟦\\d+⟧"), "")
                                }
                            }
                        }
                    val payload =
                        buildJsonArray {
                            responseTexts.forEach { t ->
                                add(
                                    buildJsonObject {
                                        putJsonArray("translations") {
                                            add(buildJsonObject { put("text", t) })
                                        }
                                    },
                                )
                            }
                        }
                    jsonResponse(req, payload.toString())
                }
            val settings =
                MutableStateFlow(
                    TranslationSettings(provider = TranslationProvider.MICROSOFT, microsoftKey = "ms-key"),
                )
            val settingsRepo =
                strictProxy(SettingsRepository::class.java) { name, _ ->
                    check(name == "getTranslationSettings") { "Unexpected $name" }
                    settings
                }
            try {
                val repo = TranslationRepository(client, settingsRepo)

                mode = "spaced"
                val spaced = repo.translateHtml("<p>Hello <code>world</code></p>").getOrThrow()
                assertEquals("<p>你好 <code>world</code></p>", spaced)

                mode = "partial_corrupt"
                val html =
                    (1..3).joinToString("") { idx ->
                        "<p>CHUNK$idx " + "x".repeat(3_400) + "</p>\n"
                    }
                val partial = repo.translateHtml(html).getOrThrow()
                assertTrue(partial.contains("<p>TRANSLATED1 "))
                assertTrue(partial.contains("<p>CHUNK2 "))
                assertTrue(partial.contains("<p>TRANSLATED3 "))
                assertFalse(partial.contains('⟦'))
                assertFalse(partial.contains('⟧'))
                assertEquals(3, Regex("<p>").findAll(partial).count())
                assertEquals(3, Regex("</p>").findAll(partial).count())

                mode = "all_corrupt"
                val allCorruptHtml =
                    (1..2).joinToString("") { idx ->
                        "<p>ALL$idx " + "y".repeat(3_400) + "</p>\n"
                    }
                val failed = repo.translateHtml(allCorruptHtml)
                assertTrue(failed.isFailure)
                assertEquals("Translation lost markup", failed.exceptionOrNull()?.message)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }

    private fun interceptedClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient
            .Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun readRequestBody(request: Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun deeplOkResponse(
        request: Request,
        translated: List<String>,
    ): Response {
        val payload =
            buildJsonObject {
                putJsonArray("translations") {
                    translated.forEach { t -> add(buildJsonObject { put("text", t) }) }
                }
            }
        return jsonResponse(request, payload.toString())
    }

    private fun jsonResponse(
        request: Request,
        body: String,
        code: Int = 200,
    ): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()
}
