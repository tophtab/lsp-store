package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.domain.model.UpdateInfo

/**
 * Pure decisions of the background update check. Kept free of Android types so
 * the JVM tests can pin them without a device.
 */
object BackgroundUpdatePlan {

    /** What the worker does with one cycle's outcome. */
    enum class WorkAction {
        SUCCESS,
        RETRY,
        FAILURE,

        /** Root stayed unavailable through every attempt; report it, then fail. */
        NOTIFY_ROOT_UNAVAILABLE_AND_FAIL,
    }

    /**
     * Maps one cycle to the worker's next step. [maxAttempts] counts the retries
     * after the first run, matching `runAttemptCount` from WorkManager.
     */
    fun workAction(
        outcome: BackgroundUpdateOutcome,
        runAttemptCount: Int,
        maxAttempts: Int,
    ): WorkAction = when (outcome) {
        BackgroundUpdateOutcome.Done -> WorkAction.SUCCESS
        else -> if (runAttemptCount < maxAttempts) {
            WorkAction.RETRY
        } else if (outcome == BackgroundUpdateOutcome.RootUnavailable) {
            WorkAction.NOTIFY_ROOT_UNAVAILABLE_AND_FAIL
        } else {
            WorkAction.FAILURE
        }
    }

    /** Stable identity of an update set, for notification dedup. Order-independent. */
    fun notificationSignature(updates: List<UpdateInfo>): String =
        // Many modules reuse their versionCode; the release tag distinguishes
        // those updates just as it does for skipped versions.
        updates.map { "${it.module.packageName}:${it.latest.raw}" }
            .sorted()
            .joinToString("\n")

    /** Drops targets another path already owns (pending hand-off / running install). */
    fun autoUpdateTargets(
        updates: List<UpdateInfo>,
        pendingPackages: Set<String>,
        runningPackages: Set<String>,
    ): List<UpdateInfo> = updates.filterNot { info ->
        info.installed.packageName in pendingPackages ||
            info.module.packageName in runningPackages ||
            info.installed.packageName in runningPackages
    }
}
