package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.CleartextNotPermittedException
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRRORS
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_AUTO
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_CUSTOM
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DEFAULT
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DIRECT
import io.github.tophtab.lspstore.data.remote.DownloadMirrorSettings
import io.github.tophtab.lspstore.data.remote.DownloadMirrorState
import io.github.tophtab.lspstore.data.remote.DownloadMirrorTester
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.MIRRORS
import io.github.tophtab.lspstore.data.remote.Mirror
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.MirrorTester
import io.github.tophtab.lspstore.data.remote.RepoEndpoint
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.isThirdPartyDownloadMirror
import io.github.tophtab.lspstore.data.remote.normalizeCustomMirrorTemplate
import io.github.tophtab.lspstore.data.remote.resolveEffectiveDownloadMirrorId
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.ui.screens.mirrors.MirrorProbeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

class MirrorStateTest {
    private val backup = "https://backup.modules.lsposed.org/"
    private val official = "https://modules.lsposed.org/"

    @Test
    fun endpointRoutingAndFullIndexPreference() {
        RepoEndpoint.entries.forEach { ep -> assertTrue("no host serves $ep", MIRRORS.any { ep in it.endpoints }) }

        val default = MirrorState()
        assertEquals(listOf(backup), default.orderedHosts(RepoEndpoint.INDEX))
        assertEquals(listOf(official), default.orderedHosts(RepoEndpoint.LIST))
        assertEquals(listOf(official, backup), default.orderedHosts(RepoEndpoint.DETAIL))
        assertFalse(default.prefersFullIndex())

        val pinnedBackup = MirrorState().apply { preferred = backup }
        assertEquals(listOf(backup, official), pinnedBackup.orderedHosts(RepoEndpoint.DETAIL))
        assertEquals(listOf(backup), pinnedBackup.orderedHosts(RepoEndpoint.INDEX))
        assertEquals(listOf(official), pinnedBackup.orderedHosts(RepoEndpoint.LIST))
        assertTrue(pinnedBackup.prefersFullIndex())

        val pinnedOfficial = MirrorState().apply { preferred = official }
        assertFalse(pinnedOfficial.prefersFullIndex())

        val unknown = MirrorState().apply { preferred = "https://example.invalid/" }
        RepoEndpoint.entries.forEach { ep ->
            assertEquals(MIRRORS.filter { ep in it.endpoints }.map { it.host }, unknown.orderedHosts(ep))
        }
    }

    @Test
    fun awaitLoadedSuspendsUntilInitialPreferenceArrives() =
        runBlocking {
            val state = MirrorState(initiallyLoaded = false)
            val done = AtomicBoolean(false)
            val waiter =
                launch(Dispatchers.Default) {
                    state.awaitLoaded()
                    done.set(true)
                }
            delay(30)
            assertFalse(done.get())
            state.preferred = backup
            waiter.join()
            assertTrue(done.get() && state.prefersFullIndex())
        }

    @Test
    fun mirrorTesterPropagatesCancellation() =
        runBlocking {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            LoopbackHttpServer { ex ->
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                ex.respond(200)
            }.use { server ->
                val client = createSharedOkHttpClient()
                try {
                    val mirror = Mirror("Test", server.url(), setOf(RepoEndpoint.LIST))
                    val deferred = async(Dispatchers.Default) { MirrorTester(client).test(mirror) }
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    deferred.cancel()
                    assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
                } finally {
                    release.countDown()
                }
            }
        }

    @Test
    fun transientOfficialFailureDoesNotPinSubsequentDetailsToBackup() =
        runBlocking {
            LoopbackHttpServer { it.respondText(200, """{"name":"fixture"}""") }.use { server ->
                val hosts = mutableListOf<String>()
                val client =
                    createHttpClient()
                        .newBuilder()
                        .addInterceptor { chain ->
                            val original = chain.request()
                            hosts += original.url.host
                            if (hosts.size == 1) throw IOException("transient failure")
                            chain.proceed(original.newBuilder().url(server.url("/fixture")).build())
                        }.build()
                val state = MirrorState()
                val api = LsposedRepoApi(client, state, createJson())
                api.moduleDetailConditional("fixture")
                api.moduleDetailConditional("fixture")
                state.preferred = backup
                api.moduleDetailConditional("fixture")
                assertEquals(
                    listOf("modules.lsposed.org", "backup.modules.lsposed.org", "modules.lsposed.org", "backup.modules.lsposed.org"),
                    hosts,
                )
            }
        }

    @Test
    fun downloadMirrorTemplateNormalizationAndThirdPartyFlag() {
        assertEquals("https://mirror.example/{url}", normalizeCustomMirrorTemplate("https://mirror.example"))
        assertEquals("https://mirror.example/{url}", normalizeCustomMirrorTemplate("  HTTPS://mirror.example/  "))
        assertEquals("https://mirror.example/p/{url}", normalizeCustomMirrorTemplate("https://mirror.example/p/{url}"))
        assertNull(normalizeCustomMirrorTemplate(""))
        assertNull(normalizeCustomMirrorTemplate("http://mirror.example/"))
        assertNull(normalizeCustomMirrorTemplate("https://mirror.example/{url}/{url}"))
        assertNull(normalizeCustomMirrorTemplate("https://mirror.example/ bad"))
        assertNull(normalizeCustomMirrorTemplate("https:///path"))

        assertFalse(isThirdPartyDownloadMirror(DOWNLOAD_MIRROR_DEFAULT))
        assertFalse(isThirdPartyDownloadMirror(DOWNLOAD_MIRROR_DIRECT))
        assertTrue(isThirdPartyDownloadMirror(DOWNLOAD_MIRROR_AUTO))
        assertTrue(isThirdPartyDownloadMirror(DOWNLOAD_MIRROR_CUSTOM))
        assertTrue(isThirdPartyDownloadMirror(DOWNLOAD_MIRRORS.first().id))
    }

    @Test
    fun downloadMirrorUrlResolutionRankingAndCooldown() =
        runBlocking {
            val cdn = "https://assets.lsposed.org/Xposed-Modules-Repo/pkg/releases/download/1/app.apk?sign=abc"
            val gh = "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/app.apk"
            val asset = ReleaseAsset("app.apk", cdn, gh, 1024L, 1, "application/vnd.android.package-archive")

            var now = 1_000L
            val state = DownloadMirrorState(initiallyLoaded = false, clock = { now })
            val done = AtomicBoolean(false)
            val waiter =
                launch(Dispatchers.Default) {
                    state.awaitLoaded()
                    done.set(true)
                }
            delay(30)
            assertFalse(done.get())

            state.update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_DEFAULT))
            waiter.join()
            assertTrue(done.get())
            assertEquals(listOf(cdn, gh), state.resolveAssetUrls(asset))

            state.update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_DIRECT))
            assertEquals(listOf(gh, cdn), state.resolveAssetUrls(asset))

            val preset = DOWNLOAD_MIRRORS.first()
            state.update(DownloadMirrorSettings(selectedId = preset.id))
            assertEquals(
                listOf(preset.template.replace("{url}", gh), cdn, gh),
                state.resolveAssetUrls(asset),
            )

            state.update(
                DownloadMirrorSettings(
                    selectedId = DOWNLOAD_MIRROR_CUSTOM,
                    customTemplate = "https://my-proxy.example/",
                ),
            )
            assertEquals(
                listOf("https://my-proxy.example/$gh", cdn, gh),
                state.resolveAssetUrls(asset),
            )

            // Auto mode follows ranked order, includes valid custom mirror, and skips recently failed mirrors.
            val second = DOWNLOAD_MIRRORS[1]
            state.update(
                DownloadMirrorSettings(
                    selectedId = DOWNLOAD_MIRROR_AUTO,
                    customTemplate = "https://my-proxy.example/{url}",
                    rankedIds = listOf(DOWNLOAD_MIRROR_CUSTOM, second.id),
                ),
            )
            val autoUrls = state.resolveAssetUrls(asset)
            assertEquals("https://my-proxy.example/$gh", autoUrls[0])
            assertEquals(second.template.replace("{url}", gh), autoUrls[1])
            assertEquals(listOf(cdn, gh), autoUrls.takeLast(2))
            assertTrue(state.isMirrorUrl(autoUrls[0]))
            assertTrue(state.isMirrorUrl(autoUrls[1]))
            assertFalse(state.isMirrorUrl(cdn))
            assertFalse(state.isMirrorUrl(gh))

            state.markUrlFailed("https://my-proxy.example/$gh")
            val afterFail = state.resolveAssetUrls(asset)
            assertFalse("https://my-proxy.example/$gh" in afterFail)
            assertEquals(second.template.replace("{url}", gh), afterFail[0])

            // Cooldown expires after 10 minutes.
            now += 10 * 60 * 1000L + 1L
            assertEquals("https://my-proxy.example/$gh", state.resolveAssetUrls(asset)[0])
        }

    @Test
    fun downloadMirrorTesterChecksRangeAndZipMagic() =
        runBlocking {
            val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)
            var mode = "ok"
            LoopbackHttpsServer { ex ->
                when (mode) {
                    "ok" -> {
                        ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
                        ex.responseHeaders.add("Content-Range", "bytes 0-${zipBytes.lastIndex}/${zipBytes.size}")
                        ex.sendResponseHeaders(206, zipBytes.size.toLong())
                        ex.responseBody.use { it.write(zipBytes) }
                    }

                    "html" -> {
                        val html = "<html>blocked</html>".toByteArray()
                        ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                        ex.sendResponseHeaders(206, html.size.toLong())
                        ex.responseBody.use { it.write(html) }
                    }

                    else -> {
                        ex.respond(404)
                    }
                }
            }.use { server ->
                val tester =
                    DownloadMirrorTester(
                        server.trustOn(createSharedOkHttpClient()),
                        probeAssetUrl = server.url("/module.apk"),
                    )
                assertTrue(tester.test(null).isSuccess)
                mode = "html"
                assertTrue(tester.test(null).isFailure)
                mode = "404"
                assertTrue(tester.test(null).isFailure)
            }
        }

    @Test
    fun downloadMirrorTesterProbesOfficialCdnFromSignedDetail() =
        runBlocking {
            val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)
            var cdnUrl = ""
            var detailMode = "signed"
            var cdnStatus = 206
            LoopbackHttpsServer { ex ->
                when (ex.requestURI.path) {
                    "/detail.json" -> {
                        val downloadUrl =
                            when (detailMode) {
                                "signed" -> cdnUrl
                                else -> "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/app.apk"
                            }
                        ex.respondText(
                            200,
                            """
                            {
                              "name": "io.github.tophtab.lspstore",
                              "releases": [
                                {
                                  "releaseAssets": [
                                    {"name": "SHA256SUMS", "downloadUrl": "${cdnUrl.replace("/cdn.apk", "/checksum")}"},
                                    {"name": "app.apk", "downloadUrl": "$downloadUrl"}
                                  ]
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }

                    "/cdn.apk" -> {
                        assertEquals("sign=abc", ex.requestURI.query)
                        if (cdnStatus == 206) {
                            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
                            ex.responseHeaders.add("Content-Range", "bytes 0-${zipBytes.lastIndex}/${zipBytes.size}")
                            ex.sendResponseHeaders(206, zipBytes.size.toLong())
                            ex.responseBody.use { it.write(zipBytes) }
                        } else {
                            ex.respond(cdnStatus)
                        }
                    }

                    else -> {
                        ex.respond(404)
                    }
                }
            }.use { server ->
                cdnUrl = server.url("/cdn.apk?sign=abc")
                val tester =
                    DownloadMirrorTester(
                        server.trustOn(createSharedOkHttpClient()),
                        officialDetailUrl = server.url("/detail.json"),
                    )
                assertTrue(tester.testOfficialCdn().isSuccess)

                cdnStatus = 403
                assertTrue(tester.testOfficialCdn().isFailure)

                cdnStatus = 206
                detailMode = "github_only"
                assertTrue(tester.testOfficialCdn().isFailure)
            }
        }

    @Test
    fun downloadMirrorTesterRejectsCleartextHttpRequests() =
        runBlocking {
            val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4)
            val cleartextHits = AtomicInteger(0)
            LoopbackHttpServer { ex ->
                cleartextHits.incrementAndGet()
                ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
                ex.sendResponseHeaders(206, zipBytes.size.toLong())
                ex.responseBody.use { it.write(zipBytes) }
            }.use { httpServer ->
                val plainClient = createSharedOkHttpClient()

                // Direct cleartext probeAssetUrl and officialDetailUrl fail with CleartextNotPermittedException.
                val httpTester =
                    DownloadMirrorTester(
                        plainClient,
                        probeAssetUrl = httpServer.url("/module.apk"),
                        officialDetailUrl = httpServer.url("/detail.json"),
                    )
                assertTrue(httpTester.test(null).exceptionOrNull() is CleartextNotPermittedException)
                assertTrue(httpTester.testOfficialCdn().exceptionOrNull() is CleartextNotPermittedException)

                // Cleartext mirror template and invalid non-HTTP template fail fast without network I/O.
                val templateResult = httpTester.test("${httpServer.url("/mirror/")}{url}")
                assertTrue(templateResult.exceptionOrNull() is CleartextNotPermittedException)
                assertTrue(httpTester.test("ftp://mirror.example/{url}").exceptionOrNull() is IllegalArgumentException)

                // HTTPS detail returning only cleartext CDN URL fails, while mixed http + https selects https.
                var includeHttpsFallback = false
                var httpsCdnUrl = ""
                LoopbackHttpsServer { ex ->
                    when (ex.requestURI.path) {
                        "/detail.json" -> {
                            val assets =
                                buildString {
                                    append("""{"name": "legacy.apk", "downloadUrl": "${httpServer.url("/cdn.apk?sign=inert")}"}""")
                                    if (includeHttpsFallback) {
                                        append(""", {"name": "app.apk", "downloadUrl": "$httpsCdnUrl"}""")
                                    }
                                }
                            ex.respondText(
                                200,
                                """{"name": "io.github.tophtab.lspstore", "releases": [{"releaseAssets": [$assets]}]}""",
                            )
                        }

                        "/cdn.apk" -> {
                            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
                            ex.responseHeaders.add("Content-Range", "bytes 0-${zipBytes.lastIndex}/${zipBytes.size}")
                            ex.sendResponseHeaders(206, zipBytes.size.toLong())
                            ex.responseBody.use { it.write(zipBytes) }
                        }

                        "/downgrade" -> {
                            ex.respond(302, headers = mapOf("Location" to httpServer.url("/module.apk")))
                        }

                        else -> {
                            ex.respond(404)
                        }
                    }
                }.use { httpsServer ->
                    httpsCdnUrl = httpsServer.url("/cdn.apk")
                    val httpsTester =
                        DownloadMirrorTester(
                            httpsServer.trustOn(plainClient),
                            probeAssetUrl = httpsServer.url("/downgrade"),
                            officialDetailUrl = httpsServer.url("/detail.json"),
                        )
                    assertTrue(httpsTester.testOfficialCdn().isFailure)

                    includeHttpsFallback = true
                    assertTrue(httpsTester.testOfficialCdn().isSuccess)

                    // HTTPS -> HTTP downgrade redirect is blocked by followSslRedirects(false).
                    assertTrue(httpsTester.test(null).isFailure)
                }

                assertEquals(0, cleartextHits.get())
            }
        }

    @Test
    fun mirrorProbeStatePartitionsResultsAndRunsHooks() =
        runBlocking {
            val state = MirrorProbeState()
            val events = mutableListOf<String>()
            var persisted: Map<String, Long>? = null

            state.runProbe(
                onBeforeProbe = {
                    events += "before"
                    assertTrue(state.testing)
                    assertFalse(state.probeCompleted)
                    state.retest()
                    assertEquals(0, state.testTick)
                },
                onProbeSuccess = { measured ->
                    events += "success"
                    persisted = measured
                },
            ) {
                listOf(
                    "slow" to suspend { Result.success(180L) },
                    "fast" to suspend { Result.success(42L) },
                    "down" to suspend { Result.failure<Long>(IOException("unreachable")) },
                )
            }

            assertEquals(listOf("before", "success"), events)
            assertEquals(mapOf("slow" to 180L, "fast" to 42L), state.latencies)
            assertEquals(mapOf("slow" to 180L, "fast" to 42L), persisted)
            assertEquals(setOf("down"), state.failures)
            assertEquals("fast", state.fastestId)
            assertTrue(state.probeCompleted)
            assertFalse(state.testing)

            state.retest()
            assertEquals(1, state.testTick)
        }

    @Test
    fun mirrorProbeStateRecordResultUpdatesSingleEntryAndFastest() {
        val state = MirrorProbeState()
        state.applyResults(
            listOf(
                "default" to Result.success(120L),
                "custom" to Result.failure(IOException("timeout")),
            ),
        )
        assertEquals("default", state.fastestId)
        assertEquals(setOf("custom"), state.failures)

        val afterSuccess = state.recordResult("custom", Result.success(35L))
        assertEquals(mapOf("default" to 120L, "custom" to 35L), afterSuccess)
        assertEquals(afterSuccess, state.latencies)
        assertTrue(state.failures.isEmpty())
        assertEquals("custom", state.fastestId)

        val afterFailure = state.recordResult("custom", Result.failure(IOException("reset")))
        assertEquals(mapOf("default" to 120L), afterFailure)
        assertEquals(afterFailure, state.latencies)
        assertEquals(setOf("custom"), state.failures)
        assertEquals("default", state.fastestId)

        val afterRemoveFailure = state.removeResult("custom")
        assertEquals(mapOf("default" to 120L), afterRemoveFailure)
        assertTrue(state.failures.isEmpty())
        assertEquals("default", state.fastestId)

        state.recordResult("custom", Result.success(20L))
        assertEquals("custom", state.fastestId)
        val afterRemoveLatency = state.removeResult("custom")
        assertEquals(mapOf("default" to 120L), afterRemoveLatency)
        assertEquals("default", state.fastestId)
    }

    @Test
    fun resolveEffectiveDownloadMirrorIdAndClearCustomFallback() {
        val presetId = DOWNLOAD_MIRRORS.first().id
        assertEquals(DOWNLOAD_MIRROR_DEFAULT, resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_DEFAULT, ""))
        assertEquals(DOWNLOAD_MIRROR_DIRECT, resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_DIRECT, ""))
        assertEquals(DOWNLOAD_MIRROR_AUTO, resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_AUTO, ""))
        assertEquals(presetId, resolveEffectiveDownloadMirrorId(presetId, ""))
        assertEquals(
            DOWNLOAD_MIRROR_CUSTOM,
            resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_CUSTOM, "https://my-proxy.example/"),
        )
        assertEquals(DOWNLOAD_MIRROR_DEFAULT, resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_CUSTOM, ""))
        assertEquals(DOWNLOAD_MIRROR_DEFAULT, resolveEffectiveDownloadMirrorId(DOWNLOAD_MIRROR_CUSTOM, "http://insecure.example/"))
        assertEquals(DOWNLOAD_MIRROR_DEFAULT, resolveEffectiveDownloadMirrorId("retired_mirror", "https://my-proxy.example/"))

        val cdn = "https://assets.lsposed.org/Xposed-Modules-Repo/pkg/releases/download/1/app.apk?sign=abc"
        val gh = "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/app.apk"
        val asset = ReleaseAsset("app.apk", gh, cdn, 1024L, 1, "application/vnd.android.package-archive")
        val state = DownloadMirrorState()

        // Unknown ID and empty custom template both resolve identically to default rawUrls order.
        state.update(DownloadMirrorSettings(selectedId = "retired_mirror"))
        assertEquals(listOf(gh, cdn), state.resolveAssetUrls(asset))

        state.update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_CUSTOM, customTemplate = ""))
        assertEquals(listOf(gh, cdn), state.resolveAssetUrls(asset))

        // Auto mode stops routing through the custom mirror and clears cooldown once custom mirror is cleared.
        val second = DOWNLOAD_MIRRORS[1]
        state.update(
            DownloadMirrorSettings(
                selectedId = DOWNLOAD_MIRROR_AUTO,
                customTemplate = "https://my-proxy.example/{url}",
                rankedIds = listOf(DOWNLOAD_MIRROR_CUSTOM, second.id),
            ),
        )
        assertEquals("https://my-proxy.example/$gh", state.resolveAssetUrls(asset).first())
        state.markUrlFailed(second.template.replace("{url}", gh))
        assertFalse(second.template.replace("{url}", gh) in state.resolveAssetUrls(asset))

        state.update(
            DownloadMirrorSettings(
                selectedId = DOWNLOAD_MIRROR_AUTO,
                customTemplate = "",
                rankedIds = listOf(second.id),
            ),
        )
        val afterClear = state.resolveAssetUrls(asset)
        assertFalse(afterClear.any { it.startsWith("https://my-proxy.example/") })
        assertEquals(second.template.replace("{url}", gh), afterClear.first())
    }
}
