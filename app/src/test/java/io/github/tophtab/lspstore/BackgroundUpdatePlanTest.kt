package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdateOutcome
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan.WorkAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure decisions of the background check: notification dedup, targets and retries. */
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
}
