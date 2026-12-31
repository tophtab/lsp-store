package io.github.tophtab.lspstore.data.install

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import io.github.tophtab.lspstore.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.coroutines.resume

enum class ShizukuStatus {
    AVAILABLE,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
}

class ShizukuInstaller(
    context: Context,
) {
    private val context: Context = context.applicationContext

    fun status(): ShizukuStatus {
        val alive = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        if (!alive) return ShizukuStatus.NOT_RUNNING
        val granted =
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)
        return if (granted) ShizukuStatus.AVAILABLE else ShizukuStatus.PERMISSION_REQUIRED
    }

    suspend fun requestPermission(timeoutMs: Long = 30_000L): Boolean {
        val current = status()
        if (current == ShizukuStatus.AVAILABLE) return true
        if (current == ShizukuStatus.NOT_RUNNING) return false
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener =
                    object : Shizuku.OnRequestPermissionResultListener {
                        override fun onRequestPermissionResult(
                            requestCode: Int,
                            grantResult: Int,
                        ) {
                            if (requestCode == REQUEST_CODE) {
                                runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                                if (cont.isActive) {
                                    cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                                }
                            }
                        }
                    }
                Shizuku.addRequestPermissionResultListener(listener)
                cont.invokeOnCancellation {
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                }
                runCatching {
                    Shizuku.requestPermission(REQUEST_CODE)
                }.onFailure { error ->
                    Log.w(TAG, "Failed to request Shizuku permission", error)
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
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
                    Log.w(TAG, "Shizuku install returned: $result")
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
                Log.w(TAG, "Shizuku uninstall returned: $result")
                false
            }
        } ?: false
    }

    private suspend fun <T> withService(block: (IShizukuInstallerService) -> T): T? {
        val args =
            Shizuku
                .UserServiceArgs(ComponentName(context.packageName, ShizukuInstallerService::class.java.name))
                .daemon(false)
                .processNameSuffix("shizuku_installer")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)

        var activeConnection: ServiceConnection? = null
        return try {
            val service =
                withTimeoutOrNull(BIND_TIMEOUT_MS) {
                    suspendCancellableCoroutine<IShizukuInstallerService?> { cont ->
                        val conn =
                            object : ServiceConnection {
                                override fun onServiceConnected(
                                    name: ComponentName?,
                                    binder: IBinder?,
                                ) {
                                    if (cont.isActive) {
                                        val stub = binder?.let(IShizukuInstallerService.Stub::asInterface)
                                        cont.resume(stub)
                                    }
                                }

                                override fun onServiceDisconnected(name: ComponentName?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            }
                        activeConnection = conn
                        runCatching {
                            Shizuku.bindUserService(args, conn)
                        }.onFailure { error ->
                            Log.w(TAG, "Failed to bind ShizukuInstallerService", error)
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                } ?: return null

            withContext(Dispatchers.IO) {
                runCatching { block(service) }
                    .onFailure { Log.w(TAG, "ShizukuInstallerService call failed", it) }
                    .getOrNull()
            }
        } finally {
            activeConnection?.let { conn ->
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
        }
    }

    private companion object {
        const val TAG = "LspStoreShizuku"
        const val REQUEST_CODE = 1001
        const val BIND_TIMEOUT_MS = 15_000L
    }
}
