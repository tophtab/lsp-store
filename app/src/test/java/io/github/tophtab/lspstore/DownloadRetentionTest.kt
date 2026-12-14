package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.pruneWorkingDownloads
import io.github.tophtab.lspstore.data.install.shouldDeleteExportedApk
import io.github.tophtab.lspstore.data.install.workingApkKey
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRetentionTest {
    private val name = "Module-0123456789abcdef.apk"
    private val week = 7L * 24 * 60 * 60 * 1_000
    private val now = 100 * week

    @Test
    fun eachFinitePolicyDeletesAtItsBoundaryAndKeepsNewerFiles() {
        listOf(1, 2, 4).forEach { weeks ->
            val boundary = now - weeks * week
            assertFalse(shouldDeleteExportedApk(name, boundary + 1, weeks, now))
            assertTrue(shouldDeleteExportedApk(name, boundary, weeks, now))
            assertTrue(shouldDeleteExportedApk(name, boundary - 1, weeks, now))
        }
    }

    @Test
    fun zeroRemovesExistingExportsRegardlessOfAgeOrMissingTimestamp() {
        listOf(0L, now, now + week).forEach { timestamp ->
            assertTrue(shouldDeleteExportedApk(name, timestamp, 0, now))
        }
    }

    @Test
    fun foreverKeepsEvenOldExports() {
        assertFalse(shouldDeleteExportedApk(name, 1L, DownloadRetention.FOREVER, now))
        assertFalse(shouldDeleteExportedApk(name, 0L, DownloadRetention.FOREVER, now))
    }

    @Test
    fun unknownAndFutureTimestampsDoNotExpireWithFiniteRetention() {
        listOf(1, 2, 4).forEach { weeks ->
            listOf(-1L, 0L, now + 1).forEach { timestamp ->
                assertFalse(shouldDeleteExportedApk(name, timestamp, weeks, now))
            }
        }
    }

    @Test
    fun cleanupKeepsOtherFilesEvenAtZeroRetention() {
        listOf("module.apk", "notes.txt", "Module-0123456789abcde.apk", "Module-0123456789abcdef.apk.bak")
            .forEach { foreignName ->
                assertFalse(shouldDeleteExportedApk(foreignName, 1L, 0, now))
                assertFalse(shouldDeleteExportedApk(foreignName, 1L, 1, now))
            }
    }

    @Test
    fun missingAndInvalidPreferencesPreserveExistingBehavior() {
        assertEquals(DownloadRetention.FOREVER, DownloadRetention.DEFAULT_WEEKS)
        assertEquals(listOf(0, 1, 2, 4, DownloadRetention.FOREVER), DownloadRetention.WEEK_OPTIONS)
        DownloadRetention.WEEK_OPTIONS.forEach { assertEquals(it, DownloadRetention.normalize(it)) }
        listOf(-2, 3, 5, Int.MAX_VALUE).forEach { weeks ->
            assertEquals(DownloadRetention.FOREVER, DownloadRetention.normalize(weeks))
            assertFalse(shouldDeleteExportedApk(name, 1L, weeks, now))
        }
    }

    @Test
    fun workingApkKeyParsesOnlyValidSixteenHexPrefixes() {
        assertEquals("0123456789abcdef", workingApkKey("0123456789abcdef-module.apk"))
        assertNull(workingApkKey("0123456789abcde-module.apk"))
        assertNull(workingApkKey("0123456789abcdefg-module.apk"))
        assertNull(workingApkKey("0123456789ABCDEF-module.apk"))
        assertNull(workingApkKey("module.apk"))
    }

    @Test
    fun zeroRetentionPrunesIdleWorkingCopiesAndProtectsActiveOnes() {
        val dir = Files.createTempDirectory("working-zero").toFile()
        try {
            val activeKey = "0123456789abcdef"
            val idleKey = "fedcba9876543210"
            val active = File(dir, "$activeKey-active.apk").apply { writeBytes(ByteArray(32)); setLastModified(now) }
            val idle = File(dir, "$idleKey-idle.apk").apply { writeBytes(ByteArray(64)); setLastModified(now) }
            val orphan = File(dir, "leftover.tmp").apply { writeBytes(ByteArray(16)); setLastModified(now) }
            val subdir = File(dir, "nested").apply { mkdir() }

            val removed = pruneWorkingDownloads(dir, weeks = 0, nowMillis = now, protectedKeys = setOf(activeKey))

            assertEquals(setOf(idleKey), removed)
            assertTrue(active.exists())
            assertFalse(idle.exists())
            assertFalse(orphan.exists())
            assertTrue(subdir.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun finiteRetentionPrunesOnlyExpiredIdleWorkingCopies() {
        val dir = Files.createTempDirectory("working-finite").toFile()
        try {
            val expiredKey = "0123456789abcdef"
            val protectedExpiredKey = "1111111111111111"
            val freshKey = "fedcba9876543210"
            val boundary = now - week
            val expired = File(dir, "$expiredKey-old.apk").apply { writeBytes(ByteArray(32)); setLastModified(boundary) }
            val protectedExpired = File(dir, "$protectedExpiredKey-pending.apk").apply { writeBytes(ByteArray(32)); setLastModified(boundary - 1_000L) }
            val fresh = File(dir, "$freshKey-new.apk").apply { writeBytes(ByteArray(32)); setLastModified(boundary + 1_000L) }

            val removed = pruneWorkingDownloads(
                dir,
                weeks = 1,
                nowMillis = now,
                protectedKeys = setOf(protectedExpiredKey),
            )

            assertEquals(setOf(expiredKey), removed)
            assertFalse(expired.exists())
            assertTrue(protectedExpired.exists())
            assertTrue(fresh.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun foreverRetentionKeepsAllWorkingCopies() {
        val dir = Files.createTempDirectory("working-forever").toFile()
        try {
            val key = "0123456789abcdef"
            val old = File(dir, "$key-old.apk").apply { writeBytes(ByteArray(32)); setLastModified(1_000L) }

            val removed = pruneWorkingDownloads(dir, weeks = DownloadRetention.FOREVER, nowMillis = now)

            assertTrue(removed.isEmpty())
            assertTrue(old.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
