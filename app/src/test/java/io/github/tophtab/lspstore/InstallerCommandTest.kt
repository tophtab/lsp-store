package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.buildSilentInstallCommand
import io.github.tophtab.lspstore.data.install.installerCommandSucceeded
import io.github.tophtab.lspstore.domain.model.runProcess
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class InstallerCommandTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun commandSuccessAndFailureAreReported() =
        runBlocking {
            assertTrue(installerCommandSucceeded(listOf("sh", "-c", "exit 0"), temporaryFolder.root))
            assertFalse(installerCommandSucceeded(listOf("sh", "-c", "exit 1"), temporaryFolder.root))
            assertTrue(
                temporaryFolder.root
                    .listFiles()
                    .orEmpty()
                    .isEmpty(),
            )
        }

    @Test
    fun verboseOutputCannotFillAPipeAndDeadlockTheQueue() =
        runBlocking {
            assertTrue(
                installerCommandSucceeded(
                    listOf("sh", "-c", "head -c 1048576 /dev/zero"),
                    temporaryFolder.root,
                    timeoutMs = 5_000L,
                ),
            )
        }

    @Test
    fun aHungCommandTimesOutAndTheNextAttemptCanRun() =
        runBlocking {
            withTimeout(5_000L) {
                assertFalse(
                    installerCommandSucceeded(
                        listOf("sh", "-c", "exec sleep 30"),
                        temporaryFolder.root,
                        timeoutMs = 100L,
                    ),
                )
                assertNull(runProcess(listOf("sh", "-c", "exec sleep 30"), timeoutMs = 100L, logDirectory = null))
                assertTrue(installerCommandSucceeded(listOf("sh", "-c", "exit 0"), temporaryFolder.root))
            }
            assertTrue(
                temporaryFolder.root
                    .listFiles()
                    .orEmpty()
                    .isEmpty(),
            )
        }

    @Test
    fun cancellationStopsTheCommandAndCleansItsLog() =
        runBlocking {
            val started = temporaryFolder.newFile("started")
            val command =
                async {
                    installerCommandSucceeded(
                        listOf("sh", "-c", "echo started > \"${started.absolutePath}\"; exec sleep 30"),
                        temporaryFolder.root,
                    )
                }
            withTimeout(5_000L) {
                while (Files.size(started.toPath()) == 0L) delay(10L)
                command.cancel()
                command.join()
            }
            assertTrue(command.isCancelled)
            assertTrue(
                temporaryFolder.root
                    .listFiles()
                    .orEmpty()
                    .all { it == started },
            )
        }

    @Test
    fun silentInstallTargetsCurrentUserAndQuotesPath() {
        val apk = File("/data/local/tmp/module's.apk")
        assertEquals(
            listOf("su", "-c", "pm install -r -d --user 0 '${apk.absolutePath.replace("'", "'\\''")}'"),
            buildSilentInstallCommand(apk, userId = 0),
        )
        assertEquals(
            listOf("su", "-c", "pm install -r -d --user 999 '${apk.absolutePath.replace("'", "'\\''")}'"),
            buildSilentInstallCommand(apk, userId = 999),
        )
    }
}
