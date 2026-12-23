package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class JsonWriterTest {
    @Test
    fun slashStaysAndNonAsciiIsRaw() {
        assertThat(JsonWriter.write("a/b")).isEqualTo("\"a/b\"")
        assertThat(JsonWriter.write("é😀")).isEqualTo("\"é😀\"")
    }

    @Test
    fun escapesLikeSwift() {
        assertThat(JsonWriter.write("\"\\\n\t\u0001"))
            .isEqualTo("\"\\\"\\\\\\n\\t\\u0001\"")
        assertThat(JsonWriter.write("\r\b\u000c")).isEqualTo("\"\\r\\b\\f\"")
    }

    @Test
    fun keysSortByUtf16CodeUnit() {
        assertThat(JsonWriter.write(mapOf("é" to "3", "a" to "2", "B" to "1")))
            .isEqualTo("{\"B\":\"1\",\"a\":\"2\",\"é\":\"3\"}")
        // U+1F600 (surrogates D83D) sorts before U+FF5E in UTF-16 order, unlike code points.
        assertThat(JsonWriter.write(mapOf("\uFF5E" to "x", "😀" to "y")))
            .isEqualTo("{\"😀\":\"y\",\"\uFF5E\":\"x\"}")
    }

    @Test
    fun listsAndNesting() {
        assertThat(JsonWriter.write(mapOf("l" to listOf(mapOf("k" to "v"), "s"))))
            .isEqualTo("{\"l\":[{\"k\":\"v\"},\"s\"]}")
    }
}
