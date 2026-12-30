package io.github.tophtab.lspstore.data.install

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Port of komi-store's `DefaultSystemInstallSerializer`.
 *
 * Delegated installs (InstallerX, system PackageInstaller, ...) are
 * asynchronous and have no callback of their own, so the app keeps a single
 * global "install in flight" slot: the next install waits for the previous one
 * to be released by [PackageEventReceiver] (or until the timeout force-claims
 * the slot) so that installer dialogs never stack up.
 */
class SystemInstallSerializer {
    private val pending = MutableStateFlow<Pair<String, String?>?>(null)

    suspend fun awaitFreeAndMarkPending(
        packageName: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        taskId: String? = null,
    ) {
        val owner = packageName to taskId
        while (true) {
            var observed: Pair<String, String?>? = pending.value
            val acquired =
                withTimeoutOrNull(timeoutMs) {
                    while (true) {
                        val current = pending.value
                        if (current == null) {
                            if (pending.compareAndSet(null, owner)) break
                        } else {
                            observed = current
                            pending.first { it != current }
                        }
                    }
                }
            if (acquired != null) return
            // The delegated installer never reported back in time; CAS-claim from
            // the stale holder we observed (or null) so a newly legitimized holder
            // is never clobbered.
            val stale = observed
            if (pending.compareAndSet(null, owner) ||
                (stale != null && pending.compareAndSet(stale, owner))
            ) {
                return
            }
        }
    }

    fun markCompleted(
        packageName: String,
        taskId: String? = null,
    ) {
        // Only the hand-off that owns the slot may release it: a late broadcast
        // for the previous install must not open the gate for the next one.
        pending.compareAndSet(packageName to taskId, null)
    }

    internal fun isHeldBy(packageName: String): Boolean = pending.value?.first == packageName

    companion object {
        /**
         * Long enough to cover the system installer UI (permissions, package
         * verifier, user reading the dialog); shorter than a forever hang.
         */
        const val DEFAULT_TIMEOUT_MS: Long = 120_000L
    }
}
