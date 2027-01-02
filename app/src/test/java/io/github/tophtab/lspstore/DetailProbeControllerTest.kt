package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.usecase.ReleaseProbeRequests
import io.github.tophtab.lspstore.domain.usecase.ResolveVariantUseCase
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.ui.screens.detail.DetailProbeController
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
