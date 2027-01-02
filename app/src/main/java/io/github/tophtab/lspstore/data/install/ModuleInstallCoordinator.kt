package io.github.tophtab.lspstore.data.install

import android.content.Context
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Which part of a module install is currently running. */
enum class InstallStage { QUEUED, PREPARING, DOWNLOADING, WAITING_TO_INSTALL, INSTALLING, PENDING_CONFIRMATION }

/**
 * One in-flight install started from a module page. Progress is published so the
 * install button can fill up instead of a separate progress bar being shown.
 */
data class ModuleInstallRun(
    val asset: ReleaseAsset?,
    val taskId: String = "",
    val stage: InstallStage = InstallStage.QUEUED,
    val downloaded: Long = 0L,
    val total: Long = 0L,
    /** Same mono log the module page shows under "Logs". */
    val logs: List<String> = emptyList(),
) {
    val progress: Float
        get() = if (total > 0L) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/** Everything the coordinator needs to install one already-chosen asset. */
data class ModuleInstallRequest(
    val repoPackageName: String,
    val title: String,
    val asset: ReleaseAsset,
    /** Installed package the APK replaces; the repository package name by default. */
    val installedPackage: String? = null,
    val versionCode: Long = 0L,
    val versionName: String = "",
    /** The user just picked this variant, so remembering it is news worth a toast. */
    val announceRemembered: Boolean = false,
    val target: ResolvedInstallTarget? = null,
    val taskId: String? = null,
    val source: InstallSource = InstallSource.MANUAL,
)

/**
 * Download → installer for one module page, run on an application scope.
 *
 * komi keeps an install alive when its page is swiped away, and this app should
 * too: the old flow lived in the detail ViewModel, so pressing back mid-download
 * cancelled the install even though the transfer itself kept running. The chain
 * therefore outlives the screen and only publishes [runs] (live progress) and
 * [messages] (outcome text, best effort) for whatever instance of the page is
 * composed. All bookkeeping (variant memory, pending install, install result) is
 * written here, so it happens even when no screen is listening.
 */
class ModuleInstallCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val downloadManager: DownloadManager,
    private val downloadSlots: DownloadSlots,
    private val libraryRepository: LibraryRepository,
    private val registry: InstallTaskRegistry,
    private val execution: InstallExecution,
    private val history: InstallHistoryRepository? = null,
    private val readInstalled: suspend (String) -> InstalledModule? = { null },
    private val onDownloadReleased: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val runs = registry.runs

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Outcome text of a finished run. Dropped when no page is open to show it. */
    val messages = _messages.asSharedFlow()

    /** Packages currently owned by a chain, for "update all" selection. */
    fun runningPackages(): Set<String> = registry.runningPackages()

    /** Starts the chain; a second start for the same module is ignored. */
    fun start(request: ModuleInstallRequest) {
        scope.launch {
            val id = request.taskId ?: registry.claim(request.repoPackageName, request.installedPackage) ?: return@launch
            if (!registry.owns(id)) return@launch
            val fixed = request.copy(taskId = id)
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        if (fixed.target?.explicitSelection == true) {
                            libraryRepository.setExplicitPreference(fixed.repoPackageName, fixed.target.signature)
                        }
                        execute(fixed)
                    } catch (cancellation: CancellationException) {
                        finish(id, context.getString(R.string.download_cancelled))
                        throw cancellation
                    } catch (error: Throwable) {
                        val message = error.toUserMessage(context, R.string.error_install_failed)
                        recordFailure(fixed, message)
                        finish(id, message)
                    }
                }
            registry.asset(id, fixed.asset)
            registry.onCancel(id) {
                downloadManager.cancel(downloadManager.keyOf(fixed.asset))
                job.cancel()
            }
            job.invokeOnCompletion {
                val current = registry.runs.value[fixed.repoPackageName]
                val awaitingConfirmation =
                    current?.taskId == id && current.stage == InstallStage.PENDING_CONFIRMATION
                if (!awaitingConfirmation) {
                    registry.release(id)
                    onDownloadReleased(downloadManager.keyOf(fixed.asset))
                }
            }
            job.start()
        }
    }

    fun cancel(repoPackageName: String) = registry.cancel(repoPackageName)

    private suspend fun execute(request: ModuleInstallRequest) {
        val repo = requireNotNull(request.taskId)
        log(repo, context.getString(R.string.detail_log_waiting_slot))
        val task =
            downloadSlots.withSlot {
                log(repo, context.getString(R.string.detail_log_downloading, request.asset.name))
                update(repo) { it.copy(stage = InstallStage.DOWNLOADING) }
                downloadManager.download(request.asset) { downloaded, total ->
                    update(repo) { run ->
                        if (run.stage == InstallStage.INSTALLING) {
                            run
                        } else {
                            run.copy(
                                stage = InstallStage.DOWNLOADING,
                                downloaded = downloaded,
                                total = if (total > 0L) total else run.total,
                            )
                        }
                    }
                }
            }

        if (task == null || task.status == DownloadStatus.CANCELLED) {
            finish(repo, context.getString(R.string.download_cancelled))
            return
        }

        if (task.status == DownloadStatus.COMPLETED) {
            val file = task.file ?: return finish(repo, null)
            log(repo, context.getString(R.string.detail_log_download_complete))
            update(repo) { it.copy(stage = InstallStage.INSTALLING) }
            install(request, file)
        } else {
            val message =
                task.error?.takeIf { it.isNotBlank() }
                    ?: task.errorCause?.toUserMessage(context, R.string.detail_download_failed)
                    ?: context.getString(R.string.detail_download_failed)
            recordFailure(request, message)
            finish(repo, message)
        }
    }

    private suspend fun install(
        request: ModuleInstallRequest,
        file: File,
    ) {
        val id = requireNotNull(request.taskId)
        val outcome =
            execution.install(
                request.repoPackageName,
                request.title,
                request.asset,
                file,
                request.installedPackage,
                request.target,
                id,
                request.versionCode,
                request.versionName,
                source = request.source,
            )
        when (outcome) {
            InstallOutcome.Completed -> {
                finish(
                    id,
                    if (request.announceRemembered) {
                        context.getString(
                            R.string.variant_remembered,
                        )
                    } else {
                        context.getString(R.string.detail_installed_apk, request.asset.name)
                    },
                )
            }

            InstallOutcome.DelegatedToSystem -> {
                log(id, context.getString(R.string.detail_log_waiting_confirmation))
            }

            is InstallOutcome.Failure -> {
                finish(id, outcome.message.ifBlank { context.getString(R.string.error_install_failed) })
            }
        }
    }

    private suspend fun recordFailure(
        request: ModuleInstallRequest,
        errorMessage: String?,
    ) {
        val sink = history ?: return
        val actual = request.installedPackage ?: request.repoPackageName
        val previous = runCatchingCancellable { readInstalled(actual) }.getOrNull()
        val targetCode =
            request.target?.apkVersionCode
                ?: request.target?.releaseVersion?.versionCode
                ?: request.versionCode
        val targetName =
            request.target?.apkVersionName?.takeIf { it.isNotBlank() }
                ?: request.versionName.ifBlank {
                    request.target
                        ?.releaseVersion
                        ?.versionName
                        .orEmpty()
                }
        sink.record(
            InstallHistoryEntry.create(
                repoPackageName = request.repoPackageName,
                packageName = actual,
                title = request.title.ifBlank { request.repoPackageName },
                source = request.source,
                succeeded = false,
                previousVersionCode = previous?.versionCode,
                previousVersionName = previous?.versionName,
                versionCode = targetCode,
                versionName = targetName,
                releaseTag = request.target?.releaseTag,
                assetName = request.asset.name,
                timestamp = clock(),
                errorMessage = errorMessage,
            ),
        )
    }

    private fun log(
        repoPackageName: String,
        line: String,
    ) {
        update(repoPackageName) { it.copy(logs = it.logs + line) }
    }

    private fun update(
        id: String,
        transform: (ModuleInstallRun) -> ModuleInstallRun,
    ) = registry.update(id, transform)

    private fun finish(
        id: String,
        message: String?,
    ) {
        registry.release(id)
        if (message != null) _messages.tryEmit(message)
    }
}
