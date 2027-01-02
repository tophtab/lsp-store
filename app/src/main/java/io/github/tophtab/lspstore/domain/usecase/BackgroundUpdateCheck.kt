package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.install.ModuleInstallCoordinator
import io.github.tophtab.lspstore.data.install.ShizukuStatus
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.update.UpdateNotifier
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.tracksPreReleases
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** How one background cycle ended. */
sealed interface BackgroundUpdateOutcome {
    /** Index or installed scan could not be refreshed; the worker retries. */
    data object Retry : BackgroundUpdateOutcome

    /** The cycle finished; notifications and installs were handled inside. */
    data object Done : BackgroundUpdateOutcome

    /**
     * Automatic install is selected but root is unreachable right now. Nothing
     * was downloaded or announced; the worker retries and reports the failure
     * once its attempts run out.
     */
    data object RootUnavailable : BackgroundUpdateOutcome

    /**
     * Automatic install is selected with Shizuku, but Shizuku is not running or
     * permission is missing. The worker retries and reports the failure once
     * its attempts run out.
     */
    data object ShizukuUnavailable : BackgroundUpdateOutcome
}

/**
 * One periodic check: refresh the repository index and the installed list, find
 * updates, then either install them silently (root + auto-update enabled) or
 * announce them.
 *
 * Reuses the batch pipeline unchanged, so variant selection, installer hand-off,
 * pending-install bookkeeping and install serialization behave exactly as they
 * do for "update all" from the Installed tab.
 */
class BackgroundUpdateCheck(
    private val moduleRepository: ModuleRepository,
    private val installedRepository: InstalledModulesRepository,
    private val libraryRepository: LibraryRepository,
    private val pendingRepository: PendingInstallRepository,
    private val settingsRepository: SettingsRepository,
    private val installer: ApkInstaller,
    private val batchInstall: BatchInstallUseCase,
    private val coordinator: ModuleInstallCoordinator,
    private val notifier: UpdateNotifier,
    private val selfPackage: String,
    private val prunePending: suspend (List<InstalledModule>) -> List<PendingInstall>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(): BackgroundUpdateOutcome {
        if (settingsRepository.updateMode.first() == UpdateMode.OFF) {
            // A worker enqueued before the user switched off still runs once.
            return BackgroundUpdateOutcome.Done
        }
        val intervalHours = settingsRepository.checkIntervalHours.first()
        val lastCheckAt = settingsRepository.lastBackgroundCheckAt.first()
        if (BackgroundUpdatePlan.isWithinCooldown(lastCheckAt, intervalHours, clock())) {
            // A self-update kills this process before WorkManager records
            // Result.success(), so the interrupted run restarts on the next
            // app launch. Completing immediately advances the cycle cleanly.
            return BackgroundUpdateOutcome.Done
        }

        val (index, installed) =
            try {
                coroutineScope {
                    val indexDeferred = async { moduleRepository.revalidateIndex() }
                    val installedDeferred = async { installedRepository.getInstalledModules(force = true) }
                    indexDeferred.await() to installedDeferred.await()
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return BackgroundUpdateOutcome.Retry
            }
        // A delegated install that landed while the app was closed still sits in
        // the pending list; settling it first keeps the module out of the updates.
        prunePending(installed)

        val preReleases = libraryRepository.preReleaseModules.first()
        val skipped = libraryRepository.skippedUpdates.first()
        val ignored = libraryRepository.ignoredUpdates.first()
        val links = libraryRepository.links.first()
        val variantStates = libraryRepository.variantStates.first()
        val pending = pendingRepository.pending.first()

        val pendingKeys = pending.keys + pending.values.mapNotNull { it.repoPackageName }
        val updates =
            UpdateChecker
                .findUpdates(
                    installed = installed,
                    index = index,
                    preReleases = preReleases,
                    skipped = skipped,
                    links = links,
                    ignored = ignored,
                    variantStates = variantStates,
                ).filterNot { it.installed.packageName in pendingKeys || it.module.packageName in pendingKeys }

        if (updates.isEmpty()) {
            settingsRepository.setNotifiedUpdateSignature("")
            settingsRepository.setLastBackgroundCheckAt(clock())
            return BackgroundUpdateOutcome.Done
        }

        val mode = settingsRepository.updateMode.first()
        if (mode == UpdateMode.OFF) {
            // A worker enqueued before the user switched off still runs once.
            return BackgroundUpdateOutcome.Done
        }
        if (mode == UpdateMode.AUTO_ROOT) {
            val installMode = settingsRepository.installMode.first()
            val unavailable =
                when (installMode) {
                    InstallMode.ROOT -> {
                        if (installer.isRootAvailable()) null else BackgroundUpdateOutcome.RootUnavailable
                    }

                    InstallMode.SHIZUKU -> {
                        if (installer.shizukuStatus() == ShizukuStatus.AVAILABLE) {
                            null
                        } else {
                            BackgroundUpdateOutcome.ShizukuUnavailable
                        }
                    }

                    InstallMode.SYSTEM -> {
                        BackgroundUpdateOutcome.RootUnavailable
                    }
                }
            // No silent path without an available privileged backend: fail this
            // attempt instead of falling back to a plain notification or UI.
            if (unavailable != null) return unavailable
            return autoUpdate(updates, pendingKeys, preReleases, variantStates)
        }
        return notify(updates)
    }

    private suspend fun autoUpdate(
        updates: List<UpdateInfo>,
        pendingPackages: Set<String>,
        preReleases: Set<String>,
        variantStates: Map<String, ModuleVariantState>,
    ): BackgroundUpdateOutcome {
        val targets =
            BackgroundUpdatePlan.autoUpdateTargets(
                updates = updates,
                pendingPackages = pendingPackages,
                runningPackages = coordinator.runningPackages(),
            )
        if (targets.isEmpty()) {
            settingsRepository.setLastBackgroundCheckAt(clock())
            return BackgroundUpdateOutcome.Done
        }

        // Terminal phases are collected here instead of a UI state: the batch
        // reports every transition, and the counts below are all the summary
        // needs. Download transitions run on per-package coroutines and install
        // transitions on the single install coroutine, so distinct keys never
        // race.
        val phases = ConcurrentHashMap<String, BatchInstallPhase>()
        val result =
            batchInstall.run(
                targets = targets,
                control = batchInstall.newControl(),
                includePreReleases = { info ->
                    preReleases.tracksPreReleases(
                        installedPackage = info.installed.packageName,
                        repoPackage = info.module.packageName,
                    )
                },
                variantStates = variantStates,
                isActive = { true },
                installLast = { info ->
                    info.module.packageName == selfPackage ||
                        info.installed.packageName == selfPackage
                },
                onItem = { packageName, transform ->
                    phases.compute(packageName) { _, previous ->
                        transform(
                            BatchInstallState(phase = previous ?: BatchInstallPhase.QUEUED),
                        ).phase
                    }
                },
            )

        settingsRepository.setLastBackgroundCheckAt(clock())
        val installedOk = phases.count { it.value == BatchInstallPhase.COMPLETED }
        val failed = result.failures.size
        notifier.notifyAutoUpdateResult(installedOk, failed)
        settingsRepository.setNotifiedUpdateSignature("")
        return BackgroundUpdateOutcome.Done
    }

    private suspend fun notify(updates: List<UpdateInfo>): BackgroundUpdateOutcome {
        val signature = BackgroundUpdatePlan.notificationSignature(updates)
        if (signature == settingsRepository.notifiedUpdateSignature.first()) {
            settingsRepository.setLastBackgroundCheckAt(clock())
            return BackgroundUpdateOutcome.Done
        }
        // Persist only when the notification landed: a denied permission must
        // not swallow the announcement once the user grants it.
        val posted = notifier.notifyUpdates(updates)
        if (posted) settingsRepository.setNotifiedUpdateSignature(signature)
        settingsRepository.setLastBackgroundCheckAt(clock())
        return BackgroundUpdateOutcome.Done
    }
}
