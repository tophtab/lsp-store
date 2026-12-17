package io.github.tophtab.lspstore.data.install

import io.github.tophtab.lspstore.data.repository.InstallHistoryRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.resolveInstallHistoryAction
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** Shared execution and bookkeeping for detail, single, batch and silent updates. */
class InstallExecution(
    private val installer: ApkInstallDriver,
    private val settings: SettingsRepository,
    private val library: LibraryRepository,
    private val pendingRepository: PendingInstallRepository,
    private val serializer: SystemInstallSerializer,
    private val registry: InstallTaskRegistry,
    private val confirmation: InstallConfirmation,
    private val history: InstallHistoryRepository? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun install(
        repo: String, title: String, asset: ReleaseAsset, file: File,
        installedPackage: String?, target: ResolvedInstallTarget?, taskId: String,
        versionCode: Long = 0L, versionName: String = "", allowUi: Boolean = true,
        source: InstallSource = InstallSource.MANUAL,
    ): InstallOutcome {
        val identity = readInstallIdentity(file)
        val actual = identity?.packageName ?: installedPackage ?: repo
        if (!registry.associate(taskId, actual)) {
            registry.release(taskId)
            return InstallOutcome.Failure("An installation for $actual is already in progress")
        }
        val resolved = target?.copy(
            apkPackageName = identity?.packageName,
            apkVersionCode = identity?.versionCode,
            apkVersionName = identity?.versionName,
            signature = target.signature.copy(packageName = identity?.packageName),
        )
        registry.stage(taskId, InstallStage.WAITING_TO_INSTALL)
        var pending: PendingInstall? = null
        var previousInstalled: InstalledModule? = null
        var previousReleaseTag: String? = null
        var delegated = false
        try {
            val outcome = installWithSlot(
                installer, serializer, file, actual, settings.rootInstall.first(), allowUi,
                taskId = taskId,
                beforeInstall = {
                    if (!registry.owns(taskId)) throw kotlinx.coroutines.CancellationException("Installation task was released")
                    // Persist before invoking the installer: package broadcasts and process
                    // death can occur before its call returns.
                    registry.stage(taskId, InstallStage.INSTALLING)
                    val previous = confirmation.installed(actual)
                    previousInstalled = previous
                    val prevTag = if (history != null && previous != null) {
                        runCatching {
                            library.variantStates.first()[repo]
                                ?.confirmedInstall
                                ?.takeIf { it.matches(previous) }
                                ?.target
                                ?.releaseTag
                        }.getOrNull()
                    } else {
                        null
                    }
                    previousReleaseTag = prevTag
                    val entry = PendingInstall(
                        packageName = actual, repoPackageName = repo, title = title,
                        versionCode = identity?.versionCode ?: versionCode,
                        versionName = identity?.versionName ?: versionName,
                        assetName = asset.name, createdAt = clock(),
                        downloadKey = assetCacheKey(asset), taskId = taskId, target = resolved,
                        previousLastUpdateTime = previous?.lastUpdateTime ?: 0L,
                        previousVersionCode = previous?.versionCode,
                        previousVersionName = previous?.versionName,
                        previousReleaseTag = prevTag,
                        source = source,
                    )
                    pending = entry
                    pendingRepository.markPending(entry)
                },
                onRootFallback = {
                    val stale = pending
                    pending = null
                    if (stale != null) {
                        pendingRepository.clearIfCurrent(stale)
                    }
                    registry.stage(taskId, InstallStage.WAITING_TO_INSTALL)
                },
            )
            when (outcome) {
                InstallOutcome.Completed -> {
                    val entry = pending
                    var confirmed = entry != null && confirmation.confirm(entry)
                    repeat(3) {
                        if (!confirmed && entry != null) {
                            kotlinx.coroutines.delay(250L)
                            confirmed = confirmation.confirm(entry)
                        }
                    }
                    if (!confirmed && registry.owns(taskId)) {
                        delegated = true
                        registry.stage(taskId, InstallStage.PENDING_CONFIRMATION)
                        return InstallOutcome.DelegatedToSystem
                    }
                }
                InstallOutcome.DelegatedToSystem -> {
                    delegated = true
                    registry.stage(taskId, InstallStage.PENDING_CONFIRMATION)
                }
                is InstallOutcome.Failure -> {
                    installer.invalidateDownload(asset)
                    library.recordInstallResult(repo, false)
                    if (history != null) {
                        val targetCode = identity?.versionCode ?: versionCode
                        val targetName = identity?.versionName?.takeIf { it.isNotBlank() } ?: versionName
                        history.record(
                            InstallHistoryEntry(
                                repoPackageName = repo,
                                packageName = actual,
                                title = title.ifBlank { repo },
                                action = resolveInstallHistoryAction(
                                    previousVersionCode = previousInstalled?.versionCode,
                                    previousVersionName = previousInstalled?.versionName,
                                    previousReleaseTag = previousReleaseTag,
                                    targetVersionCode = targetCode,
                                    targetVersionName = targetName,
                                    targetReleaseTag = resolved?.releaseTag,
                                ),
                                source = source,
                                succeeded = false,
                                previousVersionCode = previousInstalled?.versionCode,
                                previousVersionName = previousInstalled?.versionName,
                                previousReleaseTag = previousReleaseTag,
                                versionCode = targetCode,
                                versionName = targetName,
                                releaseTag = resolved?.releaseTag,
                                assetName = asset.name,
                                timestamp = clock(),
                                errorMessage = outcome.message.takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            }
            return outcome
        } finally {
            if (!delegated) withContext(NonCancellable) {
                pending?.let { confirmation.cancel(it) }
                registry.release(taskId)
                serializer.markCompleted(actual, taskId)
            }
        }
    }
}
