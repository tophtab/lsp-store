package io.github.tophtab.lspstore.domain.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Like [runCatching], but never swallows coroutine [CancellationException].
 * Use in `suspend` code instead of raw `runCatching`.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        Result.failure(error)
    }

/** Parses an ISO-8601 timestamp string into an [Instant], or null when blank/invalid. */
fun parseInstantOrNull(raw: String?): Instant? = raw?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** Returns a trimmed HTTP or HTTPS URL with a non-blank host, or null if invalid or disallowed. */
fun sanitizeHttpUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme ?: return null
    if (!scheme.equals("https", ignoreCase = true) && !scheme.equals("http", ignoreCase = true)) {
        return null
    }
    return trimmed.takeIf { !uri.host.isNullOrBlank() }
}

/** Normalizes version names for cross-source equality (LSPosed uses `_` where APKs use spaces). */
fun normalizeVersionName(name: String?): String = name.orEmpty().trim().replace(' ', '_')

private val HEX_CHARS =
    charArrayOf(
        '0',
        '1',
        '2',
        '3',
        '4',
        '5',
        '6',
        '7',
        '8',
        '9',
        'a',
        'b',
        'c',
        'd',
        'e',
        'f',
    )

/** Returns the lowercase hex SHA-256 digest of [input], truncated to [byteCount] bytes (default 32). */
fun sha256Hex(
    input: String,
    byteCount: Int = 32,
): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val count = byteCount.coerceIn(1, digest.size)
    val chars = CharArray(count * 2)
    for (i in 0 until count) {
        val value = digest[i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[value ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
    }
    return String(chars)
}

/** Each caller supplies its existing label for an empty or unknown size. */
internal fun formatByteSize(
    bytes: Long,
    emptyValue: String = "?",
    locale: Locale = Locale.getDefault(),
): String {
    if (bytes <= 0) return emptyValue
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1) {
        String.format(locale, "%.1f MB", mb)
    } else {
        String.format(locale, "%.0f KB", bytes / 1024.0)
    }
}

/** Alphabetical order for installed rows without an update (case-insensitive, package tie-break). */
fun List<InstalledModule>.sortedByLabel(): List<InstalledModule> =
    sortedWith(
        Comparator { left, right ->
            val byLabel = String.CASE_INSENSITIVE_ORDER.compare(left.label, right.label)
            if (byLabel != 0) byLabel else left.packageName.compareTo(right.packageName)
        },
    )

internal data class ProcessResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Runs [command] with merged stderr and a hard timeout, always destroying the
 * child process and closing its streams. When [logDirectory] is provided, stdout
 * is redirected to a temp file so verbose commands cannot deadlock on a full pipe.
 */
internal suspend fun runProcess(
    command: List<String>,
    timeoutMs: Long,
    logDirectory: File? = null,
): ProcessResult? =
    withContext(Dispatchers.IO) {
        var log: File? = null
        try {
            log = logDirectory?.let { File.createTempFile("proc-", ".log", it) }
            val builder = ProcessBuilder(command).redirectErrorStream(true)
            if (log != null) builder.redirectOutput(log)
            val process = builder.start()
            try {
                if (log != null) {
                    val finished = runInterruptible { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
                    if (!finished) return@withContext null
                    val exit = process.exitValue()
                    ProcessResult(exit, if (exit == 0) "" else log.readText())
                } else {
                    coroutineScope {
                        val outputJob =
                            async(Dispatchers.IO) {
                                runCatching { process.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
                            }
                        val finished = runInterruptible { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
                        if (!finished) {
                            process.destroyForcibly()
                            runCatching { process.inputStream.close() }
                            outputJob.cancel()
                            return@coroutineScope null
                        }
                        ProcessResult(process.exitValue(), outputJob.await())
                    }
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.outputStream.close() }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        } finally {
            log?.delete()
        }
    }
