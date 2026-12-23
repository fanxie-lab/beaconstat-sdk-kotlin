package com.fanxielab.beaconstat

import org.json.JSONObject
import java.io.File

/** On-disk form of the queue: `{"events":[…],"version":1}`, written with [JsonWriter]. */
internal object QueueFile {
    /** Null when the file is absent (normal); throws nothing. `unreadable` is set when it exists but cannot be parsed. */
    /**
     * `error` is set when the file exists but nothing in it could be used. `malformed` counts events
     * that were skipped while the rest of the file loaded.
     */
    class Loaded(val events: List<Event>, val bytes: Int = 0, val error: String? = null, val malformed: Int = 0) {
        val unreadable: Boolean get() = error != null
    }

    fun load(file: File): Loaded {
        val bytes = readOrNull(file) ?: return Loaded(emptyList())
        return try {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.getJSONArray("events")
            val out = ArrayList<Event>(arr.length())
            var bad = 0
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i)?.let { Event.fromJsonObject(it) }
                if (e == null) bad++ else out.add(e)
            }
            when {
                bad == 0 -> Loaded(out, bytes.size)
                out.isEmpty() -> Loaded(out, bytes.size, "malformed event in queue file", bad)
                else -> Loaded(out, bytes.size, malformed = bad)
            }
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
