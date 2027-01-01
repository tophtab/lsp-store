package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

private const val INSTALL_TIMEOUT_SECONDS = 120L
private const val UNINSTALL_TIMEOUT_SECONDS = 60L
internal const val SHIZUKU_MAX_OUTPUT_BYTES = 16 * 1024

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
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { apkIn ->
                    runInstallProcess(command, apkIn)
                }
            }.getOrElse { error ->
                runCatching { Log.w(TAG, "Shizuku install failed", error) }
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
            val command = listOf("pm", "uninstall", "--user", userId.toString(), packageName)
            runUninstallProcess(command)
        }.getOrElse { error ->
            runCatching { Log.w(TAG, "Shizuku uninstall failed", error) }
            "ERR:-1:${error.message ?: error.javaClass.simpleName}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private companion object {
        const val TAG = "ShizukuInstallerSvc"
    }
}

private fun startBoundedOutputReader(
    process: Process,
    outputBuffer: ByteArrayOutputStream,
    maxOutputBytes: Int,
): Thread =
    Thread {
        runCatching {
            process.inputStream.use { input ->
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (outputBuffer.size() < maxOutputBytes) {
                        outputBuffer.write(buf, 0, minOf(n, maxOutputBytes - outputBuffer.size()))
                    }
                }
            }
        }
    }.apply {
        isDaemon = true
        start()
    }

internal fun runInstallProcess(
    command: List<String>,
    input: InputStream,
    timeoutMs: Long = TimeUnit.SECONDS.toMillis(INSTALL_TIMEOUT_SECONDS),
    maxOutputBytes: Int = SHIZUKU_MAX_OUTPUT_BYTES,
): String {
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    val process =
        ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
    val outputBuffer = ByteArrayOutputStream()
    val readerThread = startBoundedOutputReader(process, outputBuffer, maxOutputBytes)
    val done = CountDownLatch(1)
    val timedOut = AtomicBoolean(false)
    val watchdog =
        Thread {
            val completedInTime =
                try {
                    done.await(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    true
                }
            if (!completedInTime && timedOut.compareAndSet(false, true)) {
                process.destroyForcibly()
                runCatching { process.outputStream.close() }
                runCatching { process.inputStream.close() }
                runCatching { input.close() }
            }
        }.apply {
            isDaemon = true
            start()
        }
    try {
        try {
            input.use { apkIn ->
                process.outputStream.use { procOut ->
                    apkIn.copyTo(procOut, bufferSize = 64 * 1024)
                }
            }
        } catch (e: IOException) {
            // pm may close stdin early when rejecting the APK, or the watchdog may have aborted it.
            if (!timedOut.get()) {
                runCatching { Log.w("ShizukuInstallerSvc", "Stream to pm install interrupted: ${e.message}") }
            }
        }
        if (timedOut.get()) {
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
            readerThread.join(1_000L)
            return "ERR:-1:pm install timed out"
        }
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
        val finished = if (remainingMs > 0L) process.waitFor(remainingMs, TimeUnit.MILLISECONDS) else !process.isAlive
        if (!finished || timedOut.get()) {
            timedOut.set(true)
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
            readerThread.join(1_000L)
            return "ERR:-1:pm install timed out"
        }
        readerThread.join(2_000L)
        return formatPmResult(process.exitValue(), outputBuffer)
    } finally {
        done.countDown()
        watchdog.interrupt()
        if (process.isAlive) process.destroyForcibly()
        runCatching { input.close() }
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}

internal fun runUninstallProcess(
    command: List<String>,
    timeoutMs: Long = TimeUnit.SECONDS.toMillis(UNINSTALL_TIMEOUT_SECONDS),
    maxOutputBytes: Int = SHIZUKU_MAX_OUTPUT_BYTES,
): String {
    val process =
        ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
    val outputBuffer = ByteArrayOutputStream()
    val readerThread = startBoundedOutputReader(process, outputBuffer, maxOutputBytes)
    try {
        runCatching { process.outputStream.close() }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
            readerThread.join(1_000L)
            return "ERR:-1:pm uninstall timed out"
        }
        readerThread.join(2_000L)
        return formatPmResult(process.exitValue(), outputBuffer)
    } finally {
        if (process.isAlive) process.destroyForcibly()
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}

private fun formatPmResult(
    exitCode: Int,
    outputBuffer: ByteArrayOutputStream,
): String {
    val output = outputBuffer.toString(Charsets.UTF_8.name()).trim()
    return if (exitCode == 0 || output.lineSequence().any { it.trim().equals("Success", ignoreCase = true) }) {
        "OK"
    } else {
        "ERR:$exitCode:$output"
    }
}
