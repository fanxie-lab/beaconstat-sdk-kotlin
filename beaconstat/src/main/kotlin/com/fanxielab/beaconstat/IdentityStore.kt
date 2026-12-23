package com.fanxielab.beaconstat

import org.json.JSONObject
import java.io.File

internal data class Identity(
    val installId: String,
    val installDetectedSent: Boolean,
    val lastVersionName: String?,
    val lastVersionCode: Long?,
    val previousSessionAt: String?,
    val optedOut: Boolean,
)

internal sealed class IdentityLoad {
    data class Found(val identity: Identity) : IdentityLoad()
    /** No file: a first run (or a wiped one). Safe to mint a new id. */
    object Missing : IdentityLoad()
    /** A file exists but cannot be trusted. Never mint over it; the run stays silent. */
    object Unreadable : IdentityLoad()
}

/**
 * `identity.json`: everything that must move together for a restored device to be "the same install".
 * The file may be restored from another device or an older/newer SDK, so reads are strict about types
 * (a wrong type makes the file Unreadable), tolerate missing optional fields, and ignore unknown ones.
 */
internal class IdentityStore(private val file: File) {
    fun load(): IdentityLoad {
        if (!file.exists()) return IdentityLoad.Missing
        val bytes = readOrNull(file) ?: return IdentityLoad.Unreadable
        return try {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            val installId = o.requiredOrNull("installId") as? String
            if (installId == null || installId.isBlank()) return IdentityLoad.Unreadable
            IdentityLoad.Found(
                Identity(
                    installId = installId,
                    installDetectedSent = o.optionalBoolean("installDetectedSent") ?: false,
                    lastVersionName = o.optionalString("lastVersionName"),
                    lastVersionCode = o.optionalLong("lastVersionCode"),
                    previousSessionAt = o.optionalString("previousSessionAt"),
                    optedOut = o.optionalBoolean("optedOut") ?: false,
                ),
            )
        } catch (_: Exception) {
            IdentityLoad.Unreadable
        }
    }

    fun save(identity: Identity): Boolean {
        val map = mutableMapOf<String, Any?>(
            "installId" to identity.installId,
            "installDetectedSent" to identity.installDetectedSent,
            "optedOut" to identity.optedOut,
        )
        identity.lastVersionName?.let { map["lastVersionName"] = it }
        identity.lastVersionCode?.let { map["lastVersionCode"] = it }
        identity.previousSessionAt?.let { map["previousSessionAt"] = it }
        return writeAtomically(file, JsonWriter.write(map).toByteArray(Charsets.UTF_8))
    }
}

private class WrongType : Exception()

private fun JSONObject.requiredOrNull(key: String): Any? = if (has(key) && !isNull(key)) get(key) else null

private fun JSONObject.optionalString(key: String): String? =
    when (val v = requiredOrNull(key)) {
        null -> null
        is String -> v
        else -> throw WrongType()
    }

private fun JSONObject.optionalBoolean(key: String): Boolean? =
    when (val v = requiredOrNull(key)) {
        null -> null
        is Boolean -> v
        else -> throw WrongType()
    }

private fun JSONObject.optionalLong(key: String): Long? =
    when (val v = requiredOrNull(key)) {
        null -> null
        is Int -> v.toLong()
        is Long -> v
        else -> throw WrongType()
    }
