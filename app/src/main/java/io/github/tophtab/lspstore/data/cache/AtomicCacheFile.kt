package io.github.tophtab.lspstore.data.cache

import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private fun defaultAtomicReplace(
    from: Path,
    to: Path,
) {
    try {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Same-directory staging keeps the old cache intact until the atomic rename. */
internal fun writeCacheAtomically(
    file: File,
    text: String,
    replace: (Path, Path) -> Unit = ::defaultAtomicReplace,
) = writeCacheAtomically(file, replace) { it.write(text.toByteArray(Charsets.UTF_8)) }

internal fun writeCacheAtomically(
    file: File,
    replace: (Path, Path) -> Unit = ::defaultAtomicReplace,
    write: (OutputStream) -> Unit,
) {
    val target = file.absoluteFile.toPath()
    Files.createDirectories(target.parent)
    val temporary = Files.createTempFile(target.parent, "${file.name}.", ".tmp")
    try {
        FileOutputStream(temporary.toFile()).use { output ->
            val buffered = BufferedOutputStream(output)
            write(buffered)
            buffered.flush()
            output.fd.sync()
        }
        replace(temporary, target)
    } finally {
        runCatching { Files.deleteIfExists(temporary) }
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal suspend fun <T> readJsonCache(
    file: File,
    json: Json,
    serializer: DeserializationStrategy<T>,
): T? =
    withContext(Dispatchers.IO) {
        runCatchingCancellable {
            if (!file.exists()) return@runCatchingCancellable null
            BufferedInputStream(FileInputStream(file)).use {
                json.decodeFromStream(serializer, it)
            }
        }.getOrNull()
    }

@OptIn(ExperimentalSerializationApi::class)
internal suspend fun <T> writeJsonCache(
    file: File,
    json: Json,
    serializer: SerializationStrategy<T>,
    value: T,
) {
    withContext(Dispatchers.IO) {
        runCatchingCancellable {
            writeCacheAtomically(file) { output ->
                json.encodeToStream(serializer, value, output)
            }
        }
    }
}
