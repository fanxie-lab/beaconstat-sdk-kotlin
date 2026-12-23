package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Client half of the wire contract. The server half is
 * `apps/api/src/sdk/sdk.wire-contract.spec.ts`, which asserts the identical bytes,
 * hash and signature. Keep the two in sync by hand: if either side changes the
 * format, exactly one of the two tests goes red.
 */
class WireGoldenVectorTest {
    private val goldenBody =
        "{\"environment\":{\"device.os_version\":\"17.4\",\"device.platform\":\"ios\"," +
            "\"sdk.name\":\"beaconstat-swift\",\"sdk.version\":\"1.1.0\"}," +
            "\"events\":[{\"name\":\"_bcs.install_detected\"," +
            "\"properties\":{\"_bcs.session.id\":\"3f2504e0-4f89-11d3-9a0c-0305e82c3301\"}," +
            "\"time\":\"2026-04-19T10:30:00.000Z\"}," +
            "{\"name\":\"feature_used\"," +
            "\"properties\":{\"_bcs.session.id\":\"3f2504e0-4f89-11d3-9a0c-0305e82c3301\"," +
            "\"feature\":\"export\",\"format\":\"pdf\"}," +
            "\"time\":\"2026-04-19T10:30:01.250Z\"}]," +
            "\"productVersion\":\"1.5.0\"}"

    private val session = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
    private val batch = EventBatch(
        productVersion = "1.5.0",
        environment = mapOf(
            "device.os_version" to "17.4",
            "device.platform" to "ios",
            "sdk.name" to "beaconstat-swift",
            "sdk.version" to "1.1.0",
        ),
        events = listOf(
            Event("11111111-2222-4333-8444-555555555555", "_bcs.install_detected",
                "2026-04-19T10:30:00.000Z", mapOf("_bcs.session.id" to session)),
            Event("aaaaaaaa-2222-4333-8444-555555555555", "feature_used",
                "2026-04-19T10:30:01.250Z",
                mapOf("_bcs.session.id" to session, "feature" to "export", "format" to "pdf")),
        ),
    )

    @Test
    fun bodyIsByteExact() {
        val body = PayloadEncoder.encode(batch)
        assertThat(String(body, Charsets.UTF_8)).isEqualTo(goldenBody)
        assertThat(body.size).isEqualTo(459)
    }

    @Test
    fun hashAndSignatureMatchServer() {
        val body = PayloadEncoder.encode(batch)
        assertThat(Signer.sha256Hex(body))
            .isEqualTo("57871e0d1d11e72401cea0682e2cb29a585b73540ad596f9c870bcef1563af1a")
        assertThat(
            Signer.sign(
                body, "bcs_pub_abcdef0123456789",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                "2026-04-19T10:30:00.000Z",
            ),
        ).isEqualTo("3f05497822bfcf725495a0f3c4935d33d8e4043643e5075633bb34937208e6af")
    }

    @Test
    fun includeEventIdsPutsIdFirst() {
        val s = String(PayloadEncoder.encode(batch, includeEventIds = true), Charsets.UTF_8)
        assertThat(s).contains("{\"id\":\"11111111-2222-4333-8444-555555555555\",\"name\":\"_bcs.install_detected\"")
        assertThat(String(PayloadEncoder.encode(batch), Charsets.UTF_8)).doesNotContain("\"id\"")
    }

    @Test
    fun idempotencyKeyAndFingerprint() {
        assertThat(IdempotencyKey.forBatch(batch.events)).isEqualTo(
            Signer.sha256Hex("11111111-2222-4333-8444-555555555555\naaaaaaaa-2222-4333-8444-555555555555".toByteArray()),
        )
        assertThat(fingerprint("com.x", "abc")).isEqualTo(Signer.sha256Hex("com.x|abc".toByteArray()))
        assertThat(fingerprint("com.x", "abc")).hasLength(64)
    }
}
