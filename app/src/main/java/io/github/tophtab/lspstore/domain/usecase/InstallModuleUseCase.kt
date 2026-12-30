package io.github.tophtab.lspstore.domain.usecase

import android.content.Context
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.DownloadManager
import io.github.tophtab.lspstore.data.install.InstallExecution
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.ui.toUserMessage
import io.github.tophtab.lspstore.ui.variant.variantReasonText
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Result of resolving a release asset and downloading it. */
sealed interface PreparedInstall {
    val info: UpdateInfo

    data class Ready(
        override val info: UpdateInfo,
        val file: File,
        val asset: ReleaseAsset,
        val target: ResolvedInstallTarget? = null,
        val taskId: String? = null,
    ) : PreparedInstall

    data class Failed(
        override val info: UpdateInfo,
        val message: String,
    ) : PreparedInstall
}

/**
 * Resolves which APK of the latest release fits this device and downloads it,
 * without touching the global install slot. Shared by the single-module update
 * button, the batch queue and (through it) the detail screen.
 */
class PrepareModuleInstallUseCase(
    private val moduleRepository: ModuleRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadManager: DownloadManager,
    private val resolveVariant: ResolveVariantUseCase,
    private val deviceProfile: () -> DeviceProfile,
    private val context: Context,
    private val useForegroundService: Boolean = true,
) : ModuleInstallPreparer {
    override suspend fun prepare(
        info: UpdateInfo,
        includePreReleases: Boolean,
        state: ModuleVariantState,
        onAssetResolved: (ReleaseAsset) -> Unit,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): PreparedInstall =
        try {
            val detail = moduleRepository.getDetail(info.module.packageName)
            val release = detail.releaseForUpdate(info.latest, includePreReleases)
            if (release == null) {
                PreparedInstall.Failed(info, context.getString(R.string.error_repository_stale))
            } else {
                val resolution =
                    resolveVariant.resolve(
                        release = release,
                        state = state.forInstalled(info.installed),
                        device = deviceProfile(),
                        expectedPackage = info.installed.packageName,
                        installed = InstalledVariantHint.of(info.installed),
                    )
                when (val decision = resolution.decision) {
                    is VariantDecision.Pick -> {
                        val asset = decision.asset
                        onAssetResolved(asset)
                        val file = downloadManager.downloadBlocking(asset, useForegroundService, onProgress)
                        PreparedInstall.Ready(info, file, asset, ResolvedInstallTarget.of(release, asset))
                    }

                    is VariantDecision.NotApplicable -> {
                        libraryRepository.recordInstallResult(info.module.packageName, ok = false)
                        PreparedInstall.Failed(info, context.variantReasonText(decision.reason))
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            PreparedInstall.Failed(info, error.toUserMessage(context, R.string.error_install_failed))
        }
}

internal fun InstallExecution.asModuleInstaller(
    allowUi: Boolean = true,
    source: InstallSource = InstallSource.BATCH,
): ModuleInstaller =
    ModuleInstaller { prepared ->
        val info = prepared.info
        install(
            info.module.packageName,
            info.module.title,
            prepared.asset,
            prepared.file,
            info.installed.packageName,
            prepared.target,
            requireNotNull(prepared.taskId),
            info.latest.versionCode,
            info.latest.versionName,
            allowUi,
            source,
        )
    }
