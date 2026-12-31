package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.EXPORT_COPY_BUFFER_BYTES
import io.github.tophtab.lspstore.data.install.ExportOperationGate
import io.github.tophtab.lspstore.data.install.assetCacheKey
import io.github.tophtab.lspstore.data.install.copyStreamCancellable
import io.github.tophtab.lspstore.data.install.exportedApkKey
import io.github.tophtab.lspstore.data.install.exportedApkName
import io.github.tophtab.lspstore.data.install.forEachExpiredWorkingFile
import io.github.tophtab.lspstore.data.install.groupWorkingFiles
import io.github.tophtab.lspstore.data.install.invalidateCachedDownload
import io.github.tophtab.lspstore.data.install.shouldDeleteExportedApk
import io.github.tophtab.lspstore.data.install.workingApkKey
import io.github.tophtab.lspstore.data.probe.KeyedMutex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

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

    @Test
    fun exportedApkKeyExtractsHashAndFallsBackToDisplayName() {
        assertEquals(key, exportedApkKey("Wren-$key.apk"))
        assertEquals(key, exportedApkKey("Wren-$key.APK"))
        assertEquals("module.apk", exportedApkKey("module.apk"))
        assertEquals("Module-0123456789abcde.apk", exportedApkKey("Module-0123456789abcde.apk"))
        assertEquals("Module-$key.apk.bak", exportedApkKey("Module-$key.apk.bak"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun exportOperationGateParallelizesDistinctKeysSerializesSameKeyAndGuardsBulkCleanup() =
        runTest {
            val gate = ExportOperationGate(permits = ExportOperationGate.MAX_CONCURRENT_SHARED_OPS)
            val keyLocks = KeyedMutex<String>()

            // Distinct keys run in parallel under shared permits.
            val enteredA1 = CompletableDeferred<Unit>()
            val releaseA1 = CompletableDeferred<Unit>()
            val enteredB = CompletableDeferred<Unit>()
            val releaseB = CompletableDeferred<Unit>()
            val enteredA2 = CompletableDeferred<Unit>()

            val opA1 =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withShared {
                        keyLocks.withLock("key-a") {
                            enteredA1.complete(Unit)
                            releaseA1.await()
                        }
                    }
                }
            val opB =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withShared {
                        keyLocks.withLock("key-b") {
                            enteredB.complete(Unit)
                            releaseB.await()
                        }
                    }
                }
            enteredA1.await()
            enteredB.await()

            // Same key serializes while distinct keys stay concurrent.
            val opA2 =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withShared {
                        keyLocks.withLock("key-a") {
                            enteredA2.complete(Unit)
                        }
                    }
                }
            assertFalse(enteredA2.isCompleted)
            releaseA1.complete(Unit)
            opA1.join()
            enteredA2.await()
            opA2.join()

            // Exclusive bulk cleanup waits for active shared operations and blocks new ones.
            val enteredExclusive = CompletableDeferred<Unit>()
            val releaseExclusive = CompletableDeferred<Unit>()
            val exclusive =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withExclusive {
                        enteredExclusive.complete(Unit)
                        releaseExclusive.await()
                    }
                }
            assertFalse(enteredExclusive.isCompleted)
            releaseB.complete(Unit)
            opB.join()
            enteredExclusive.await()

            val enteredAfterExclusive = CompletableDeferred<Unit>()
            val blockedShared =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withShared { enteredAfterExclusive.complete(Unit) }
                }
            assertFalse(enteredAfterExclusive.isCompleted)
            releaseExclusive.complete(Unit)
            exclusive.join()
            enteredAfterExclusive.await()
            blockedShared.join()

            // Cancelling an exclusive waiter mid-acquisition releases all acquired permits.
            val holderEntered = CompletableDeferred<Unit>()
            val holderRelease = CompletableDeferred<Unit>()
            val holder =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withShared {
                        holderEntered.complete(Unit)
                        holderRelease.await()
                    }
                }
            holderEntered.await()
            val cancelledExclusive =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withExclusive { fail("cancelled exclusive should not run") }
                }
            cancelledExclusive.cancelAndJoin()
            holderRelease.complete(Unit)
            holder.join()

            // All permits must be available again after cancellation.
            val allAcquired = CompletableDeferred<Unit>()
            val releaseAll = CompletableDeferred<Unit>()
            val activeCount = AtomicInteger(0)
            val sharedJobs =
                List(ExportOperationGate.MAX_CONCURRENT_SHARED_OPS) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        gate.withShared {
                            if (activeCount.incrementAndGet() == ExportOperationGate.MAX_CONCURRENT_SHARED_OPS) {
                                allAcquired.complete(Unit)
                            }
                            releaseAll.await()
                        }
                    }
                }
            allAcquired.await()
            releaseAll.complete(Unit)
            sharedJobs.forEach { it.join() }
            assertEquals(0, keyLocks.size)
        }

    @Test
    fun copyStreamCancellableCopiesInChunksAndAbortsPromptlyOnCancel() =
        runBlocking {
            val payload = ByteArray(EXPORT_COPY_BUFFER_BYTES * 3 + 1234) { (it * 31).toByte() }
            val fullOut = ByteArrayOutputStream()
            val copied = copyStreamCancellable(ByteArrayInputStream(payload), fullOut)
            assertEquals(payload.size.toLong(), copied)
            assertArrayEquals(payload, fullOut.toByteArray())

            val largePayload = ByteArray(EXPORT_COPY_BUFFER_BYTES * 16) { it.toByte() }
            val partialOut = ByteArrayOutputStream()
            var chunksWritten = 0
            var copyJob: kotlinx.coroutines.Job? = null
            val cancellingOut =
                object : FilterOutputStream(partialOut) {
                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        out.write(b, off, len)
                        chunksWritten++
                        if (chunksWritten == 2) {
                            copyJob?.cancel()
                        }
                    }
                }
            var caughtCancel = false
            copyJob =
                launch(start = CoroutineStart.LAZY) {
                    try {
                        copyStreamCancellable(ByteArrayInputStream(largePayload), cancellingOut)
                        fail("expected CancellationException")
                    } catch (_: CancellationException) {
                        caughtCancel = true
                    }
                }
            copyJob.start()
            copyJob.join()
            assertTrue(caughtCancel)
            assertEquals(2, chunksWritten)
            assertEquals(EXPORT_COPY_BUFFER_BYTES * 2, partialOut.size())
        }

    @Test
    fun concurrentBatchExportsDoNotStallReadsOrUnrelatedDeletes() =
        runBlocking(Dispatchers.IO) {
            val exportCount = DownloadSlots.MAX_LIMIT
            val payloadSize = 2 * 1024 * 1024
            val chunkDelayMs = 2L
            val sources =
                List(exportCount) { index ->
                    File(tempFolder.root, "source-$index.apk").apply {
                        writeBytes(ByteArray(payloadSize) { (it + index).toByte() })
                    }
                }
            val destDir = tempFolder.newFolder("exported")

            suspend fun copySimulatedApk(
                source: File,
                dest: File,
                onFirstChunk: (() -> Unit)? = null,
            ) {
                var notified = false
                dest.outputStream().use { rawOut ->
                    val pacedOut =
                        object : FilterOutputStream(rawOut) {
                            override fun write(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ) {
                                out.write(b, off, len)
                                if (!notified) {
                                    notified = true
                                    onFirstChunk?.invoke()
                                }
                                Thread.sleep(chunkDelayMs)
                            }
                        }
                    source.inputStream().use { input ->
                        copyStreamCancellable(input, pacedOut)
                    }
                }
            }

            // Before: single global mutex serializes exports, reads, and unrelated deletes.
            val globalMutex = Mutex()
            val serializedFirstChunk = CompletableDeferred<Unit>()
            var serializedReadMs = -1L
            var serializedDeleteMs = -1L
            val serializedWallMs =
                measureTimeMillis {
                    val exports =
                        sources.mapIndexed { i, src ->
                            async {
                                globalMutex.withLock {
                                    copySimulatedApk(src, File(destDir, "ser-$i.apk")) {
                                        serializedFirstChunk.complete(Unit)
                                    }
                                }
                            }
                        }
                    serializedFirstChunk.await()
                    val read =
                        async {
                            serializedReadMs =
                                measureTimeMillis {
                                    globalMutex.withLock {
                                        destDir.listFiles()?.sumOf { it.length() } ?: 0L
                                    }
                                }
                        }
                    val delete =
                        async {
                            serializedDeleteMs =
                                measureTimeMillis {
                                    globalMutex.withLock {}
                                }
                        }
                    exports.awaitAll()
                    read.await()
                    delete.await()
                }

            // After: shared-exclusive gate + per-key mutex + lock-free read.
            val gate = ExportOperationGate()
            val keyLocks = KeyedMutex<String>()
            val allExportsStarted = CompletableDeferred<Unit>()
            val startedExports = AtomicInteger(0)
            val anyExportFinished = AtomicBoolean(false)
            var concurrentReadMs = -1L
            var concurrentDeleteMs = -1L
            var readFinishedWhileExporting = false
            var deleteFinishedWhileExporting = false
            val concurrentWallMs =
                measureTimeMillis {
                    val exports =
                        sources.mapIndexed { i, src ->
                            val key = "%016x".format(i)
                            async {
                                gate.withShared {
                                    keyLocks.withLock(key) {
                                        copySimulatedApk(src, File(destDir, "par-$i.apk")) {
                                            if (startedExports.incrementAndGet() == exportCount) {
                                                allExportsStarted.complete(Unit)
                                            }
                                        }
                                        anyExportFinished.set(true)
                                    }
                                }
                            }
                        }
                    allExportsStarted.await()
                    val readJob =
                        async {
                            concurrentReadMs =
                                measureTimeMillis {
                                    readFinishedWhileExporting = !anyExportFinished.get()
                                    destDir.listFiles()?.sumOf { it.length() } ?: 0L
                                }
                        }
                    val deleteJob =
                        async {
                            val unrelatedKey = "ffffffffffffffff"
                            concurrentDeleteMs =
                                measureTimeMillis {
                                    gate.withShared {
                                        keyLocks.withLock(unrelatedKey) {
                                            deleteFinishedWhileExporting = !anyExportFinished.get()
                                        }
                                    }
                                }
                        }
                    readJob.await()
                    deleteJob.await()
                    exports.awaitAll()
                }

            assertTrue("lock-free exportedBytes should finish while exports are in flight", readFinishedWhileExporting)
            assertTrue("unrelated delete(key) should finish while exports are in flight", deleteFinishedWhileExporting)
            assertTrue(
                "parallel batch ($concurrentWallMs ms) should be faster than serialized ($serializedWallMs ms)",
                concurrentWallMs < serializedWallMs,
            )
            assertTrue(
                "read ($concurrentReadMs ms vs $serializedReadMs ms) and unrelated delete ($concurrentDeleteMs ms vs $serializedDeleteMs ms) should not wait on batch ($concurrentWallMs ms)",
                concurrentReadMs < serializedReadMs && concurrentDeleteMs < serializedDeleteMs,
            )
        }
}
