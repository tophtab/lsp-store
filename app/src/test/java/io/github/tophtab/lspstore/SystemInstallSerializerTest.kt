package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.ApkExportStore
import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.install.DownloadManager
import io.github.tophtab.lspstore.data.install.InstallForegroundState
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.install.installWithSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SystemInstallSerializerTest {
    @Test
    fun onlyTheMatchingHolderAndTaskIdReleaseTheSlot() =
        runTest {
            val serializer = SystemInstallSerializer()
            serializer.awaitFreeAndMarkPending("com.example.a", taskId = "old")
            serializer.markCompleted("com.example.b", taskId = "old")
            assertTrue(serializer.isHeldBy("com.example.a"))

            serializer.markCompleted("com.example.a", taskId = "old")
            assertFalse(serializer.isHeldBy("com.example.a"))

            serializer.awaitFreeAndMarkPending("com.example.a", taskId = "new")
            serializer.markCompleted("com.example.a", taskId = "old")
            assertTrue(serializer.isHeldBy("com.example.a"))
            serializer.markCompleted("com.example.a", taskId = "new")
            assertFalse(serializer.isHeldBy("com.example.a"))
        }

    @Test
    fun nextHolderWaitsAndTimeoutCasNeverClobbersFreshHolder() =
        runBlocking {
            val serializer = SystemInstallSerializer()
            serializer.awaitFreeAndMarkPending("pkg.a", timeoutMs = 1_000L, taskId = "t1")
            val waiter =
                async(Dispatchers.Default) {
                    serializer.awaitFreeAndMarkPending("pkg.c", timeoutMs = 40L, taskId = "t3")
                }
            delay(20)
            assertTrue(serializer.isHeldBy("pkg.a"))
            serializer.markCompleted("pkg.a", taskId = "t1")
            withTimeout(2_000L) { waiter.await() }
            assertTrue(serializer.isHeldBy("pkg.c"))
            serializer.markCompleted("pkg.c", taskId = "t3")
            assertFalse(serializer.isHeldBy("pkg.c"))
        }

    @Test
    fun interactiveInstallWaitsUntilStoreResumes() =
        runBlocking {
            val state = InstallForegroundState()
            var continued = false
            val waiting =
                async {
                    state.awaitResumed()
                    continued = true
                }
            yield()
            assertFalse(continued)
            state.setResumed(true)
            waiting.await()
            assertTrue(continued)
            state.setResumed(false)
            val again = async { state.awaitResumed() }
            yield()
            assertFalse(again.isCompleted)
            again.cancel()
        }

    @Test
    fun installWithSlotFallbackAndForegroundGating() =
        runBlocking {
            // Fallback cleanup runs before awaiting foreground, without holding the slot.
            val events = mutableListOf<String>()
            val foreground = InstallForegroundState()
            val serializer = SystemInstallSerializer()
            val driver =
                FakeApkDriver(onInstall = { _, mode, _ ->
                    events += if (mode.isPrivileged) "root" else "ui"
                    if (mode.isPrivileged) InstallOutcome.Failure("su failed") else InstallOutcome.DelegatedToSystem
                }).apply {
                    onAwaitForeground = {
                        events += "awaitForeground"
                        foreground.awaitResumed()
                    }
                }
            val waiting =
                async {
                    installWithSlot(
                        driver,
                        serializer,
                        File("unused.apk"),
                        "com.example.mod",
                        installMode = io.github.tophtab.lspstore.domain.model.InstallMode.ROOT,
                        allowUi = true,
                        taskId = "task-1",
                        beforeInstall = { events += "beforeInstall" },
                        onRootFallback = { events += "onRootFallback" },
                    )
                }
            yield()
            assertFalse(serializer.isHeldBy("com.example.mod"))
            assertFalse(waiting.isCompleted)
            foreground.setResumed(true)
            assertEquals(InstallOutcome.DelegatedToSystem, waiting.await())
            assertTrue(serializer.isHeldBy("com.example.mod"))
            assertEquals(listOf("beforeInstall", "root", "onRootFallback", "awaitForeground", "beforeInstall", "ui"), events)

            // Pausing while queued does not hold slot or launch next installer.
            val fg2 = InstallForegroundState().apply { setResumed(true) }
            val ser2 = SystemInstallSerializer()
            ser2.awaitFreeAndMarkPending("previous.package")
            var handedOff = false
            val d2 =
                object : io.github.tophtab.lspstore.data.install.ApkInstallDriver {
                    override val canLaunchUi: Boolean get() = fg2.isResumed

                    override suspend fun install(
                        file: File,
                        installMode: io.github.tophtab.lspstore.domain.model.InstallMode,
                        allowUi: Boolean,
                    ): InstallOutcome {
                        handedOff = true
                        return InstallOutcome.DelegatedToSystem
                    }

                    override suspend fun invalidateDownload(asset: io.github.tophtab.lspstore.domain.model.ReleaseAsset) {}

                    override suspend fun awaitForeground() {
                        fg2.awaitResumed()
                    }
                }
            val q =
                async {
                    installWithSlot(
                        d2,
                        ser2,
                        File("unused.apk"),
                        "com.example.next",
                        installMode = io.github.tophtab.lspstore.domain.model.InstallMode.SYSTEM,
                        allowUi = true,
                    )
                }
            yield()
            fg2.setResumed(false)
            ser2.markCompleted("previous.package")
            yield()
            assertFalse(handedOff)
            assertFalse(ser2.isHeldBy("com.example.next"))
            fg2.setResumed(true)
            assertEquals(InstallOutcome.DelegatedToSystem, q.await())
            assertTrue(handedOff)
        }

    @Test
    fun injectedForegroundStateIsSharedWithApkInstallerWithoutEagerDownloadSetup() {
        val foreground = InstallForegroundState()
        foreground.setResumed(true)
        assertTrue(foreground.isResumed)

        val context = allocateRecordingContext()
        var okHttpProviderCalls = 0
        val exporter = ApkExportStore(context, location = { "" }, retentionWeeks = { -1 })
        val downloadManager =
            DownloadManager(
                context = context,
                exporter = exporter,
                baseOkHttpClient = {
                    okHttpProviderCalls++
                    OkHttpClient()
                },
            )
        val installer = ApkInstaller(context, downloadManager, foreground)

        assertSame(foreground, installer.foregroundState)
        assertTrue(installer.canLaunchUi)
        foreground.setResumed(false)
        assertFalse(installer.canLaunchUi)
        assertFalse(installer.foregroundState.isResumed)
        assertEquals(0, okHttpProviderCalls)
        assertEquals(0, context.cacheDirCalls)
    }
}
