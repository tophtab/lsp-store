package io.github.tophtab.lspstore

import android.content.SharedPreferences
import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiErrorReason
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createProbeHttpClient
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.webdav.CredentialStore
import io.github.tophtab.lspstore.data.webdav.ENCRYPTED_SECRET_PREFIX
import io.github.tophtab.lspstore.ui.resolveAiErrorMessage
import io.github.tophtab.lspstore.ui.screens.detail.AiBodyLine
import io.github.tophtab.lspstore.ui.screens.detail.AiBodySection
import io.github.tophtab.lspstore.ui.screens.detail.AiSlotState
import io.github.tophtab.lspstore.ui.screens.detail.parseAiBody
import io.github.tophtab.lspstore.ui.screens.detail.syncCached
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory

class AiClientTest {
    @get:Rule val tempFolder = TemporaryFolder()

    @Test
    fun cacheFileForPreventsPathTraversal() {
        val dir = tempFolder.newFolder("starry_ai")
        val traversal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "../../etc/passwd")
        val slash = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.ANALYZE, "com.a/../../evil")
        val normal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")

        assertEquals(dir.canonicalFile, traversal.canonicalFile.parentFile)
        assertEquals(dir.canonicalFile, slash.canonicalFile.parentFile)
        assertFalse(".." in traversal.name || '/' in traversal.name)
        assertNotEquals(traversal.name, normal.name)
    }

    @Test
    fun readCachedAnswerRunsCacheDirResolutionAndReadOffCallerThread() =
        runBlocking {
            val callerThread = Thread.currentThread()
            val dir = tempFolder.newFolder("starry_ai_io")
            val file = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")
            file.writeText("expected-hash\nCached explanation")

            var resolveThread: Thread? = null
            val answer =
                ModuleAiService.readCachedAnswerOnIo(
                    resolveDir = {
                        resolveThread = Thread.currentThread()
                        dir
                    },
                    kind = ModuleAiService.Kind.EXPLAIN,
                    packageName = "com.example.module",
                    expectedHash = "expected-hash",
                )
            assertEquals("Cached explanation", answer)
            assertNotEquals(callerThread, resolveThread)

            val mismatch =
                ModuleAiService.readCachedAnswerOnIo(
                    resolveDir = { dir },
                    kind = ModuleAiService.Kind.EXPLAIN,
                    packageName = "com.example.module",
                    expectedHash = "wrong-hash",
                )
            assertNull(mismatch)
            assertFalse(file.exists())
        }

    @Test
    fun promptFingerprintInvalidatesCacheOnInputChangeAndHitsWhenUnchanged() =
        runBlocking {
            val dir = tempFolder.newFolder("starry_ai_fp")
            val pkg = "com.example.module"
            val detail =
                uiDetail(module = uiModule(packageName = pkg, title = "Sample"))
                    .copy(scope = listOf("com.target.app"))
            val device = "Pixel 9 / Android 15"
            val baseModules = listOf(uiInstalled("com.other.mod", label = "Other"))
            val baseScope = listOf("com.target.app" to false)

            fun explainHash(
                readme: String = "Initial README",
                model: String = "deepseek-chat",
                locale: String = "zh-CN",
            ): String =
                ModuleAiService.promptFingerprint(
                    model = model,
                    localeTag = locale,
                    system = ModuleAiService.explainSystemPrompt(Locale.forLanguageTag(locale)),
                    prompt = ModuleAiService.buildExplainPrompt(detail, readme),
                )

            fun analyzeHash(
                readme: String = "Initial README",
                modules: List<io.github.tophtab.lspstore.domain.model.InstalledModule> = baseModules,
                scopeStatus: List<Pair<String, Boolean>> = baseScope,
                model: String = "deepseek-chat",
                locale: String = "zh-CN",
            ): String =
                ModuleAiService.promptFingerprint(
                    model = model,
                    localeTag = locale,
                    system = ModuleAiService.analyzeSystemPrompt(Locale.forLanguageTag(locale)),
                    prompt = ModuleAiService.buildAnalyzePrompt(detail, device, modules, scopeStatus, readme),
                )

            val initialExplainHash = explainHash()
            val explainFile = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, pkg)
            explainFile.writeText("$initialExplainHash\nCached explain")
            assertEquals(
                "Cached explain",
                ModuleAiService.readCachedAnswerOnIo({ dir }, ModuleAiService.Kind.EXPLAIN, pkg, initialExplainHash),
            )
            assertNotEquals(initialExplainHash, explainHash(readme = "Updated README"))
            assertNotEquals(initialExplainHash, explainHash(model = "deepseek-reasoner"))
            assertNotEquals(initialExplainHash, explainHash(locale = "en-US"))
            assertNull(
                ModuleAiService.readCachedAnswerOnIo(
                    { dir },
                    ModuleAiService.Kind.EXPLAIN,
                    pkg,
                    explainHash(model = "deepseek-reasoner"),
                ),
            )
            assertFalse(explainFile.exists())

            val initialAnalyzeHash = analyzeHash()
            val analyzeFile = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.ANALYZE, pkg)
            analyzeFile.writeText("$initialAnalyzeHash\n结论：不建议")
            assertEquals(
                "结论：不建议",
                ModuleAiService.readCachedAnswerOnIo({ dir }, ModuleAiService.Kind.ANALYZE, pkg, initialAnalyzeHash),
            )
            assertNotEquals(initialAnalyzeHash, analyzeHash(readme = "Updated README"))
            assertNotEquals(initialAnalyzeHash, analyzeHash(modules = baseModules + uiInstalled("com.conflict.mod")))
            assertNotEquals(initialAnalyzeHash, analyzeHash(scopeStatus = listOf("com.target.app" to true)))
            assertNotEquals(initialAnalyzeHash, analyzeHash(model = "deepseek-reasoner"))
            assertNotEquals(initialAnalyzeHash, analyzeHash(locale = "en-US"))
            assertNull(
                ModuleAiService.readCachedAnswerOnIo(
                    { dir },
                    ModuleAiService.Kind.ANALYZE,
                    pkg,
                    analyzeHash(scopeStatus = listOf("com.target.app" to true)),
                ),
            )
            assertFalse(analyzeFile.exists())
        }

    @Test
    fun aiSlotSyncCachedUpdatesClearsStaleAndPreservesInFlightLoading() {
        val stale = AiSlotState(text = "Old verdict", loading = false, error = "Old error")
        assertEquals(AiSlotState(text = "Fresh verdict"), stale.syncCached("Fresh verdict"))
        assertEquals(AiSlotState(text = null), stale.syncCached(null))

        val inFlight = AiSlotState(text = "Old verdict", loading = true, error = null)
        assertEquals(inFlight, inFlight.syncCached(null))
        assertEquals(inFlight, inFlight.syncCached("Fresh verdict"))
    }

    @Test
    fun listModelsReadsOpenAiShapeAndUsesDraftEndpoint() =
        runBlocking {
            val paths = mutableListOf<String>()
            var authorization: String? = null
            LoopbackHttpServer { exchange ->
                paths += exchange.requestURI.path
                authorization = exchange.requestHeaders.getFirst("Authorization")
                exchange.respondText(
                    200,
                    """{"object":"list","data":[{"id":"deepseek-chat","object":"model","created":1700000000,"owned_by":"proxy","context_length":1000000},{"id":"deepseek-reasoner"},{"id":"deepseek-chat"}]}""",
                )
            }.use { server ->
                val http = createAiHttpClient(createSharedOkHttpClient())
                try {
                    val client =
                        AiClient(
                            loadConfig = { AiConfigStore.Config("http://127.0.0.1:${server.port}/v1", "test", "unused") },
                            client = http,
                        )
                    val models = client.listModels("http://127.0.0.1:${server.port}/v1/", "sk-draft")
                    val fromModelsPath = client.listModels("http://127.0.0.1:${server.port}/v1/models", "sk-draft")
                    assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), models)
                    assertEquals(models, fromModelsPath)
                    assertEquals(listOf("/v1/models", "/v1/models"), paths)
                    assertEquals("Bearer sk-draft", authorization)
                    val ex =
                        assertThrows(AiException::class.java) {
                            runBlocking { client.listModels("not a url", "sk-draft") }
                        }
                    assertEquals(AiErrorReason.INVALID_BASE_URL, ex.reason)
                    assertNull(ex.statusCode)
                } finally {
                    http.dispatcher.executorService.shutdown()
                    http.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun schemeLessBaseUrlDefaultsToHttps() {
        assertEquals("https://api.deepseek.com/v1", AiConfigStore.normalizeBaseUrl(" api.deepseek.com/v1/ "))
        assertEquals("https://api.deepseek.com", AiConfigStore.normalizeBaseUrl("api.deepseek.com"))
        assertEquals("https://proxy.example.com/v1", AiConfigStore.normalizeBaseUrl("https://proxy.example.com/v1/"))
        assertEquals("http://192.168.1.10:8080/v1", AiConfigStore.normalizeBaseUrl("http://192.168.1.10:8080/v1"))
        assertEquals("https://host/v1", AiConfigStore.normalizeBaseUrl("//host/v1"))
        assertEquals("", AiConfigStore.normalizeBaseUrl("   "))
    }

    @Test
    fun disabledConfigIsNotReadyAndBlocksChat() {
        val disabled = AiConfigStore.Config("https://api.example.com/v1", "gpt-5", "sk-test", enabled = false)
        assertTrue(disabled.configured)
        assertFalse(disabled.ready)

        val http = createAiHttpClient(createSharedOkHttpClient())
        try {
            val client = AiClient(loadConfig = { disabled }, client = http)
            val ex =
                assertThrows(AiException::class.java) {
                    runBlocking { client.chat("sys", "user") }
                }
            assertEquals(AiErrorReason.DISABLED, ex.reason)
            assertNull(ex.statusCode)
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun streamReadFailureIsWrappedInAiException() =
        runBlocking {
            LoopbackHttpServer { exchange ->
                exchange.respondTruncated(
                    status = 200,
                    body = """{"choices":""".toByteArray(),
                    advertisedLength = 1000L,
                    contentType = "application/json",
                )
            }.use { server ->
                val http = createAiHttpClient(createSharedOkHttpClient())
                try {
                    val client =
                        AiClient(
                            loadConfig = { AiConfigStore.Config(server.url(""), "test", "sk-test") },
                            client = http,
                        )
                    val ex = assertThrows(AiException::class.java) { runBlocking { client.chat("sys", "user") } }
                    assertEquals(AiErrorReason.NETWORK, ex.reason)
                    assertTrue(ex.cause is IOException)
                    assertFalse(ex.message.orEmpty().contains("choices"))
                } finally {
                    http.dispatcher.executorService.shutdown()
                    http.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun httpClientsBlockSslDowngradesWhilePreservingHttpsRedirectsAndLanHttpAi() =
        runBlocking {
            val shared = createSharedOkHttpClient()
            val repo = createHttpClient(shared)
            val probe = createProbeHttpClient(shared)
            val translation = createTranslationHttpClient(shared)
            val ai = createAiHttpClient(shared)
            try {
                assertFalse(shared.followSslRedirects)
                assertFalse(repo.followSslRedirects)
                assertFalse(probe.followSslRedirects)
                assertFalse(translation.followSslRedirects)
                assertFalse(ai.followSslRedirects)
                assertTrue(repo.followRedirects)
                assertTrue(probe.followRedirects)
                assertFalse(translation.followRedirects)
                assertFalse(ai.followRedirects)

                val httpHits = AtomicInteger(0)
                LoopbackHttpServer { ex ->
                    httpHits.incrementAndGet()
                    ex.respondText(200, """{"ok":true}""")
                }.use { httpServer ->
                    assertThrows(IOException::class.java) {
                        repo.newCall(Request.Builder().url(httpServer.url("/index.json")).build()).execute().close()
                    }
                    assertEquals(0, httpHits.get())

                    lateinit var httpsServer: LoopbackHttpsServer
                    httpsServer =
                        LoopbackHttpsServer { ex ->
                            when (ex.requestURI.path) {
                                "/downgrade" -> ex.respond(302, headers = mapOf("Location" to httpServer.url("/target")))
                                "/v1/models" -> ex.respond(307, headers = mapOf("Location" to httpServer.url("/v1/models")))
                                "/redirect" -> ex.respond(302, headers = mapOf("Location" to httpsServer.url("/final")))
                                "/final" -> ex.respondText(200, """{"ok":true}""")
                                else -> ex.respond(404)
                            }
                        }
                    httpsServer.use {
                        val trustedRepo = httpsServer.trustOn(repo)
                        val downgradeResponse =
                            trustedRepo
                                .newCall(
                                    Request.Builder().url(httpsServer.url("/downgrade")).build(),
                                ).execute()
                        downgradeResponse.use { assertEquals(302, it.code) }
                        assertEquals(0, httpHits.get())

                        val okResponse =
                            trustedRepo
                                .newCall(
                                    Request.Builder().url(httpsServer.url("/redirect")).build(),
                                ).execute()
                        okResponse.use { assertEquals(200, it.code) }

                        val aiClient =
                            AiClient(
                                loadConfig = { AiConfigStore.Config(httpsServer.url("/v1"), "test", "sk-secret") },
                                client = httpsServer.trustOn(ai),
                            )
                        assertThrows(AiException::class.java) {
                            runBlocking { aiClient.listModels(httpsServer.url("/v1"), "sk-secret") }
                        }
                        assertEquals(0, httpHits.get())
                    }
                }
            } finally {
                shared.dispatcher.executorService.shutdown()
                shared.connectionPool.evictAll()
            }
        }

    @Test
    fun aiConfigStoreEncryptsKeyMigratesLegacyPlaintextAndFailsClosed() {
        val values = linkedMapOf<String, Any?>()
        val prefs = inMemorySharedPreferences(values)
        var invalidated = false
        val credentials =
            object : CredentialStore {
                override fun encrypt(plaintext: String): String = Base64.getEncoder().encodeToString("ai:${plaintext.reversed()}".toByteArray(Charsets.UTF_8))

                override fun decrypt(stored: String): String? {
                    if (invalidated) return null
                    val decoded =
                        runCatching {
                            String(Base64.getDecoder().decode(stored), Charsets.UTF_8)
                        }.getOrNull() ?: return null
                    return decoded.takeIf { it.startsWith("ai:") }?.removePrefix("ai:")?.reversed()
                }
            }
        val store = AiConfigStore(prefsProvider = { prefs }, credentials = credentials)

        store.save(AiConfigStore.Config("https://api.example.com/v1", "deepseek-chat", "sk-secret-key", enabled = true))
        val storedCipher = values[AiConfigStore.KEY_KEY] as String
        assertTrue(storedCipher.startsWith(ENCRYPTED_SECRET_PREFIX))
        assertFalse("sk-secret-key" in storedCipher)
        assertEquals("sk-secret-key", store.configFlow.value.key)
        assertEquals("sk-secret-key", store.load().key)

        // Blank keys remain empty rather than encrypting an empty payload.
        store.save(AiConfigStore.Config("https://api.example.com/v1", "deepseek-chat", "   ", enabled = false))
        assertEquals("", values[AiConfigStore.KEY_KEY])
        assertEquals("", store.load().key)

        // Legacy plaintext key is returned intact and transparently migrated to ciphertext.
        values[AiConfigStore.KEY_KEY] = "sk-legacy-plain"
        values[AiConfigStore.KEY_ENABLED] = true
        val migrated = store.load()
        assertEquals("sk-legacy-plain", migrated.key)
        assertTrue(migrated.ready)
        val migratedStored = values[AiConfigStore.KEY_KEY] as String
        assertTrue(migratedStored.startsWith(ENCRYPTED_SECRET_PREFIX))
        assertFalse("sk-legacy-plain" in migratedStored)

        // Invalidated keystore fails closed to an empty string without crashing.
        invalidated = true
        val afterInvalidation = store.load()
        assertEquals("", afterInvalidation.key)
        assertFalse(afterInvalidation.configured)
        assertFalse(afterInvalidation.ready)
    }

    @Test
    fun aiClientClassifiesHttpEmptyAndConfigErrorsWithoutLeakingBody() =
        runBlocking {
            val http = createAiHttpClient(createSharedOkHttpClient())
            try {
                val unconfigured = AiClient(loadConfig = { AiConfigStore.Config("https://api.example.com", "m", "", enabled = true) }, client = http)
                val unconfiguredEx = assertThrows(AiException::class.java) { runBlocking { unconfigured.chat("sys", "user") } }
                assertEquals(AiErrorReason.NOT_CONFIGURED, unconfiguredEx.reason)

                var nextStatus = 200
                var nextBody = """{"choices":[{"message":{"role":"assistant","content":"   "}}]}"""
                LoopbackHttpServer { exchange ->
                    exchange.respondText(nextStatus, nextBody)
                }.use { server ->
                    val client =
                        AiClient(
                            loadConfig = { AiConfigStore.Config(server.url("/v1"), "test", "sk-test") },
                            client = http,
                        )
                    val emptyEx = assertThrows(AiException::class.java) { runBlocking { client.chat("sys", "user") } }
                    assertEquals(AiErrorReason.EMPTY_RESPONSE, emptyEx.reason)

                    val cases =
                        listOf(
                            401 to AiErrorReason.UNAUTHORIZED,
                            402 to AiErrorReason.PAYMENT_REQUIRED,
                            429 to AiErrorReason.RATE_LIMITED,
                            503 to AiErrorReason.HTTP_STATUS,
                        )
                    for ((code, expectedReason) in cases) {
                        nextStatus = code
                        nextBody = """{"error":"secret-server-body-leak-$code"}"""
                        val ex = assertThrows(AiException::class.java) { runBlocking { client.chat("sys", "user") } }
                        assertEquals(expectedReason, ex.reason)
                        assertEquals(code, ex.statusCode)
                        assertFalse(ex.message.orEmpty().contains("secret-server-body-leak"))
                    }
                }
            } finally {
                http.dispatcher.executorService.shutdown()
                http.connectionPool.evictAll()
            }
        }

    @Test
    fun localizedAiErrorMappingCoversLocalesAndNeverLeaksRawDetails() {
        val localeDirs = listOf("values", "values-ja", "values-zh-rCN")
        for (dir in localeDirs) {
            val strings = loadStringsXml(dir)
            val getString: (Int) -> String = { id -> strings.getValue(stringResName(id)) }
            val getIntString: (Int, Int) -> String = { id, arg ->
                String.format(Locale.US, strings.getValue(stringResName(id)), arg)
            }

            assertEquals(strings["ai_error_disabled"], AiException(AiErrorReason.DISABLED).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_not_configured"], AiException(AiErrorReason.NOT_CONFIGURED).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_invalid_base_url"], AiException(AiErrorReason.INVALID_BASE_URL).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_empty_response"], AiException(AiErrorReason.EMPTY_RESPONSE).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_unauthorized"], AiException(AiErrorReason.UNAUTHORIZED, 401).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_payment_required"], AiException(AiErrorReason.PAYMENT_REQUIRED, 402).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            assertEquals(strings["ai_error_rate_limited"], AiException(AiErrorReason.RATE_LIMITED, 429).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString))
            val httpMsg = AiException(AiErrorReason.HTTP_STATUS, 502).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString)
            assertEquals(String.format(Locale.US, strings.getValue("ai_error_http_status"), 502), httpMsg)

            val networkMsg = AiException(AiErrorReason.NETWORK, cause = UnknownHostException("secret.internal.host")).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString)
            assertEquals(strings["error_network"], networkMsg)
            assertFalse(networkMsg.contains("secret.internal.host"))

            val timeoutMsg = AiException(AiErrorReason.NETWORK, cause = SocketTimeoutException("read timed out secret")).resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString)
            assertEquals(strings["error_timeout"], timeoutMsg)
            assertFalse(timeoutMsg.contains("secret"))

            val actionFallback = IllegalStateException("raw-boom-stack").resolveAiErrorMessage(R.string.ai_action_failed, getString, getIntString)
            assertEquals(strings["ai_action_failed"], actionFallback)
            assertFalse(actionFallback.contains("raw-boom-stack"))
            assertFalse(actionFallback.contains("IllegalStateException"))
        }
    }

    @Test
    fun promptsAdaptToLocaleAndParseAiBodySupportsSquareAndCjkBrackets() {
        val zhExplain = ModuleAiService.explainSystemPrompt(Locale.SIMPLIFIED_CHINESE)
        val zhAnalyze = ModuleAiService.analyzeSystemPrompt(Locale.SIMPLIFIED_CHINESE)
        assertTrue(zhExplain.contains("只用简体中文"))
        assertTrue(zhAnalyze.contains("结论：推荐"))

        val enExplain = ModuleAiService.explainSystemPrompt(Locale.US)
        val enAnalyze = ModuleAiService.analyzeSystemPrompt(Locale.US)
        assertFalse(enExplain.contains("只用简体中文"))
        assertFalse(enAnalyze.contains("只用简体中文"))
        assertTrue(enExplain.contains("English"))
        assertTrue(enAnalyze.contains("Verdict: Recommended"))
        assertTrue(enAnalyze.contains("Verdict: Not recommended"))

        val jaExplain = ModuleAiService.explainSystemPrompt(Locale.JAPAN)
        val jaAnalyze = ModuleAiService.analyzeSystemPrompt(Locale.JAPAN)
        assertFalse(jaExplain.contains("只用简体中文"))
        assertTrue(jaExplain.contains("Japanese"))
        assertTrue(jaAnalyze.contains("Japanese"))
        assertTrue(jaAnalyze.contains("Verdict: Unnecessary"))

        val englishBody =
            """
            [Summary] Removes splash ads cleanly
            [Why]
            · Target app is installed on this phone
            - No overlap with installed modules
            【Notes】
            Requires soft reboot
            """.trimIndent()
        assertEquals(
            listOf(
                AiBodySection("Summary", listOf(AiBodyLine("Removes splash ads cleanly", isBullet = false))),
                AiBodySection(
                    "Why",
                    listOf(
                        AiBodyLine("Target app is installed on this phone", isBullet = true),
                        AiBodyLine("No overlap with installed modules", isBullet = true),
                    ),
                ),
                AiBodySection("Notes", listOf(AiBodyLine("Requires soft reboot", isBullet = false))),
            ),
            parseAiBody(englishBody),
        )
    }

    private fun stringResName(id: Int): String =
        when (id) {
            R.string.ai_action_failed -> "ai_action_failed"
            R.string.ai_error_disabled -> "ai_error_disabled"
            R.string.ai_error_not_configured -> "ai_error_not_configured"
            R.string.ai_error_invalid_base_url -> "ai_error_invalid_base_url"
            R.string.ai_error_empty_response -> "ai_error_empty_response"
            R.string.ai_error_unauthorized -> "ai_error_unauthorized"
            R.string.ai_error_payment_required -> "ai_error_payment_required"
            R.string.ai_error_rate_limited -> "ai_error_rate_limited"
            R.string.ai_error_http_status -> "ai_error_http_status"
            R.string.error_network -> "error_network"
            R.string.error_timeout -> "error_timeout"
            R.string.error_http -> "error_http"
            else -> error("Unmapped string res id: $id")
        }

    private fun loadStringsXml(valuesDir: String): Map<String, String> {
        val candidates =
            listOf(
                File("src/main/res/$valuesDir/strings.xml"),
                File("app/src/main/res/$valuesDir/strings.xml"),
            )
        val file = candidates.firstOrNull { it.isFile } ?: error("Could not find $valuesDir/strings.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            map[name] = node.textContent.replace("\\'", "'")
        }
        return map
    }

    private fun inMemorySharedPreferences(values: MutableMap<String, Any?>): SharedPreferences =
        object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)

            override fun getString(
                key: String?,
                defValue: String?,
            ): String? = values[key] as? String ?: defValue

            override fun getStringSet(
                key: String?,
                defValues: MutableSet<String>?,
            ): MutableSet<String>? = defValues

            override fun getInt(
                key: String?,
                defValue: Int,
            ): Int = values[key] as? Int ?: defValue

            override fun getLong(
                key: String?,
                defValue: Long,
            ): Long = values[key] as? Long ?: defValue

            override fun getFloat(
                key: String?,
                defValue: Float,
            ): Float = values[key] as? Float ?: defValue

            override fun getBoolean(
                key: String?,
                defValue: Boolean,
            ): Boolean = values[key] as? Boolean ?: defValue

            override fun contains(key: String?): Boolean = values.containsKey(key)

            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

            override fun edit(): SharedPreferences.Editor =
                object : SharedPreferences.Editor {
                    private val pending = linkedMapOf<String, Any?>()

                    override fun putString(
                        key: String?,
                        value: String?,
                    ) = apply { if (key != null) pending[key] = value }

                    override fun putStringSet(
                        key: String?,
                        values: MutableSet<String>?,
                    ) = apply { if (key != null) pending[key] = values }

                    override fun putInt(
                        key: String?,
                        value: Int,
                    ) = apply { if (key != null) pending[key] = value }

                    override fun putLong(
                        key: String?,
                        value: Long,
                    ) = apply { if (key != null) pending[key] = value }

                    override fun putFloat(
                        key: String?,
                        value: Float,
                    ) = apply { if (key != null) pending[key] = value }

                    override fun putBoolean(
                        key: String?,
                        value: Boolean,
                    ) = apply { if (key != null) pending[key] = value }

                    override fun remove(key: String?) = apply { if (key != null) pending[key] = null }

                    override fun clear() =
                        apply {
                            values.clear()
                            pending.clear()
                        }

                    override fun commit(): Boolean {
                        apply()
                        return true
                    }

                    override fun apply() {
                        pending.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
                    }
                }
        }
}
