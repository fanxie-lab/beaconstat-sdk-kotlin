package com.fanxielab.beaconstat

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes `bytes` to `<name>.tmp` beside `file`, fsyncs, then renames over it. False on any failure.
 * The temp path is fixed and overwritten by each write, so a process killed mid-write leaves at most
 * that one file behind, never a growing set of orphans. Callers serialise writes to the same file.
 */
internal fun writeAtomically(file: File, bytes: ByteArray): Boolean = writeAtomicallyOrError(file, bytes) == null

/** As [writeAtomically], but returns why the write failed (null on success). */
internal fun writeAtomicallyOrError(file: File, bytes: ByteArray): Exception? {
    var tmp: File? = null
    return try {
        val dir = file.absoluteFile.parentFile ?: return java.io.IOException("no parent directory")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return java.io.IOException("could not create ${dir.name}")
        tmp = File(dir, "${file.name}.tmp")
        FileOutputStream(tmp, false).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        null
    } catch (e: Exception) {
        tmp?.delete()
        e
    }
}

/** The file's bytes, or null when it is missing or unreadable. */
internal fun readOrNull(file: File): ByteArray? = try {
    if (file.isFile) file.readBytes() else null
} catch (_: Exception) {
    null
}
