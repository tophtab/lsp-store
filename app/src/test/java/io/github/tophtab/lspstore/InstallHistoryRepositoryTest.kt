package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepositoryImpl
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class InstallHistoryRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = createJson()

    private fun entry(index: Int) =
        InstallHistoryEntry(
            id = "id-$index",
            repoPackageName = "io.example.mod$index",
            packageName = "io.example.mod$index",
            title = "Module $index",
            action = InstallAction.UPDATE,
            source = InstallSource.AUTO,
            succeeded = true,
            previousVersionCode = index.toLong(),
            previousVersionName = "1.$index.0",
            versionCode = (index + 1).toLong(),
            versionName = "1.${index + 1}.0",
            releaseTag = "${index + 1}-v1.${index + 1}.0",
            timestamp = 1_000L + index,
        )

    @Test
    fun recordsNewestFirstAndPersistsAcrossInstances() =
        runTest {
            val file = File(tempFolder.root, "install_history.json")
            val firstRepo = InstallHistoryRepositoryImpl(file, json)
            firstRepo.record(entry(1))
            firstRepo.record(entry(2))

            assertEquals(listOf("id-2", "id-1"), firstRepo.entries.first().map { it.id })

            val reloaded = InstallHistoryRepositoryImpl(file, json)
            assertEquals(listOf("id-2", "id-1"), reloaded.entries.first().map { it.id })
        }

    @Test
    fun enforcesMaxEntriesCapByDroppingOldest() =
        runTest {
            val file = File(tempFolder.root, "install_history.json")
            val repo = InstallHistoryRepositoryImpl(file, json, maxEntries = 3)
            repeat(5) { idx -> repo.record(entry(idx + 1)) }

            assertEquals(listOf("id-5", "id-4", "id-3"), repo.entries.first().map { it.id })

            val reloaded = InstallHistoryRepositoryImpl(file, json, maxEntries = 3)
            assertEquals(listOf("id-5", "id-4", "id-3"), reloaded.entries.first().map { it.id })
        }

    @Test
    fun clearEmptiesFlowAndDeletesFile() =
        runTest {
            val file = File(tempFolder.root, "install_history.json")
            val repo = InstallHistoryRepositoryImpl(file, json)
            repo.record(entry(1))
            assertTrue(file.exists())

            repo.clear()
            assertTrue(repo.entries.first().isEmpty())
            assertFalse(file.exists())
        }

    @Test
    fun corruptedFileDegradesGracefully() =
        runTest {
            val file = File(tempFolder.root, "install_history.json")
            file.writeText("{not valid json")

            val repo = InstallHistoryRepositoryImpl(file, json)
            assertTrue(repo.entries.first().isEmpty())

            repo.record(entry(7))
            assertEquals(listOf("id-7"), repo.entries.first().map { it.id })
        }

    @Test
    fun transientIoErrorDoesNotClobberDisk() =
        runTest {
            val dirInsteadOfFile = tempFolder.newFolder("history_as_dir")
            val repo = InstallHistoryRepositoryImpl(dirInsteadOfFile, json)
            assertTrue(repo.entries.first().isEmpty())

            repo.record(entry(1))
            assertEquals(listOf("id-1"), repo.entries.first().map { it.id })
            assertTrue(dirInsteadOfFile.isDirectory)
        }

    @Test
    fun concurrentRecordsCoalesceDiskWritesWithoutBlockingReaders() =
        runBlocking {
            val file = File(tempFolder.root, "install_history.json")
            val writeCount = AtomicInteger(0)
            val firstWriteEntered = CompletableDeferred<Unit>()
            val releaseFirstWrite = CompletableDeferred<Unit>()
            val repo =
                InstallHistoryRepositoryImpl(file, json) { write ->
                    if (writeCount.incrementAndGet() == 1) {
                        firstWriteEntered.complete(Unit)
                        releaseFirstWrite.await()
                    }
                    write()
                }

            val first = async(start = CoroutineStart.UNDISPATCHED) { repo.record(entry(1)) }
            firstWriteEntered.await()

            val rest = (2..5).map { idx -> async(start = CoroutineStart.UNDISPATCHED) { repo.record(entry(idx)) } }

            // Readers observe all in-memory updates immediately without waiting for the in-flight disk write.
            assertEquals(listOf("id-5", "id-4", "id-3", "id-2", "id-1"), repo.entries.first().map { it.id })

            releaseFirstWrite.complete(Unit)
            first.await()
            rest.awaitAll()

            assertEquals(2, writeCount.get())
            val reloaded = InstallHistoryRepositoryImpl(file, json)
            assertEquals(listOf("id-5", "id-4", "id-3", "id-2", "id-1"), reloaded.entries.first().map { it.id })
        }

    @Test
    fun clearDuringInFlightRecordDeletesFileCleanly() =
        runBlocking {
            val file = File(tempFolder.root, "install_history.json")
            val writeEntered = CompletableDeferred<Unit>()
            val releaseWrite = CompletableDeferred<Unit>()
            val repo =
                InstallHistoryRepositoryImpl(file, json) { write ->
                    withContext(NonCancellable) {
                        writeEntered.complete(Unit)
                        releaseWrite.await()
                        write()
                    }
                }

            val recordJob = async(start = CoroutineStart.UNDISPATCHED) { repo.record(entry(1)) }
            writeEntered.await()

            val clearJob = async(start = CoroutineStart.UNDISPATCHED) { repo.clear() }
            assertTrue(repo.entries.first().isEmpty())

            releaseWrite.complete(Unit)
            recordJob.await()
            clearJob.await()

            assertFalse(file.exists())
            assertTrue(InstallHistoryRepositoryImpl(file, json).entries.first().isEmpty())
        }
}
