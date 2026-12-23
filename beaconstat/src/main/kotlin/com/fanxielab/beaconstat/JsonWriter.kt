package com.fanxielab.beaconstat

/**
 * Minimal deterministic JSON writer for maps, lists and strings: keys sorted by
 * UTF-16 code unit, `/` not escaped, non-ASCII written raw. Escapes `"`, `\` and
 * control characters like Swift's `JSONEncoder`. Does not use `org.json`.
 */
internal object JsonWriter {
    fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(sb: StringBuilder, value: Any?) {
        when (value) {
            is String -> appendString(sb, value)
            is Boolean -> sb.append(value)
            is Int, is Long -> sb.append(value.toString())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for (key in value.keys.map { it as String }.sorted()) {
                    if (!first) sb.append(',')
                    first = false
                    appendString(sb, key)
                    sb.append(':')
                    append(sb, value[key])
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                value.forEachIndexed { i, v ->
                    if (i > 0) sb.append(',')
                    append(sb, v)
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException("unsupported JSON value: ${value?.javaClass}")
        }
    }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\b' -> sb.append("\\b")
                c == '\u000c' -> sb.append("\\f")
                c < ' ' -> sb.append("\\u00").append(HEX[c.code shr 4]).append(HEX[c.code and 0xF])
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    private const val HEX = "0123456789abcdef"
}
