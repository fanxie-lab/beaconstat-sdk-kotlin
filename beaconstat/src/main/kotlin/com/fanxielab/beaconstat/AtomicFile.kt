package com.fanxielab.beaconstat

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Writes `bytes` to a temp file beside `file`, fsyncs, then renames over it. False on any failure. */
internal fun writeAtomically(file: File, bytes: ByteArray): Boolean {
    var tmp: File? = null
    return try {
        val dir = file.absoluteFile.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        tmp = File.createTempFile(file.name, ".tmp", dir)
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (_: Exception) {
        tmp?.delete()
        false
    }
}

/** The file's bytes, or null when it is missing or unreadable. */
internal fun readOrNull(file: File): ByteArray? = try {
    if (file.isFile) file.readBytes() else null
} catch (_: Exception) {
    null
}
