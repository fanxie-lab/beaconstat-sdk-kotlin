package com.fanxielab.beaconstat

import org.json.JSONObject
import java.io.File

/** On-disk form of the queue: `{"events":[…],"version":1}`, written with [JsonWriter]. */
internal object QueueFile {
    /** Null when the file is absent (normal); throws nothing. `unreadable` is set when it exists but cannot be parsed. */
    class Loaded(val events: List<Event>, val bytes: Int = 0, val error: String? = null) {
        val unreadable: Boolean get() = error != null
    }

    fun load(file: File): Loaded {
        val bytes = readOrNull(file) ?: return Loaded(emptyList())
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.getJSONArray("events")
            val out = ArrayList<Event>(arr.length())
            var bad = false
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i)?.let { Event.fromJsonObject(it) }
                if (e == null) bad = true else out.add(e)
            }
            Loaded(out, bytes.size, if (bad) "malformed event in queue file" else null)
        } catch (e: Exception) {
            Loaded(emptyList(), bytes.size, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Null on success, else why the write failed. */
    fun save(file: File, events: List<Event>): Exception? {
        val json = "{\"events\":[" + events.joinToString(",") { it.toJson() } + "],\"version\":1}"
        return writeAtomicallyOrError(file, json.toByteArray(Charsets.UTF_8))
    }
}
