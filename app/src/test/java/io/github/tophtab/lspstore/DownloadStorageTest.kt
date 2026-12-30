package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.assetCacheKey
import io.github.tophtab.lspstore.data.install.exportedApkName
import io.github.tophtab.lspstore.data.install.forEachExpiredWorkingFile
import io.github.tophtab.lspstore.data.install.groupWorkingFiles
import io.github.tophtab.lspstore.data.install.invalidateCachedDownload
import io.github.tophtab.lspstore.data.install.shouldDeleteExportedApk
import io.github.tophtab.lspstore.data.install.workingApkKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStorageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val key = "0123456789abcdef"
    private val exportedName = "Module-$key.apk"
    private val week = 7L * 24 * 60 * 60 * 1_000
    private val now = 100 * week

    @Test
    fun exportedApkNameDerivesProjectNameAndSanitizes() {
        val cases =
            listOf(
                Triple("app-release.apk", "https://github.com/owner/Wren/releases/download/v1.2/app-release.apk", "Wren-$key.apk"),
                Triple("module.apk", "https://assets.lsposed.org/a/com.example.module/1.2.3/module.apk", "com.example.module-$key.apk"),
                Triple("Wren-v1.2.apk", "https://example.com/Wren-v1.2.apk", "Wren-v1.2-$key.apk"),
                Triple("app-release.apk", "https://example.com/download", "app-release-$key.apk"),
                Triple("Wren build #2.apk", "https://example.com/Wren build #2.apk", "Wren_build__2-$key.apk"),
            )
        for ((name, url, expected) in cases) {
            assertEquals(expected, exportedApkName(key, uiAsset(name).copy(downloadUrl = url)))
        }
    }

    @Test
    fun assetCacheKeyDistinguishesUrlFallbackAndSize() {
        val first = uiAsset("app-release.apk").copy(downloadUrl = "https://assets.lsposed.org/a/module.one/app-release.apk")
        val second = first.copy(downloadUrl = "https://assets.lsposed.org/a/module.two/app-release.apk")
        val v2 = first.copy(downloadUrl = "https://assets.lsposed.org/a/module.one/v2/app-release.apk")
        assertEquals(assetCacheKey(first), assetCacheKey(first.copy()))
        assertNotEquals(assetCacheKey(first), assetCacheKey(second))
        assertNotEquals(assetCacheKey(first), assetCacheKey(v2))
        assertNotEquals(assetCacheKey(first), assetCacheKey(first.copy(fallbackUrl = "https://github.com/other/m.apk")))
        assertNotEquals(assetCacheKey(first), assetCacheKey(first.copy(size = first.size + 1)))
    }

    @Test
    fun exportRetentionPolicyBoundariesAndInvalidPreferences() {
        listOf(1, 2, 4).forEach { weeks ->
            val boundary = now - weeks * week
            assertFalse(shouldDeleteExportedApk(exportedName, boundary + 1, weeks, now))
            assertTrue(shouldDeleteExportedApk(exportedName, boundary, weeks, now))
            assertTrue(shouldDeleteExportedApk(exportedName, boundary - 1, weeks, now))
            listOf(-1L, 0L, now + 1).forEach { ts -> assertFalse(shouldDeleteExportedApk(exportedName, ts, weeks, now)) }
        }
        listOf(0L, now, now + week).forEach { assertTrue(shouldDeleteExportedApk(exportedName, it, 0, now)) }
        assertFalse(shouldDeleteExportedApk(exportedName, 1L, DownloadRetention.FOREVER, now))
        assertFalse(shouldDeleteExportedApk(exportedName, 0L, DownloadRetention.FOREVER, now))
        listOf("module.apk", "notes.txt", "Module-0123456789abcde.apk", "Module-$key.apk.bak").forEach { foreign ->
            assertFalse(shouldDeleteExportedApk(foreign, 1L, 0, now))
            assertFalse(shouldDeleteExportedApk(foreign, 1L, 1, now))
        }
        listOf(-2, 3, 5, Int.MAX_VALUE).forEach { invalid ->
            assertEquals(DownloadRetention.FOREVER, DownloadRetention.normalize(invalid))
            assertFalse(shouldDeleteExportedApk(exportedName, 1L, invalid, now))
        }
    }

    @Test
    fun workingApkKeyAndWorkingCopyPruningAndInvalidation() {
        assertEquals("0123456789abcdef", workingApkKey("0123456789abcdef-module.apk"))
        listOf("0123456789abcde-module.apk", "0123456789abcdefg-module.apk", "0123456789ABCDEF-module.apk", "module.apk")
            .forEach { assertNull(workingApkKey(it)) }

        val dir = tempFolder.newFolder("working")
        val activeKey = "0123456789abcdef"
        val idleKey = "fedcba9876543210"
        val active =
            File(dir, "$activeKey-active.apk").apply {
                writeBytes(ByteArray(32))
                setLastModified(now)
            }
        val idle =
            File(dir, "$idleKey-idle.apk").apply {
                writeBytes(ByteArray(64))
                setLastModified(now)
            }
        val orphan =
            File(dir, "leftover.tmp").apply {
                writeBytes(ByteArray(16))
                setLastModified(now)
            }
        val subdir = File(dir, "nested").apply { mkdir() }

        fun prune(
            directory: File,
            weeks: Int,
            protectedKeys: Set<String> = emptySet(),
        ): Set<String> =
            buildSet {
                forEachExpiredWorkingFile(directory, weeks, now) { file, key ->
                    if (key != null && key in protectedKeys) return@forEachExpiredWorkingFile
                    if (file.delete() && key != null) add(key)
                }
            }
        assertEquals(setOf(idleKey), prune(dir, weeks = 0, protectedKeys = setOf(activeKey)))
        assertTrue(active.exists() && subdir.exists())
        assertFalse(idle.exists() || orphan.exists())

        val finiteDir = tempFolder.newFolder("finite")
        val boundary = now - week
        val expiredKey = "0123456789abcdef"
        val protectedKey = "1111111111111111"
        val freshKey = "fedcba9876543210"
        val expired =
            File(finiteDir, "$expiredKey-old.apk").apply {
                writeBytes(ByteArray(16))
                setLastModified(boundary)
            }
        val kept =
            File(finiteDir, "$protectedKey-p.apk").apply {
                writeBytes(ByteArray(16))
                setLastModified(boundary - 1_000)
            }
        val fresh =
            File(finiteDir, "$freshKey-new.apk").apply {
                writeBytes(ByteArray(16))
                setLastModified(boundary + 1_000)
            }
        assertTrue(prune(finiteDir, weeks = DownloadRetention.FOREVER).isEmpty())
        assertEquals(setOf(expiredKey), prune(finiteDir, weeks = 1, protectedKeys = setOf(protectedKey)))
        assertFalse(expired.exists())
        assertTrue(kept.exists() && fresh.exists())

        invalidateCachedDownload(finiteDir, protectedKey)
        assertFalse(kept.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun bulkWorkingFileGroupingUsesSingleDirectoryScan() {
        val rawDir = tempFolder.newFolder("bulk-working")
        var listCalls = 0
        val countingDir =
            object : File(rawDir.absolutePath) {
                override fun listFiles(): Array<File>? {
                    listCalls++
                    return super.listFiles()
                }
            }
        val protectedKey = "%016x".format(0)
        repeat(200) { i ->
            val key = "%016x".format(i)
            File(rawDir, "$key-mod-$i.apk").writeBytes(ByteArray(8))
        }
        val orphan = File(rawDir, "orphan.tmp").apply { writeBytes(ByteArray(8)) }
        val subdir = File(rawDir, "nested").apply { mkdir() }

        val groups = groupWorkingFiles(countingDir)
        assertEquals(1, listCalls)
        assertEquals(200, groups.keyed.size)
        assertEquals(setOf(orphan.name, subdir.name), groups.unkeyed.map { it.name }.toSet())

        groups.unkeyed.forEach { it.deleteRecursively() }
        groups.keyed.forEach { (key, files) ->
            if (key != protectedKey) files.forEach { it.delete() }
        }
        assertEquals(1, listCalls)
        assertTrue(File(rawDir, "$protectedKey-mod-0.apk").exists())
        assertFalse(orphan.exists() || subdir.exists())
        assertEquals(1, rawDir.listFiles()!!.size)
    }
}
