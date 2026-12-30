package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.VariantFixtures.asset
import io.github.tophtab.lspstore.VariantFixtures.latestRelease
import io.github.tophtab.lspstore.VariantFixtures.releaseOf
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.Reason
import io.github.tophtab.lspstore.domain.variant.ScoredAsset
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.domain.variant.VariantResolver
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.VendorOs
import io.github.tophtab.lspstore.domain.variant.parseTraits
import io.github.tophtab.lspstore.domain.variant.selectInstallAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariantResolverTest {
    private val device = DeviceProfile(sdkInt = 36, abis = listOf("arm64-v8a", "armeabi-v7a"))
    private val resolver = VariantResolver(device)

    private class CountingProbes(
        private val delegate: Map<String, ApkMeta>,
    ) : Map<String, ApkMeta> by delegate {
        var reads = 0
            private set

        override fun get(key: String): ApkMeta? {
            reads++
            return delegate[key]
        }
    }

    @Test
    fun rankingLadderPlainBuildAbiDebugBundledAndEmptyRelease() {
        val plain = uiRelease("1-1.0").copy(assets = listOf(asset("KnoxPatch-v0.8.3.apk", 10), asset("KnoxPatch-v0.8.3-sep-lite.apk", 900)))
        val plainPick = resolver.resolve(plain) as VariantDecision.Pick
        assertEquals("KnoxPatch-v0.8.3.apk", plainPick.asset.name)
        assertEquals(VariantDecision.Confidence.DEFAULT, plainPick.confidence)

        val hint = InstalledVariantHint("com.example.module", abi = "arm64-v8a")
        assertEquals("app-release.apk", (resolver.resolve(releaseOf("app-release.apk", "app-release-lite.apk"), installed = hint) as VariantDecision.Pick).asset.name)
        assertEquals("app-panel.apk", (resolver.resolve(releaseOf("app-tile.apk", "app-panel.apk")) as VariantDecision.Pick).asset.name)

        val onlyDebug = resolver.resolve(releaseOf("app-debug.apk")) as VariantDecision.Pick
        assertEquals("app-debug.apk", onlyDebug.asset.name)
        assertEquals(VariantDecision.Confidence.HIGH, onlyDebug.confidence)
        assertTrue(onlyDebug.reasons.isEmpty())
        assertEquals("app-release.apk", (resolver.resolve(releaseOf("app-debug.apk", "app-release.apk")) as VariantDecision.Pick).asset.name)

        // ABI preference hierarchy
        assertEquals("app-arm64-v8a-release.apk", (resolver.resolve(releaseOf("app-armeabi-v7a-release.apk", "app-arm64-v8a-release.apk")) as VariantDecision.Pick).asset.name)
        assertEquals("app-arm64-v8a-release.apk", (resolver.resolve(releaseOf("app-universal.apk", "app-arm64-v8a-release.apk")) as VariantDecision.Pick).asset.name)
        val universalVsArm32 = releaseOf("app-universal.apk", "app-armeabi-v7a-release.apk")
        assertEquals("app-armeabi-v7a-release.apk", (resolver.resolve(universalVsArm32) as VariantDecision.Pick).asset.name)
        assertEquals("app-universal.apk", (VariantResolver(DeviceProfile(36, listOf("arm64-v8a"))).resolve(universalVsArm32) as VariantDecision.Pick).asset.name)

        // Bundled companion only warns and never displaces even a lone debug build
        val bundled = releaseOf("module.apk", "Module_Client.apk")
        assertEquals(
            Reason.Kind.BUNDLED_APP,
            resolver
                .candidates(bundled, expectedPackage = "com.example.module")
                .first { it.asset.name == "Module_Client.apk" }
                .warning
                ?.kind,
        )
        assertEquals("module.apk", (resolver.resolve(bundled) as VariantDecision.Pick).asset.name)
        assertEquals("module-debug.apk", (resolver.resolve(releaseOf("module-debug.apk", "Module_Client.apk")) as VariantDecision.Pick).asset.name)

        val single = resolver.resolve(releaseOf("app-arm64-v8a-release.apk")) as VariantDecision.Pick
        assertTrue(single.confidence == VariantDecision.Confidence.HIGH && single.reasons.any { it.kind == Reason.Kind.MATCHES_DEVICE })
        assertEquals(Reason.Kind.NO_APK, (resolver.resolve(uiRelease("1-1.0", emptyList())) as VariantDecision.NotApplicable).reason.kind)
    }

    @Test
    fun deviceProfileMatchingVendorOsMinSdkAbiAndApiWarnings() {
        val oldSdk = VariantResolver(DeviceProfile(33, listOf("arm64-v8a")))
        val minSdkRel = releaseOf("app-arm64Minsdk35-release.apk")
        assertEquals("app-arm64Minsdk35-release.apk", (oldSdk.resolve(minSdkRel) as VariantDecision.Pick).asset.name)
        val minSdkWarn = oldSdk.candidates(minSdkRel).single().warning
        assertEquals(Reason.Kind.MIN_SDK_TOO_HIGH, minSdkWarn?.kind)
        assertEquals(listOf("35", "33"), minSdkWarn?.args)

        val hyperOs = VariantResolver(DeviceProfile(36, listOf("arm64-v8a"), vendorOs = VendorOs(VendorOs.Family.HYPEROS, 3)))
        val hc = hyperOs.resolve(latestRelease("com.sevtinge.hyperceiler")) as VariantDecision.Pick
        assertEquals("OS3_HyperCeiler-2.10.166-20260331-release.apk", hc.asset.name)
        assertTrue(hc.reasons.any { it.kind == Reason.Kind.MATCHES_DEVICE })

        val oneUi = VariantResolver(DeviceProfile(36, listOf("arm64-v8a"), vendorOs = VendorOs(VendorOs.Family.ONEUI, 8), lsposedApi = 102))
        assertEquals("KillAppNow_Ext_3.0_A16_OneUI8.x_API-101.0.1.apk", (oneUi.resolve(latestRelease("com.asameer.killappnowext")) as VariantDecision.Pick).asset.name)
        assertEquals("app-arm64Minsdk35-release.apk", (resolver.resolve(latestRelease("io.github.xjyzs.systemednotificationblocker")) as VariantDecision.Pick).asset.name)

        // Device ABI fit outranks download prior
        val smsCode = latestRelease("com.github.tianma8023.xposed.smscode")
        val x86 = VariantResolver(DeviceProfile(36, listOf("x86_64", "x86", "arm64-v8a", "armeabi-v7a")))
        assertTrue((x86.resolve(smsCode) as VariantDecision.Pick).asset.name.startsWith("x86_64_"))
        assertTrue((resolver.resolve(smsCode) as VariantDecision.Pick).asset.name.startsWith("arm64-v8a_"))

        // Newer declared API warns without refusing
        val olderApi = VariantResolver(DeviceProfile(36, listOf("arm64-v8a"), lsposedApi = 100))
        val apiRel = releaseOf("Hook_app-api-102.apk")
        assertEquals("Hook_app-api-102.apk", (olderApi.resolve(apiRel) as VariantDecision.Pick).asset.name)
        assertEquals(
            Reason.Kind.API_TOO_NEW,
            olderApi
                .candidates(apiRel)
                .single()
                .warning
                ?.kind,
        )
        assertEquals(
            listOf("102"),
            olderApi
                .candidates(apiRel)
                .single()
                .warning
                ?.args,
        )
    }

    @Test
    fun probeRulesInstalledPackageTrustedSignatureAndAdvisoryWarnings() {
        val rel = uiRelease("1-1.0").copy(assets = listOf(asset("Other-App-release.apk", 9000), asset("Installed-App-release.apk", 5)))
        val probes =
            mapOf(
                "Other-App-release.apk" to ApkMeta(packageName = "com.other.module", hasXposedDeclaration = true),
                "Installed-App-release.apk" to ApkMeta(packageName = "com.example.module", hasXposedDeclaration = true),
            )
        val installed = InstalledVariantHint("com.example.module", abi = "arm64-v8a", minSdk = 29, targetSdk = 34)
        val updatePick = resolver.resolve(rel, probes = probes, expectedPackage = "com.example.module", installed = installed) as VariantDecision.Pick
        assertEquals("Installed-App-release.apk", updatePick.asset.name)
        assertEquals(VariantDecision.Confidence.HIGH, updatePick.confidence)
        assertEquals("Other-App-release.apk", (resolver.resolve(rel, probes = probes, expectedPackage = "com.example.module") as VariantDecision.Pick).asset.name)

        // Trusted signature maps without probing; cached probes never override remembered variant.
        val hc = latestRelease("com.sevtinge.hyperceiler")
        val counting = CountingProbes(hc.apkAssets.associate { it.name to ApkMeta(debuggable = false) })
        val sigPick = resolver.resolve(hc, VariantSignature(os = "hyperos3"), counting) as VariantDecision.Pick
        assertEquals("OS3_HyperCeiler-2.10.166-20260331-release.apk", sigPick.asset.name)
        assertTrue(sigPick.reasons.any { it.kind == Reason.Kind.REMEMBERED })
        assertEquals(0, counting.reads)
        assertEquals(VariantDecision.Confidence.DEFAULT, (resolver.resolve(hc, VariantSignature(abi = "x86_64"), counting) as VariantDecision.Pick).confidence)
        assertEquals(0, counting.reads)

        val cachedProbes = CountingProbes(hc.apkAssets.associate { it.name to ApkMeta(debuggable = true) })
        val state = ModuleVariantState(ModuleVariantState.Status.TRUSTED, signature = VariantSignature(os = "hyperos2"))
        assertEquals("OS2_HyperCeiler-2.10.166-20260402-release.apk", (resolver.resolve(hc, state.recommendationSignature, cachedProbes, allowProbes = true) as VariantDecision.Pick).asset.name)
        assertTrue(cachedProbes.reads > 0)

        // Probe-derived advisory warnings
        val appRel = releaseOf("app.apk")
        assertEquals(
            Reason.Kind.ABI_INCOMPATIBLE,
            resolver
                .candidates(appRel, mapOf("app.apk" to ApkMeta(abis = setOf("riscv64"), hasXposedDeclaration = true)), expectedPackage = "com.example")
                .single()
                .warning
                ?.kind,
        )
        assertEquals(
            Reason.Kind.MIN_SDK_TOO_HIGH,
            resolver
                .candidates(appRel, mapOf("app.apk" to ApkMeta(minSdk = 37, hasXposedDeclaration = true)), expectedPackage = "com.example")
                .single()
                .warning
                ?.kind,
        )

        val bundled = releaseOf("module.apk", "Module_Client.apk")
        assertNull(resolver.candidates(bundled, mapOf("Module_Client.apk" to ApkMeta(packageName = "com.example.module", hasXposedDeclaration = true)), expectedPackage = "com.example.module").first { it.asset.name == "Module_Client.apk" }.warning)

        val companion = releaseOf("module.apk", "companion.apk")
        val compProbes = mapOf("companion.apk" to ApkMeta(packageName = "com.other", hasXposedDeclaration = false))
        assertEquals("module.apk", (resolver.resolve(companion, probes = compProbes, expectedPackage = "com.example.module") as VariantDecision.Pick).asset.name)
        assertEquals(
            Reason.Kind.PACKAGE_MISMATCH,
            resolver
                .candidates(companion, probes = compProbes, expectedPackage = "com.example.module")
                .first { it.asset.name == "companion.apk" }
                .warning
                ?.kind,
        )
        assertEquals(2, resolver.candidates(releaseOf("module.apk", "renamed.apk"), mapOf("renamed.apk" to ApkMeta(packageName = "com.other", hasXposedDeclaration = true)), expectedPackage = "com.example.module").size)

        // Legacy init suppresses API warning; targetApiVersion overrides minApiVersion floor.
        val older = VariantResolver(DeviceProfile(36, listOf("arm64-v8a"), lsposedApi = 100))
        assertNull(older.candidates(releaseOf("module.apk"), mapOf("module.apk" to ApkMeta("com.example", hasXposedDeclaration = true, minApiVersion = 102, targetApiVersion = 100, hasLegacyInit = true))).single().warning)
        assertEquals(
            listOf("101"),
            older
                .candidates(releaseOf("module.apk"), mapOf("module.apk" to ApkMeta("com.example", hasXposedDeclaration = true, minApiVersion = 102, targetApiVersion = 101)))
                .single()
                .warning
                ?.args,
        )
    }

    @Test
    fun selectInstallAssetPreservesManualPickAcrossWarningsAndFallsBackWhenMissing() {
        fun cand(
            name: String,
            warning: Reason? = null,
        ) = ScoredAsset(uiAsset(name), parseTraits(name), 0, false, warning)
        val warn = Reason(Reason.Kind.PACKAGE_MISMATCH)
        val pair = listOf(cand("a.apk", warn), cand("b.apk"))
        assertEquals("a.apk", selectInstallAsset(pair, uiAsset("a.apk"), "")?.name)
        assertEquals("b.apk", selectInstallAsset(pair, uiAsset("b.apk"), "")?.name)
        assertEquals("a.apk", selectInstallAsset(pair, uiAsset("b.apk"), "a.apk")?.name)
        assertEquals("b.apk", selectInstallAsset(listOf(cand("b.apk")), uiAsset("b.apk"), "a.apk")?.name)
    }
}
