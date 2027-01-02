package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.install.ModuleInstallCoordinator
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.update.UpdateNotifier
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdateCheck
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdateOutcome
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan.WorkAction
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Pure decisions of the background check: notification dedup, targets and retries. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundUpdatePlanTest {
    private fun update(
        repoPackage: String,
        installedPackage: String,
        code: Long,
    ) = uiUpdate(
        packageName = repoPackage,
        installedPackage = installedPackage,
        latest = "$code-1.$code",
        installedCode = code - 1,
        installedName = "1.${code - 1}",
    )

    @Test
    fun signatureIgnoresOrder() {
        val first = update("a.one", "a.one", 10)
        val second = update("b.two", "b.two", 20)

        assertEquals(
            BackgroundUpdatePlan.notificationSignature(listOf(first, second)),
            BackgroundUpdatePlan.notificationSignature(listOf(second, first)),
        )
        assertEquals("", BackgroundUpdatePlan.notificationSignature(emptyList()))
    }

    @Test
    fun signatureChangesWithTheLatestVersionCode() {
        val before = BackgroundUpdatePlan.notificationSignature(listOf(update("a.one", "a.one", 10)))
        val after = BackgroundUpdatePlan.notificationSignature(listOf(update("a.one", "a.one", 11)))

        assertEquals(false, before == after)
    }

    @Test
    fun signatureChangesWhenVersionNameChangesWithTheSameCode() {
        val first = update("a.one", "a.one", 1)
        val nextVersion = ModuleVersion(1, "2.0", "1-2.0")
        val second =
            first.copy(
                module = first.module.copy(latestRelease = nextVersion),
                latest = nextVersion,
            )

        assertEquals(
            false,
            BackgroundUpdatePlan.notificationSignature(listOf(first)) ==
                BackgroundUpdatePlan.notificationSignature(listOf(second)),
        )
    }

    @Test
    fun autoUpdateTargetsDropOwnedPackagesAndKeepOrder() {
        val pendingInstalled = update("repo.pending", "installed.pending", 10)
        val runningRepo = update("running.repo", "installed.repo", 20)
        val runningInstalled = update("repo.installed", "running.installed", 30)
        val first = update("free.one", "free.one", 40)
        val second = update("free.two", "free.two", 50)

        val targets =
            BackgroundUpdatePlan.autoUpdateTargets(
                updates = listOf(pendingInstalled, runningRepo, runningInstalled, first, second),
                pendingPackages = setOf("installed.pending"),
                runningPackages = setOf("running.repo", "running.installed"),
            )

        assertEquals(listOf(first, second), targets)
    }

    @Test
    fun aFinishedCycleSucceedsWithoutRetry() {
        assertEquals(
            WorkAction.SUCCESS,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Done, runAttemptCount = 0, maxAttempts = 3),
        )
        assertEquals(
            WorkAction.SUCCESS,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Done, runAttemptCount = 3, maxAttempts = 3),
        )
    }

    @Test
    fun transientFailuresRetryUntilTheAttemptsRunOut() {
        assertEquals(
            WorkAction.RETRY,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Retry, runAttemptCount = 0, maxAttempts = 3),
        )
        assertEquals(
            WorkAction.RETRY,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Retry, runAttemptCount = 2, maxAttempts = 3),
        )
        assertEquals(
            WorkAction.SKIP_CYCLE,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Retry, runAttemptCount = 3, maxAttempts = 3),
        )
    }

    @Test
    fun onlyExhaustedRootRetriesAskForTheFailureNotification() {
        assertEquals(
            WorkAction.RETRY,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.RootUnavailable,
                runAttemptCount = 0,
                maxAttempts = 3,
            ),
        )
        assertEquals(
            WorkAction.NOTIFY_ROOT_UNAVAILABLE,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.RootUnavailable,
                runAttemptCount = 3,
                maxAttempts = 3,
            ),
        )
        assertNotEquals(
            WorkAction.NOTIFY_ROOT_UNAVAILABLE,
            BackgroundUpdatePlan.workAction(BackgroundUpdateOutcome.Retry, runAttemptCount = 3, maxAttempts = 3),
        )
    }

    @Test
    fun onlyExhaustedShizukuRetriesAskForTheShizukuFailureNotification() {
        assertEquals(
            WorkAction.RETRY,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.ShizukuUnavailable,
                runAttemptCount = 0,
                maxAttempts = 3,
            ),
        )
        assertEquals(
            WorkAction.RETRY,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.ShizukuUnavailable,
                runAttemptCount = 2,
                maxAttempts = 3,
            ),
        )
        assertEquals(
            WorkAction.NOTIFY_SHIZUKU_UNAVAILABLE,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.ShizukuUnavailable,
                runAttemptCount = 3,
                maxAttempts = 3,
            ),
        )
        assertNotEquals(
            WorkAction.NOTIFY_ROOT_UNAVAILABLE,
            BackgroundUpdatePlan.workAction(
                BackgroundUpdateOutcome.ShizukuUnavailable,
                runAttemptCount = 3,
                maxAttempts = 3,
            ),
        )
    }

    @Test
    fun cooldownSuppressesImmediateRestartButAllowsScheduledNextCycle() {
        val hour = 3_600_000L
        val minute = 60_000L
        val started = 1_000_000_000L

        assertFalse(BackgroundUpdatePlan.isWithinCooldown(lastCheckAt = 0L, intervalHours = 72, now = started))
        assertFalse(BackgroundUpdatePlan.isWithinCooldown(lastCheckAt = started, intervalHours = 72, now = started - 1L))

        assertTrue(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 72, now = started + 5 * minute))
        assertTrue(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 72, now = started + 24 * hour))
        assertTrue(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 72, now = started + 71 * hour))
        assertFalse(
            BackgroundUpdatePlan.isWithinCooldown(
                started,
                intervalHours = 72,
                now = started + 71 * hour + 30 * minute,
            ),
        )
        assertFalse(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 72, now = started + 72 * hour))

        assertEquals(54 * minute, BackgroundUpdatePlan.cooldownMillis(intervalHours = 1))
        assertTrue(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 1, now = started + 53 * minute))
        assertFalse(BackgroundUpdatePlan.isWithinCooldown(started, intervalHours = 1, now = started + 54 * minute))
    }

    @Test
    fun autoUpdateExcludesPendingRenamedVariantByRepoPackage() {
        val target = update("com.repo.renamed", "com.installed.renamed", code = 2L)
        assertTrue(
            BackgroundUpdatePlan
                .autoUpdateTargets(
                    updates = listOf(target),
                    pendingPackages = setOf("com.repo.renamed"),
                    runningPackages = emptySet(),
                ).isEmpty(),
        )
    }

    @Test
    fun backgroundUpdateCheckRunsRevalidateAndInstalledScanConcurrently() =
        runTest {
            val indexDeferred = CompletableDeferred<List<Module>>()
            val installedDeferred = CompletableDeferred<List<InstalledModule>>()
            var revalidateStarted = false
            var installedForce: Boolean? = null
            var prunedWith: List<InstalledModule>? = null

            val check =
                createBackgroundCheck(
                    revalidate = {
                        revalidateStarted = true
                        indexDeferred.await()
                    },
                    getInstalled = { force ->
                        installedForce = force
                        installedDeferred.await()
                    },
                    prunePending = { installed ->
                        prunedWith = installed
                        emptyList()
                    },
                )

            val outcome = async { check.run() }
            runCurrent()
            assertTrue(revalidateStarted)
            assertEquals(true, installedForce)
            assertFalse(outcome.isCompleted)

            val installed = listOf(uiInstalled("mod.a", code = 2))
            indexDeferred.complete(listOf(uiModule("mod.a", latest = "2-2.0")))
            installedDeferred.complete(installed)
            assertEquals(BackgroundUpdateOutcome.Done, outcome.await())
            assertEquals(installed, prunedWith)
        }

    @Test
    fun backgroundUpdateCheckCancelsSiblingAndRetriesOnEitherFailure() =
        runTest {
            for (failIndex in listOf(true, false)) {
                val indexGate = CompletableDeferred<List<Module>>()
                val installedGate = CompletableDeferred<List<InstalledModule>>()
                var siblingCancelled = false

                val check =
                    createBackgroundCheck(
                        revalidate = {
                            try {
                                indexGate.await()
                            } catch (cancellation: CancellationException) {
                                if (!failIndex) siblingCancelled = true
                                throw cancellation
                            }
                        },
                        getInstalled = {
                            try {
                                installedGate.await()
                            } catch (cancellation: CancellationException) {
                                if (failIndex) siblingCancelled = true
                                throw cancellation
                            }
                        },
                    )

                val outcome = async { check.run() }
                runCurrent()
                if (failIndex) {
                    indexGate.completeExceptionally(IOException("index failed"))
                } else {
                    installedGate.completeExceptionally(IOException("scan failed"))
                }
                assertEquals(BackgroundUpdateOutcome.Retry, outcome.await())
                assertTrue(siblingCancelled)
            }
        }

    @Test
    fun backgroundUpdateCheckPropagatesCancellationAndCancelsBothTasks() =
        runTest {
            val indexGate = CompletableDeferred<List<Module>>()
            val installedGate = CompletableDeferred<List<InstalledModule>>()
            var indexCancelled = false
            var installedCancelled = false

            val check =
                createBackgroundCheck(
                    revalidate = {
                        try {
                            indexGate.await()
                        } catch (cancellation: CancellationException) {
                            indexCancelled = true
                            throw cancellation
                        }
                    },
                    getInstalled = {
                        try {
                            installedGate.await()
                        } catch (cancellation: CancellationException) {
                            installedCancelled = true
                            throw cancellation
                        }
                    },
                )

            val job = launch { check.run() }
            runCurrent()
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(indexCancelled)
            assertTrue(installedCancelled)

            val directCancelCheck =
                createBackgroundCheck(
                    revalidate = { throw CancellationException("cancelled") },
                    getInstalled = { emptyList() },
                )
            var propagated = false
            try {
                directCancelCheck.run()
            } catch (_: CancellationException) {
                propagated = true
            }
            assertTrue(propagated)
        }

    private fun createBackgroundCheck(
        revalidate: suspend () -> List<Module>,
        getInstalled: suspend (Boolean) -> List<InstalledModule>,
        prunePending: suspend (List<InstalledModule>) -> List<PendingInstall> = { emptyList() },
    ): BackgroundUpdateCheck {
        val moduleRepo =
            object : ModuleRepository {
                override suspend fun getCachedIndex(): List<Module>? = null

                override suspend fun refreshIndexIfNeeded(
                    force: Boolean,
                    onPartial: (suspend (List<Module>) -> Unit)?,
                ): List<Module> = error("Unexpected refreshIndexIfNeeded")

                override fun hasFetchedIndexThisSession(): Boolean = false

                override suspend fun revalidateIndex(): List<Module> = revalidate()

                override suspend fun getIndex(force: Boolean): List<Module> = error("Unexpected getIndex")

                override suspend fun getDetail(packageName: String): ModuleDetail = error("Unexpected getDetail")

                override suspend fun clearCache() = Unit

                override fun cacheSizeBytes(): Long = 0L
            }
        val installedRepo =
            object : InstalledModulesRepository {
                override suspend fun getCachedInstalledModules(): List<InstalledModule>? = null

                override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> = getInstalled(force)

                override suspend fun getInstalledModule(packageName: String): InstalledModule? = error("Unexpected lookup")
            }
        val settingsRepo =
            strictProxy(SettingsRepository::class.java) { name, _ ->
                when (name) {
                    "getUpdateMode" -> flowOf(UpdateMode.NOTIFY)
                    "getCheckIntervalHours" -> flowOf(24)
                    "getLastBackgroundCheckAt" -> flowOf(0L)
                    "setNotifiedUpdateSignature", "setLastBackgroundCheckAt" -> Unit
                    else -> error("Unexpected settings call $name")
                }
            }
        val libraryRepo =
            strictProxy(LibraryRepository::class.java) { name, _ ->
                when (name) {
                    "getPreReleaseModules", "getIgnoredUpdates" -> flowOf(emptySet<String>())
                    "getSkippedUpdates" -> flowOf(emptyMap<String, Long>())
                    "getLinks" -> flowOf(emptyMap<String, String>())
                    "getVariantStates" -> flowOf(emptyMap<String, ModuleVariantState>())
                    else -> error("Unexpected library call $name")
                }
            }
        val pendingRepo =
            strictProxy(PendingInstallRepository::class.java) { name, _ ->
                when (name) {
                    "getPending" -> flowOf(emptyMap<String, PendingInstall>())
                    else -> error("Unexpected pending call $name")
                }
            }
        return BackgroundUpdateCheck(
            moduleRepository = moduleRepo,
            installedRepository = installedRepo,
            libraryRepository = libraryRepo,
            pendingRepository = pendingRepo,
            settingsRepository = settingsRepo,
            installer = allocateStub(ApkInstaller::class.java),
            batchInstall = allocateStub(BatchInstallUseCase::class.java),
            coordinator = allocateStub(ModuleInstallCoordinator::class.java),
            notifier = allocateStub(UpdateNotifier::class.java),
            selfPackage = "io.github.tophtab.lspstore",
            prunePending = prunePending,
            clock = { 100_000L },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(type: Class<T>): T {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(type) as T
    }
}
