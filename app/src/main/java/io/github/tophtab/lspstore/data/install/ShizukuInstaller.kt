package io.github.tophtab.lspstore.data.install

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import io.github.tophtab.lspstore.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

enum class ShizukuStatus {
    AVAILABLE,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
}

internal interface ShizukuBridge {
    fun pingBinder(): Boolean

    fun isPreV11(): Boolean

    fun checkSelfPermission(): Int

    fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener)

    fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener)

    fun requestPermission(requestCode: Int)

    fun bindUserService(
        packageName: String,
        connection: ServiceConnection,
    ): Any

    fun unbindUserService(
        handle: Any,
        connection: ServiceConnection,
        remove: Boolean,
    )

    fun asService(binder: IBinder): IShizukuInstallerService? = IShizukuInstallerService.Stub.asInterface(binder)

    fun isBinderAlive(service: IShizukuInstallerService): Boolean = service.asBinder().isBinderAlive
}

internal object DefaultShizukuBridge : ShizukuBridge {
    override fun pingBinder(): Boolean = Shizuku.pingBinder()

    override fun isPreV11(): Boolean = Shizuku.isPreV11()

    override fun checkSelfPermission(): Int = Shizuku.checkSelfPermission()

    override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        Shizuku.addRequestPermissionResultListener(listener)
    }

    override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        Shizuku.removeRequestPermissionResultListener(listener)
    }

    override fun requestPermission(requestCode: Int) {
        Shizuku.requestPermission(requestCode)
    }

    override fun bindUserService(
        packageName: String,
        connection: ServiceConnection,
    ): Any {
        val args =
            Shizuku
                .UserServiceArgs(ComponentName(packageName, ShizukuInstallerService::class.java.name))
                .daemon(false)
                .processNameSuffix("shizuku_installer")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)
        Shizuku.bindUserService(args, connection)
        return args
    }

    override fun unbindUserService(
        handle: Any,
        connection: ServiceConnection,
        remove: Boolean,
    ) {
        Shizuku.unbindUserService(handle as Shizuku.UserServiceArgs, connection, remove)
    }
}

class ShizukuInstaller internal constructor(
    private val packageName: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
    private val bindTimeoutMs: Long = BIND_TIMEOUT_MS,
    private val idleScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val bridge: ShizukuBridge = DefaultShizukuBridge,
) {
    private class PooledConnection(
        val handle: Any,
        val connection: ServiceConnection,
        val service: IShizukuInstallerService,
    ) {
        @Volatile
        var disconnected: Boolean = false
        val unbound = AtomicBoolean(false)
    }

    private val serviceMutex = Mutex()

    @Volatile
    private var cachedConnection: PooledConnection? = null
    private var idleJob: Job? = null

    suspend fun status(): ShizukuStatus =
        withContext(ioDispatcher) {
            val alive = runCatching { bridge.pingBinder() && !bridge.isPreV11() }.getOrDefault(false)
            if (!alive) return@withContext ShizukuStatus.NOT_RUNNING
            val granted =
                runCatching { bridge.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                    .getOrDefault(false)
            if (granted) ShizukuStatus.AVAILABLE else ShizukuStatus.PERMISSION_REQUIRED
        }

    suspend fun requestPermission(timeoutMs: Long = 30_000L): Boolean {
        val current = status()
        if (current == ShizukuStatus.AVAILABLE) return true
        if (current == ShizukuStatus.NOT_RUNNING) return false
        return withContext(ioDispatcher) {
            var listener: Shizuku.OnRequestPermissionResultListener? = null
            try {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { cont ->
                        val permListener =
                            object : Shizuku.OnRequestPermissionResultListener {
                                override fun onRequestPermissionResult(
                                    requestCode: Int,
                                    grantResult: Int,
                                ) {
                                    if (requestCode == REQUEST_CODE && cont.isActive) {
                                        cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                                    }
                                }
                            }
                        listener = permListener
                        bridge.addRequestPermissionResultListener(permListener)
                        runCatching {
                            bridge.requestPermission(REQUEST_CODE)
                        }.onFailure { error ->
                            logWarn("Failed to request Shizuku permission", error)
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                } ?: false
            } finally {
                listener?.let { registered ->
                    withContext(NonCancellable + ioDispatcher) {
                        runCatching { bridge.removeRequestPermissionResultListener(registered) }
                    }
                }
            }
        }
    }

    suspend fun install(
        file: File,
        userId: Int,
    ): Boolean {
        if (status() != ShizukuStatus.AVAILABLE) return false
        return withService { service ->
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val result = service.install(pfd, file.length(), userId)
                if (result == "OK") {
                    true
                } else {
                    logWarn("Shizuku install returned: $result")
                    false
                }
            }
        } ?: false
    }

    suspend fun uninstall(
        packageName: String,
        userId: Int,
    ): Boolean {
        if (status() != ShizukuStatus.AVAILABLE) return false
        return withService { service ->
            val result = service.uninstall(packageName, userId)
            if (result == "OK") {
                true
            } else {
                logWarn("Shizuku uninstall returned: $result")
                false
            }
        } ?: false
    }

    suspend fun closeShizukuSession() {
        serviceMutex.withLock {
            idleJob?.cancel()
            idleJob = null
            val current = cachedConnection
            cachedConnection = null
            if (current != null) {
                unbindQuietly(current)
            }
        }
    }

    private suspend fun <T> withService(block: (IShizukuInstallerService) -> T): T? =
        serviceMutex.withLock {
            idleJob?.cancel()
            idleJob = null
            try {
                for (attempt in 0..1) {
                    val pooled = getOrBindLocked() ?: return@withLock null
                    try {
                        return@withLock withContext(ioDispatcher) { block(pooled.service) }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (remote: RemoteException) {
                        logWarn("ShizukuInstallerService remote call failed (attempt ${attempt + 1})", remote)
                        if (cachedConnection === pooled) {
                            cachedConnection = null
                        }
                        unbindQuietly(pooled)
                        if (attempt == 1) return@withLock null
                    } catch (error: Throwable) {
                        logWarn("ShizukuInstallerService call failed", error)
                        return@withLock null
                    }
                }
                null
            } finally {
                val active = cachedConnection
                if (active != null) {
                    if (isAlive(active)) {
                        scheduleIdleUnbindLocked(active)
                    } else {
                        cachedConnection = null
                        unbindQuietly(active)
                    }
                }
            }
        }

    private suspend fun getOrBindLocked(): PooledConnection? {
        val existing = cachedConnection
        if (existing != null) {
            if (isAlive(existing)) return existing
            cachedConnection = null
            unbindQuietly(existing)
        }
        val bound = bindServiceOnIo() ?: return null
        cachedConnection = bound
        return bound
    }

    private suspend fun bindServiceOnIo(): PooledConnection? =
        withContext(ioDispatcher) {
            var activeHandle: Any? = null
            var activeConn: ServiceConnection? = null
            var pooledRef: PooledConnection? = null
            val disconnectedDuringBind = AtomicBoolean(false)
            try {
                val service =
                    withTimeoutOrNull(bindTimeoutMs) {
                        suspendCancellableCoroutine<IShizukuInstallerService?> { cont ->
                            val conn =
                                object : ServiceConnection {
                                    override fun onServiceConnected(
                                        name: ComponentName?,
                                        binder: IBinder?,
                                    ) {
                                        if (cont.isActive) {
                                            val stub = binder?.let(bridge::asService)
                                            cont.resume(stub)
                                        }
                                    }

                                    override fun onServiceDisconnected(name: ComponentName?) {
                                        if (cont.isActive) {
                                            cont.resume(null)
                                        } else {
                                            disconnectedDuringBind.set(true)
                                            pooledRef?.let { disconnectedPooled ->
                                                disconnectedPooled.disconnected = true
                                                idleScope.launch(ioDispatcher) {
                                                    invalidateDisconnected(disconnectedPooled)
                                                }
                                            }
                                        }
                                    }
                                }
                            activeConn = conn
                            runCatching {
                                activeHandle = bridge.bindUserService(packageName, conn)
                            }.onFailure { error ->
                                logWarn("Failed to bind ShizukuInstallerService", error)
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    }
                val handle = activeHandle
                val conn = activeConn
                if (service != null && handle != null && conn != null) {
                    val created = PooledConnection(handle, conn, service)
                    pooledRef = created
                    if (disconnectedDuringBind.get()) {
                        created.disconnected = true
                        pooledRef = null
                        null
                    } else {
                        created
                    }
                } else {
                    null
                }
            } finally {
                if (pooledRef == null) {
                    val handle = activeHandle
                    val conn = activeConn
                    if (handle != null && conn != null) {
                        withContext(NonCancellable + ioDispatcher) {
                            runCatching { bridge.unbindUserService(handle, conn, true) }
                        }
                    }
                }
            }
        }

    private suspend fun invalidateDisconnected(target: PooledConnection) {
        serviceMutex.withLock {
            if (cachedConnection === target) {
                cachedConnection = null
                idleJob?.cancel()
                idleJob = null
                unbindQuietly(target)
            }
        }
    }

    private fun scheduleIdleUnbindLocked(target: PooledConnection) {
        idleJob?.cancel()
        idleJob =
            idleScope.launch(ioDispatcher) {
                delay(idleTimeoutMs)
                serviceMutex.withLock {
                    if (cachedConnection === target) {
                        cachedConnection = null
                        idleJob = null
                        unbindQuietly(target)
                    }
                }
            }
    }

    private fun isAlive(pooled: PooledConnection): Boolean = !pooled.disconnected && runCatching { bridge.isBinderAlive(pooled.service) }.getOrDefault(false)

    private suspend fun unbindQuietly(pooled: PooledConnection) {
        if (!pooled.unbound.compareAndSet(false, true)) return
        withContext(NonCancellable + ioDispatcher) {
            runCatching { bridge.unbindUserService(pooled.handle, pooled.connection, true) }
        }
    }

    private fun logWarn(
        message: String,
        error: Throwable? = null,
    ) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    companion object {
        private const val TAG = "LspStoreShizuku"
        internal const val REQUEST_CODE = 1001
        internal const val BIND_TIMEOUT_MS = 15_000L
        internal const val IDLE_TIMEOUT_MS = 30_000L
    }
}
