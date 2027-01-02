package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.InstalledPackageCandidate
import io.github.tophtab.lspstore.data.device.InstalledPackageRead
import io.github.tophtab.lspstore.data.device.InstalledPackageScanner
import io.github.tophtab.lspstore.data.device.InstalledPackageSource
import io.github.tophtab.lspstore.data.device.ModuleMarker
import io.github.tophtab.lspstore.data.device.PackageFingerprint
import io.github.tophtab.lspstore.data.device.resolvePackageRead
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepositoryImpl
import io.github.tophtab.lspstore.data.repository.findInstalledCopy
import io.github.tophtab.lspstore.domain.model.InstalledModule
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class InstalledPackageCacheTest {
    @get:Rule val directory = TemporaryFolder()

    private class Item {
        var fingerprint = PackageFingerprint(1, "1", 100, "/base.apk", emptyList(), "", 29, 36, 0, "/lib/arm64")
        var readable = true
        var throws = false
        var reads = 0
    }

    private class Source : InstalledPackageSource {
        override var environmentKey = "36:en"
        val items = linkedMapOf("direct" to Item(), "renamed" to Item())
        val queries = mutableListOf<String>()
        var enumerations = 0
        var duplicate = false
        var onAllPackages: () -> Unit = {}

        override fun allPackages(trackedPackages: Set<String>): List<InstalledPackageCandidate> {
            enumerations++
            onAllPackages()
            val result = items.map { (name, item) -> candidate(name, item) }
            return if (duplicate) result + result else result
        }

        override fun packageNamed(packageName: String): InstalledPackageCandidate? {
            queries += packageName
            return items[packageName]?.let { candidate(packageName, it) }
        }

        private fun candidate(
            name: String,
            item: Item,
        ): InstalledPackageCandidate {
            val signature = item.fingerprint.copy(environment = environmentKey)
            val fallback = InstalledModule(name, signature.versionCode, signature.versionName, name, false, null, lastUpdateTime = signature.lastUpdateTime)
            return InstalledPackageCandidate(name, signature, fallback) {
                item.reads++
                if (item.throws) throw IOException("unreadable metadata")
                InstalledPackageRead(
                    fallback.copy(label = "$name:$environmentKey", isXposedModule = item.readable),
                    reusable = item.readable,
                )
            }
        }
    }

    private fun repository(
        source: Source,
        trackedPackages: suspend () -> Set<String> = { emptySet() },
        clock: () -> Long = { 1000L },
    ) = InstalledModulesRepositoryImpl(
        directory.newFile(),
        Json { ignoreUnknownKeys = true },
        source,
        clock,
        trackedPackages,
    )

    @Test
    fun `single package queries see installs replacements and removals without enumeration`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            assertEquals(1L, repository.getInstalledModule("direct")!!.versionCode)
            source.items.getValue("direct").fingerprint =
                source.items
                    .getValue("direct")
                    .fingerprint
                    .copy(versionCode = 2)
            assertEquals(2L, repository.getInstalledModule("direct")!!.versionCode)
            source.items.remove("direct")
            assertNull(repository.getInstalledModule("direct"))
            source.items["new"] = Item()
            assertNotNull(repository.getInstalledModule("new"))
            assertEquals(0, source.enumerations)
            assertEquals(listOf("direct", "direct", "direct", "new"), source.queries)
        }

    @Test
    fun `forced lists reuse unchanged packages and invalidate only a replacement`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            val initial = repository.getInstalledModules(force = true)
            assertEquals(initial, repository.getInstalledModules(force = true))
            assertEquals(1, source.items.getValue("direct").reads)
            assertEquals(1, source.items.getValue("renamed").reads)
            val direct = source.items.getValue("direct")
            direct.fingerprint = direct.fingerprint.copy(lastUpdateTime = 200)
            assertEquals(200L, repository.getInstalledModules(force = true).first().lastUpdateTime)
            assertEquals(2, direct.reads)
            assertEquals(1, source.items.getValue("renamed").reads)
            assertEquals(3, source.enumerations)
        }

    @Test
    fun `version name APK paths SDK and flags invalidate module fields`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            val item = source.items.getValue("direct")
            repository.getInstalledModule("direct")
            val changes: List<(PackageFingerprint) -> PackageFingerprint> =
                listOf(
                    { it.copy(versionName = "same-code-new-name") },
                    { it.copy(sourceDir = "/replaced.apk") },
                    { it.copy(splitSourceDirs = listOf("/split.apk")) },
                    { it.copy(minSdk = 30) },
                    { it.copy(targetSdk = 37) },
                    { it.copy(flags = 2) },
                    { it.copy(nativeLibraryDir = "/lib/x86") },
                )
            changes.forEachIndexed { index, change ->
                item.fingerprint = change(item.fingerprint)
                repository.getInstalledModule("direct")
                assertEquals(index + 2, item.reads)
            }
            source.environmentKey = "37:en"
            repository.getInstalledModule("direct")
            assertEquals(changes.size + 2, item.reads)
        }

    @Test
    fun `language changes bypass the list TTL and reload translated labels`() =
        runBlocking {
            val source = Source()
            var now = 0L
            val repository = repository(source) { now }
            repository.getInstalledModules()
            now = 100
            repository.getInstalledModules()
            assertEquals(1, source.enumerations)
            source.environmentKey = "36:zh-CN"
            assertEquals("direct:36:zh-CN", repository.getInstalledModules().first().label)
            assertEquals(2, source.enumerations)
            assertEquals(2, source.items.getValue("direct").reads)
        }

    @Test
    fun `failed module reads retain package versions and retry without memoizing`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            val item = source.items.getValue("direct")
            item.throws = true
            val failed = repository.getInstalledModules(force = true).first()
            assertEquals(1L, failed.versionCode)
            assertEquals(100L, failed.lastUpdateTime)
            assertFalse(failed.isXposedModule)
            item.throws = false
            item.readable = false
            assertFalse(repository.getInstalledModule("direct")!!.isXposedModule)
            item.readable = true
            assertTrue(repository.getInstalledModule("direct")!!.isXposedModule)
            repository.getInstalledModule("direct")
            assertEquals(3, item.reads)
        }

    @Test
    fun `a removed package loses its metadata cache even when reinstalled identically`() =
        runBlocking {
            val source = Source()
            source.duplicate = true
            val repository = repository(source)
            assertEquals(2, repository.getInstalledModules(force = true).size)
            val old = source.items.remove("direct")!!
            repository.getInstalledModules(force = true)
            source.items["direct"] = old
            repository.getInstalledModules(force = true)
            assertEquals(2, old.reads)
        }

    @Test
    fun `detail queries only related copies and preserve preferred and newest rules`() =
        runBlocking {
            val source = Source()
            source.items["unrelated"] = Item()
            val renamed = source.items.getValue("renamed")
            renamed.fingerprint = renamed.fingerprint.copy(versionCode = 2, lastUpdateTime = 200)
            val repository = repository(source)
            val links = mapOf("renamed" to "direct", "unrelated" to "other")
            assertEquals("direct", repository.findInstalledCopy("direct", links, "direct")!!.packageName)
            assertEquals("renamed", repository.findInstalledCopy("direct", links, null)!!.packageName)
            source.items.remove("direct")
            assertEquals("renamed", repository.findInstalledCopy("direct", links, "direct")!!.packageName)
            assertEquals(setOf("direct", "renamed"), source.queries.toSet())
            assertEquals(0, source.enumerations)
        }

    @Test
    fun `persisted fingerprints survive cold restart and skip unchanged reads`() =
        runBlocking {
            val file = directory.newFile()
            val json = Json { ignoreUnknownKeys = true }
            val source = Source()
            val first = InstalledModulesRepositoryImpl(file, json, source)
            first.getInstalledModules(force = true)
            first.awaitPendingWrite()
            assertEquals(1, source.items.getValue("direct").reads)

            val restarted = InstalledModulesRepositoryImpl(file, json, source)
            restarted.getInstalledModules(force = true)
            assertEquals(1, source.items.getValue("direct").reads)
            assertEquals(1, source.items.getValue("renamed").reads)
        }

    @Test
    fun `single package update during full scan is not overwritten by stale scan`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            repository.getInstalledModules(force = true)

            val scanStarted = CountDownLatch(1)
            val releaseScan = CountDownLatch(1)
            source.onAllPackages = {
                scanStarted.countDown()
                releaseScan.await(5, TimeUnit.SECONDS)
            }
            val scanJob = async(Dispatchers.Default) { repository.getInstalledModules(force = true) }
            assertTrue(scanStarted.await(2, TimeUnit.SECONDS))
            source.items.getValue("direct").fingerprint =
                source.items
                    .getValue("direct")
                    .fingerprint
                    .copy(versionCode = 99)
            assertEquals(99L, repository.getInstalledModule("direct")!!.versionCode)
            releaseScan.countDown()
            val afterScan = scanJob.await()
            assertEquals(99L, afterScan.first { it.packageName == "direct" }.versionCode)
        }

    @Test
    fun `uncached package scan runs concurrently up to bound and preserves order`() =
        runBlocking {
            val packageCount = 12
            val inFlight = AtomicInteger(0)
            val peakInFlight = AtomicInteger(0)
            val overlapBarrier = CountDownLatch(2)
            val fp = PackageFingerprint(1, "1", 100, "/base.apk", emptyList(), "36:en", 29, 36, 0, "/lib/arm64")
            val concurrentSource =
                object : InstalledPackageSource {
                    override val environmentKey = "36:en"

                    override fun allPackages(trackedPackages: Set<String>): List<InstalledPackageCandidate> =
                        (0 until packageCount).map { i ->
                            val pkg = "pkg.$i"
                            val fallback = InstalledModule(pkg, 1L, "1", pkg, false, null, lastUpdateTime = 100L)
                            InstalledPackageCandidate(pkg, fp, fallback) {
                                val active = inFlight.incrementAndGet()
                                peakInFlight.accumulateAndGet(active, ::maxOf)
                                try {
                                    overlapBarrier.countDown()
                                    assertTrue("expected concurrent reads", overlapBarrier.await(3, TimeUnit.SECONDS))
                                    Thread.sleep(15)
                                    InstalledPackageRead(fallback.copy(isXposedModule = true), reusable = true)
                                } finally {
                                    inFlight.decrementAndGet()
                                }
                            }
                        }

                    override fun packageNamed(packageName: String): InstalledPackageCandidate? = null
                }

            val scanner = InstalledPackageScanner(concurrentSource)
            val result = scanner.scan()
            assertEquals((0 until packageCount).map { "pkg.$it" }, result.map { it.packageName })
            assertTrue("peak=${peakInFlight.get()}", peakInFlight.get() >= 2)
            assertTrue("peak=${peakInFlight.get()}", peakInFlight.get() <= InstalledPackageScanner.MAX_SCAN_CONCURRENCY)
        }

    @Test
    fun `async cache persistence skips stale snapshot when single-package lookup mutates state`() =
        runBlocking {
            val file = directory.newFile()
            val json = Json { ignoreUnknownKeys = true }
            val source = Source()
            val repo = InstalledModulesRepositoryImpl(file, json, source)
            val modules = repo.getInstalledModules(force = true)
            assertEquals(2, modules.size)
            repo.awaitPendingWrite()
            assertTrue(file.readText().contains("direct"))

            // Mutating via single-package lookup immediately after a scan works without blocking on disk.
            source.items.getValue("direct").fingerprint =
                source.items
                    .getValue("direct")
                    .fingerprint
                    .copy(versionCode = 42)
            assertEquals(42L, repo.getInstalledModule("direct")!!.versionCode)
            repo.awaitPendingWrite()
        }

    @Test
    fun `locale changes reload Xposed and tracked labels without rereading unlinked non-Xposed apps`() =
        runBlocking {
            class AppEntry(
                val isXposed: Boolean,
                var fp: PackageFingerprint = PackageFingerprint(1, "1", 100, "/base.apk", emptyList(), "", 29, 36, 0, "/lib/arm64"),
            ) {
                var reads = 0
                var labelLoads = 0
            }

            val entries =
                linkedMapOf(
                    "xposed.mod" to AppEntry(isXposed = true),
                    "tracked.app" to AppEntry(isXposed = false),
                    "plain.app" to AppEntry(isXposed = false),
                )
            var tracked = setOf("tracked.app")
            val source =
                object : InstalledPackageSource {
                    override var environmentKey = "36:en"

                    override fun allPackages(trackedPackages: Set<String>): List<InstalledPackageCandidate> = entries.map { (name, entry) -> candidate(name, entry, requireLabel = name in trackedPackages) }

                    override fun packageNamed(packageName: String): InstalledPackageCandidate? = entries[packageName]?.let { candidate(packageName, it, requireLabel = true) }

                    private fun candidate(
                        name: String,
                        entry: AppEntry,
                        requireLabel: Boolean,
                    ): InstalledPackageCandidate {
                        val fp = entry.fp.copy(environment = environmentKey)
                        val fallback = InstalledModule(name, fp.versionCode, fp.versionName, name, false, null, lastUpdateTime = fp.lastUpdateTime)
                        return InstalledPackageCandidate(name, fp, fallback, requireLabel = requireLabel) {
                            entry.reads++
                            val shouldLoad = requireLabel || entry.isXposed
                            if (shouldLoad) entry.labelLoads++
                            InstalledPackageRead(
                                module =
                                    fallback.copy(
                                        label = if (shouldLoad) "$name:$environmentKey" else name,
                                        isXposedModule = entry.isXposed,
                                    ),
                                reusable = true,
                                labelLoaded = shouldLoad,
                            )
                        }
                    }
                }

            val cacheFile = directory.newFile()
            val json = Json { ignoreUnknownKeys = true }
            val repo = InstalledModulesRepositoryImpl(cacheFile, json, source, trackedPackages = { tracked })

            val initial = repo.getInstalledModules(force = true).associateBy { it.packageName }
            assertEquals("xposed.mod:36:en", initial.getValue("xposed.mod").label)
            assertEquals("tracked.app:36:en", initial.getValue("tracked.app").label)
            assertEquals("plain.app", initial.getValue("plain.app").label)
            assertEquals(0, entries.getValue("plain.app").labelLoads)
            repo.awaitPendingWrite()

            // Locale change reloads Xposed + tracked labels without touching unlinked plain.app.
            source.environmentKey = "36:zh-CN"
            val afterLocale = repo.getInstalledModules().associateBy { it.packageName }
            assertEquals("xposed.mod:36:zh-CN", afterLocale.getValue("xposed.mod").label)
            assertEquals("tracked.app:36:zh-CN", afterLocale.getValue("tracked.app").label)
            assertEquals("plain.app", afterLocale.getValue("plain.app").label)
            assertEquals(2, entries.getValue("xposed.mod").reads)
            assertEquals(2, entries.getValue("tracked.app").reads)
            assertEquals(1, entries.getValue("plain.app").reads)
            assertEquals(0, entries.getValue("plain.app").labelLoads)
            repo.awaitPendingWrite()

            // Persisted labelLoaded=false also skips plain.app across cold restart + locale change.
            source.environmentKey = "36:ja"
            val restarted = InstalledModulesRepositoryImpl(cacheFile, json, source, trackedPackages = { tracked })
            val afterRestart = restarted.getInstalledModules().associateBy { it.packageName }
            assertEquals("xposed.mod:36:ja", afterRestart.getValue("xposed.mod").label)
            assertEquals("tracked.app:36:ja", afterRestart.getValue("tracked.app").label)
            assertEquals("plain.app", afterRestart.getValue("plain.app").label)
            assertEquals(1, entries.getValue("plain.app").reads)

            // Single-package lookup or linking plain.app invalidates the unlabeled cache entry and loads its real label.
            val single = restarted.getInstalledModule("plain.app")!!
            assertEquals("plain.app:36:ja", single.label)
            assertEquals(2, entries.getValue("plain.app").reads)
            assertEquals(1, entries.getValue("plain.app").labelLoads)

            // Linking a second unlinked package bypasses TTL and loads its label without rereading others.
            entries["plain2.app"] = AppEntry(isXposed = false)
            restarted.getInstalledModules(force = true)
            assertEquals(0, entries.getValue("plain2.app").labelLoads)
            tracked = setOf("tracked.app", "plain2.app")
            val afterTrack = restarted.getInstalledModules().associateBy { it.packageName }
            assertEquals("plain2.app:36:ja", afterTrack.getValue("plain2.app").label)
            assertEquals(1, entries.getValue("plain2.app").labelLoads)

            // SDK upgrade still invalidates unlabeled entries.
            entries["plain3.app"] = AppEntry(isXposed = false)
            restarted.getInstalledModules(force = true)
            assertEquals(1, entries.getValue("plain3.app").reads)
            source.environmentKey = "37:ja"
            restarted.getInstalledModules()
            assertEquals(2, entries.getValue("plain3.app").reads)
        }

    @Test
    fun `synthetic 300-package benchmark reduces label loads and ZipFile opens by at least 75 percent`() =
        runBlocking {
            val totalPackages = 300
            val xposedCount = 15
            val splitNames = listOf("split_config.xhdpi.apk", "split_config.en.apk", "split_config.zh.apk", "split_config.fr.apk")

            fun writeApk(
                dir: File,
                name: String,
                entry: String,
            ): String =
                File(dir, name)
                    .also { file ->
                        ZipOutputStream(file.outputStream()).use { zip ->
                            zip.putNextEntry(ZipEntry(entry))
                            zip.write("minApiVersion=101\n".toByteArray())
                            zip.closeEntry()
                        }
                    }.absolutePath

            data class FixturePkg(
                val name: String,
                val basePath: String,
                val splitPaths: Array<String>,
                val isXposed: Boolean,
            )

            val root = directory.newFolder("bench-apks")
            val fixtures =
                (0 until totalPackages).map { index ->
                    val isXposed = index < xposedCount
                    val dir = File(root, "pkg_$index").apply { mkdirs() }
                    val base = writeApk(dir, "base.apk", if (isXposed) "META-INF/xposed/java_init.list" else "META-INF/plain.txt")
                    val splits = splitNames.map { writeApk(dir, it, "resources.arsc") }.toTypedArray()
                    FixturePkg("com.example.pkg$index", base, splits, isXposed)
                }

            // Baseline: scan base + all splits unconditionally and load label for every package.
            val baselineLabelLoads = AtomicInteger(0)
            val baselineZipOpens = AtomicInteger(0)
            val baselineStartNs = System.nanoTime()
            for (pkg in fixtures) {
                var foundModern = false
                for (apk in listOf(pkg.basePath) + pkg.splitPaths) {
                    baselineZipOpens.incrementAndGet()
                    ZipFile(apk).use { zip ->
                        if (ModuleMarker.MODERN_MARKERS.any { zip.getEntry(it) != null }) {
                            foundModern = true
                        }
                    }
                    if (foundModern) break
                }
                baselineLabelLoads.incrementAndGet()
            }
            val baselineMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0

            // Post-fix: InstalledPackageScanner + resolvePackageRead + ModuleMarker.readArchiveMarker.
            val postFixLabelLoads = AtomicInteger(0)
            val postFixZipOpens = AtomicInteger(0)
            val nonXposedLocaleLabelLoads = AtomicInteger(0)
            val nonXposedLocaleZipOpens = AtomicInteger(0)
            var measuringLocaleRescan = false

            val source =
                object : InstalledPackageSource {
                    override var environmentKey = "36:en"

                    override fun allPackages(trackedPackages: Set<String>): List<InstalledPackageCandidate> =
                        fixtures.map { pkg ->
                            val fp =
                                PackageFingerprint(
                                    versionCode = 1L,
                                    versionName = "1.0",
                                    lastUpdateTime = 100L,
                                    sourceDir = pkg.basePath,
                                    splitSourceDirs = pkg.splitPaths.toList(),
                                    environment = environmentKey,
                                    minSdk = 29,
                                    targetSdk = 36,
                                    flags = 0,
                                    nativeLibraryDir = null,
                                )
                            val fallback = InstalledModule(pkg.name, 1L, "1.0", pkg.name, false, null, lastUpdateTime = 100L)
                            InstalledPackageCandidate(pkg.name, fp, fallback, requireLabel = pkg.name in trackedPackages) {
                                resolvePackageRead(
                                    packageName = pkg.name,
                                    versionCode = 1L,
                                    versionName = "1.0",
                                    lastUpdateTime = 100L,
                                    minSdk = 29,
                                    targetSdk = 36,
                                    reflectedPrimaryCpuAbi = null,
                                    nativeLibraryDir = null,
                                    debuggable = false,
                                    hasExtras = true,
                                    hasLegacyMeta = false,
                                    hasLibXposedProvider = false,
                                    descriptionResult = Result.success(null),
                                    readArchiveMarker = {
                                        ModuleMarker.readArchiveMarker(pkg.basePath, pkg.splitPaths) {
                                            if (measuringLocaleRescan) {
                                                if (!pkg.isXposed) nonXposedLocaleZipOpens.incrementAndGet()
                                            } else {
                                                postFixZipOpens.incrementAndGet()
                                            }
                                        }
                                    },
                                    requireLabel = pkg.name in trackedPackages,
                                    loadLabel = {
                                        if (measuringLocaleRescan) {
                                            if (!pkg.isXposed) nonXposedLocaleLabelLoads.incrementAndGet()
                                        } else {
                                            postFixLabelLoads.incrementAndGet()
                                        }
                                        Result.success("Label:${pkg.name}:$environmentKey")
                                    },
                                )
                            }
                        }

                    override fun packageNamed(packageName: String): InstalledPackageCandidate? = null
                }

            val scanner = InstalledPackageScanner(source)
            val postFixStartNs = System.nanoTime()
            val scanned = scanner.scan()
            val postFixMs = (System.nanoTime() - postFixStartNs) / 1_000_000.0

            assertEquals(totalPackages, scanned.size)
            assertEquals(xposedCount, scanned.count { it.isXposedModule })
            assertEquals(totalPackages, baselineLabelLoads.get())
            assertEquals(xposedCount, postFixLabelLoads.get())
            assertEquals(1440, baselineZipOpens.get())
            assertEquals(totalPackages, postFixZipOpens.get())

            val labelReduction = 1.0 - (postFixLabelLoads.get().toDouble() / baselineLabelLoads.get())
            val zipReduction = 1.0 - (postFixZipOpens.get().toDouble() / baselineZipOpens.get())
            assertTrue("expected >=75% label load reduction, got $labelReduction", labelReduction >= 0.75)
            assertTrue("expected >=75% ZipFile open reduction, got $zipReduction", zipReduction >= 0.75)

            // Locale change rescan: zero label reloads and zero archive reads for unlinked non-Xposed packages.
            measuringLocaleRescan = true
            source.environmentKey = "36:zh-CN"
            val afterLocale = scanner.scan()
            assertEquals(0, nonXposedLocaleLabelLoads.get())
            assertEquals(0, nonXposedLocaleZipOpens.get())
            assertTrue(afterLocale.filter { it.isXposedModule }.all { it.label.endsWith(":36:zh-CN") })
            assertTrue(afterLocale.filterNot { it.isXposedModule }.all { it.label == it.packageName })
            println(
                "Benchmark(300 pkgs): labels ${baselineLabelLoads.get()}->${postFixLabelLoads.get()} " +
                    "(${"%.1f".format(labelReduction * 100)}%), " +
                    "zipOpens ${baselineZipOpens.get()}->${postFixZipOpens.get()} " +
                    "(${"%.1f".format(zipReduction * 100)}%), " +
                    "time ${"%.1f".format(baselineMs)}ms->${"%.1f".format(postFixMs)}ms",
            )
        }

    @Test
    fun `concurrent forced scans coalesce into one enumeration and one cache flush`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            val scanStarted = CountDownLatch(1)
            val releaseScan = CountDownLatch(1)
            source.onAllPackages = {
                scanStarted.countDown()
                assertTrue(releaseScan.await(5, TimeUnit.SECONDS))
            }

            val leading = async(Dispatchers.Default) { repository.getInstalledModules(force = true) }
            assertTrue(scanStarted.await(2, TimeUnit.SECONDS))
            val queued =
                List(3) {
                    async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        repository.getInstalledModules(force = true)
                    }
                }

            releaseScan.countDown()
            val results = (listOf(leading) + queued).awaitAll()
            repository.awaitPendingWrite()

            assertEquals(1, source.enumerations)
            assertEquals(1, repository.cacheWriteCount)
            val expected = results.first()
            assertEquals(listOf("direct", "renamed"), expected.map { it.packageName })
            results.forEach { assertSame(expected, it) }
        }

    @Test
    fun `sequential forced scans each trigger an independent enumeration`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)

            val first = repository.getInstalledModules(force = true)
            repository.awaitPendingWrite()
            val second = repository.getInstalledModules(force = true)
            repository.awaitPendingWrite()

            assertEquals(first, second)
            assertEquals(2, source.enumerations)
            assertEquals(2, repository.cacheWriteCount)
        }

    @Test
    fun `environment or tracked package changes invalidate coalesced scan reuse`() =
        runBlocking {
            val source = Source()
            var tracked = setOf("direct")
            val repository = repository(source, trackedPackages = { tracked })

            // Environment change while a forced scan is in flight forces queued caller to rescan.
            val envStarted = CountDownLatch(1)
            val releaseEnv = CountDownLatch(1)
            source.onAllPackages = {
                if (source.enumerations == 1) {
                    envStarted.countDown()
                    assertTrue(releaseEnv.await(5, TimeUnit.SECONDS))
                }
            }
            val firstEnv = async(Dispatchers.Default) { repository.getInstalledModules(force = true) }
            assertTrue(envStarted.await(2, TimeUnit.SECONDS))
            val secondEnv =
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    repository.getInstalledModules(force = true)
                }
            source.environmentKey = "36:zh-CN"
            releaseEnv.countDown()

            firstEnv.await()
            assertEquals("direct:36:zh-CN", secondEnv.await().first { it.packageName == "direct" }.label)
            assertEquals(2, source.enumerations)

            // Tracked packages change while a forced scan is in flight also prevents reuse.
            val trackedStarted = CountDownLatch(1)
            val releaseTracked = CountDownLatch(1)
            source.onAllPackages = {
                if (source.enumerations == 3) {
                    trackedStarted.countDown()
                    assertTrue(releaseTracked.await(5, TimeUnit.SECONDS))
                }
            }
            val firstTracked = async(Dispatchers.Default) { repository.getInstalledModules(force = true) }
            assertTrue(trackedStarted.await(2, TimeUnit.SECONDS))
            val secondTracked =
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    repository.getInstalledModules(force = true)
                }
            tracked = setOf("direct", "renamed")
            releaseTracked.countDown()

            firstTracked.await()
            secondTracked.await()
            assertEquals(4, source.enumerations)
        }

    @Test
    fun `concurrent single package mutation invalidates coalesced scan reuse`() =
        runBlocking {
            val source = Source()
            val repository = repository(source)
            repository.getInstalledModules(force = true)
            repository.awaitPendingWrite()

            val scanStarted = CountDownLatch(1)
            val releaseScan = CountDownLatch(1)
            source.onAllPackages = {
                if (source.enumerations == 2) {
                    scanStarted.countDown()
                    assertTrue(releaseScan.await(5, TimeUnit.SECONDS))
                }
            }

            val leading = async(Dispatchers.Default) { repository.getInstalledModules(force = true) }
            assertTrue(scanStarted.await(2, TimeUnit.SECONDS))
            val queued =
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    repository.getInstalledModules(force = true)
                }

            source.items.getValue("direct").fingerprint =
                source.items
                    .getValue("direct")
                    .fingerprint
                    .copy(versionCode = 99)
            assertEquals(99L, repository.getInstalledModule("direct")!!.versionCode)
            releaseScan.countDown()

            assertEquals(99L, leading.await().first { it.packageName == "direct" }.versionCode)
            assertEquals(99L, queued.await().first { it.packageName == "direct" }.versionCode)
            assertEquals(3, source.enumerations)
        }

    @Test
    fun `leading scan failure or cancellation lets queued forced callers take over and succeed`() =
        runBlocking {
            // Failure case: leading scan throws, queued caller scans and succeeds.
            val failingSource = Source()
            val failingRepo = repository(failingSource)
            val failStarted = CountDownLatch(1)
            val releaseFail = CountDownLatch(1)
            failingSource.onAllPackages = {
                if (failingSource.enumerations == 1) {
                    failStarted.countDown()
                    assertTrue(releaseFail.await(5, TimeUnit.SECONDS))
                    throw IOException("PackageManager binder failure")
                }
            }

            val failingLeading =
                async(Dispatchers.Default) {
                    runCatching { failingRepo.getInstalledModules(force = true) }
                }
            assertTrue(failStarted.await(2, TimeUnit.SECONDS))
            val failingWaiter =
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    failingRepo.getInstalledModules(force = true)
                }
            releaseFail.countDown()

            assertTrue(failingLeading.await().isFailure)
            assertEquals(listOf("direct", "renamed"), failingWaiter.await().map { it.packageName })
            assertEquals(2, failingSource.enumerations)

            // Cancellation case: leading scan is cancelled, queued caller scans and succeeds.
            val cancelSource = Source()
            val cancelRepo = repository(cancelSource)
            val cancelStarted = CountDownLatch(1)
            val releaseCancel = CountDownLatch(1)
            cancelSource.onAllPackages = {
                if (cancelSource.enumerations == 1) {
                    cancelStarted.countDown()
                    assertTrue(releaseCancel.await(5, TimeUnit.SECONDS))
                }
            }

            val cancelledLeading =
                async(Dispatchers.Default) {
                    cancelRepo.getInstalledModules(force = true)
                }
            assertTrue(cancelStarted.await(2, TimeUnit.SECONDS))
            val cancelWaiter =
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    cancelRepo.getInstalledModules(force = true)
                }
            cancelledLeading.cancel()
            releaseCancel.countDown()
            cancelledLeading.join()

            assertTrue(cancelledLeading.isCancelled)
            assertEquals(listOf("direct", "renamed"), cancelWaiter.await().map { it.packageName })
            assertEquals(2, cancelSource.enumerations)
        }
}
