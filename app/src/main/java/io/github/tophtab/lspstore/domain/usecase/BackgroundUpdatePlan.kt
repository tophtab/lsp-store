package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.domain.model.UpdateInfo

/**
 * Pure decisions of the background update check. Kept free of Android types so
 * the JVM tests can pin them without a device.
 */
object BackgroundUpdatePlan {
    private const val HOUR_MILLIS = 3_600_000L
    private const val MAX_COOLDOWN_TOLERANCE_MILLIS = 30 * 60_000L

    /** What the worker does with one cycle's outcome. */
    enum class WorkAction {
        SUCCESS,
        RETRY,

        /** Retries ran out; keep the periodic schedule alive for the next cycle. */
        SKIP_CYCLE,

        /** Root stayed unavailable through every attempt; report it, then wait for the next cycle. */
        NOTIFY_ROOT_UNAVAILABLE,

        /** Shizuku stayed unavailable through every attempt; report it, then wait for the next cycle. */
        NOTIFY_SHIZUKU_UNAVAILABLE,
    }

    /**
     * Maps one cycle to the worker's next step. [maxAttempts] counts the retries
     * after the first run, matching `runAttemptCount` from WorkManager.
     */
    fun workAction(
        outcome: BackgroundUpdateOutcome,
        runAttemptCount: Int,
        maxAttempts: Int,
    ): WorkAction =
        when (outcome) {
            BackgroundUpdateOutcome.Done -> {
                WorkAction.SUCCESS
            }

            BackgroundUpdateOutcome.Retry -> {
                if (runAttemptCount < maxAttempts) WorkAction.RETRY else WorkAction.SKIP_CYCLE
            }

            BackgroundUpdateOutcome.RootUnavailable -> {
                if (runAttemptCount < maxAttempts) WorkAction.RETRY else WorkAction.NOTIFY_ROOT_UNAVAILABLE
            }

            BackgroundUpdateOutcome.ShizukuUnavailable -> {
                if (runAttemptCount < maxAttempts) WorkAction.RETRY else WorkAction.NOTIFY_SHIZUKU_UNAVAILABLE
            }
        }

    /**
     * Minimum elapsed time before another background check may run. A small
     * tolerance below the full interval absorbs WorkManager scheduling jitter
     * and index fetch time so the next scheduled run is never skipped, while a
     * restarted worker right after a self-update kill is suppressed.
     */
    fun cooldownMillis(intervalHours: Int): Long {
        val intervalMillis = intervalHours.coerceAtLeast(1).toLong() * HOUR_MILLIS
        val tolerance = minOf(MAX_COOLDOWN_TOLERANCE_MILLIS, intervalMillis / 10L)
        return intervalMillis - tolerance
    }

    /**
     * Whether [now] is still inside the cooldown window of [lastCheckAt].
     * Unset timestamps (`<= 0`) and clock rollbacks (`now < lastCheckAt`) never
     * suppress a run.
     */
    fun isWithinCooldown(
        lastCheckAt: Long,
        intervalHours: Int,
        now: Long,
    ): Boolean {
        if (lastCheckAt <= 0L || now < lastCheckAt) return false
        return (now - lastCheckAt) < cooldownMillis(intervalHours)
    }

    /** Stable identity of an update set, for notification dedup. Order-independent. */
    fun notificationSignature(updates: List<UpdateInfo>): String =
        // Many modules reuse their versionCode; the release tag distinguishes
        // those updates just as it does for skipped versions.
        updates
            .map { "${it.module.packageName}:${it.latest.raw}" }
            .sorted()
            .joinToString("\n")

    /** Drops targets another path already owns (pending hand-off / running install). */
    fun autoUpdateTargets(
        updates: List<UpdateInfo>,
        pendingPackages: Set<String>,
        runningPackages: Set<String>,
    ): List<UpdateInfo> =
        updates.filterNot { info ->
            info.installed.packageName in pendingPackages ||
                info.module.packageName in pendingPackages ||
                info.module.packageName in runningPackages ||
                info.installed.packageName in runningPackages
        }
}
