package io.github.tophtab.lspstore.data.cache

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private fun defaultAtomicReplace(from: Path, to: Path) {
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
