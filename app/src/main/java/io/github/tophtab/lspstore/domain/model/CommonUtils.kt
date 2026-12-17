package io.github.tophtab.lspstore.domain.model

import java.security.MessageDigest
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Like [runCatching], but never swallows coroutine [CancellationException].
 * Use in `suspend` code instead of raw `runCatching`.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Throwable) {
    Result.failure(error)
}

/** Parses an ISO-8601 timestamp string into an [Instant], or null when blank/invalid. */
fun parseInstantOrNull(raw: String?): Instant? =
    raw?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** Normalizes version names for cross-source equality (LSPosed uses `_` where APKs use spaces). */
fun normalizeVersionName(name: String?): String =
    name.orEmpty().trim().replace(' ', '_')

private val HEX_CHARS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
)

/** Returns the lowercase hex SHA-256 digest of [input], truncated to [byteCount] bytes (default 32). */
fun sha256Hex(input: String, byteCount: Int = 32): String {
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
