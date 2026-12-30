package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.Reason
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.domain.variant.VariantResolver
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.onInstallFailed
import io.github.tophtab.lspstore.domain.variant.onInstallSucceeded
import io.github.tophtab.lspstore.domain.variant.onUserPicked
import io.github.tophtab.lspstore.domain.variant.parseTraits
import io.github.tophtab.lspstore.domain.variant.withoutNotApplicableVerdicts
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariantStateMachineTest {
    private val signature =
        VariantSignature(
            abi = "arm64-v8a",
            api = "libxposed",
            os = "hyperos3",
        )

    @Test
    fun successIsTrustedAndClearsFailures() {
        val state =
            ModuleVariantState(
                status = ModuleVariantState.Status.SUSPECT,
                failures = 2,
            ).onInstallSucceeded(signature, now = 10L)

        assertEquals(ModuleVariantState.Status.TRUSTED, state.status)
        assertEquals(signature, state.signature)
        assertEquals(0, state.failures)
        assertEquals(10L, state.updatedAt)
    }

    @Test
    fun firstFailureIsSuspectAndKeepsTheSignature() {
        val state =
            ModuleVariantState(
                status = ModuleVariantState.Status.TRUSTED,
                signature = signature,
                failures = 0,
            ).onInstallFailed(now = 20L)

        assertEquals(ModuleVariantState.Status.SUSPECT, state.status)
        assertEquals(1, state.failures)
        assertEquals(signature, state.signature)
    }

    @Test
    fun repeatedFailuresKeepTheModuleVisibleAndBoundTheCounter() {
        var state = ModuleVariantState()
        repeat(5) { state = state.onInstallFailed() }
        // An install failure is not a verdict about the device: the module keeps
        // re-probing its variants and stays in the update list (#65, #69).
        assertEquals(ModuleVariantState.Status.SUSPECT, state.status)
        assertEquals(ModuleVariantState.MAX_FAILURES, state.failures)
        assertNull(state.reason)
    }

    @Test
    fun aFailureAfterALegacyVerdictClearsIt() {
        val verdict =
            ModuleVariantState(
                status = ModuleVariantState.Status.NOT_APPLICABLE,
                reason = "MIN_SDK_TOO_HIGH\u001f35\u001f33",
                updatedAt = 5L,
            )
        val retried = verdict.onInstallFailed(now = 10L)

        assertEquals(ModuleVariantState.Status.SUSPECT, retried.status)
        assertNull(retried.reason)
        assertEquals(10L, retried.updatedAt)
    }

    @Test
    fun userPickIsTrustedImmediately() {
        val picked = VariantSignature(os = "hyperos2")
        val state =
            ModuleVariantState(status = ModuleVariantState.Status.NOT_APPLICABLE)
                .onUserPicked(picked, now = 30L)

        assertEquals(ModuleVariantState.Status.TRUSTED, state.status)
        assertEquals(picked, state.explicitPreference)
        assertNull(state.signature)
        assertEquals(0, state.failures)
    }

    @Test
    fun everyLegacyVerdictIsForgottenButTrustedChoicesStay() {
        val trusted =
            ModuleVariantState(
                status = ModuleVariantState.Status.TRUSTED,
                signature = signature,
            )

        val legacy =
            Reason.Kind.entries.associate { kind ->
                kind.name to
                    ModuleVariantState(
                        status = ModuleVariantState.Status.NOT_APPLICABLE,
                        reason = kind.name,
                        updatedAt = 6L,
                    )
            }
        val cleaned = (legacy + ("trusted" to trusted)).withoutNotApplicableVerdicts()

        assertEquals(setOf("trusted"), cleaned.keys)
        assertEquals(trusted, cleaned["trusted"])
    }

    @Test
    fun stateRoundTripsThroughJson() {
        val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        val state =
            ModuleVariantState(
                status = ModuleVariantState.Status.TRUSTED,
                signature = signature,
                updatedAt = 42L,
            )
        val raw = json.encodeToString(ModuleVariantState.serializer(), state)
        assertEquals(state, json.decodeFromString(ModuleVariantState.serializer(), raw))
    }

    @Test
    fun rememberedVariantSurvivesMissingCachedProbes() {
        val release = VariantFixtures.releaseOf("OS3_module.apk", "OS2_module.apk")
        val probes =
            object : Map<String, ApkMeta> by emptyMap() {
                var reads = 0

                override fun get(key: String): ApkMeta? {
                    reads++
                    return null
                }
            }
        val trusted =
            ModuleVariantState(
                status = ModuleVariantState.Status.TRUSTED,
                signature = VariantSignature.ofAsset("OS2_module.apk"),
            )
        val decision =
            VariantResolver(DeviceProfile(36, listOf("arm64-v8a")))
                .resolve(release, signature = trusted.recommendationSignature, probes = probes, allowProbes = true)
        assertTrue(decision is VariantDecision.Pick)
        assertEquals("OS2_module.apk", (decision as VariantDecision.Pick).asset.name)

        VariantResolver(DeviceProfile(36, listOf("arm64-v8a")))
            .resolve(release, signature = ModuleVariantState().recommendationSignature, probes = probes, allowProbes = true)
        assertTrue("untrusted path should probe", probes.reads > 0)
    }

    @Test
    fun explicitPreferenceMigrationVerdictCleaningAndAssetFamilyMatching() {
        val target = uiTarget("4571-2.10", uiAsset("OS2_module.apk"), apkPackage = "com.example.module", apkCode = 4559, apkName = "2.10")
        val record = ConfirmedInstallRecord(target, "com.example.module", 4559, "2.10", 1_000L)
        val picked = VariantSignature.ofAsset("OS3_module.apk")
        val state = ModuleVariantState(confirmedInstall = record, preferenceMigrated = true).onUserPicked(picked)
        assertEquals(picked, state.onInstallFailed().explicitPreference)
        val ok = state.onInstallSucceeded(target.signature)
        assertEquals(picked, ok.explicitPreference)
        assertEquals(picked, ok.recommendationSignature)
        val auto = ok.copy(explicitPreference = null)
        assertEquals(record, auto.confirmedInstall)
        assertEquals(record.target.signature, auto.recommendationSignature)
        assertNull(ModuleVariantState(preferenceMigrated = true).onInstallSucceeded(target.signature).explicitPreference)

        val cleaned =
            mapOf("repo" to ModuleVariantState(ModuleVariantState.Status.NOT_APPLICABLE, signature = target.signature))
                .withoutNotApplicableVerdicts()
                .getValue("repo")
        assertEquals(target.signature, cleaned.explicitPreference)
        assertFalse(cleaned.isNotApplicable)
        assertNull(cleaned.reason)

        val legacy = ModuleVariantState(signature = VariantSignature.ofAsset("OS2_module.apk", "pkg"))
        val migrated = legacy.migrated()
        assertEquals(legacy.signature, migrated.explicitPreference)
        assertNull(migrated.signature?.assetFamily)
        assertNull(migrated.copy(explicitPreference = null).migrated().explicitPreference)
        val seed = ModuleVariantState(signature = VariantSignature(abi = "arm64-v8a", packageName = "pkg")).migrated()
        assertNull(seed.explicitPreference)
        assertEquals("arm64-v8a", seed.signature?.abi)

        // Asset family matching across versions.
        val trigger = VariantSignature.ofAsset("VISTrigger_2.6.apk")
        assertTrue(trigger.matches("VISTrigger_2.7.apk", parseTraits("VISTrigger_2.7.apk")))
        assertFalse(trigger.matches("MiCTS_2.7.apk", parseTraits("MiCTS_2.7.apk")))
        val api = VariantSignature.ofAsset("module-api-100-x86_64-v1.0.apk")
        assertTrue(api.matches("module-api-100-x86_64-v2.0.apk", parseTraits("module-api-100-x86_64-v2.0.apk")))
        assertFalse(api.matches("module-api-102-x86_64-v2.0.apk", parseTraits("module-api-102-x86_64-v2.0.apk")))
        assertEquals("module-beta", VariantSignature.familyOf("module-v1.0-beta1.apk"))
        assertEquals("module-beta", VariantSignature.familyOf("module-v2.0-beta2.apk"))
        assertNotEquals(VariantSignature.familyOf("module-v2.0.apk"), VariantSignature.familyOf("module-v2.0-beta2.apk"))
    }
}
