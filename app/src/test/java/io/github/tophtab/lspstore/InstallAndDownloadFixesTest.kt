package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.ApkInstallDriver
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.install.contentRangeStart
import io.github.tophtab.lspstore.data.install.contentRangeTotal
import io.github.tophtab.lspstore.data.install.installWithSlot
import io.github.tophtab.lspstore.data.probe.ByteRangeSource
import io.github.tophtab.lspstore.data.probe.RangeProbe
import io.github.tophtab.lspstore.data.probe.ZipDirectory
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.ModuleInstallPreparer
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.usecase.UpdateChecker
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class InstallAndDownloadFixesTest {

    @Test
    fun downloadSlotsNeverLeakUnderConcurrentCancellation() = runBlocking {
        val slots = DownloadSlots { 2 }
        repeat(20) {
            val enteredCount = java.util.concurrent.atomic.AtomicInteger(0)
            val full = CompletableDeferred<Unit>()
            val jobs = List(8) {
                launch(Dispatchers.Default) {
                    slots.withSlot {
                        if (enteredCount.incrementAndGet() == 2) full.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
            withTimeout(2_000L) { full.await() }
            jobs.forEach { it.cancel() }
            jobs.joinAll()
        }

        // All slots must still be available after repeated concurrent cancellations.
        withTimeout(2_000L) {
            val enteredCount = java.util.concurrent.atomic.AtomicInteger(0)
            val bothEntered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val workers = List(2) {
                launch(Dispatchers.Default) {
                    slots.withSlot {
                        if (enteredCount.incrementAndGet() == 2) bothEntered.complete(Unit)
                        release.await()
                    }
                }
            }
            bothEntered.await()
            release.complete(Unit)
            workers.joinAll()
        }
    }

    @Test
    fun registryRestoreDoesNotResurrectTaskReleasedBeforeRestore() = runBlocking {
        val registry = InstallTaskRegistry(initiallyReady = false)
        val settled = PendingInstall(
            packageName = "com.example.settled",
            repoPackageName = "com.example.settled",
            taskId = "task-settled",
        )
        val stillPending = PendingInstall(
            packageName = "com.example.pending",
            repoPackageName = "com.example.pending",
            taskId = "task-pending",
        )

        // Simulates startup reconcile settling one pending install before restore() runs.
        registry.release("task-settled")
        registry.restore(listOf(settled, stillPending))

        assertFalse(registry.isRunning("com.example.settled"))
        assertTrue(registry.isRunning("com.example.pending"))
        assertEquals(InstallStage.PENDING_CONFIRMATION, registry.runs.value["com.example.pending"]?.stage)
        assertNotNull(registry.claim("com.example.settled"))
    }

    @Test
    fun batchInstallWorkerSurvivesUnexpectedInstallerException() = runBlocking {
        val assetA = ReleaseAsset("a.apk", "https://example.test/a.apk", null, 100L, 0, null)
        val assetB = ReleaseAsset("b.apk", "https://example.test/b.apk", null, 100L, 0, null)
        val infoA = updateInfo("com.example.a")
        val infoB = updateInfo("com.example.b")
        val fileA = File.createTempFile("mod-a-", ".apk").apply { deleteOnExit() }
        val fileB = File.createTempFile("mod-b-", ".apk").apply { deleteOnExit() }

        val preparer = object : ModuleInstallPreparer {
            override suspend fun prepare(
                info: UpdateInfo,
                includePreReleases: Boolean,
                state: ModuleVariantState,
                onAssetResolved: (ReleaseAsset) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): PreparedInstall {
                val (asset, file) = if (info.module.packageName == "com.example.a") assetA to fileA else assetB to fileB
                onAssetResolved(asset)
                return PreparedInstall.Ready(info, file, asset)
            }
        }
        val installed = CopyOnWriteArrayList<String>()
        val installer = object : ModuleInstaller {
            override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome {
                if (prepared.info.module.packageName == "com.example.a") {
                    throw IOException("DataStore read failed")
                }
                installed += prepared.info.module.packageName
                return InstallOutcome.Completed
            }
        }
        val phases = mutableMapOf<String, BatchInstallPhase>()
        val useCase = BatchInstallUseCase(
            prepareInstall = preparer,
            installPrepared = installer,
            abandonDownload = {},
            downloadSlots = DownloadSlots { 2 },
        )

        val result = useCase.run(
            targets = listOf(infoA, infoB),
            control = useCase.newControl(),
            includePreReleases = { false },
            variantStates = emptyMap(),
            isActive = { true },
            onItem = { pkg, transform ->
                phases[pkg] = transform(io.github.tophtab.lspstore.domain.usecase.BatchInstallState(phases[pkg] ?: BatchInstallPhase.QUEUED)).phase
            },
        )

        assertEquals(1, result.failures.size)
        assertEquals("com.example.a", result.failures.single().packageName)
        assertEquals(BatchInstallPhase.FAILED, phases["com.example.a"])
        assertEquals(BatchInstallPhase.COMPLETED, phases["com.example.b"])
        assertEquals(listOf("com.example.b"), installed)
    }

    @Test
    fun batchCancelAllAbandonsAlreadyQueuedDownloads() = runBlocking {
        val assetA = ReleaseAsset("a.apk", "https://example.test/a.apk", null, 100L, 0, null)
        val assetB = ReleaseAsset("b.apk", "https://example.test/b.apk", null, 100L, 0, null)
        val infoA = updateInfo("com.example.a")
        val infoB = updateInfo("com.example.b")
        val fileA = File.createTempFile("mod-a-", ".apk").apply { deleteOnExit() }
        val fileB = File.createTempFile("mod-b-", ".apk").apply { deleteOnExit() }
        val aInstalling = CompletableDeferred<Unit>()
        val bDownloaded = CompletableDeferred<Unit>()
        val abandoned = CopyOnWriteArrayList<String>()

        val preparer = object : ModuleInstallPreparer {
            override suspend fun prepare(
                info: UpdateInfo,
                includePreReleases: Boolean,
                state: ModuleVariantState,
                onAssetResolved: (ReleaseAsset) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): PreparedInstall {
                val (asset, file) = if (info.module.packageName == "com.example.a") assetA to fileA else assetB to fileB
                onAssetResolved(asset)
                if (info.module.packageName == "com.example.b") {
                    aInstalling.await()
                    bDownloaded.complete(Unit)
                }
                return PreparedInstall.Ready(info, file, asset)
            }
        }
        val installer = object : ModuleInstaller {
            override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome {
                if (prepared.info.module.packageName == "com.example.a") {
                    aInstalling.complete(Unit)
                    awaitCancellation()
                }
                return InstallOutcome.Completed
            }
        }
        val useCase = BatchInstallUseCase(
            prepareInstall = preparer,
            installPrepared = installer,
            abandonDownload = { abandoned += it.name },
            downloadSlots = DownloadSlots { 2 },
        )
        val control = useCase.newControl()
        val job = launch {
            useCase.run(
                targets = listOf(infoA, infoB),
                control = control,
                includePreReleases = { false },
                variantStates = emptyMap(),
                isActive = { true },
                onItem = { _, _ -> },
            )
        }
        bDownloaded.await()
        // Wait briefly so B's download coroutine detaches from control.jobs while B sits in installQueue.
        kotlinx.coroutines.delay(50L)
        control.cancelAll()
        job.cancelAndJoin()

        assertTrue("Queued APK b.apk should be abandoned on cancelAll", "b.apk" in abandoned)
    }

    @Test
    fun installWithSlotRunsFallbackCleanupBeforeWaitingForForeground() = runBlocking {
        val events = mutableListOf<String>()
        val serializer = SystemInstallSerializer()
        val driver = object : ApkInstallDriver {
            override suspend fun install(file: File, useRoot: Boolean, allowUi: Boolean): InstallOutcome {
                events += if (useRoot) "root" else "ui"
                return if (useRoot) InstallOutcome.Failure("su failed") else InstallOutcome.DelegatedToSystem
            }

            override suspend fun invalidateDownload(asset: ReleaseAsset) {}

            override suspend fun awaitForeground() {
                events += "awaitForeground"
            }
        }
        val file = File.createTempFile("slot-", ".apk").apply { deleteOnExit() }

        val outcome = installWithSlot(
            installer = driver,
            serializer = serializer,
            file = file,
            packageName = "com.example.mod",
            useRoot = true,
            allowUi = true,
            taskId = "task-1",
            beforeInstall = { events += "beforeInstall" },
            onRootFallback = { events += "onRootFallback" },
        )

        assertEquals(InstallOutcome.DelegatedToSystem, outcome)
        assertEquals(
            listOf("beforeInstall", "root", "onRootFallback", "awaitForeground", "beforeInstall", "ui"),
            events,
        )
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
        // Append a fake EOCD signature inside the comment and update real EOCD commentLength.
        val realEocdOffset = valid.size - 22 - "padding".length
        val fakeEocdBytes = byteArrayOf(0x50, 0x4b, 0x05, 0x06) + ByteArray(20)
        val mutated = valid + fakeEocdBytes
        val newCommentLength = "padding".length + fakeEocdBytes.size
        mutated[realEocdOffset + 20] = (newCommentLength and 0xFF).toByte()
        mutated[realEocdOffset + 21] = ((newCommentLength ushr 8) and 0xFF).toByte()

        val record = ZipDirectory.findEndRecord(mutated)
        assertNotNull(record)
        assertEquals(1, record!!.entryCount)
    }

    @Test
    fun rangeProbeFallsBackToFallbackUrlWhenPrimaryFails() = runBlocking {
        val apk = minimalApkBytes()
        val requestedUrls = mutableListOf<String>()
        val source = ByteRangeSource { url, start, end ->
            requestedUrls += url
            if (url.contains("primary")) null else apk.copyOfRange(start.toInt(), end.toInt() + 1)
        }
        val dir = Files.createTempDirectory("fallback-probe").toFile()
        try {
            val probe = RangeProbe(source, File(dir, "cache.json"), Json { ignoreUnknownKeys = true })
            val asset = ReleaseAsset(
                name = "app.apk",
                downloadUrl = "https://primary.invalid/app.apk",
                fallbackUrl = "https://fallback.invalid/app.apk",
                size = apk.size.toLong(),
                downloadCount = 0,
                contentType = null,
            )
            // Even without valid AXML in minimal zip, verify fallback URL was actually attempted.
            probe.fetch(asset)
            assertTrue(requestedUrls.any { it.contains("primary") })
            assertTrue(requestedUrls.any { it.contains("fallback") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun contentRangeParsesCaseInsensitiveBytesUnit() {
        assertEquals(100L, contentRangeStart("Bytes 100-199/200"))
        assertEquals(200L, contentRangeTotal("BYTES 100-199/200"))
    }

    @Test
    fun confirmedSameReleaseTagWithoutTimestampsDoesNotLoopUpdates() {
        val installed = InstalledModule(
            packageName = "com.example.mod",
            versionCode = 100L,
            versionName = "1.0",
            label = "Mod",
            isXposedModule = true,
            description = null,
            lastUpdateTime = 1_000L,
        )
        val latest = ModuleVersion(versionCode = 200L, versionName = "1.0", raw = "200-1.0")
        val asset = ReleaseAsset("mod.apk", "https://example.test/mod.apk", null, 100L, 0, null)
        val confirmed = ConfirmedInstallRecord(
            target = ResolvedInstallTarget(
                releaseTag = "200-1.0",
                releaseVersion = latest,
                publishedAt = null,
                asset = asset,
                signature = VariantSignature.ofAsset(asset.name),
                apkPackageName = installed.packageName,
                apkVersionCode = installed.versionCode,
                apkVersionName = installed.versionName,
            ),
            packageName = installed.packageName,
            versionCode = installed.versionCode,
            versionName = installed.versionName,
            lastUpdateTime = installed.lastUpdateTime,
        )

        assertFalse(UpdateChecker.isUpdateAvailable(latest, installed, publishedRaw = null, confirmed = confirmed))
    }

    private fun minimalApkBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(byteArrayOf(0, 1, 2, 3))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun updateInfo(packageName: String): UpdateInfo {
        val version = ModuleVersion.parse("10-1.1")!!
        return UpdateInfo(
            module = Module(
                packageName = packageName,
                title = packageName.substringAfterLast('.'),
                summary = null,
                url = null,
                homepageUrl = null,
                sourceUrl = null,
                updatedAt = null,
                stars = 0,
                contributor = null,
                contributorAvatarUrl = null,
                latestRelease = version,
                latestBetaRelease = null,
                latestSnapshotRelease = null,
                latestReleaseTime = null,
            ),
            installed = InstalledModule(
                packageName = packageName,
                versionCode = 9L,
                versionName = "1.0",
                label = packageName,
                isXposedModule = true,
                description = null,
            ),
            latest = version,
        )
    }
}
