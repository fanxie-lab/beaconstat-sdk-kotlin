package com.fanxielab.beaconstat

/**
 * Client-side normalisation for USER event names and property keys (FX-578).
 *
 * The same rule runs on the server and in every SDK and is tested against
 * `_docs/sdk/events/normalisation-cases.json`. Reserved `_bcs.*` names are never
 * normalised. Lengths and orderings are UTF-16 code units, which is what Kotlin
 * `String` compares and measures natively.
 */
internal const val RESERVED_PREFIX: String = "_bcs."
internal const val MAX_NAME_LENGTH: Int = 100
internal const val MAX_VALUE_LENGTH: Int = 1024

internal sealed interface NameResult {
    data class Ok(val value: String) : NameResult

    /** `reason` is `invalid_characters`, `starts_with_digit`, `empty` or `too_long`. */
    data class Dropped(val reason: String) : NameResult
}

internal data class Rename(val from: String, val to: String)

internal data class KeyDrop(val key: String, val reason: String)

internal data class KeyMapResult(
    val values: Map<String, String>,
    val renamed: List<Rename>,
    val dropped: List<KeyDrop>,
)

private val boundaryRuns = Regex("([A-Z]+)([A-Z][a-z])")
private val boundaryCamel = Regex("([a-z0-9])([A-Z])")
private val repeatedUnderscores = Regex("_+")

/** JavaScript `String.prototype.trim` whitespace, so the SDK agrees with the server. */
private fun isJsWhitespace(c: Char): Boolean = when (c.code) {
    in 0x09..0x0D, 0x20, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
    else -> false
}

private fun trimJs(s: String): String {
    var start = 0
    var end = s.length
    while (start < end && isJsWhitespace(s[start])) start++
    while (end > start && isJsWhitespace(s[end - 1])) end--
    return s.substring(start, end)
}

/** `[A-Za-z0-9_\- .]` */
private fun isAllowedChar(c: Char): Boolean =
    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == ' ' || c == '.'

private fun normaliseSegment(seg: String): String {
    var s = boundaryRuns.replace(seg, "$1_$2")
    s = boundaryCamel.replace(s, "$1_$2")
    s = s.replace('-', '_').replace(' ', '_')
    s = s.lowercase()
    s = repeatedUnderscores.replace(s, "_")
    return s.removePrefix("_").removeSuffix("_")
}

internal fun normaliseName(raw: String): NameResult {
    val trimmed = trimJs(raw)
    if (!trimmed.all(::isAllowedChar)) return NameResult.Dropped("invalid_characters")
    val segments = trimmed.split('.').map(::normaliseSegment).filter { it.isNotEmpty() }
    if (segments.isEmpty()) return NameResult.Dropped("empty")
    if (segments.any { it[0] in '0'..'9' }) return NameResult.Dropped("starts_with_digit")
    val value = segments.joinToString(".")
    if (value.length > MAX_NAME_LENGTH) return NameResult.Dropped("too_long")
    return NameResult.Ok(value)
}

private val utf16Order: Comparator<String> = Comparator { a, b -> a.compareTo(b) } // String.compareTo is UTF-16 code-unit order

/**
 * Processing order (identical in every SDK): (1) drop keys invalid as written,
 * (2) normalise the rest, (3) resolve collisions by original-key order,
 * (4) cap by normalised-key order. `dropped` is sorted by original key and
 * `renamed` by `from`. Null values are skipped.
 */
internal fun normaliseKeyMap(
    input: Map<String, String?>,
    isReservedKeyAllowed: (String) -> Boolean,
    maxKeys: Int = 50,
): KeyMapResult {
    class Candidate(val original: String, val normalised: String, val value: String)

    val dropped = mutableListOf<KeyDrop>()
    val candidates = mutableListOf<Candidate>()
    for ((original, value) in input) {
        if (value == null) continue
        val reserved = original.startsWith(RESERVED_PREFIX)
        if (reserved && !isReservedKeyAllowed(original)) {
            dropped += KeyDrop(original, "reserved_key_not_allowed")
            continue
        }
        if (value.length > MAX_VALUE_LENGTH) {
            dropped += KeyDrop(original, "value_too_long")
            continue
        }
        if (reserved) {
            candidates += Candidate(original, original, value)
            continue
        }
        when (val name = normaliseName(original)) {
            is NameResult.Dropped -> dropped += KeyDrop(original, name.reason)
            is NameResult.Ok -> candidates += Candidate(original, name.value, value)
        }
    }

    // Collisions: the smallest original key wins.
    candidates.sortWith { a, b -> utf16Order.compare(a.original, b.original) }
    val winners = HashMap<String, Candidate>()
    for (c in candidates) {
        if (winners.containsKey(c.normalised)) {
            dropped += KeyDrop(c.original, "duplicate_after_normalising")
        } else {
            winners[c.normalised] = c
        }
    }

    // Cap, by normalised key order.
    val survivors = winners.values.sortedWith { a, b -> utf16Order.compare(a.normalised, b.normalised) }
    val kept = survivors.take(maxKeys)
    for (c in survivors.drop(maxKeys)) dropped += KeyDrop(c.original, "too_many_keys")

    dropped.sortWith { a, b -> utf16Order.compare(a.key, b.key) }
    val values = LinkedHashMap<String, String>()
    for (c in kept) values[c.normalised] = c.value
    val renamed = kept.filter { it.normalised != it.original }
        .map { Rename(it.original, it.normalised) }
        .sortedWith { a, b -> utf16Order.compare(a.from, b.from) }
    return KeyMapResult(values, renamed, dropped)
}

private const val SESSION_ID_KEY = "_bcs.session.id"

/**
 * The single table of reserved keys each SDK-emitted event may carry (Android
 * and universal keys). Mirrors the server's `isReservedKeyAllowedOnEvent`: an
 * event that is not in the table (every user event) allows only the universal
 * keys.
 */
private val reservedKeysByEvent: Map<String, Set<String>> = mapOf(
    "_bcs.install_detected" to setOf("_bcs.install.source"),
    "_bcs.session_started" to setOf("_bcs.is_first_session", "_bcs.previous_session_at"),
    "_bcs.android.app_updated" to setOf("_bcs.android.previous_version", "_bcs.android.previous_build"),
    "_bcs.android.app_backgrounded" to emptySet(),
    "_bcs.android.opened_from_link" to
        setOf("_bcs.android.entry_type", "_bcs.android.url_scheme", "_bcs.android.url_host"),
    "_bcs.android.opened_from_shortcut" to setOf("_bcs.android.shortcut_type"),
    "_bcs.android.opened_from_widget" to setOf("_bcs.android.widget_kind"),
    "_bcs.android.push_received" to setOf("_bcs.android.push_category", "_bcs.android.push_was_silent"),
    "_bcs.android.push_opened" to setOf("_bcs.android.push_category", "_bcs.android.push_action_id"),
)

internal fun isReservedKeyAllowedOnEvent(eventName: String, key: String): Boolean {
    if (key == SESSION_ID_KEY) return true
    return reservedKeysByEvent[eventName]?.contains(key) ?: false
}

/**
 * Host-supplied scalars bound for reserved `_bcs.android.*` dimensions (shortcut ids, widget kinds,
 * notification categories and action ids). Port of Swift's `ReservedValue`:
 *
 * 1. Cut at the first `:`, `/`, `?` or `#`, so a target encoded after the label never reaches the wire.
 * 2. Trim surrounding whitespace.
 * 3. Keep what is left only if it is a 1-64 character ASCII label of `A-Z a-z 0-9 . _ -`.
 *
 * Rejection drops the property, never the event. Not applied to `url_scheme`/`url_host`, which the SDK
 * derives itself from the `Uri`.
 */
internal object ReservedValue {
    const val MAX_LENGTH: Int = 64

    /** The reserved keys whose values come from the host and so pass through [sanitize]. */
    val HOST_SUPPLIED_KEYS: Set<String> = setOf(
        "_bcs.android.shortcut_type",
        "_bcs.android.widget_kind",
        "_bcs.android.push_category",
        "_bcs.android.push_action_id",
    )

    fun sanitize(raw: String): String? {
        val cut = raw.indexOfFirst { it == ':' || it == '/' || it == '?' || it == '#' }
        val label = (if (cut >= 0) raw.substring(0, cut) else raw).trim()
        if (label.isEmpty() || label.length > MAX_LENGTH || !label.all(::isLabelChar)) return null
        return label
    }

    private fun isLabelChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '-'
}
