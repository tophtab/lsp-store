package io.github.tophtab.lspstore

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

internal class CountingList<T>(
    private val entries: List<T>,
) : AbstractList<T>() {
    var reads = 0
    override val size get() = entries.size

    override fun get(index: Int): T {
        reads++
        return entries[index]
    }
}

internal class QueuedDispatcher : CoroutineDispatcher() {
    private val queued = ArrayDeque<Runnable>()
    val pendingCount: Int get() = queued.size

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        queued += block
    }

    fun runAll() {
        while (queued.isNotEmpty()) queued.removeFirst().run()
    }
}
