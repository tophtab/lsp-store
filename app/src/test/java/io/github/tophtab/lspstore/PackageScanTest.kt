package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.ModuleMarker
import io.github.tophtab.lspstore.data.device.ScannedPackage
import io.github.tophtab.lspstore.data.device.resolvePackageRead
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackageScanTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun tempApk(
        entry: String,
        fileName: String = "mod-${System.nanoTime()}.apk",
    ): File =
        tempFolder.newFile(fileName).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(entry))
                zip.write("minApiVersion=101\n".toByteArray())
                zip.closeEntry()
            }
        }

    private fun pkg(
        legacy: Boolean = false,
        provider: Boolean = false,
        modern: Boolean = false,
        reflectedAbi: String? = null,
        libDir: String? = null,
        versionCode: Long = 42L,
        debuggable: Boolean = false,
    ) = ScannedPackage(
        packageName = "com.example.module",
        label = "Module",
        versionCode = versionCode,
        versionName = "1.0",
        hasLegacyXposedMeta = legacy,
        hasLibXposedProvider = provider,
        hasModernMarker = modern,
        description = "does things",
        minSdk = 26,
        targetSdk = 34,
        reflectedPrimaryCpuAbi = reflectedAbi,
        nativeLibraryDir = libDir,
        debuggable = debuggable,
        lastUpdateTime = 1_700_000_000_000L,
    )

    @Test
    fun modernArchiveMarkersSplitsAndUnreadableFiles() {
        listOf("META-INF/xposed/java_init.list", "META-INF/xposed/module.prop", "META-INF/xposed/native_init.list")
            .forEach {
                assertEquals(
                    ModuleMarker.ArchiveMarker.MODERN,
                    ModuleMarker.readArchiveMarker(tempApk(it).absolutePath, null),
                )
            }

        val plain = tempApk("META-INF/androidx.core_core.version")
        val split = tempApk("META-INF/xposed/java_init.list")
        assertEquals(
            ModuleMarker.ArchiveMarker.MODERN,
            ModuleMarker.readArchiveMarker(plain.absolutePath, arrayOf(split.absolutePath)),
        )
        assertEquals(
            ModuleMarker.ArchiveMarker.NONE,
            ModuleMarker.readArchiveMarker(plain.absolutePath, null),
        )
        assertNull(ModuleMarker.readArchiveMarker(plain.absolutePath, arrayOf("/missing.apk")))
        assertNull(ModuleMarker.readArchiveMarker(null, null))
        assertNull(ModuleMarker.readArchiveMarker("  ", emptyArray()))
        assertNull(ModuleMarker.readArchiveMarker("/does/not/exist.apk", arrayOf("/also/missing.apk")))

        plain.writeText("not a zip")
        assertNull(ModuleMarker.readArchiveMarker(plain.absolutePath, null))
    }

    @Test
    fun scannedPackageDetectionAbiResolutionAndMapping() {
        assertTrue(pkg(legacy = true).isXposedModule)
        assertTrue(pkg(provider = true).isXposedModule)
        assertTrue(pkg(modern = true).isXposedModule)
        assertFalse(pkg().isXposedModule)

        assertEquals("arm64-v8a", pkg(reflectedAbi = "arm64-v8a", libDir = "/data/app/lib/x86").primaryCpuAbi)
        listOf(
            "/data/app/~~abc/lib/arm64" to "arm64-v8a",
            "/data/app/~~abc/lib/arm" to "armeabi-v7a",
            "/data/app/~~abc/lib/x86_64" to "x86_64",
            "/data/app/~~abc/lib/x86" to "x86",
            "/data/app/~~abc/lib/X64" to "x86_64",
        ).forEach { (dir, abi) -> assertEquals(abi, pkg(libDir = dir).primaryCpuAbi) }
        assertNull(pkg(libDir = "/data/app/~~abc/lib/riscv64").primaryCpuAbi)
        assertNull(pkg(reflectedAbi = "  ", libDir = null).primaryCpuAbi)

        assertEquals(4_294_967_296L, pkg(versionCode = 4_294_967_296L).toInstalledModule().versionCode)
        val mapped = pkg(provider = true, libDir = "/data/app/~~abc/lib/arm64", debuggable = true).toInstalledModule()
        assertEquals(
            uiInstalled(
                "com.example.module",
                "Module",
                42L,
                "1.0",
                xposed = true,
                updatedAt = 1_700_000_000_000L,
                description = "does things",
            ).copy(minSdk = 26, targetSdk = 34, primaryCpuAbi = "arm64-v8a", debuggable = true, hasLibXposedProvider = true),
            mapped,
        )

        val modernOnly = pkg(modern = true).toInstalledModule()
        assertTrue(modernOnly.hasModernMarker)
        assertTrue(InstalledVariantHint.of(modernOnly).libXposed)
        assertEquals(VariantSignature.API_LIBXPOSED, VariantSignature.of(modernOnly).api)
        assertEquals(
            ModuleMarker.ArchiveMarker.LEGACY,
            ModuleMarker.readArchiveMarker(tempApk(ModuleMarker.LEGACY_INIT).absolutePath, null),
        )
    }

    @Test
    fun resourceConfigSplitsAreSkippedWhileBaseFeatureAndAbiSplitsAreScanned() {
        val base = tempApk("META-INF/plain.txt", "base.apk")
        val densitySplit = tempApk("META-INF/xposed/java_init.list", "split_config.xhdpi.apk")
        val localeSplit = tempApk("META-INF/xposed/java_init.list", "split_config.en.apk")
        val regionLocaleSplit = tempApk("META-INF/xposed/java_init.list", "split_config.zh_cn.apk")
        val numericLocaleSplit = tempApk("META-INF/xposed/java_init.list", "split_config.es_419.apk")
        val featureLocaleSplit = tempApk("META-INF/xposed/java_init.list", "split_feature_ui.config.fr.apk")
        val featureDensitySplit = tempApk("META-INF/xposed/java_init.list", "split_feature_ui.config.xxhdpi.apk")

        val opened = mutableListOf<String>()
        assertEquals(
            ModuleMarker.ArchiveMarker.NONE,
            ModuleMarker.readArchiveMarker(
                base.absolutePath,
                arrayOf(
                    densitySplit.absolutePath,
                    localeSplit.absolutePath,
                    regionLocaleSplit.absolutePath,
                    numericLocaleSplit.absolutePath,
                    featureLocaleSplit.absolutePath,
                    featureDensitySplit.absolutePath,
                ),
                onOpenArchive = { opened += File(it).name },
            ),
        )
        assertEquals(listOf("base.apk"), opened)

        // Feature splits, ABI splits, and unrecognized split names must still be scanned.
        val abiModernSplit = tempApk("META-INF/xposed/native_init.list", "split_config.arm64_v8a.apk")
        val x86LegacySplit = tempApk(ModuleMarker.LEGACY_INIT, "split_config.x86.apk")
        val featureModernSplit = tempApk("META-INF/xposed/java_init.list", "split_feature_xposed.apk")
        val customLegacySplit = tempApk(ModuleMarker.LEGACY_INIT, "custom_split.apk")

        val abiOpened = mutableListOf<String>()
        assertEquals(
            ModuleMarker.ArchiveMarker.MODERN,
            ModuleMarker.readArchiveMarker(
                base.absolutePath,
                arrayOf(densitySplit.absolutePath, abiModernSplit.absolutePath),
                onOpenArchive = { abiOpened += File(it).name },
            ),
        )
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk"), abiOpened)

        assertEquals(
            ModuleMarker.ArchiveMarker.LEGACY,
            ModuleMarker.readArchiveMarker(base.absolutePath, arrayOf(localeSplit.absolutePath, x86LegacySplit.absolutePath)),
        )
        assertEquals(
            ModuleMarker.ArchiveMarker.MODERN,
            ModuleMarker.readArchiveMarker(base.absolutePath, arrayOf(featureModernSplit.absolutePath)),
        )
        assertEquals(
            ModuleMarker.ArchiveMarker.LEGACY,
            ModuleMarker.readArchiveMarker(base.absolutePath, arrayOf(customLegacySplit.absolutePath)),
        )
        assertFalse(ModuleMarker.isResourceConfigSplit("/data/app/split_config.armeabi_v7a.apk"))
        assertFalse(ModuleMarker.isResourceConfigSplit("/data/app/split_config.x86_64.apk"))
        assertFalse(ModuleMarker.isResourceConfigSplit("/data/app/split_config.riscv64.apk"))
        assertFalse(ModuleMarker.isResourceConfigSplit("/data/app/split_config.arm.apk"))
        assertFalse(ModuleMarker.isResourceConfigSplit("/data/app/base.apk"))
    }

    @Test
    fun resolvePackageReadGatesLabelLoadsAndEvaluatesMarkersFirst() {
        fun runRead(
            hasExtras: Boolean = true,
            hasLegacyMeta: Boolean = false,
            hasProvider: Boolean = false,
            marker: ModuleMarker.ArchiveMarker? = ModuleMarker.ArchiveMarker.NONE,
            requireLabel: Boolean = false,
            labelResult: Result<String> = Result.success("Localized App"),
            descriptionResult: Result<String?> = Result.success(null),
            events: MutableList<String> = mutableListOf(),
        ) = resolvePackageRead(
            packageName = "com.example.app",
            versionCode = 1L,
            versionName = "1.0",
            lastUpdateTime = 100L,
            minSdk = 29,
            targetSdk = 36,
            reflectedPrimaryCpuAbi = null,
            nativeLibraryDir = null,
            debuggable = false,
            hasExtras = hasExtras,
            hasLegacyMeta = hasLegacyMeta,
            hasLibXposedProvider = hasProvider,
            descriptionResult = descriptionResult,
            readArchiveMarker = {
                events += "marker"
                marker
            },
            requireLabel = requireLabel,
            loadLabel = {
                events += "label"
                labelResult
            },
        )

        // Unlinked non-Xposed package during bulk scan skips label loading.
        val nonXposedEvents = mutableListOf<String>()
        val nonXposed = runRead(events = nonXposedEvents)
        assertEquals(listOf("marker"), nonXposedEvents)
        assertEquals("com.example.app", nonXposed.module.label)
        assertFalse(nonXposed.module.isXposedModule)
        assertTrue(nonXposed.reusable)
        assertFalse(nonXposed.labelLoaded)

        // Modern archive Xposed module evaluates marker before loading label.
        val modernEvents = mutableListOf<String>()
        val modern = runRead(marker = ModuleMarker.ArchiveMarker.MODERN, events = modernEvents)
        assertEquals(listOf("marker", "label"), modernEvents)
        assertEquals("Localized App", modern.module.label)
        assertTrue(modern.module.isXposedModule)
        assertTrue(modern.reusable)
        assertTrue(modern.labelLoaded)

        // Tracked or single-package lookup loads label even for non-Xposed packages.
        val trackedEvents = mutableListOf<String>()
        val tracked = runRead(requireLabel = true, events = trackedEvents)
        assertEquals(listOf("marker", "label"), trackedEvents)
        assertEquals("Localized App", tracked.module.label)
        assertFalse(tracked.module.isXposedModule)
        assertTrue(tracked.reusable)
        assertTrue(tracked.labelLoaded)

        // Provider-backed module skips archive scan and loads label.
        val providerEvents = mutableListOf<String>()
        val provider = runRead(hasProvider = true, events = providerEvents)
        assertEquals(listOf("label"), providerEvents)
        assertEquals("Localized App", provider.module.label)
        assertTrue(provider.module.isXposedModule)
        assertTrue(provider.reusable)
        assertTrue(provider.labelLoaded)

        // Failed reads remain non-reusable so subsequent scans retry.
        assertFalse(runRead(hasExtras = false).reusable)
        assertFalse(runRead(marker = null).reusable)
        assertFalse(runRead(requireLabel = true, labelResult = Result.failure(RuntimeException("boom"))).reusable)
        assertFalse(runRead(descriptionResult = Result.failure(RuntimeException("boom"))).reusable)
    }
}
