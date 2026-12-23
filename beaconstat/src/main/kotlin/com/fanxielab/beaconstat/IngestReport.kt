package com.fanxielab.beaconstat

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * What the ingest endpoint says it did to a batch it accepted (202). `index` values refer to the
 * request's `events` array in wire order. Entries are decoded one by one, so a malformed one costs
 * only itself ([unreadableEntries]).
 */
internal data class IngestReport(
    val eventsQueued: Int,
    val rejections: List<Rejection>,
    val adjustments: List<Adjustment>,
    val adjustmentsTruncated: Int,
    val unreadableEntries: Int,
) {
    data class Rejection(val index: Int, val reason: String)

    data class Adjustment(
        /** Absent for environment adjustments, which belong to the whole batch. */
        val index: Int?,
        /** `"name"`, `"properties"` or `"environment"`. */
        val field: String,
        val key: String?,
        val from: String?,
        val to: String?,
        /** `"renamed"` for a rename, otherwise a drop code. */
        val reason: String,
    )

    companion object {
        /**
         * Null for an empty or non-JSON body (a portal's HTML, an older server). JSON that is not a
         * report object comes back as an empty report with `unreadableEntries == 1`.
         */
        fun parse(body: String): IngestReport? {
            if (body.isBlank()) return null
            val root = try {
                JSONTokener(body).nextValue()
            } catch (_: JSONException) {
                return null
            }
            // org.json is lenient: unquoted text such as `<html>` parses to a String, so only an
            // array counts as "JSON that is not a report".
            if (root is JSONArray) return IngestReport(0, emptyList(), emptyList(), 0, 1)
            if (root !is JSONObject) return null
            var unreadable = 0
            val rejections = lossyList(root, "rejections", ::rejection) { unreadable += it }
            val adjustments = lossyList(root, "adjustments", ::adjustment) { unreadable += it }
            return IngestReport(
                eventsQueued = (root.opt("eventsQueued") as? Int)?.coerceAtLeast(0) ?: 0,
                rejections = rejections,
                adjustments = adjustments,
                adjustmentsTruncated = (root.opt("adjustmentsTruncated") as? Int)?.coerceAtLeast(0) ?: 0,
                unreadableEntries = unreadable,
            )
        }

        private fun <T> lossyList(
            root: JSONObject,
            key: String,
            decode: (JSONObject) -> T?,
            skipped: (Int) -> Unit,
        ): List<T> {
            val raw = root.opt(key)
            if (raw == null || raw == JSONObject.NULL) return emptyList()
            if (raw !is JSONArray) {
                skipped(1) // present but not an array
                return emptyList()
            }
            val out = ArrayList<T>(raw.length())
            var bad = 0
            for (i in 0 until raw.length()) {
                val item = (raw.opt(i) as? JSONObject)?.let(decode)
                if (item == null) bad++ else out.add(item)
            }
            skipped(bad)
            return out
        }

        private fun rejection(o: JSONObject): Rejection? {
            val index = o.opt("index") as? Int ?: return null
            val reason = o.opt("reason") as? String ?: return null
            return Rejection(index, reason)
        }

        private fun adjustment(o: JSONObject): Adjustment? {
            val field = o.opt("field") as? String ?: return null
            val reason = o.opt("reason") as? String ?: return null
            val index = optionalInt(o, "index") ?: return null
            val key = optionalString(o, "key") ?: return null
            val from = optionalString(o, "from") ?: return null
            val to = optionalString(o, "to") ?: return null
            return Adjustment(index.value, field, key.value, from.value, to.value, reason)
        }

        /** Wraps an optional value so "absent" (Present(null)) differs from "wrong type" (null). */
        private class Present<T>(val value: T?)

        private fun optionalString(o: JSONObject, name: String): Present<String>? {
            val v = o.opt(name)
            return when {
                v == null || v == JSONObject.NULL -> Present(null)
                v is String -> Present(v)
                else -> null
            }
        }

        private fun optionalInt(o: JSONObject, name: String): Present<Int>? {
            val v = o.opt(name)
            return when {
                v == null || v == JSONObject.NULL -> Present(null)
                v is Int -> Present(v)
                else -> null
            }
        }
    }
}
