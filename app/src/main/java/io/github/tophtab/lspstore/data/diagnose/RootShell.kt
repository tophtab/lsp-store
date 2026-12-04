package io.github.tophtab.lspstore.data.diagnose

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Runs one shell script as root and returns its combined output, or null when su is missing/denied. */
internal object RootShell {
    suspend fun run(script: String, workDir: File, timeoutMs: Long = 90_000L): String? = withContext(Dispatchers.IO) {
        val out = File.createTempFile("doctor-", ".txt", workDir)
        try {
            val process = runCatching {
                ProcessBuilder("su")
                    .redirectErrorStream(true)
                    .redirectOutput(out)
                    .start()
            }.getOrNull() ?: return@withContext null
            try {
                process.outputStream.bufferedWriter().use { w ->
                    w.write(script)
                    w.write("\nexit\n")
                }
                val finished = runInterruptible { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
                if (!finished) return@withContext out.readText().ifBlank { null }
                val text = out.readText()
                if (process.exitValue() != 0 && !text.contains("@@END")) null else text
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } catch (_: Exception) {
            null
        } finally {
            out.delete()
        }
    }
}
