package com.fanxielab.beaconstat

import org.json.JSONObject
import java.io.File

/** On-disk form of the queue: `{"events":[…],"version":1}`, written with [JsonWriter]. */
internal object QueueFile {
    /** Null when the file is absent (normal); throws nothing. `unreadable` is set when it exists but cannot be parsed. */
    class Loaded(val events: List<Event>, val unreadable: Boolean)

    fun load(file: File): Loaded {
        val bytes = readOrNull(file) ?: return Loaded(emptyList(), false)
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.getJSONArray("events")
            val out = ArrayList<Event>(arr.length())
            var bad = false
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i)?.let { Event.fromJsonObject(it) }
                if (e == null) bad = true else out.add(e)
            }
            Loaded(out, bad)
        } catch (_: Exception) {
            Loaded(emptyList(), true)
        }
    }

    fun save(file: File, events: List<Event>): Boolean {
        val json = "{\"events\":[" + events.joinToString(",") { it.toJson() } + "],\"version\":1}"
        return writeAtomically(file, json.toByteArray(Charsets.UTF_8))
    }
}
