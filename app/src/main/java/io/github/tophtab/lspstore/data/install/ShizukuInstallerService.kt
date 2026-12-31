package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in Shizuku's privileged shell/root process.
 *
 * Streams the APK over stdin (`pm install -S`) so the remote process never
 * needs direct filesystem access to LSP Store's private cache directory.
 */
class ShizukuInstallerService : IShizukuInstallerService.Stub {
    constructor() : super()

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : super()

    override fun install(
        apkFd: ParcelFileDescriptor?,
        size: Long,
        userId: Int,
    ): String {
        if (apkFd == null) return "ERR:-1:Missing APK file descriptor"
        if (size <= 0L) {
            runCatching { apkFd.close() }
            return "ERR:-1:Invalid APK size: $size"
        }
        return apkFd.use { pfd ->
            runCatching {
                val command = listOf("pm", "install", "-r", "-d", "-S", size.toString(), "--user", userId.toString())
                val process =
                    ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .start()
                val outputBuffer = ByteArrayOutputStream()
                val readerThread =
                    Thread {
                        runCatching {
                            process.inputStream.use { input ->
                                val buf = ByteArray(8 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    if (outputBuffer.size() < MAX_OUTPUT_BYTES) {
                                        outputBuffer.write(buf, 0, minOf(n, MAX_OUTPUT_BYTES - outputBuffer.size()))
                                    }
                                }
                            }
                        }
                    }.apply {
                        isDaemon = true
                        start()
                    }
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { apkIn ->
                        process.outputStream.use { procOut ->
                            apkIn.copyTo(procOut, bufferSize = 64 * 1024)
                        }
                    }
                } catch (e: IOException) {
                    // pm may close stdin early when rejecting the APK; wait for its error output below.
                    Log.w(TAG, "Stream to pm install interrupted: ${e.message}")
                }
                val finished = process.waitFor(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    readerThread.join(1_000L)
                    return@use "ERR:-1:pm install timed out"
                }
                readerThread.join(2_000L)
                val output = outputBuffer.toString(Charsets.UTF_8.name()).trim()
                val exitCode = process.exitValue()
                if (exitCode == 0 || output.lineSequence().any { it.trim().equals("Success", ignoreCase = true) }) {
                    "OK"
                } else {
                    "ERR:$exitCode:$output"
                }
            }.getOrElse { error ->
                Log.w(TAG, "Shizuku install failed", error)
                "ERR:-1:${error.message ?: error.javaClass.simpleName}"
            }
        }
    }

    override fun uninstall(
        packageName: String?,
        userId: Int,
    ): String {
        if (packageName.isNullOrBlank()) return "ERR:-1:Missing package name"
        return runCatching {
            val process =
                ProcessBuilder("pm", "uninstall", "--user", userId.toString(), packageName)
                    .redirectErrorStream(true)
                    .start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            val finished = process.waitFor(UNINSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return "ERR:-1:pm uninstall timed out"
            }
            val exitCode = process.exitValue()
            if (exitCode == 0 || output.lineSequence().any { it.trim().equals("Success", ignoreCase = true) }) {
                "OK"
            } else {
                "ERR:$exitCode:$output"
            }
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku uninstall failed", error)
            "ERR:-1:${error.message ?: error.javaClass.simpleName}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private companion object {
        const val TAG = "ShizukuInstallerSvc"
        const val INSTALL_TIMEOUT_SECONDS = 120L
        const val UNINSTALL_TIMEOUT_SECONDS = 60L
        const val MAX_OUTPUT_BYTES = 16 * 1024
    }
}
