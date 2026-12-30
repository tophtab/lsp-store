package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class InstallTaskRegistryTest {
    @Test
    fun fourEntrypointsShareOneAtomicClaimBeforePreparing() =
        runTest {
            val registry = InstallTaskRegistry()
            val ids = List(4) { async { registry.claim("repo", "old.package") } }.awaitAll()
            val id = ids.filterNotNull().single()
            InstallStage.entries.forEach { phase ->
                registry.stage(id, phase)
                assertNull(registry.claim("repo"))
                assertNull(registry.claim("another.repo", "old.package"))
            }
            assertTrue(registry.associate(id, "new.package"))
            assertNull(registry.claim("another.repo", "new.package"))
        }

    @Test
    fun processRecoveryBlocksRequestsUntilPendingIsRestored() =
        runTest {
            val registry = InstallTaskRegistry(initiallyReady = false)
            val claim = async { registry.claim("repo") }
            yield()
            assertFalse(claim.isCompleted)
            registry.restore(listOf(uiPending("com.example.module", repoPackage = "repo", taskId = "task-1")))
            assertNull(claim.await())
            assertEquals(InstallStage.PENDING_CONFIRMATION, registry.runs.value["repo"]?.stage)
            assertNull(registry.claim("other", "com.example.module"))
        }

    @Test
    fun oldCleanupAndProgressCannotReleaseOrOverwriteANewTask() =
        runTest {
            val registry = InstallTaskRegistry()
            val old = requireNotNull(registry.claim("repo"))
            registry.release(old)
            val next = requireNotNull(registry.claim("repo"))
            registry.stage(next, InstallStage.DOWNLOADING)
            registry.release(old)
            registry.stage(old, InstallStage.INSTALLING)
            assertEquals(next, registry.runs.value["repo"]?.taskId)
            assertEquals(InstallStage.DOWNLOADING, registry.runs.value["repo"]?.stage)
        }

    @Test
    fun renamedPackagesCannotBeClaimedByTwoRepositoryTasks() =
        runTest {
            val registry = InstallTaskRegistry()
            val first = requireNotNull(registry.claim("repo.one"))
            val second = requireNotNull(registry.claim("repo.two"))
            assertTrue(registry.associate(first, "actual.package"))
            assertFalse(registry.associate(second, "actual.package"))
            registry.release(second)
            assertNull(registry.claim("repo.three", "actual.package"))
        }

    @Test
    fun returningInstallerSnapshotDoesNotIncludeANewTask() =
        runTest {
            val registry = InstallTaskRegistry()
            registry.restore(listOf(uiPending("com.example.module", repoPackage = "repo", taskId = "task-1")))
            val returning = registry.pendingIds()
            registry.release("task-1")
            val next = requireNotNull(registry.claim("repo"))
            registry.stage(next, InstallStage.PENDING_CONFIRMATION)
            assertFalse(next in returning)
        }

    @Test
    fun registryRestoreDoesNotResurrectReleasedTask() =
        runTest {
            val registry = InstallTaskRegistry(initiallyReady = false)
            registry.release("task-settled")
            registry.restore(
                listOf(
                    uiPending("com.example.settled", taskId = "task-settled"),
                    uiPending("com.example.pending", taskId = "task-pending"),
                ),
            )
            assertFalse(registry.isRunning("com.example.settled"))
            assertTrue(registry.isRunning("com.example.pending"))
            assertEquals(InstallStage.PENDING_CONFIRMATION, registry.runs.value["com.example.pending"]?.stage)
            assertNotNull(registry.claim("com.example.settled"))
        }

    @Test
    fun cancelAllInvokesBatchAndActiveCancellersOnly() =
        runTest {
            val registry = InstallTaskRegistry()
            val activeId = requireNotNull(registry.claim("active.mod"))
            registry.stage(activeId, InstallStage.DOWNLOADING)
            val pendingId = requireNotNull(registry.claim("pending.mod"))
            registry.stage(pendingId, InstallStage.PENDING_CONFIRMATION)
            var activeCancelled = 0
            var pendingCancelled = 0
            var batchCancelled = 0
            registry.onCancel(activeId) { activeCancelled++ }
            registry.onCancel(pendingId) { pendingCancelled++ }
            val batchCanceller: () -> Unit = { batchCancelled++ }
            registry.registerBatchCanceller(batchCanceller)
            registry.cancelAll()
            registry.unregisterBatchCanceller(batchCanceller)
            assertEquals(1, activeCancelled)
            assertEquals(0, pendingCancelled)
            assertEquals(1, batchCancelled)
        }

    @Test
    fun downloadSlotsNeverLeakUnderConcurrentCancellation() =
        runBlocking {
            val slots = DownloadSlots { 2 }
            repeat(15) {
                val entered = AtomicInteger(0)
                val full = CompletableDeferred<Unit>()
                val jobs =
                    List(8) {
                        launch(Dispatchers.Default) {
                            slots.withSlot {
                                if (entered.incrementAndGet() == 2) full.complete(Unit)
                                awaitCancellation()
                            }
                        }
                    }
                withTimeout(2_000L) { full.await() }
                jobs.forEach { it.cancel() }
                jobs.joinAll()
            }
            withTimeout(2_000L) {
                val entered = AtomicInteger(0)
                val both = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val workers =
                    List(2) {
                        launch(Dispatchers.Default) {
                            slots.withSlot {
                                if (entered.incrementAndGet() == 2) both.complete(Unit)
                                release.await()
                            }
                        }
                    }
                both.await()
                release.complete(Unit)
                workers.joinAll()
            }
        }
}
