package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.ModuleMarker
import io.github.tophtab.lspstore.data.device.ScannedPackage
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

    private fun tempApk(entry: String): File =
        tempFolder.newFile("mod-${System.nanoTime()}.apk").also { file ->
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
}
