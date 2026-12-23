package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SignerTest {
    @Test
    fun sha256OfEmpty() {
        assertThat(Signer.sha256Hex(ByteArray(0)))
            .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    }

    @Test
    fun signatureIsLowercaseHex64() {
        val sig = Signer.sign("{}".toByteArray(), "pk", "secret", "2026-01-01T00:00:00.000Z")
        assertThat(sig).matches("[0-9a-f]{64}")
    }

    @Test
    fun eventJsonRoundTrips() {
        val e = Event("id-1", "n", "2026-04-19T10:30:00.000Z", mapOf("k" to "é\"/"))
        assertThat(Event.fromJson(e.toJson())).isEqualTo(e)
        val bare = Event("id-2", "n", "t", null)
        assertThat(Event.fromJson(bare.toJson())).isEqualTo(bare)
        assertThat(Event.fromJson("not json")).isNull()
    }

    @Test
    fun legacyEventWithoutIdGetsOne() {
        val e = Event.fromJson("{\"name\":\"n\",\"time\":\"t\"}")!!
        assertThat(e.id).matches("[0-9a-f-]{36}")
    }
}
