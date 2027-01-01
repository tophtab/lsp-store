package io.github.tophtab.lspstore

import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.github.tophtab.lspstore.data.install.IShizukuInstallerService
import io.github.tophtab.lspstore.data.install.ShizukuBridge
import io.github.tophtab.lspstore.data.install.ShizukuInstaller
import io.github.tophtab.lspstore.data.install.ShizukuStatus
import io.github.tophtab.lspstore.data.install.runInstallProcess
import io.github.tophtab.lspstore.data.install.runUninstallProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.Shizuku
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class ShizukuInstallerTest {
    private class FakeService(
        var alive: Boolean = true,
        var onUninstall: (String, Int) -> String = { _, _ -> "OK" },
    ) : IShizukuInstallerService {
        var uninstallCalls: Int = 0

        override fun install(
            apkFd: ParcelFileDescriptor?,
            size: Long,
            userId: Int,
        ): String = "OK"

        override fun uninstall(
            packageName: String?,
            userId: Int,
        ): String {
            uninstallCalls++
            return onUninstall(packageName.orEmpty(), userId)
        }

        override fun destroy() {}

        override fun asBinder(): IBinder = dummyBinder()
    }

    private class FakeShizukuBridge(
        var ping: Boolean = true,
        var preV11: Boolean = false,
        var permission: Int = PackageManager.PERMISSION_GRANTED,
        var autoConnect: Boolean = true,
        var serviceFactory: (Int) -> FakeService = { FakeService() },
    ) : ShizukuBridge {
        val callThreads = CopyOnWriteArrayList<Pair<String, String>>()
        val listeners = CopyOnWriteArrayList<Shizuku.OnRequestPermissionResultListener>()
        val activeConnections = CopyOnWriteArrayList<ServiceConnection>()
        val unbindRemoves = CopyOnWriteArrayList<Boolean>()
        var bindCount: Int = 0
        var unbindCount: Int = 0
        var requestPermissionCount: Int = 0
        var onRequestPermissionCalled: (() -> Unit)? = null
        var onBindCalled: (() -> Unit)? = null

        private val servicesByBinder = mutableMapOf<IBinder, FakeService>()

        private fun record(name: String) {
            callThreads.add(name to Thread.currentThread().name)
        }

        override fun pingBinder(): Boolean {
            record("pingBinder")
            return ping
        }

        override fun isPreV11(): Boolean {
            record("isPreV11")
            return preV11
        }

        override fun checkSelfPermission(): Int {
            record("checkSelfPermission")
            return permission
        }

        override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            record("addPermissionListener")
            listeners.add(listener)
        }

        override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            record("removePermissionListener")
            listeners.remove(listener)
        }

        override fun requestPermission(requestCode: Int) {
            record("requestPermission")
            requestPermissionCount++
            onRequestPermissionCalled?.invoke()
        }

        override fun bindUserService(
            packageName: String,
            connection: ServiceConnection,
        ): Any {
            record("bindUserService")
            val index = ++bindCount
            activeConnections.add(connection)
            onBindCalled?.invoke()
            val handle = "handle-$index"
            if (autoConnect) {
                val binder = dummyBinder()
                val service = serviceFactory(index)
                servicesByBinder[binder] = service
                connection.onServiceConnected(null, binder)
            }
            return handle
        }

        override fun unbindUserService(
            handle: Any,
            connection: ServiceConnection,
            remove: Boolean,
        ) {
            record("unbindUserService")
            unbindCount++
            unbindRemoves.add(remove)
            activeConnections.remove(connection)
        }

        override fun asService(binder: IBinder): IShizukuInstallerService? = servicesByBinder[binder]

        override fun isBinderAlive(service: IShizukuInstallerService): Boolean = (service as? FakeService)?.alive ?: true
    }

    @Test
    fun statusAndPermissionAndBindRunOnIoDispatcher() {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "shizuku-io-test") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            runBlocking {
                val callerThread = Thread.currentThread().name
                val bridge = FakeShizukuBridge(permission = PackageManager.PERMISSION_DENIED)
                bridge.onRequestPermissionCalled = {
                    bridge.listeners.firstOrNull()?.onRequestPermissionResult(
                        ShizukuInstaller.REQUEST_CODE,
                        PackageManager.PERMISSION_GRANTED,
                    )
                    bridge.permission = PackageManager.PERMISSION_GRANTED
                }
                val installer =
                    ShizukuInstaller(
                        packageName = "io.github.tophtab.lspstore",
                        ioDispatcher = ioDispatcher,
                        idleTimeoutMs = 60_000L,
                        bridge = bridge,
                    )

                assertEquals(ShizukuStatus.PERMISSION_REQUIRED, installer.status())
                assertTrue(installer.requestPermission())
                assertTrue(installer.listenersEmpty(bridge))
                assertTrue(installer.uninstall("com.example.mod", userId = 0))
                installer.closeShizukuSession()

                assertTrue(bridge.callThreads.isNotEmpty())
                assertTrue(
                    "Expected all Shizuku IPC on shizuku-io-test, got: ${bridge.callThreads}",
                    bridge.callThreads.all { (_, thread) -> thread.startsWith("shizuku-io-test") && thread != callerThread },
                )
            }
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun cancellingPermissionRequestAndBindCleansUpOnIoDispatcher() {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "shizuku-io-cancel") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            runBlocking {
                val permRequested = CountDownLatch(1)
                val bindStarted = CountDownLatch(1)
                val bridge =
                    FakeShizukuBridge(
                        permission = PackageManager.PERMISSION_DENIED,
                        autoConnect = false,
                    ).apply {
                        onRequestPermissionCalled = { permRequested.countDown() }
                        onBindCalled = { bindStarted.countDown() }
                    }
                val installer =
                    ShizukuInstaller(
                        packageName = "io.github.tophtab.lspstore",
                        ioDispatcher = ioDispatcher,
                        bridge = bridge,
                    )

                val permJob = async(Dispatchers.Default) { installer.requestPermission(timeoutMs = 30_000L) }
                assertTrue(permRequested.await(5, TimeUnit.SECONDS))
                permJob.cancelAndJoin()
                assertTrue(bridge.listeners.isEmpty())

                bridge.permission = PackageManager.PERMISSION_GRANTED
                val bindJob = launch(Dispatchers.Default) { installer.uninstall("com.example.mod", userId = 0) }
                assertTrue(bindStarted.await(5, TimeUnit.SECONDS))
                bindJob.cancelAndJoin()

                assertEquals(1, bridge.unbindCount)
                assertEquals(listOf(true), bridge.unbindRemoves)
                assertTrue(
                    bridge.callThreads.all { (_, thread) -> thread.startsWith("shizuku-io-cancel") },
                )
            }
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun reusesConnectionAcrossConsecutiveOperationsAndUnbindsAfterIdleTimeout() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val bridge = FakeShizukuBridge()
            val installer =
                ShizukuInstaller(
                    packageName = "io.github.tophtab.lspstore",
                    ioDispatcher = ioDispatcher,
                    idleTimeoutMs = 30_000L,
                    idleScope = backgroundScope,
                    bridge = bridge,
                )

            repeat(5) { index ->
                assertTrue(installer.uninstall("com.example.mod$index", userId = 0))
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals("Connection should stay alive while active", 1, bridge.bindCount)
                assertEquals(0, bridge.unbindCount)
            }

            advanceTimeBy(19_999L)
            runCurrent()
            assertEquals(0, bridge.unbindCount)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(1, bridge.unbindCount)
            assertEquals(listOf(true), bridge.unbindRemoves)

            // Subsequent operation binds a fresh service.
            assertTrue(installer.uninstall("com.example.mod5", userId = 0))
            assertEquals(2, bridge.bindCount)
            installer.closeShizukuSession()
            assertEquals(2, bridge.unbindCount)
        }

    @Test
    fun reconnectsAfterServiceDisconnectedAndDeadObjectException() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val services = mutableListOf<FakeService>()
            val bridge =
                FakeShizukuBridge(
                    serviceFactory = { attempt ->
                        val svc =
                            FakeService(
                                onUninstall = { pkg, _ ->
                                    if (attempt == 2 && pkg == "com.example.dead") {
                                        throw allocateDeadObjectException()
                                    }
                                    "OK"
                                },
                            )
                        services.add(svc)
                        svc
                    },
                )
            val installer =
                ShizukuInstaller(
                    packageName = "io.github.tophtab.lspstore",
                    ioDispatcher = ioDispatcher,
                    idleTimeoutMs = 30_000L,
                    idleScope = backgroundScope,
                    bridge = bridge,
                )

            // 1. Initial bind
            assertTrue(installer.uninstall("com.example.one", userId = 0))
            assertEquals(1, bridge.bindCount)

            // 2. Simulate onServiceDisconnected -> next op rebinds cleanly
            bridge.activeConnections.first().onServiceDisconnected(null)
            runCurrent()
            assertEquals("callThreads=${bridge.callThreads}", 1, bridge.unbindCount)

            assertTrue(installer.uninstall("com.example.two", userId = 0))
            assertEquals(2, bridge.bindCount)

            // 3. Simulate DeadObjectException mid-call -> transparent reconnect once and succeed
            assertTrue(installer.uninstall("com.example.dead", userId = 0))
            assertEquals(3, bridge.bindCount)
            assertEquals(2, bridge.unbindCount)

            // 4. Simulate dead binder detected before call -> rebinds cleanly
            services.last().alive = false
            assertTrue(installer.uninstall("com.example.afterDeadBinder", userId = 0))
            assertEquals(4, bridge.bindCount)
            assertEquals(3, bridge.unbindCount)

            installer.closeShizukuSession()
            assertEquals(4, bridge.unbindCount)
        }

    @Test
    fun uninstallProcessEnforcesTimeoutWhenStdoutNeverCloses() {
        val startMs = System.currentTimeMillis()
        val result =
            runUninstallProcess(
                command = listOf("sh", "-c", "echo hanging; exec sleep 30"),
                timeoutMs = 200L,
            )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals("ERR:-1:pm uninstall timed out", result)
        assertTrue("Expected timeout well under 5s, took ${elapsedMs}ms", elapsedMs < 5_000L)
    }

    @Test
    fun installProcessEnforcesTimeoutWhenStdinWriteBlocks() {
        // 2 MiB exceeds Linux pipe capacity (~64 KiB), so writing to a non-reading child blocks stdin.
        val payload = ByteArray(2 * 1024 * 1024)
        val startMs = System.currentTimeMillis()
        val result =
            runInstallProcess(
                command = listOf("sh", "-c", "exec sleep 30"),
                input = ByteArrayInputStream(payload),
                timeoutMs = 200L,
            )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals("ERR:-1:pm install timed out", result)
        assertTrue("Expected timeout well under 5s, took ${elapsedMs}ms", elapsedMs < 5_000L)
    }

    @Test
    fun installAndUninstallProcessesReportSuccessFailureAndBoundOutput() {
        val okInstall =
            runInstallProcess(
                command = listOf("sh", "-c", "cat > /dev/null; echo Success"),
                input = ByteArrayInputStream("apk-bytes".toByteArray()),
                timeoutMs = 5_000L,
            )
        assertEquals("OK", okInstall)

        val failUninstall =
            runUninstallProcess(
                command = listOf("sh", "-c", "head -c 65536 /dev/zero | tr '\\0' 'x'; exit 1"),
                timeoutMs = 5_000L,
                maxOutputBytes = 128,
            )
        assertTrue(failUninstall.startsWith("ERR:1:"))
        assertEquals("ERR:1:".length + 128, failUninstall.length)
    }

    private fun ShizukuInstaller.listenersEmpty(bridge: FakeShizukuBridge): Boolean = bridge.listeners.isEmpty()

    companion object {
        private fun dummyBinder(): IBinder =
            Proxy.newProxyInstance(
                IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "isBinderAlive", "pingBinder" -> true
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> args?.firstOrNull() === proxy
                    "toString" -> "DummyBinder"
                    else -> null
                }
            } as IBinder

        private fun allocateDeadObjectException(): DeadObjectException =
            try {
                DeadObjectException()
            } catch (_: RuntimeException) {
                // android.jar JVM stubs throw "Stub!" in constructors; allocate without invoking constructor.
                val unsafeClass = Class.forName("sun.misc.Unsafe")
                val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
                val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
                allocateInstance.invoke(theUnsafe, DeadObjectException::class.java) as DeadObjectException
            }
    }
}
