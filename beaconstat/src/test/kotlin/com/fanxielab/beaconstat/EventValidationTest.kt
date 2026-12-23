package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EventValidationTest {
    private fun run(value: String) = normaliseKeyMap(mapOf("a" to value), { false })

    @Test
    fun utf16Length() {
        assertThat(run("é".repeat(1024)).values).containsKey("a")
        val over = run("é".repeat(1025))
        assertThat(over.values).isEmpty()
        assertThat(over.dropped).containsExactly(KeyDrop("a", "value_too_long"))
        // 512 astral characters = 1024 UTF-16 units: kept; 513 = 1026: dropped.
        assertThat(run("😀".repeat(512)).values).containsKey("a")
        assertThat(run("😀".repeat(513)).dropped).containsExactly(KeyDrop("a", "value_too_long"))
    }

    @Test
    fun nullValuesAreSkipped() {
        val r = normaliseKeyMap(mapOf("a" to null, "b" to "x"), { false })
        assertThat(r.values).containsExactly("b", "x")
        assertThat(r.dropped).isEmpty()
    }

    @Test
    fun droppedKeysSortByUtf16CodeUnits() {
        val r = normaliseKeyMap(mapOf("\uFF5E" to "x", "\uD83D\uDE00" to "y"), { false })
        assertThat(r.dropped.map { it.key }).containsExactly("\uD83D\uDE00", "\uFF5E").inOrder()
    }

    @Test
    fun reservedKeysPerEvent() {
        assertThat(isReservedKeyAllowedOnEvent("anything", "_bcs.session.id")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("user_event", "_bcs.android.push_category")).isFalse()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.install_detected", "_bcs.install.source")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.session_started", "_bcs.is_first_session")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.session_started", "_bcs.previous_session_at")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.app_updated", "_bcs.android.previous_build")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.app_backgrounded", "_bcs.android.previous_build")).isFalse()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.opened_from_link", "_bcs.android.url_host")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.opened_from_widget", "_bcs.android.widget_kind")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.push_opened", "_bcs.android.push_action_id")).isTrue()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.push_opened", "_bcs.android.push_was_silent")).isFalse()
        assertThat(isReservedKeyAllowedOnEvent("_bcs.android.push_received", "_bcs.android.push_was_silent")).isTrue()
    }
}
