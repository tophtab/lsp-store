package io.github.tophtab.lspstore

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer

/**
 * A late broadcast for the previous install must not open the gate for the next
 * one; a cancelled installer must be able to release a gate the next row waits on.
 */
class SystemInstallSerializerTest {

    @Test
    fun onlyTheHolderReleasesTheSlot() {
        val serializer = SystemInstallSerializer()
        runBlocking {
            serializer.awaitFreeAndMarkPending("com.example.a")
            serializer.markCompleted("com.example.b")
            assertTrue(serializer.isHeldBy("com.example.a"))

            serializer.markCompleted("com.example.a")
            assertFalse(serializer.isHeldBy("com.example.a"))
        }
    }

    @Test
    fun theNextHolderWaitsForTheCurrentOne() {
        val serializer = SystemInstallSerializer()
        runBlocking {
            serializer.awaitFreeAndMarkPending("com.example.a")
            launch {
                serializer.awaitFreeAndMarkPending("com.example.b")
            }
            delay(50)
            // Still owned by a: b is parked in awaitFreeAndMarkPending.
            assertTrue(serializer.isHeldBy("com.example.a"))

            serializer.markCompleted("com.example.a")
            withTimeout(2_000) {
                while (!serializer.isHeldBy("com.example.b")) delay(10)
            }
        }
    }

    @Test
    fun timeoutCasDoesNotClobberFreshHolder() = runBlocking {
        val serializer = SystemInstallSerializer()
        serializer.awaitFreeAndMarkPending("pkg.a", timeoutMs = 1_000L, taskId = "t1")
        val waiter = async(Dispatchers.Default) {
            serializer.awaitFreeAndMarkPending("pkg.c", timeoutMs = 50L, taskId = "t3")
        }
        delay(20)
        serializer.markCompleted("pkg.a", taskId = "t1")
        serializer.awaitFreeAndMarkPending("pkg.b", timeoutMs = 1_000L, taskId = "t2")
        delay(80)
        serializer.markCompleted("pkg.b", taskId = "t2")
        waiter.await()
        assertTrue(serializer.isHeldBy("pkg.c"))
        serializer.markCompleted("pkg.c", taskId = "t3")
        assertFalse(serializer.isHeldBy("pkg.c"))
    }
}
