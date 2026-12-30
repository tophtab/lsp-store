package io.github.tophtab.lspstore.data.repository

import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Ignore writes to other fields before decoding a potentially large payload. */
internal fun <T, R> Flow<Preferences>.decodedField(
    key: Preferences.Key<T>,
    decode: (T?) -> R,
): Flow<R> = map { it[key] }.distinctUntilChanged().map(decode)

internal fun decodeLines(raw: String?): List<String> = raw?.split('\n')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()

internal fun encodeLines(values: List<String>): String = values.joinToString("\n")

internal inline fun <V> decodeDelimitedMap(
    raw: String?,
    delimiter: Char,
    trimKey: Boolean = false,
    parseValue: (String) -> V?,
): Map<String, V> =
    raw
        ?.split('\n')
        ?.mapNotNull { line ->
            val index = line.indexOf(delimiter)
            if (index <= 0) return@mapNotNull null
            val key = line.substring(0, index).let { if (trimKey) it.trim() else it }
            if (key.isEmpty()) return@mapNotNull null
            val value = parseValue(line.substring(index + 1)) ?: return@mapNotNull null
            key to value
        }?.toMap()
        ?: emptyMap()

internal fun <V> encodeDelimitedMap(
    values: Map<String, V>,
    delimiter: Char,
    formatValue: (V) -> String = { it.toString() },
): String = values.entries.joinToString("\n") { "${it.key}$delimiter${formatValue(it.value)}" }
