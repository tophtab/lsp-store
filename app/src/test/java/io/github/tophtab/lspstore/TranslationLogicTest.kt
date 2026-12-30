package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.translation.ContentLanguage
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.translation.translationLanguage
import io.github.tophtab.lspstore.data.translation.translationTarget
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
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
        assertEquals("zh", ContentLanguage.detect("日本語説明のテスト"))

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
}
