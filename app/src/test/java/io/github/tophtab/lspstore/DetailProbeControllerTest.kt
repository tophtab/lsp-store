package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.usecase.ReleaseProbeRequests
import io.github.tophtab.lspstore.domain.usecase.ResolveVariantUseCase
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.ui.screens.detail.DetailProbeController
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import io.github.tophtab.lspstore.ui.screens.detail.findInstalledCopyOrFallback
import io.github.tophtab.lspstore.ui.screens.detail.loadModuleDetailPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DetailProbeControllerTest {
    @Test
    fun aSingleApkClearsOldPickerMetadataWithoutProbing() =
        runTest {
            val state = MutableStateFlow(ModuleDetailUiState(isProbing = true, probedTag = "old", probes = mapOf("old" to ApkMeta())))
            var calls = 0
            val controller =
                controller(
                    this,
                    state,
                    ApkProbe {
                        calls++
                        null
                    },
                )
            controller.probeRelease(uiRelease(), forceProbe = true)
            runCurrent()
            assertEquals(0, calls)
            assertFalse(state.value.isProbing)
            assertTrue(state.value.probes.isEmpty())
            assertNull(state.value.probedTag)
            assertNull(state.value.variantResolution)
        }

    @Test
    fun aReloadWithTheSameTagRejectsTheOldRequestsMetadata() =
        runTest {
            val state = MutableStateFlow(ModuleDetailUiState())
            val old = uiRelease(names = listOf("old-a.apk", "old-b.apk"))
            val fresh = uiRelease(names = listOf("new-a.apk", "new-b.apk"))
            val controller =
                controller(
                    this,
                    state,
                    ApkProbe { asset ->
                        if (asset.name.startsWith("old")) withContext(NonCancellable) { delay(100) }
                        ApkMeta(packageName = asset.name, versionCode = 2)
                    },
                )
            controller.probeRelease(old, forceProbe = true)
            runCurrent()
            assertTrue(state.value.isProbing)
            controller.probeRelease(fresh, forceProbe = true)
            advanceUntilIdle()
            assertEquals(fresh, state.value.probedRelease)
            assertEquals(setOf("new-a.apk", "new-b.apk"), state.value.probes.keys)
            assertFalse(state.value.isProbing)
        }

    @Test
    fun loadCancellationDoesNotRepopulateClearedMetadata() =
        runTest {
            val state = MutableStateFlow(ModuleDetailUiState())
            val controller =
                controller(
                    this,
                    state,
                    ApkProbe {
                        withContext(NonCancellable) { delay(100) }
                        ApkMeta(packageName = "late")
                    },
                )
            controller.probeRelease(uiRelease(names = listOf("a.apk", "b.apk")), forceProbe = true)
            runCurrent()
            controller.cancel()
            state.update { it.copy(isProbing = false, probes = emptyMap()) }
            advanceUntilIdle()
            assertFalse(state.value.isProbing)
            assertTrue(state.value.probes.isEmpty())
            assertNull(state.value.variantResolution)
        }

    @Test
    fun anOldFailureCannotReplaceTheFreshReleasesResolution() =
        runTest {
            val state = MutableStateFlow(ModuleDetailUiState())
            val old = uiRelease(names = listOf("old-a.apk", "old-b.apk"))
            val fresh = uiRelease(names = listOf("fresh-a.apk", "fresh-b.apk"))
            val controller =
                controller(
                    this,
                    state,
                    ApkProbe { asset ->
                        if (asset.name.startsWith("old")) {
                            withContext(NonCancellable) {
                                delay(100)
                                throw java.io.IOException("old failure")
                            }
                        }
                        ApkMeta(packageName = asset.name)
                    },
                )
            controller.probeRelease(old, forceProbe = true)
            runCurrent()
            controller.probeRelease(fresh, forceProbe = true)
            advanceUntilIdle()
            assertEquals(fresh, state.value.probedRelease)
            assertEquals(setOf("fresh-a.apk", "fresh-b.apk"), state.value.probes.keys)
            assertFalse(state.value.isProbing)
        }

    @Test
    fun reprobingSameReleasePreservesMetadataUntilCompletionAndDifferentReleaseClearsIt() =
        runTest {
            val state = MutableStateFlow(ModuleDetailUiState())
            val releaseA = uiRelease("1-1.0", names = listOf("a.apk", "b.apk"))
            val releaseB = uiRelease("2-2.0", names = listOf("c.apk", "d.apk"))
            var round = 0
            val controller =
                controller(
                    this,
                    state,
                    ApkProbe { asset ->
                        if (round > 0) delay(100)
                        ApkMeta(packageName = "${asset.name}-r$round", versionCode = round.toLong() + 1L)
                    },
                )
            controller.probeRelease(releaseA, forceProbe = true)
            advanceUntilIdle()
            val firstProbes = state.value.probes
            val firstResolution = state.value.variantResolution
            assertEquals("a.apk-r0", firstProbes["a.apk"]?.packageName)
            assertFalse(state.value.isProbing)

            // Re-probing the same Release keeps existing probes and variantResolution while isProbing is true.
            round = 1
            controller.probeRelease(releaseA, forceProbe = true)
            runCurrent()
            assertTrue(state.value.isProbing)
            assertEquals(firstProbes, state.value.probes)
            assertEquals(firstResolution, state.value.variantResolution)

            advanceUntilIdle()
            assertFalse(state.value.isProbing)
            assertEquals("a.apk-r1", state.value.probes["a.apk"]?.packageName)

            // Switching to a different Release clears old metadata immediately while probing.
            controller.probeRelease(releaseB, forceProbe = true)
            runCurrent()
            assertTrue(state.value.isProbing)
            assertEquals(releaseB, state.value.probedRelease)
            assertTrue(state.value.probes.isEmpty())
            assertNull(state.value.variantResolution)

            advanceUntilIdle()
            assertFalse(state.value.isProbing)
            assertEquals(setOf("c.apk", "d.apk"), state.value.probes.keys)
        }

    @Test
    fun releaseProbeRequestsRejectsStaleAndInvalidatedTokens() {
        val gate = ReleaseProbeRequests()
        val old = gate.begin(uiRelease("1-1.0"))
        val next = gate.begin(uiRelease("2-2.0"))
        assertFalse(gate.isCurrent(old))
        assertTrue(gate.isCurrent(next))
        val refreshed = gate.begin(next.release.copy(assets = listOf(uiAsset("new.apk"))))
        assertFalse(gate.isCurrent(next))
        assertTrue(gate.isCurrent(refreshed))
        gate.invalidate()
        assertFalse(gate.isCurrent(refreshed))
    }

    @Test
    fun moduleDetailPageLoadsDetailAndInstalledConcurrentlyThenAiCachesConcurrently() =
        runTest {
            val detailGate = CompletableDeferred<ModuleDetail>()
            val installedGate = CompletableDeferred<InstalledModule?>()
            val explainGate = CompletableDeferred<String?>()
            val analyzeGate = CompletableDeferred<String?>()
            var detailStarted = false
            var installedStarted = false
            var explainStarted = false
            var analyzeStarted = false

            val result =
                async {
                    loadModuleDetailPage(
                        fetchDetail = {
                            detailStarted = true
                            detailGate.await()
                        },
                        findInstalled = {
                            installedStarted = true
                            installedGate.await()
                        },
                        readCachedExplain = {
                            explainStarted = true
                            explainGate.await()
                        },
                        readCachedAnalyze = {
                            analyzeStarted = true
                            analyzeGate.await()
                        },
                    )
                }

            runCurrent()
            assertTrue(detailStarted)
            assertTrue(installedStarted)
            assertFalse(explainStarted)
            assertFalse(analyzeStarted)

            val detail = uiDetail(module = uiModule("mod.a"))
            detailGate.complete(detail)
            runCurrent()
            // Both AI cache reads start concurrently as soon as detail arrives, even while findInstalled is pending.
            assertTrue(explainStarted)
            assertTrue(analyzeStarted)
            assertFalse(result.isCompleted)

            val installed = uiInstalled("mod.a")
            installedGate.complete(installed)
            explainGate.complete("cached explain")
            analyzeGate.complete("cached analyze")

            val loaded = result.await()
            assertEquals(detail, loaded.detail)
            assertEquals(installed, loaded.installed)
            assertEquals("cached explain", loaded.cachedExplain)
            assertEquals("cached analyze", loaded.cachedAnalyze)
        }

    @Test
    fun moduleDetailPageIsolatesInstalledFailureWithFallbackAndPropagatesCancellation() =
        runTest {
            val fallback = uiInstalled("mod.a", code = 1, name = "1.0")
            val failingRepo =
                object : InstalledModulesRepository {
                    override suspend fun getCachedInstalledModules(): List<InstalledModule>? = null

                    override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> = throw IOException("pm error")

                    override suspend fun getInstalledModule(packageName: String): InstalledModule? = throw IOException("pm error")
                }
            val detail = uiDetail(module = uiModule("mod.a"))
            val loaded =
                loadModuleDetailPage(
                    fetchDetail = { detail },
                    findInstalled = {
                        findInstalledCopyOrFallback(
                            installedRepository = failingRepo,
                            packageName = "mod.a",
                            links = emptyMap(),
                            activePackage = null,
                            fallback = fallback,
                        )
                    },
                    readCachedExplain = { "cached explain" },
                    readCachedAnalyze = { "cached analyze" },
                )
            assertEquals(detail, loaded.detail)
            assertEquals(fallback, loaded.installed)
            assertEquals("cached explain", loaded.cachedExplain)
            assertEquals("cached analyze", loaded.cachedAnalyze)

            val cancellingRepo =
                object : InstalledModulesRepository {
                    override suspend fun getCachedInstalledModules(): List<InstalledModule>? = null

                    override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> = throw CancellationException("cancelled")

                    override suspend fun getInstalledModule(packageName: String): InstalledModule? = throw CancellationException("cancelled")
                }
            var propagated = false
            try {
                findInstalledCopyOrFallback(
                    installedRepository = cancellingRepo,
                    packageName = "mod.a",
                    links = emptyMap(),
                    activePackage = null,
                    fallback = fallback,
                )
            } catch (_: CancellationException) {
                propagated = true
            }
            assertTrue(propagated)
        }

    @Test
    fun moduleDetailPageCancelsInstalledAndSkipsAiCachesWhenDetailFails() =
        runTest {
            val detailGate = CompletableDeferred<ModuleDetail>()
            val installedGate = CompletableDeferred<InstalledModule?>()
            var installedCancelled = false
            var aiCacheReads = 0

            val deferred =
                async {
                    runCatching {
                        loadModuleDetailPage(
                            fetchDetail = { detailGate.await() },
                            findInstalled = {
                                try {
                                    installedGate.await()
                                } catch (cancellation: CancellationException) {
                                    installedCancelled = true
                                    throw cancellation
                                }
                            },
                            readCachedExplain = {
                                aiCacheReads++
                                null
                            },
                            readCachedAnalyze = {
                                aiCacheReads++
                                null
                            },
                        )
                    }
                }
            runCurrent()
            detailGate.completeExceptionally(IOException("network error"))
            val result = deferred.await()
            assertTrue(result.isFailure)
            assertTrue(installedCancelled)
            assertEquals(0, aiCacheReads)
        }

    @Test
    fun moduleDetailPagePropagatesExternalCancellationToAllChildren() =
        runTest {
            val detailGate = CompletableDeferred<ModuleDetail>()
            val installedGate = CompletableDeferred<InstalledModule?>()
            var detailCancelled = false
            var installedCancelled = false

            val job =
                launch {
                    loadModuleDetailPage(
                        fetchDetail = {
                            try {
                                detailGate.await()
                            } catch (cancellation: CancellationException) {
                                detailCancelled = true
                                throw cancellation
                            }
                        },
                        findInstalled = {
                            try {
                                installedGate.await()
                            } catch (cancellation: CancellationException) {
                                installedCancelled = true
                                throw cancellation
                            }
                        },
                        readCachedExplain = { null },
                        readCachedAnalyze = { null },
                    )
                }
            runCurrent()
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(detailCancelled)
            assertTrue(installedCancelled)
        }

    private fun controller(
        scope: TestScope,
        state: MutableStateFlow<ModuleDetailUiState>,
        probe: ApkProbe,
    ) = DetailProbeController(
        scope,
        { state.value },
        { state.update(it) },
        "module",
        ResolveVariantUseCase(probe),
        { DeviceProfile(36, listOf("arm64-v8a")) },
        { ModuleVariantState() },
    )
}
