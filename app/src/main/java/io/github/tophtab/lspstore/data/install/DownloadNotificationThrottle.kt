package io.github.tophtab.lspstore.data.install

/** Progress is limited to 1 Hz; membership/status changes are immediate. */
internal class DownloadNotificationThrottle(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var phases: Map<String, DownloadStatus>? = null
    private var publishedAt = 0L

    fun shouldPublish(tasks: List<DownloadTask>): Boolean {
        val previous = phases
        val now = clock()
        if (previous != null && matchesPhases(previous, tasks) && now - publishedAt < 1000L) {
            return false
        }
        val next = HashMap<String, DownloadStatus>(tasks.size)
        for (task in tasks) {
            next[task.key] = task.status
        }
        phases = next
        publishedAt = now
        return true
    }

    private fun matchesPhases(previous: Map<String, DownloadStatus>, tasks: List<DownloadTask>): Boolean {
        if (previous.size != tasks.size) return false
        for (task in tasks) {
            if (previous[task.key] != task.status) return false
        }
        return true
    }
}
