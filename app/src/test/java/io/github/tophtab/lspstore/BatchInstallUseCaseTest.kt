package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.BatchCompletion
import io.github.tophtab.lspstore.domain.usecase.BatchFailureKind
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.usecase.batchCompletion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class BatchInstallUseCaseTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val asset = uiAsset("module-1.1.apk", size = 1_000L, contentType = "application/vnd.android.package-archive")

    private fun updateInfo(
        packageName: String,
        installedPackage: String = packageName,
    ): UpdateInfo = uiUpdate(packageName, installedPackage, latest = "10-1.1", installedCode = 10L, installedName = "1.0")

    private fun ready(info: UpdateInfo) = PreparedInstall.Ready(info, File(tempFolder.root, "${info.module.packageName}.apk"), asset)

    private class Recorder {
        val phases = mutableMapOf<String, BatchInstallPhase>()
        var installs = 0
    }

    private fun runBatch(
        targets: List<UpdateInfo>,
        prepared: (UpdateInfo) -> PreparedInstall = { ready(it) },
        installer: (PreparedInstall.Ready) -> InstallOutcome = { InstallOutcome.Completed },
        isActive: () -> Boolean = { true },
        onInstalled: (String) -> Unit = {},
        downloadLimit: Int = 3,
        downloadDelay: (UpdateInfo) -> Long = { 0L },
        installLast: (UpdateInfo) -> Boolean = { false },
        onPrepareFailure: (suspend (UpdateInfo, String?) -> Unit)? = null,
    ): Pair<BatchInstallUseCase.Result, Recorder> {
        val recorder = Recorder()
        val useCase =
            BatchInstallUseCase(
                prepareInstall =
                    preparerOf { info, onAsset, onProgress ->
                        delay(downloadDelay(info))
                        onAsset(asset)
                        onProgress(500L, 1_000L)
                        prepared(info)
                    },
                installPrepared =
                    installerOf {
                        recorder.installs++
                        onInstalled(it.info.module.packageName)
                        delay(5)
                        installer(it)
                    },
                abandonDownload = {},
                downloadSlots = DownloadSlots { downloadLimit },
                onPrepareFailure = onPrepareFailure,
            )
        val result =
            runBlocking {
                useCase.run(
                    targets = targets,
                    control = useCase.newControl(),
                    includePreReleases = { false },
                    variantStates = emptyMap(),
                    isActive = isActive,
                    installLast = installLast,
                    onItem = { pkg, transform ->
                        val current = BatchInstallState(phase = recorder.phases[pkg] ?: BatchInstallPhase.QUEUED)
                        recorder.phases[pkg] = transform(current).phase
                    },
                )
            }
        return result to recorder
    }

    @Test
    fun allModulesCompleteAndInstallLastRunsAfterRegularTargets() {
        val self = "io.github.tophtab.lspstore"
        val installed = mutableListOf<String>()
        val (result, recorder) =
            runBatch(
                targets = listOf(updateInfo(self), updateInfo("com.example.a"), updateInfo("com.example.b")),
                downloadDelay = { if (it.module.packageName == self) 0L else 20L },
                installLast = { it.module.packageName == self || it.installed.packageName == self },
                onInstalled = { installed += it },
            )
        assertEquals(3, recorder.installs)
        assertEquals(self, installed.last())
        assertTrue(result.failures.isEmpty())
        assertTrue(recorder.phases.values.all { it == BatchInstallPhase.COMPLETED })
    }

    @Test
    fun failuresAndExceptionsDoNotStopBatchAndReportDetails() {
        val (res1, rec1) =
            runBatch(
                targets = listOf(updateInfo("com.example.a"), updateInfo("com.example.b")),
                installer = { if (it.info.module.packageName == "com.example.a") InstallOutcome.Failure("boom") else InstallOutcome.Completed },
            )
        assertEquals(2, rec1.installs)
        assertEquals(BatchInstallPhase.FAILED, rec1.phases["com.example.a"])
        assertEquals(BatchInstallPhase.COMPLETED, rec1.phases["com.example.b"])
        assertEquals("com.example.a", res1.failures.single().packageName)
        assertEquals(BatchFailureKind.INSTALL, res1.failures.single().kind)
        assertEquals("boom", res1.failures.single().detail)

        val installed = CopyOnWriteArrayList<String>()
        val (res2, rec2) =
            runBatch(
                targets = listOf(updateInfo("com.example.a"), updateInfo("com.example.b")),
                installer = {
                    if (it.info.module.packageName == "com.example.a") throw IOException("store boom")
                    installed += it.info.module.packageName
                    InstallOutcome.Completed
                },
            )
        assertEquals(listOf("com.example.a"), res2.failures.map { it.packageName })
        assertEquals(BatchInstallPhase.FAILED, rec2.phases["com.example.a"])
        assertEquals(BatchInstallPhase.COMPLETED, rec2.phases["com.example.b"])
        assertEquals(listOf("com.example.b"), installed)
    }

    @Test
    fun prepareFailureInvokesCallbackOnceWhileInstallFailureDoesNot() {
        val prepareFailures = mutableListOf<Pair<String, String?>>()
        val (result, recorder) =
            runBatch(
                targets = listOf(updateInfo("io.a"), updateInfo("io.b")),
                prepared = { if (it.module.packageName == "io.a") PreparedInstall.Failed(it, "Network timeout") else ready(it) },
                installer = { InstallOutcome.Failure("Signature mismatch") },
                onPrepareFailure = { info, detail -> prepareFailures += info.module.packageName to detail },
            )
        assertEquals(1, recorder.installs)
        assertEquals(BatchInstallPhase.FAILED, recorder.phases["io.a"])
        assertEquals(BatchFailureKind.DOWNLOAD, result.failures.first { it.packageName == "io.a" }.kind)
        assertEquals(listOf("io.a" to "Network timeout"), prepareFailures)
    }

    @Test
    fun delegatedHandOffDoesNotBlockNextTargetAndPreservesPendingTask() =
        runBlocking {
            val installed = mutableListOf<String>()
            val (result, recorder) =
                runBatch(
                    targets = listOf(updateInfo("com.example.a"), updateInfo("com.example.b")),
                    installer = { InstallOutcome.DelegatedToSystem },
                    onInstalled = { installed += it },
                )
            assertEquals(2, result.delegated)
            assertEquals(listOf("com.example.a", "com.example.b"), installed)
            assertEquals(BatchInstallPhase.PENDING_CONFIRMATION, recorder.phases["com.example.a"])

            val registry = InstallTaskRegistry()
            val useCase =
                BatchInstallUseCase(
                    prepareInstall = preparerOf { info, _, _ -> ready(info) },
                    installPrepared =
                        installerOf {
                            registry.stage(requireNotNull(it.taskId), InstallStage.PENDING_CONFIRMATION)
                            InstallOutcome.DelegatedToSystem
                        },
                    abandonDownload = {},
                    downloadSlots = DownloadSlots { 1 },
                    registry = registry,
                )
            useCase.run(listOf(updateInfo("com.example.delegated")), useCase.newControl(), { false }, emptyMap(), { true }, onItem = { _, _ -> })
            assertTrue(registry.isRunning("com.example.delegated"))
            assertEquals(1, registry.pendingIds().size)
        }

    @Test
    fun installsSerializeWhileDownloadsCapAtConfiguredLimit() =
        runBlocking {
            val targets = (1..6).map { updateInfo("com.example.$it") }
            val activeInstalls = AtomicInteger()
            val maxInstalls = AtomicInteger()
            for (limit in 1..3) {
                val activeDownloads = AtomicInteger()
                val maxDownloads = AtomicInteger()
                val useCase =
                    BatchInstallUseCase(
                        prepareInstall =
                            preparerOf { info, onAsset, _ ->
                                onAsset(asset)
                                val now = activeDownloads.incrementAndGet()
                                maxDownloads.updateAndGet { maxOf(it, now) }
                                delay(20)
                                activeDownloads.decrementAndGet()
                                ready(info)
                            },
                        installPrepared =
                            installerOf {
                                val now = activeInstalls.incrementAndGet()
                                maxInstalls.updateAndGet { maxOf(it, now) }
                                delay(5)
                                activeInstalls.decrementAndGet()
                                InstallOutcome.Completed
                            },
                        abandonDownload = {},
                        downloadSlots = DownloadSlots { limit },
                    )
                useCase.run(targets, useCase.newControl(), { false }, emptyMap(), { true }, onItem = { _, _ -> })
                assertEquals("limit $limit", limit, maxDownloads.get())
            }
            assertEquals(1, maxInstalls.get())
        }

    @Test
    fun linkedModuleReportsCompletedAndFailedPhasesUnderRepositoryKey() {
        val target = listOf(updateInfo("dev.example.repo", installedPackage = "dev.example.renamed"))
        val (ok, okRec) = runBatch(target)
        assertEquals(BatchInstallPhase.COMPLETED, okRec.phases["dev.example.repo"])
        assertFalse(okRec.phases.containsKey("dev.example.renamed"))
        assertTrue(ok.failures.isEmpty())

        val (fail, failRec) = runBatch(target, installer = { InstallOutcome.Failure("boom") })
        assertEquals(BatchInstallPhase.FAILED, failRec.phases["dev.example.repo"])
        assertEquals("dev.example.repo", fail.failures.single().packageName)
    }

    @Test
    fun concurrentBatchesDoNotDuplicateAndRowCancelIsolatesTarget() =
        runTest {
            val registry = InstallTaskRegistry()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var prepares = 0
            var installs = 0
            val batch =
                BatchInstallUseCase(
                    prepareInstall =
                        preparerOf { info, _, _ ->
                            prepares++
                            entered.complete(Unit)
                            resume.await()
                            ready(info)
                        },
                    installPrepared =
                        installerOf {
                            installs++
                            InstallOutcome.Completed
                        },
                    abandonDownload = {},
                    downloadSlots = DownloadSlots { 3 },
                    registry = registry,
                )
            val first = async { batch.run(listOf(updateInfo("repo")), batch.newControl(), { false }, emptyMap(), { true }, onItem = { _, _ -> }) }
            entered.await()
            val phases = mutableListOf<BatchInstallPhase>()
            val dup = batch.run(listOf(updateInfo("repo")), batch.newControl(), { false }, emptyMap(), { true }, onItem = { _, t -> phases += t(BatchInstallState(BatchInstallPhase.QUEUED)).phase })
            assertEquals(listOf(BatchInstallPhase.ALREADY_RUNNING), phases)
            assertEquals(0, dup.delegated)
            assertTrue(dup.failures.isEmpty())
            assertEquals(1, prepares)
            resume.complete(Unit)
            first.await()
            assertEquals(1, installs)
            assertFalse(registry.isRunning("repo"))

            // Cancelling a module waiting to install leaves other modules running.
            val waitEntered = CompletableDeferred<Unit>()
            val waitRelease = CompletableDeferred<Unit>()
            val rowPhases = mutableMapOf<String, BatchInstallPhase>()
            val batch2 =
                BatchInstallUseCase(
                    prepareInstall = preparerOf { info, _, _ -> ready(info) },
                    installPrepared =
                        installerOf {
                            if (it.info.module.packageName == "first") {
                                registry.stage(requireNotNull(it.taskId), InstallStage.WAITING_TO_INSTALL)
                                waitEntered.complete(Unit)
                                waitRelease.await()
                            }
                            InstallOutcome.Completed
                        },
                    abandonDownload = {},
                    downloadSlots = DownloadSlots { 3 },
                    registry = registry,
                )
            val run2 =
                async {
                    batch2.run(listOf(updateInfo("first"), updateInfo("second")), batch2.newControl(), { false }, emptyMap(), { true }, onItem = { repo, t ->
                        rowPhases[repo] = t(BatchInstallState(rowPhases[repo] ?: BatchInstallPhase.QUEUED)).phase
                    })
                }
            waitEntered.await()
            registry.cancel("first")
            assertTrue(run2.await().failures.isEmpty())
            assertEquals(BatchInstallPhase.CANCELLED, rowPhases["first"])
            assertEquals(BatchInstallPhase.COMPLETED, rowPhases["second"])
            assertTrue(registry.runs.value.isEmpty())
        }

    @Test
    fun cancelAllEarlyStopAndRenamedCancelReleaseQueuedDownloads() =
        runBlocking {
            val aInstalling = CompletableDeferred<Unit>()
            val bQueued = CompletableDeferred<Unit>()
            val abandoned = CopyOnWriteArrayList<String>()
            val useCase1 =
                BatchInstallUseCase(
                    prepareInstall =
                        preparerOf { info, onAsset, _ ->
                            val a = uiAsset("${info.module.packageName}.apk")
                            onAsset(a)
                            if (info.module.packageName == "com.example.b") {
                                aInstalling.await()
                                bQueued.complete(Unit)
                            }
                            PreparedInstall.Ready(info, File(a.name), a)
                        },
                    installPrepared =
                        installerOf {
                            if (it.info.module.packageName == "com.example.a") {
                                aInstalling.complete(Unit)
                                awaitCancellation()
                            }
                            InstallOutcome.Completed
                        },
                    abandonDownload = { abandoned += it.name },
                    downloadSlots = DownloadSlots { 2 },
                )
            val control = useCase1.newControl()
            val job1 =
                launch {
                    useCase1.run(listOf(updateInfo("com.example.a"), updateInfo("com.example.b")), control, { false }, emptyMap(), { true }, onItem = { _, _ -> })
                }
            bQueued.await()
            delay(50)
            control.cancelAll()
            job1.cancelAndJoin()
            assertTrue("com.example.b.apk" in abandoned)

            // isActive flipping false releases queued items and all registry claims.
            val registry = InstallTaskRegistry()
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            var active = true
            abandoned.clear()
            val useCase2 =
                BatchInstallUseCase(
                    prepareInstall =
                        preparerOf { info, _, _ ->
                            val a = uiAsset("${info.module.packageName}.apk")
                            PreparedInstall.Ready(info, File(a.name), a)
                        },
                    installPrepared =
                        installerOf {
                            if (it.info.module.packageName == "com.example.one") {
                                firstStarted.complete(Unit)
                                releaseFirst.await()
                                active = false
                            }
                            InstallOutcome.Completed
                        },
                    abandonDownload = { abandoned += it.name },
                    downloadSlots = DownloadSlots { 2 },
                    registry = registry,
                )
            val job2 =
                launch {
                    useCase2.run(listOf(updateInfo("com.example.one"), updateInfo("com.example.two")), useCase2.newControl(), { false }, emptyMap(), { active }, onItem = { _, _ -> })
                }
            firstStarted.await()
            delay(50)
            releaseFirst.complete(Unit)
            job2.join()
            assertTrue("com.example.two.apk" in abandoned)
            assertTrue(registry.runningPackages().isEmpty())

            // Cancelling a renamed module during install reports CANCELLED on repo key.
            val started = CompletableDeferred<Unit>()
            var phase = BatchInstallPhase.QUEUED
            val cancelUseCase =
                BatchInstallUseCase(
                    prepareInstall = preparerOf { info, _, _ -> ready(info) },
                    installPrepared =
                        installerOf {
                            started.complete(Unit)
                            delay(5_000)
                            InstallOutcome.Completed
                        },
                    abandonDownload = {},
                    downloadSlots = DownloadSlots { 1 },
                )
            val c3 = cancelUseCase.newControl()
            val job3 =
                launch {
                    cancelUseCase.run(listOf(updateInfo("com.repo.pkg", "com.installed.variant")), c3, { false }, emptyMap(), { true }, onItem = { pkg, t ->
                        if (pkg == "com.repo.pkg") phase = t(BatchInstallState(phase)).phase
                    })
                }
            started.await()
            c3.cancel("com.installed.variant")
            c3.cancel("com.repo.pkg")
            job3.join()
            assertEquals(BatchInstallPhase.CANCELLED, phase)
        }

    @Test
    fun batchCompletionPriority() {
        fun states(vararg phases: BatchInstallPhase) = phases.map { BatchInstallState(it) }
        val root = BatchInstallUseCase.Result()
        val delegated = BatchInstallUseCase.Result(delegated = 1)
        assertEquals(BatchCompletion.COMPLETED, batchCompletion(root, states(BatchInstallPhase.COMPLETED)))
        assertEquals(BatchCompletion.PROCESSED, batchCompletion(delegated, states(BatchInstallPhase.PENDING_CONFIRMATION)))
        assertEquals(BatchCompletion.PROCESSED, batchCompletion(root, states(BatchInstallPhase.ALREADY_RUNNING)))
        assertEquals(BatchCompletion.CANCELLED, batchCompletion(delegated, states(BatchInstallPhase.CANCELLED)))
        assertEquals(BatchCompletion.FAILURES, batchCompletion(delegated, states(BatchInstallPhase.FAILED, BatchInstallPhase.CANCELLED)))
    }

    @Test
    fun thrownPrepareAndInstallExceptionsUseLocalizedFormatterWithoutLeakingRawMessage() =
        runBlocking {
            val prepareFailures = mutableListOf<Pair<String, String?>>()
            val useCase =
                BatchInstallUseCase(
                    prepareInstall =
                        preparerOf { info, _, _ ->
                            if (info.module.packageName == "io.prepare") {
                                throw IOException("raw English download error")
                            }
                            ready(info)
                        },
                    installPrepared =
                        installerOf {
                            throw IllegalStateException("raw English install crash")
                        },
                    abandonDownload = {},
                    downloadSlots = DownloadSlots { 2 },
                    onPrepareFailure = { info, detail -> prepareFailures += info.module.packageName to detail },
                    formatError = { _, kind ->
                        if (kind == BatchFailureKind.DOWNLOAD) "localized-download-error" else "localized-install-error"
                    },
                )
            val result =
                useCase.run(
                    targets = listOf(updateInfo("io.prepare"), updateInfo("io.install")),
                    control = useCase.newControl(),
                    includePreReleases = { false },
                    variantStates = emptyMap(),
                    isActive = { true },
                    onItem = { _, _ -> },
                )

            val byPkg = result.failures.associateBy { it.packageName }
            assertEquals("localized-download-error", byPkg["io.prepare"]?.detail)
            assertEquals("localized-install-error", byPkg["io.install"]?.detail)
            assertEquals(listOf("io.prepare" to "localized-download-error"), prepareFailures)
        }
}
