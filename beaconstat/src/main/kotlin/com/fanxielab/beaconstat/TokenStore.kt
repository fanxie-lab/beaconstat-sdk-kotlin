package com.fanxielab.beaconstat

import android.content.Context
import java.io.File

/** Where the SDK keeps its files. Identity is backed up with the app; queue and token never are. */
internal object StoragePaths {
    fun identity(context: Context): File = File(context.filesDir, "beaconstat/identity.json")
    fun queue(context: Context): File = File(context.noBackupFilesDir, "beaconstat/queue.json")
    fun token(context: Context): File = File(context.noBackupFilesDir, "beaconstat/token")
}

/** The site token is a bearer credential: it is never logged, and one handshake replaces it. */
internal class TokenStore(private val file: File) {
    fun get(): String? =
        readOrNull(file)?.toString(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }

    fun set(token: String): Boolean = writeAtomically(file, token.toByteArray(Charsets.UTF_8))

    fun clear() {
        try {
            file.delete()
        } catch (_: Exception) {
        }
    }
}
