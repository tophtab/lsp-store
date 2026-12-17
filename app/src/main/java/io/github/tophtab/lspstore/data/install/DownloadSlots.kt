package io.github.tophtab.lspstore.data.install

import kotlinx.coroutines.CompletableDeferred

/**
 * The single place that decides how many APK transfers may run at once.
 *
 * "Update all" and a module page install both take a slot here, so the setting
 * applies to the app rather than to one screen. Waiters are admitted first in,
 * first out; a transfer already running when the setting changes finishes
 * normally and the new limit applies to the next admission.
 */
class DownloadSlots(
    private val limit: () -> Int,
) {
    private val lock = Any()
    private var active = 0
    private val waiters = mutableListOf<CompletableDeferred<Unit>>()

    val currentLimit: Int
        get() = limit().coerceIn(1, MAX_LIMIT)

    suspend fun <T> withSlot(block: suspend () -> T): T {
        val turn = CompletableDeferred<Unit>()
        synchronized(lock) {
            waiters += turn
            admitLocked()
        }
        try {
            turn.await()
            return block()
        } finally {
            synchronized(lock) {
                if (turn.isCompleted) {
                    active--
                    admitLocked()
                } else {
                    // Cancelled while still queued: leave the queue without
                    // holding a slot.
                    waiters.remove(turn)
                }
            }
        }
    }

    /** Hands free slots to the longest-waiting transfers. Caller holds [lock]. */
    private fun admitLocked() {
        while (active < currentLimit && waiters.isNotEmpty()) {
            active++
            waiters.removeAt(0).complete(Unit)
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 3
        const val MAX_LIMIT = 5
    }
}
