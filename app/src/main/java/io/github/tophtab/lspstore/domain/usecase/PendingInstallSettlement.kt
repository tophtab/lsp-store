package io.github.tophtab.lspstore.domain.usecase

import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable

/** A hand-off that never produced a package event is considered abandoned. */
const val DEFAULT_PENDING_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L

/** What a persisted hand-off looks like against what the device currently runs. */
enum class PendingSettlement {
    /** The target (or a newer build) is installed. */
    LANDED,

    /** The old build is still installed; the installer may not have finished. */
    PENDING,

    /** Too old to still be in flight: cancelled, dismissed, or the package is gone. */
    ABANDONED,
}

/**
 * Whether the device runs the build a pending hand-off was for.
 *
 * `versionCode` alone cannot answer this: authors re-upload with the same code
 * (18% of the LSPosed index uses code 1 for every release), and the old build
 * already satisfies `installed >= target`. A re-install of the same code does
 * move [InstalledModule.lastUpdateTime] forward, so the timestamps decide that
 * case. A newer code is always enough, and an unknown target (`0`) keeps the old
 * "package exists" rule.
 */
fun pendingInstallLanded(
    pending: PendingInstall,
    installedVersionCode: Long?,
    installedLastUpdateTime: Long?,
    installedVersionName: String? = null,
): Boolean {
    if (installedVersionCode == null) return false
    if (pending.target != null) {
        val target = pending.target
        if (target.apkPackageName != null && target.apkPackageName != pending.packageName) return false
        if (target.apkVersionCode != null && target.apkVersionCode != installedVersionCode) return false
        if (target.apkVersionName != null && target.apkVersionName != installedVersionName) return false
        return installedAfterHandOff(pending, installedLastUpdateTime)
    }
    val target = pending.versionCode
    if (target <= 0L) return true
    if (installedVersionCode > target) return true
    if (installedVersionCode < target) return false
    // A legacy hand-off has no timestamp to compare, so the old code-based rule
    // is the only one available; new entries always carry createdAt.
    if (pending.createdAt <= 0L) return true
    return installedAfterHandOff(pending, installedLastUpdateTime)
}

private fun installedAfterHandOff(
    pending: PendingInstall,
    installedLastUpdateTime: Long?,
): Boolean {
    val updated = installedLastUpdateTime ?: return false
    // PackageInfo.lastUpdateTime is truncated to whole seconds on some filesystems/ROMs.
    val minCreatedAt = (pending.createdAt / 1_000L) * 1_000L
    return updated >= minCreatedAt && updated > (pending.previousLastUpdateTime ?: 0L)
}

/**
 * Settles one persisted hand-off. [abandonAfterMs] is the window in which a
 * hand-off that has not landed is still considered in flight; past it, the
 * installer dialog was dismissed or the package was uninstalled. Background
 * scans set [allowAbandonment] to false: the user may still be reading the
 * external installer's confirmation page, so elapsed time cannot cancel it.
 */
fun settlePendingInstall(
    pending: PendingInstall,
    installed: InstalledModule?,
    now: Long,
    abandonAfterMs: Long,
    allowAbandonment: Boolean = true,
): PendingSettlement {
    if (pendingInstallLanded(pending, installed?.versionCode, installed?.lastUpdateTime, installed?.versionName)) {
        return PendingSettlement.LANDED
    }
    if (allowAbandonment && pending.createdAt > 0L && now - pending.createdAt > abandonAfterMs) {
        return PendingSettlement.ABANDONED
    }
    return PendingSettlement.PENDING
}

internal data class PendingInstallCheck(
    val pending: PendingInstall,
    val settlement: PendingSettlement,
    val readable: Boolean,
)

/** An unreadable package remains pending and must not be abandoned on resume. */
internal suspend fun checkPendingInstalls(
    pending: Collection<PendingInstall>,
    readInstalled: suspend (String) -> InstalledModule?,
    now: Long,
    abandonAfterMs: Long,
    allowAbandonment: Boolean,
): List<PendingInstallCheck> {
    val observations =
        pending.map { it.packageName }.distinct().associateWith { name ->
            runCatchingCancellable { readInstalled(name) }
        }
    return pending.map { entry ->
        val observation = observations.getValue(entry.packageName)
        PendingInstallCheck(
            entry,
            if (observation.isFailure) {
                PendingSettlement.PENDING
            } else {
                settlePendingInstall(
                    entry,
                    observation.getOrNull(),
                    now,
                    abandonAfterMs,
                    allowAbandonment,
                )
            },
            readable = observation.isSuccess,
        )
    }
}
