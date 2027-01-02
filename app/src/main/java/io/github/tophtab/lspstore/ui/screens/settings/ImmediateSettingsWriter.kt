package io.github.tophtab.lspstore.ui.screens.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Saves every changed value in order, comparing against storage after earlier writes. */
internal class ImmediateSettingsWriter(
    private val scope: CoroutineScope,
) {
    private val locks = mutableMapOf<Any, Mutex>()

    fun <T> save(
        current: Flow<T>,
        value: T,
        force: Boolean = false,
        onDone: () -> Unit = {},
        write: suspend (T) -> Unit,
    ) = save(current, value, lockKey = current, force = force, onDone = onDone, write = write)

    fun <T> save(
        current: Flow<T>,
        value: T,
        lockKey: Any,
        force: Boolean = false,
        onDone: () -> Unit = {},
        write: suspend (T) -> Unit,
    ) {
        val lock = locks.getOrPut(lockKey) { Mutex() }
        scope.launch {
            try {
                lock.withLock {
                    if (force || current.first() != value) write(value)
                }
            } finally {
                onDone()
            }
        }
    }
}
