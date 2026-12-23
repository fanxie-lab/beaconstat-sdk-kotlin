package com.fanxielab.beaconstat

import org.json.JSONObject
import java.util.UUID

/** One tracked event. `id` is a lowercased UUID minted once and carried through the queue. */
internal data class Event(
    val id: String,
    val name: String,
    val time: String,
    val properties: Map<String, String>?,
) {
    companion object
}

/** The `/v1/events` request body. */
internal data class EventBatch(
    val productVersion: String,
    val environment: Map<String, String>,
    val events: List<Event>,
)

/** Byte-stable JSON. Encode once; sign and send the same bytes. */
internal object PayloadEncoder {
    /** `includeEventIds` puts each event's `id` in the body; off by default, as in Swift. */
    fun encode(batch: EventBatch, includeEventIds: Boolean = false): ByteArray {
        val events = batch.events.map { e ->
            val m = LinkedHashMap<String, Any>()
            if (includeEventIds) m["id"] = e.id
            m["name"] = e.name
            m["time"] = e.time
            if (!e.properties.isNullOrEmpty()) m["properties"] = e.properties
            m
        }
        val root = mapOf(
            "productVersion" to batch.productVersion,
            "environment" to batch.environment,
            "events" to events,
        )
        return JsonWriter.write(root).toByteArray(Charsets.UTF_8)
    }
}

/** Per-batch idempotency key: sha256 hex of the event ids joined by newlines. */
internal object IdempotencyKey {
    fun forBatch(events: List<Event>): String =
        Signer.sha256Hex(events.joinToString("\n") { it.id }.toByteArray(Charsets.UTF_8))
}

/** Queue-file form of an event (always includes `id`). */
internal fun Event.toJson(): String {
    val m = LinkedHashMap<String, Any>()
    m["id"] = id
    m["name"] = name
    m["time"] = time
    if (!properties.isNullOrEmpty()) m["properties"] = properties
    return JsonWriter.write(m)
}

/** Parses a queue-file event; null when malformed. A missing `id` (older file) gets a fresh one. */
internal fun Event.Companion.fromJson(json: String): Event? = try {
    val o = JSONObject(json)
    val props = o.optJSONObject("properties")?.let { p ->
        p.keys().asSequence().associateWith { p.getString(it) }
    }
    Event(
        id = if (o.has("id")) o.getString("id") else UUID.randomUUID().toString().lowercase(),
        name = o.getString("name"),
        time = o.getString("time"),
        properties = if (props.isNullOrEmpty()) null else props,
    )
} catch (_: Exception) {
    null
}
