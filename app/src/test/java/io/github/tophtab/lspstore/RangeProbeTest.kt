package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.probe.AxmlParser
import io.github.tophtab.lspstore.data.probe.ByteRangeSource
import io.github.tophtab.lspstore.data.probe.KeyedMutex
import io.github.tophtab.lspstore.data.probe.ProbeFailureCache
import io.github.tophtab.lspstore.data.probe.RangeProbe
import io.github.tophtab.lspstore.data.probe.ZipDirectory
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRRORS
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_AUTO
import io.github.tophtab.lspstore.data.remote.DownloadMirrorSettings
import io.github.tophtab.lspstore.data.remote.DownloadMirrorState
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RangeProbeTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private fun asset(
        bytes: ByteArray,
        url: String = "https://example.invalid/app.apk",
    ) = ReleaseAsset(
        name = "app.apk",
        downloadUrl = url,
        fallbackUrl = null,
        size = bytes.size.toLong(),
        downloadCount = 0,
        contentType = null,
    )

    private fun probe(source: ByteRangeSource): RangeProbe {
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "probe-${System.nanoTime()}")
        return RangeProbe(source, File(cacheDir, "variant-cache.json"), json)
    }

    @Test
    fun concurrentRequestsForOneAssetShareTheSameRangeProbe() =
        kotlinx.coroutines.test.runTest {
            val bytes = apkBytes(ManifestFixture().bytes())
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
            var reads = 0
            val source =
                ByteRangeSource { _, start, end ->
                    reads++
                    entered.complete(Unit)
                    resume.await()
                    bytes.copyOfRange(start.toInt(), end.toInt() + 1)
                }
            val directory = Files.createTempDirectory("shared-probe").toFile()
            try {
                val probe = RangeProbe(source, File(directory, "cache.json"), Json { ignoreUnknownKeys = true })
                val asset = ReleaseAsset("module.apk", "https://example.invalid/module.apk", null, bytes.size.toLong(), 0, null)
                val first = async { probe.fetch(asset) }
                entered.await()
                val second = async { probe.fetch(asset) }
                kotlinx.coroutines.yield()
                resume.complete(Unit)
                assertEquals(first.await(), second.await())
                val initialReads = reads
                val reference = FakeRangeSource(bytes)
                RangeProbe(reference, File(directory, "reference.json"), json).fetch(asset)
                assertEquals(reference.reads, initialReads)
                assertNotNull(probe.cached(asset))
                assertEquals(probe.cached(asset), probe.fetch(asset))
                assertEquals(initialReads, reads)
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun cancelledProbeCanRetryTheSameAssetWithoutANegativeCacheEntry() =
        kotlinx.coroutines.test.runTest {
            val bytes = apkBytes(ManifestFixture().bytes())
            val reference = FakeRangeSource(bytes)
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            var stall = true
            val source =
                ByteRangeSource { url, start, end ->
                    if (stall) {
                        entered.complete(Unit)
                        kotlinx.coroutines.awaitCancellation()
                    }
                    reference.read(url, start, end)
                }
            val directory = Files.createTempDirectory("cancelled-probe").toFile()
            try {
                val probe = RangeProbe(source, File(directory, "cache.json"), json)
                val first = async { probe.fetch(asset(bytes)) }
                entered.await()
                first.cancel()
                first.join()
                stall = false
                assertNotNull(probe.fetch(asset(bytes)))
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun readsManifestAbisAndModulePropOverRanges() =
        runBlocking {
            val apk = apkBytes(ManifestFixture(provider = true).bytes())
            val source = FakeRangeSource(apk)
            val rangeProbe = probe(source)

            val meta = rangeProbe.fetch(asset(apk))!!
            assertEquals("com.example.module", meta.packageName)
            assertEquals(7L, meta.versionCode)

            val longApk = apkBytes(ManifestFixture(versionCode = 7, versionCodeMajor = 3).bytes())
            val longMeta = probe(FakeRangeSource(longApk)).fetch(asset(longApk))!!
            assertEquals((3L shl 32) or 7L, longMeta.versionCode)
            assertEquals("1.2", meta.versionName)
            assertEquals(29, meta.minSdk)
            assertEquals(36, meta.targetSdk)
            assertTrue(meta.debuggable)
            assertEquals(setOf("arm64-v8a"), meta.abis)
            assertTrue(meta.hasXposedDeclaration)
            assertEquals(102, meta.minApiVersion)
            assertEquals(102, meta.targetApiVersion)
            assertFalse(meta.hasLegacyInit)
            assertEquals(listOf("com.android.systemui"), meta.scope)

            // Cache key ignores the query string and the second lookup is free.
            val reads = source.reads
            val again = rangeProbe.fetch(asset(apk, url = "https://example.invalid/app.apk?signature=abc"))
            assertEquals(meta, again)
            assertEquals(reads, source.reads)
        }

    @Test
    fun legacyMetaDeclarationCounts() =
        runBlocking {
            val apk =
                apkBytes(
                    ManifestFixture(
                        meta = mapOf("xposedmodule" to "true", "xposedminversion" to "93"),
                        provider = false,
                    ).bytes(),
                )
            val meta = probe(FakeRangeSource(apk)).fetch(asset(apk))!!
            assertTrue(meta.hasXposedDeclaration)
        }

    @Test
    fun legacyInitEntryIsDetected() =
        runBlocking {
            val apk = apkBytes(ManifestFixture().bytes(), legacyInit = true)
            val meta = probe(FakeRangeSource(apk)).fetch(asset(apk))!!
            assertTrue(meta.hasLegacyInit)
            assertEquals(102, meta.targetApiVersion)
        }

    @Test
    fun fallsBackToWholeFileWhenRangeIsUnsupported() =
        runBlocking {
            // > 70 KB so the tail request is a real range, which this source rejects.
            val apk = apkBytes(ManifestFixture().bytes(), padding = 90_000)
            val source = FakeRangeSource(apk, supportsRanges = false)
            val meta = probe(source).fetch(asset(apk))!!
            assertEquals("com.example.module", meta.packageName)
            assertTrue(meta.abis.contains("arm64-v8a"))
        }

    @Test
    fun failuresReturnNullAndAreRemembered() =
        runBlocking {
            val source =
                object : ByteRangeSource {
                    var reads = 0

                    override suspend fun read(
                        url: String,
                        start: Long,
                        endInclusive: Long,
                    ): ByteArray? {
                        reads++
                        return null
                    }
                }
            val rangeProbe = probe(source)
            assertNull(rangeProbe.fetch(asset(ByteArray(1024))))
            val reads = source.reads
            assertNull(rangeProbe.fetch(asset(ByteArray(1024))))
            assertEquals("negative cache", reads, source.reads)
        }

    @Test
    fun garbageBodyIsIgnored() =
        runBlocking {
            val garbage = ByteArray(2048) { it.toByte() }
            assertNull(probe(FakeRangeSource(garbage)).fetch(asset(garbage)))
        }

    @Test
    fun modernInitWithoutModulePropOrManifestDeclarationIsRecognized() =
        runBlocking {
            val apk =
                apkBytes(
                    ManifestFixture(meta = emptyMap(), provider = false).bytes(),
                    moduleProp = false,
                    modernInit = true,
                )
            assertTrue(probe(FakeRangeSource(apk)).fetch(asset(apk))!!.hasXposedDeclaration)
        }

    @Test
    fun failedModulePropReadDoesNotPersistPartialMetadata() =
        runBlocking {
            val apk = apkBytes(ManifestFixture(meta = emptyMap(), provider = false).bytes())
            val end = ZipDirectory.findEndRecord(apk)!!
            val (entries, _) =
                ZipDirectory.scanApkDirectory(
                    apk.copyOfRange(end.directoryOffset.toInt(), (end.directoryOffset + end.directorySize).toInt()),
                    end.entryCount,
                    setOf("META-INF/xposed/module.prop"),
                )
            val prop = entries.single()
            var unavailable = true
            val source =
                ByteRangeSource { _, start, finish ->
                    if (unavailable && start == prop.localHeaderOffset) {
                        null
                    } else {
                        apk.copyOfRange(start.toInt(), finish.toInt() + 1)
                    }
                }
            val directory =
                java.nio.file.Files
                    .createTempDirectory("probe-partial")
                    .toFile()
            val cache = File(directory, "cache.json")
            try {
                assertNull(RangeProbe(source, cache, json).fetch(asset(apk)))
                unavailable = false
                val meta = RangeProbe(source, cache, json).fetch(asset(apk))!!
                assertTrue(meta.hasXposedDeclaration)
                assertEquals(102, meta.targetApiVersion)
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun zipDirectoryIgnoresFakeEocdSignatureInsideZipComment() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(byteArrayOf(1, 2, 3, 4))
            zip.closeEntry()
            zip.setComment("padding")
        }
        val valid = out.toByteArray()
        val realOffset = valid.size - 22 - "padding".length
        val fakeEocd = byteArrayOf(0x50, 0x4b, 0x05, 0x06) + ByteArray(20)
        val mutated = valid + fakeEocd
        val commentLen = "padding".length + fakeEocd.size
        mutated[realOffset + 20] = (commentLen and 0xFF).toByte()
        mutated[realOffset + 21] = ((commentLen ushr 8) and 0xFF).toByte()
        assertEquals(1, ZipDirectory.findEndRecord(mutated)?.entryCount)
    }

    @Test
    fun fallsBackToFallbackUrlWhenPrimaryFails() =
        runBlocking {
            val apk = apkBytes(ManifestFixture().bytes())
            val requested = mutableListOf<String>()
            val source =
                ByteRangeSource { url, start, end ->
                    requested += url
                    if ("primary" in url) null else apk.copyOfRange(start.toInt(), end.toInt() + 1)
                }
            val dir = Files.createTempDirectory("fallback-probe").toFile()
            try {
                val meta =
                    RangeProbe(source, File(dir, "cache.json"), json).fetch(
                        asset(apk, "https://primary.invalid/app.apk").copy(fallbackUrl = "https://fallback.invalid/app.apk"),
                    )
                assertNotNull(meta)
                assertTrue(requested.any { "primary" in it } && requested.any { "fallback" in it })
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun axmlParserRejectsMalformedStringPoolBounds() {
        val bytes =
            byteArrayOf(
                0x03,
                0x00,
                0x08,
                0x00,
                0x24,
                0x00,
                0x00,
                0x00,
                0x01,
                0x00,
                0x1C,
                0x00,
                0x1C,
                0x00,
                0x00,
                0x00,
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0x7F,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x01,
                0x00,
                0x00,
                0xFF.toByte(),
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
            )
        assertNull(AxmlParser.parse(bytes))
    }

    private class FakeRangeSource(
        private val bytes: ByteArray,
        private val supportsRanges: Boolean = true,
    ) : ByteRangeSource {
        var reads = 0
            private set

        override suspend fun read(
            url: String,
            start: Long,
            endInclusive: Long,
        ): ByteArray? {
            reads++
            if (start < 0 || start > endInclusive || endInclusive >= bytes.size) return null
            val wholeFile = start == 0L && endInclusive == bytes.size - 1L
            if (!supportsRanges && !wholeFile) return null
            return bytes.copyOfRange(start.toInt(), endInclusive.toInt() + 1)
        }
    }

    private fun apkBytes(
        manifest: ByteArray,
        padding: Int = 0,
        legacyInit: Boolean = false,
        moduleProp: Boolean = true,
        modernInit: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(
                name: String,
                data: ByteArray,
            ) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            put("AndroidManifest.xml", manifest)
            if (moduleProp) {
                put(
                    "META-INF/xposed/module.prop",
                    "minApiVersion=102\ntargetApiVersion=102\n".toByteArray(),
                )
            }
            put("META-INF/xposed/scope.list", "com.android.systemui\n".toByteArray())
            put("lib/arm64-v8a/libhook.so", ByteArray(32))
            if (legacyInit) put("assets/xposed_init", "com.example.Hook\n".toByteArray())
            if (modernInit) put("META-INF/xposed/java_init.list", "com.example.Hook\n".toByteArray())
            if (padding > 0) put("assets/padding.bin", ByteArray(padding) { 0x5A })
        }
        return out.toByteArray()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun keyedMutexAndFailureCacheEnforceBoundsAndCleanup() =
        runTest {
            val locks = KeyedMutex<String>()
            val release1 = CompletableDeferred<Unit>()
            val release2 = CompletableDeferred<Unit>()
            val entered2 = CompletableDeferred<Unit>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) { locks.withLock("apk") { release1.await() } }
            val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { locks.withLock("apk") { fail("cancelled waiter entered") } }
            val second =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    locks.withLock("apk") {
                        entered2.complete(Unit)
                        release2.await()
                    }
                }
            cancelled.cancelAndJoin()
            assertEquals(1, locks.size)
            release1.complete(Unit)
            first.join()
            entered2.await()
            locks.withLock("other") { assertEquals(2, locks.size) }
            release2.complete(Unit)
            second.join()
            assertEquals(0, locks.size)

            val cache = ProbeFailureCache({ testScheduler.currentTime })
            repeat(600) { cache.record("apk-$it") }
            assertEquals(500, cache.size)
            assertFalse(cache.contains("apk-0"))
            assertTrue(cache.contains("apk-599"))
            advanceTimeBy(600_000)
            assertFalse(cache.contains("apk-599"))
            assertEquals(0, cache.size)
            cache.record("old")
            advanceTimeBy(600_001)
            cache.record("new")
            assertEquals(1, cache.size)
            assertFalse(cache.contains("old"))
        }

    @Test
    fun coalescedRangeProbeUsesFourReadsAndParallelizesEntriesWithFallbacks() =
        runBlocking {
            // 1. Standard APK with >70KB incompressible payload so entries are outside tail, CD fits inside tail -> 4 reads
            val standardApk =
                ByteArrayOutputStream()
                    .also { out ->
                        ZipOutputStream(out).use { zip ->
                            zip.setLevel(0)

                            fun put(
                                name: String,
                                data: ByteArray,
                            ) {
                                zip.putNextEntry(ZipEntry(name))
                                zip.write(data)
                                zip.closeEntry()
                            }
                            put("AndroidManifest.xml", ManifestFixture().bytes())
                            put("META-INF/xposed/module.prop", "minApiVersion=102\ntargetApiVersion=102\n".toByteArray())
                            put("META-INF/xposed/scope.list", "com.android.systemui\n".toByteArray())
                            put("assets/padding.bin", ByteArray(90_000) { (it * 31).toByte() })
                        }
                    }.toByteArray()
            assertTrue(standardApk.size > 70_000)
            val countingSource = FakeRangeSource(standardApk)
            val standardMeta = probe(countingSource).fetch(asset(standardApk))
            assertNotNull(standardMeta)
            assertEquals(102, standardMeta!!.minApiVersion)
            assertEquals(listOf("com.android.systemui"), standardMeta.scope)
            assertEquals(4, countingSource.reads)

            // 2. Entry reads run concurrently (suspending barrier on all 3 entry reads after tail read)
            val tailStart = (standardApk.size - 70_000).coerceAtLeast(0).toLong()
            assertTrue(tailStart > 0L)
            val entryArrived = AtomicInteger(0)
            val allEntriesStarted = CompletableDeferred<Unit>()
            val parallelSource =
                ByteRangeSource { _, start, end ->
                    if (start < tailStart) {
                        if (entryArrived.incrementAndGet() == 3) allEntriesStarted.complete(Unit)
                        allEntriesStarted.await()
                    }
                    standardApk.copyOfRange(start.toInt(), end.toInt() + 1)
                }
            val parallelMeta = probe(parallelSource).fetch(asset(standardApk, "https://example.invalid/parallel.apk"))
            assertNotNull(parallelMeta)
            assertEquals("com.example.module", parallelMeta!!.packageName)
            assertEquals(3, entryArrived.get())

            // 3. Fallback when local extra field exceeds 256 bytes
            val extraApk =
                ByteArrayOutputStream()
                    .also { out ->
                        ZipOutputStream(out).use { zip ->
                            val manifestEntry = ZipEntry("AndroidManifest.xml").apply { extra = ByteArray(400) { 1 } }
                            zip.putNextEntry(manifestEntry)
                            zip.write(ManifestFixture(packageName = "com.example.extra").bytes())
                            zip.closeEntry()
                            zip.putNextEntry(ZipEntry("META-INF/xposed/module.prop"))
                            zip.write("minApiVersion=101\ntargetApiVersion=101\n".toByteArray())
                            zip.closeEntry()
                        }
                    }.toByteArray()
            val extraSource = FakeRangeSource(extraApk)
            val extraMeta = probe(extraSource).fetch(asset(extraApk, "https://example.invalid/extra.apk"))
            assertNotNull(extraMeta)
            assertEquals("com.example.extra", extraMeta!!.packageName)
            assertEquals(101, extraMeta.minApiVersion)
            // 1 tail + 2 coalesced entry reads + 1 fallback read for >256B local extra field
            assertEquals(4, extraSource.reads)

            // 4. Fallback when central directory exceeds 70KB tail window
            val bigCdApk =
                ByteArrayOutputStream()
                    .also { out ->
                        ZipOutputStream(out).use { zip ->
                            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                            zip.write(ManifestFixture(packageName = "com.example.bigcd").bytes())
                            zip.closeEntry()
                            // ~1000 entries with 80-char names => >120KB central directory
                            for (i in 0 until 1000) {
                                val name = "res/drawable-xxhdpi-v4/icon_placeholder_asset_padding_name_${i.toString().padStart(6, '0')}.png"
                                zip.putNextEntry(ZipEntry(name))
                                zip.closeEntry()
                            }
                        }
                    }.toByteArray()
            val bigCdSource = FakeRangeSource(bigCdApk)
            val bigCdMeta = probe(bigCdSource).fetch(asset(bigCdApk, "https://example.invalid/bigcd.apk"))
            assertNotNull(bigCdMeta)
            assertEquals("com.example.bigcd", bigCdMeta!!.packageName)
            // 1 tail + 1 remote CD read + 1 manifest read
            assertEquals(3, bigCdSource.reads)
        }

    @Test
    fun coalescedAsyncPersistBatchesConcurrentProbesAcrossRestart() =
        runBlocking {
            val dir = Files.createTempDirectory("coalesced-persist").toFile()
            try {
                val cacheFile = File(dir, "variant-cache.json")
                val apk = apkBytes(ManifestFixture().bytes())
                val assets =
                    (1..5).map { i ->
                        asset(apk, "https://example.invalid/module-$i.apk").copy(name = "module-$i.apk")
                    }
                val source =
                    ByteRangeSource { _, start, end ->
                        apk.copyOfRange(start.toInt(), end.toInt() + 1)
                    }
                val firstProbe = RangeProbe(source, cacheFile, json)
                val results = assets.map { item -> async { firstProbe.fetch(item) } }.map { it.await() }
                assertTrue(results.all { it != null })
                assertTrue(assets.all { firstProbe.cached(it) != null })

                firstProbe.awaitPendingPersist()
                assertTrue(cacheFile.exists())

                val restarted =
                    RangeProbe(
                        ByteRangeSource { _, _, _ -> throw AssertionError("should not read network on cache hit") },
                        cacheFile,
                        json,
                    )
                assertTrue(assets.all { restarted.cached(it)?.packageName == "com.example.module" })
            } finally {
                dir.deleteRecursively()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deadMirrorsAreEvictedAndQueuedProbesSkipThem() =
        runTest {
            val dir = Files.createTempDirectory("mirror-eviction-bench").toFile()
            try {
                val apk = apkBytes(ManifestFixture().bytes())
                val mirrorState =
                    DownloadMirrorState(clock = { testScheduler.currentTime }).apply {
                        update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_AUTO))
                    }
                val deadPrefix0 = DOWNLOAD_MIRRORS[0].template.substringBefore("{url}")
                val deadPrefix1 = DOWNLOAD_MIRRORS[1].template.substringBefore("{url}")
                val requestedUrls = CopyOnWriteArrayList<String>()
                val source =
                    ByteRangeSource { url, start, end ->
                        requestedUrls += url
                        if (url.startsWith(deadPrefix0) || url.startsWith(deadPrefix1)) {
                            awaitCancellation()
                        }
                        delay(50)
                        apk.copyOfRange(start.toInt(), end.toInt() + 1)
                    }
                val rangeProbe =
                    RangeProbe(
                        source = source,
                        cacheFile = File(dir, "cache.json"),
                        json = json,
                        clock = { testScheduler.currentTime },
                        mirrorState = mirrorState,
                    )
                val assets =
                    (1..5).map { i ->
                        ReleaseAsset(
                            name = "module-$i.apk",
                            downloadUrl = "https://assets.lsposed.org/repo/module-$i.apk",
                            fallbackUrl = "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/module-$i.apk",
                            size = apk.size.toLong(),
                            downloadCount = 0,
                            contentType = null,
                        )
                    }

                // Warm up the disk cache load so all 5 probes contend on the semaphore deterministically.
                assertNull(rangeProbe.cached(assets.first()))
                val startTime = testScheduler.currentTime
                val results = assets.map { item -> async { rangeProbe.fetch(item) } }.map { it.await() }
                val elapsed = testScheduler.currentTime - startTime

                assertTrue(results.all { it?.packageName == "com.example.module" })
                val remainingUrls = mirrorState.resolveAssetUrls(assets.first())
                assertFalse(remainingUrls.any { it.startsWith(deadPrefix0) })
                assertFalse(remainingUrls.any { it.startsWith(deadPrefix1) })
                // Only the initial MAX_CONCURRENCY=3 batch touches the 2 hanging mirrors; queued APKs 4 & 5 skip them.
                assertEquals(3, requestedUrls.count { it.startsWith(deadPrefix0) })
                assertEquals(3, requestedUrls.count { it.startsWith(deadPrefix1) })
                assertTrue("expected bounded latency, got ${elapsed}ms", elapsed < 10_000L)
            } finally {
                dir.deleteRecursively()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedMirrorsAreEvictedAndOfficialUrlsRunWhenAllMirrorsHang() =
        runTest {
            val dir = Files.createTempDirectory("mirror-fallback-official").toFile()
            try {
                val apk = apkBytes(ManifestFixture().bytes())
                val releaseAsset =
                    ReleaseAsset(
                        name = "module.apk",
                        downloadUrl = "https://assets.lsposed.org/repo/module.apk",
                        fallbackUrl = "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/module.apk",
                        size = apk.size.toLong(),
                        downloadCount = 0,
                        contentType = null,
                    )

                // Part 1: null return and non-cancellation exception both evict mirrors.
                val state1 =
                    DownloadMirrorState(clock = { testScheduler.currentTime }).apply {
                        update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_AUTO))
                    }
                val prefix0 = DOWNLOAD_MIRRORS[0].template.substringBefore("{url}")
                val prefix1 = DOWNLOAD_MIRRORS[1].template.substringBefore("{url}")
                val source1 =
                    ByteRangeSource { url, start, end ->
                        when {
                            url.startsWith(prefix0) -> null
                            url.startsWith(prefix1) -> throw IOException("connection reset")
                            else -> apk.copyOfRange(start.toInt(), end.toInt() + 1)
                        }
                    }
                val probe1 = RangeProbe(source1, File(dir, "cache1.json"), json, { testScheduler.currentTime }, state1)
                assertNotNull(probe1.fetch(releaseAsset))
                val resolvedAfter = state1.resolveAssetUrls(releaseAsset)
                assertFalse(resolvedAfter.any { it.startsWith(prefix0) })
                assertFalse(resolvedAfter.any { it.startsWith(prefix1) })

                // Part 2: when all mirrors hang, reserved budget still lets official URLs succeed.
                val state2 =
                    DownloadMirrorState(clock = { testScheduler.currentTime }).apply {
                        update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_AUTO))
                    }
                val requested = CopyOnWriteArrayList<String>()
                val source2 =
                    ByteRangeSource { url, start, end ->
                        requested += url
                        if (state2.isMirrorUrl(url)) awaitCancellation()
                        delay(100)
                        apk.copyOfRange(start.toInt(), end.toInt() + 1)
                    }
                val probe2 = RangeProbe(source2, File(dir, "cache2.json"), json, { testScheduler.currentTime }, state2)
                val startTime = testScheduler.currentTime
                val meta = probe2.fetch(releaseAsset)
                val elapsed = testScheduler.currentTime - startTime

                assertNotNull(meta)
                assertEquals("com.example.module", meta!!.packageName)
                assertTrue(requested.any { it == releaseAsset.downloadUrl })
                assertTrue("expected official URL to finish within TIMEOUT_MS, got ${elapsed}ms", elapsed < 20_000L)
            } finally {
                dir.deleteRecursively()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun callerCancellationDoesNotEvictMirrorOrRecordNegativeCache() =
        runTest {
            val dir = Files.createTempDirectory("mirror-cancel").toFile()
            try {
                val apk = apkBytes(ManifestFixture().bytes())
                val releaseAsset =
                    ReleaseAsset(
                        name = "module.apk",
                        downloadUrl = "https://assets.lsposed.org/repo/module.apk",
                        fallbackUrl = "https://github.com/Xposed-Modules-Repo/pkg/releases/download/1/module.apk",
                        size = apk.size.toLong(),
                        downloadCount = 0,
                        contentType = null,
                    )
                val mirrorState =
                    DownloadMirrorState(clock = { testScheduler.currentTime }).apply {
                        update(DownloadMirrorSettings(selectedId = DOWNLOAD_MIRROR_AUTO))
                    }
                val firstMirrorPrefix = DOWNLOAD_MIRRORS[0].template.substringBefore("{url}")
                val entered = CompletableDeferred<Unit>()
                var stall = true
                val source =
                    ByteRangeSource { url, start, end ->
                        if (stall && url.startsWith(firstMirrorPrefix)) {
                            entered.complete(Unit)
                            awaitCancellation()
                        }
                        apk.copyOfRange(start.toInt(), end.toInt() + 1)
                    }
                val rangeProbe =
                    RangeProbe(source, File(dir, "cache.json"), json, { testScheduler.currentTime }, mirrorState)
                val job = async { rangeProbe.fetch(releaseAsset) }
                entered.await()
                job.cancelAndJoin()

                assertTrue(mirrorState.resolveAssetUrls(releaseAsset).first().startsWith(firstMirrorPrefix))
                stall = false
                assertNotNull(rangeProbe.fetch(releaseAsset))
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun smallApkTailReadFailureSkipsDuplicateFullProbe() =
        runTest {
            var reads = 0
            val source =
                ByteRangeSource { _, _, _ ->
                    reads++
                    null
                }
            assertNull(probe(source).fetch(asset(ByteArray(1024))))
            assertEquals(1, reads)
        }

    /** Minimal AXML encoder for a manifest with the attributes the probe reads. */
    internal class ManifestFixture(
        private val packageName: String = "com.example.module",
        private val versionCode: Int = 7,
        private val versionCodeMajor: Int? = null,
        private val versionName: String = "1.2",
        private val minSdk: Int = 29,
        private val targetSdk: Int = 36,
        private val debuggable: Boolean = true,
        private val meta: Map<String, String> = mapOf("xposedmodule" to "true"),
        private val provider: Boolean = false,
    ) {
        private data class Attr(
            val name: String,
            val value: String? = null,
            val int: Int? = null,
            val bool: Boolean? = null,
        )

        private data class Element(
            val name: String,
            val attrs: List<Attr>,
        )

        fun bytes(): ByteArray {
            val elements =
                buildList {
                    add(
                        Element(
                            "manifest",
                            buildList {
                                add(Attr("package", value = packageName))
                                add(Attr("versionCode", int = versionCode))
                                if (versionCodeMajor != null) add(Attr("versionCodeMajor", int = versionCodeMajor))
                                add(Attr("versionName", value = versionName))
                            },
                        ),
                    )
                    add(
                        Element(
                            "uses-sdk",
                            listOf(
                                Attr("minSdkVersion", int = minSdk),
                                Attr("targetSdkVersion", int = targetSdk),
                            ),
                        ),
                    )
                    add(Element("application", listOf(Attr("debuggable", bool = debuggable))))
                    meta.forEach { (key, value) ->
                        add(
                            Element(
                                "meta-data",
                                listOf(Attr("name", value = key), Attr("value", value = value)),
                            ),
                        )
                    }
                    if (provider) {
                        add(
                            Element(
                                "provider",
                                listOf(
                                    Attr("name", value = "io.github.libxposed.service.XposedProvider"),
                                ),
                            ),
                        )
                    }
                }

            val strings = mutableListOf<String>()

            fun register(value: String): Int {
                val index = strings.indexOf(value)
                return if (index >= 0) index else strings.size.also { strings += value }
            }
            elements.forEach { element ->
                register(element.name)
                element.attrs.forEach { attribute ->
                    register(attribute.name)
                    attribute.value?.let(::register)
                }
            }

            val pool = stringPool(strings)
            val chunks = elements.map { elementChunk(it, strings) }
            val total = 8 + pool.size + chunks.sumOf { it.size }
            val out = ByteArrayOutputStream()
            out.u16(0x0003)
            out.u16(8)
            out.u32(total.toLong())
            out.write(pool)
            chunks.forEach(out::write)
            return out.toByteArray()
        }

        private fun stringPool(strings: List<String>): ByteArray {
            val data = ByteArrayOutputStream()
            val offsets = ArrayList<Int>(strings.size)
            strings.forEach { value ->
                offsets += data.size()
                data.u16(value.length)
                data.write(value.toByteArray(Charsets.UTF_16LE))
                data.u16(0)
            }
            while (data.size() % 4 != 0) data.write(0)
            val headerSize = 28
            val stringsStart = headerSize + 4 * strings.size
            val size = stringsStart + data.size()
            val out = ByteArrayOutputStream()
            out.u16(0x0001)
            out.u16(headerSize)
            out.u32(size.toLong())
            out.u32(strings.size.toLong())
            out.u32(0)
            out.u32(0)
            out.u32(stringsStart.toLong())
            out.u32(0)
            offsets.forEach { out.u32(it.toLong()) }
            out.write(data.toByteArray())
            return out.toByteArray()
        }

        private fun elementChunk(
            element: Element,
            strings: List<String>,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val size = 36 + 20 * element.attrs.size
            out.u16(0x0102)
            out.u16(16)
            out.u32(size.toLong())
            out.u32(0)
            out.u32(0xFFFFFFFFL)
            out.u32(0xFFFFFFFFL)
            out.u32(strings.indexOf(element.name).toLong())
            out.u16(20)
            out.u16(20)
            out.u16(element.attrs.size)
            out.u16(0)
            out.u16(0)
            out.u16(0)
            element.attrs.forEach { attribute ->
                out.u32(0xFFFFFFFFL)
                out.u32(strings.indexOf(attribute.name).toLong())
                out.u32(0xFFFFFFFFL)
                out.u16(8)
                out.write(0)
                when {
                    attribute.bool != null -> {
                        out.write(0x12)
                        out.u32(if (attribute.bool) 0xFFFFFFFFL else 0L)
                    }

                    attribute.int != null -> {
                        out.write(0x10)
                        out.u32(attribute.int.toLong() and 0xFFFFFFFFL)
                    }

                    else -> {
                        out.write(0x03)
                        out.u32(strings.indexOf(attribute.value).toLong())
                    }
                }
            }
            return out.toByteArray()
        }
    }
}

private fun ByteArrayOutputStream.u16(value: Int) {
    write(value and 0xFF)
    write((value ushr 8) and 0xFF)
}

private fun ByteArrayOutputStream.u32(value: Long) {
    write((value and 0xFF).toInt())
    write(((value ushr 8) and 0xFF).toInt())
    write(((value ushr 16) and 0xFF).toInt())
    write(((value ushr 24) and 0xFF).toInt())
}
