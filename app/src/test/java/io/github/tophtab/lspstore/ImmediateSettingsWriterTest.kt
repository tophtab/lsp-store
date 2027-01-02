package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.screens.settings.ImmediateSettingsWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

@OptIn(ExperimentalCoroutinesApi::class)
class ImmediateSettingsWriterTest {
    @Test
    fun duplicateValuesDoNotWriteAndRapidChangesBackToTheOriginalAreStillSaved() =
        runTest {
            val stored = MutableStateFlow(false)
            val writes = mutableListOf<Boolean>()
            val writer = ImmediateSettingsWriter(this)

            fun save(value: Boolean) =
                writer.save(stored, value) {
                    delay(100)
                    writes += it
                    stored.value = it
                }
            save(false)
            save(true)
            save(true)
            save(false)
            var doneCalls = 0
            writer.save(stored, false, onDone = { doneCalls++ }) {
                writes += it
                stored.value = it
            }
            advanceUntilIdle()
            assertEquals(listOf(true, false), writes)
            assertEquals(1, doneCalls)
            assertFalse(stored.value)
        }

    @Test
    fun everyTextEditSavesImmediatelyWithoutWaitingForAnotherEdit() =
        runTest {
            val stored = MutableStateFlow("")
            val writes = mutableListOf<String>()
            val writer = ImmediateSettingsWriter(this)
            writer.save(stored, "a") {
                writes += it
                stored.value = it
            }
            runCurrent()
            assertEquals(listOf("a"), writes)
            writer.save(stored, "ab") {
                writes += it
                stored.value = it
            }
            runCurrent()
            assertEquals(listOf("a", "ab"), writes)
        }

    @Test
    fun aSlowSettingDoesNotHoldUpAnotherSetting() =
        runTest {
            val slow = MutableStateFlow(false)
            val text = MutableStateFlow("")
            val finish = CompletableDeferred<Unit>()
            val writer = ImmediateSettingsWriter(this)
            writer.save(slow, true) {
                finish.await()
                slow.value = it
            }
            writer.save(text, "saved") { text.value = it }
            runCurrent()
            assertEquals("saved", text.value)
            assertFalse(slow.value)
            finish.complete(Unit)
            advanceUntilIdle()
            assertTrue(slow.value)
        }

    @Test
    fun sharedLockKeySerializesDifferentFlows() =
        runTest {
            val writer = ImmediateSettingsWriter(this)
            val first = MutableStateFlow(false)
            val second = MutableStateFlow(0)
            val events = mutableListOf<String>()
            val gate = CompletableDeferred<Unit>()
            val key = Any()
            writer.save(first, true, lockKey = key) {
                events += "first-start"
                gate.await()
                first.value = it
                events += "first-end"
            }
            writer.save(second, 1, lockKey = key) {
                events += "second-start"
                second.value = it
                events += "second-end"
            }
            runCurrent()
            assertEquals(listOf("first-start"), events)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("first-start", "first-end", "second-start", "second-end"), events)
        }

    @Test
    fun ioThreadSwitchingWritesPreserveMutexOrderingAndDeduplication() =
        runBlocking {
            val callerThread = Thread.currentThread()
            val stored = MutableStateFlow(0)
            val writes = Collections.synchronizedList(mutableListOf<Int>())
            val ioThreads = Collections.synchronizedList(mutableListOf<Thread>())
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val lastDone = CompletableDeferred<Unit>()
            val scopeJob = Job()
            val writer = ImmediateSettingsWriter(CoroutineScope(coroutineContext + scopeJob))

            writer.save(stored, 1) { value ->
                withContext(Dispatchers.IO) {
                    ioThreads += Thread.currentThread()
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    writes += value
                    stored.value = value
                }
            }
            // Duplicate of the in-flight target value should be skipped once the mutex is released.
            writer.save(stored, 1) { value ->
                withContext(Dispatchers.IO) {
                    writes += value
                    stored.value = value
                }
            }
            writer.save(stored, 2, onDone = { lastDone.complete(Unit) }) { value ->
                withContext(Dispatchers.IO) {
                    ioThreads += Thread.currentThread()
                    writes += value
                    stored.value = value
                }
            }

            firstStarted.await()
            assertTrue(writes.isEmpty())
            releaseFirst.complete(Unit)
            lastDone.await()
            scopeJob.cancelAndJoin()

            assertEquals(listOf(1, 2), writes)
            assertEquals(2, stored.value)
            assertEquals(2, ioThreads.size)
            assertTrue(ioThreads.all { it != callerThread })
        }

    @Test
    fun cancellationInsideIoWritePropagatesInsteadOfBeingSwallowed() =
        runBlocking {
            val stored = MutableStateFlow(false)
            val enteredIo = CompletableDeferred<Unit>()
            val doneCalled = CompletableDeferred<Unit>()
            var caughtFailure = false
            var wroteStored = false
            val scopeJob = Job()
            val writer = ImmediateSettingsWriter(CoroutineScope(coroutineContext + scopeJob))

            writer.save(stored, true, onDone = { doneCalled.complete(Unit) }) { value ->
                val result =
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            enteredIo.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        }
                    }
                if (result.isFailure) {
                    caughtFailure = true
                    return@save
                }
                wroteStored = true
                stored.value = value
            }

            enteredIo.await()
            scopeJob.cancelAndJoin()
            doneCalled.await()

            assertFalse(caughtFailure)
            assertFalse(wroteStored)
            assertFalse(stored.value)
        }

    @Test
    fun forceBypassesSameValueGuardWhilePreservingOnDone() =
        runTest {
            val stored = MutableStateFlow("shizuku")
            val calls = mutableListOf<String>()
            var doneCalls = 0
            val writer = ImmediateSettingsWriter(this)

            writer.save(stored, "shizuku") { calls += "skipped:$it" }
            writer.save(stored, "shizuku", force = true, onDone = { doneCalls++ }) {
                calls += "forced:$it"
            }

            advanceUntilIdle()
            assertEquals(listOf("forced:shizuku"), calls)
            assertEquals(1, doneCalls)
            assertEquals("shizuku", stored.value)
        }

    @Test
    fun forcedSameValueWriteStillSerializesOnSharedLockKey() =
        runTest {
            val writer = ImmediateSettingsWriter(this)
            val installMode = MutableStateFlow("shizuku")
            val updateMode = MutableStateFlow("auto")
            val events = mutableListOf<String>()
            val gate = CompletableDeferred<Unit>()
            val lockKey = Any()

            writer.save(installMode, "shizuku", lockKey = lockKey, force = true) {
                events += "recheck-start"
                gate.await()
                events += "recheck-end"
            }
            writer.save(updateMode, "notify", lockKey = lockKey) {
                events += "update-start"
                updateMode.value = it
                events += "update-end"
            }

            runCurrent()
            assertEquals(listOf("recheck-start"), events)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("recheck-start", "recheck-end", "update-start", "update-end"),
                events,
            )
            assertEquals("notify", updateMode.value)
        }
}
