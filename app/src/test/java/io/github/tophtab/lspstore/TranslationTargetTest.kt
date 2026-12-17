package io.github.tophtab.lspstore

import com.sun.net.httpserver.HttpServer
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.translation.translationTarget
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * The target follows the app language, but providers spell the same language
 * differently. These are the spellings the settings no longer ask the user for.
 */
class TranslationTargetTest {

    @Test
    fun `chinese keeps its script`() {
        val simplified = Locale.forLanguageTag("zh-CN")
        val traditional = Locale.forLanguageTag("zh-TW")

        assertEquals("ZH-HANS", translationTarget(TranslationProvider.DEEPL, simplified))
        assertEquals("ZH-HANT", translationTarget(TranslationProvider.DEEPL, traditional))
        assertEquals("zh-CN", translationTarget(TranslationProvider.GOOGLE, simplified))
        assertEquals("zh-TW", translationTarget(TranslationProvider.GOOGLE, traditional))
        assertEquals("zh-Hans", translationTarget(TranslationProvider.MICROSOFT, simplified))
        assertEquals("zh-Hant", translationTarget(TranslationProvider.MICROSOFT, traditional))
        assertEquals("zh", translationTarget(TranslationProvider.LIBRE_TRANSLATE, traditional))
    }

    @Test
    fun `deepL gets the region it needs`() {
        assertEquals("EN-US", translationTarget(TranslationProvider.DEEPL, Locale.US))
        assertEquals("EN-GB", translationTarget(TranslationProvider.DEEPL, Locale.UK))
        assertEquals("PT-BR", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("pt-BR")))
        assertEquals("PT-PT", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("pt-PT")))
        assertEquals("NB", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("nb-NO")))
    }

    @Test
    fun `an undetermined language falls back to English`() {
        assertEquals("EN-US", translationTarget(TranslationProvider.DEEPL, Locale.forLanguageTag("und")))
        assertEquals("en", translationTarget(TranslationProvider.GOOGLE, Locale.forLanguageTag("und")))
    }

    @Test
    fun `translation repository isolates libre url cache evicts by char budget and propagates cancellation`() = runBlocking {
        val calls = AtomicInteger(0)
        val slowStarted = CountDownLatch(1)
        val slowRelease = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            fun reply(path: String, text: () -> String) = createContext(path) { ex ->
                val body = """{"translatedText":"${text()}"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            reply("/a") { "res-${calls.incrementAndGet().toString().padStart(6, '0')}" }
            reply("/b") { "alt-${calls.incrementAndGet().toString().padStart(6, '0')}" }
            reply("/slow") {
                slowStarted.countDown()
                slowRelease.await(5, TimeUnit.SECONDS)
                "slow"
            }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val settings = MutableStateFlow(TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "$base/a"))
        val settingsRepo = Proxy.newProxyInstance(
            SettingsRepository::class.java.classLoader,
            arrayOf(SettingsRepository::class.java),
        ) { _, method, _ ->
            if (method.name == "getTranslationSettings") settings else error("Unexpected ${method.name}")
        } as SettingsRepository
        val client = createTranslationHttpClient()
        try {
            // Budget fits at most two 10-char translations.
            val repo = TranslationRepository(client, settingsRepo, maxCacheEntries = 100, maxCacheChars = 20)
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

            // Switching LibreTranslate URL separates cache keys.
            settings.value = TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "$base/b")
            assertTrue(repo.translate("one").getOrThrow().startsWith("alt-"))
            assertEquals(5, calls.get())

            // Cancellation must propagate out of translate().
            settings.value = TranslationSettings(TranslationProvider.LIBRE_TRANSLATE, libreUrl = "$base/slow")
            val deferred = async(Dispatchers.Default) { repo.translate("cancel me") }
            assertTrue(slowStarted.await(2, TimeUnit.SECONDS))
            deferred.cancel()
            assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
        } finally {
            slowRelease.countDown()
            client.close()
            server.stop(0)
        }
    }
}
