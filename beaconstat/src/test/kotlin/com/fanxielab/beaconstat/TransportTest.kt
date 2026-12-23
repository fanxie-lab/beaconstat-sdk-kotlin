package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TransportTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: Transport

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        transport = Transport(server.url("/").toUrl())
    }
    @After fun tearDown() { server.shutdown() }

    @Test fun handshakePostsSortedJsonWithApiKey() {
        server.enqueue(MockResponse().setBody("""{"siteToken":"st","serverTime":"2026-01-01T00:00:00.000Z"}"""))
        val result = transport.handshake("pk_1", "fp", "1.2.3", "production")
        assertEquals(HandshakeResponse("st", "2026-01-01T00:00:00.000Z"), result.getOrThrow())
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/handshake", req.path)
        assertEquals("pk_1", req.getHeader("x-api-key"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals("""{"environmentType":"production","fingerprint":"fp","productVersion":"1.2.3"}""", req.body.readUtf8())
    }

    @Test fun handshakeFailuresAreFailedResults() {
        for (code in listOf(400, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val failure = transport.handshake("pk", "f", "v", "production").exceptionOrNull()
            assertEquals(code, (failure as HandshakeFailure.Other).status)
        }
        server.enqueue(MockResponse().setBody("not json"))
        assertTrue(transport.handshake("pk", "f", "v", "production").isFailure)
        server.enqueue(MockResponse().setBody("""{"siteToken":"x"}"""))
        assertTrue(transport.handshake("pk", "f", "v", "production").isFailure)
    }

    @Test fun handshake401IsUnauthorized() {
        server.enqueue(MockResponse().setResponseCode(401))
        val failure = transport.handshake("pk", "f", "v", "production").exceptionOrNull()
        assertTrue(failure is HandshakeFailure.Unauthorized)
    }

    @Test fun handshakeIoErrorIsOtherWithoutStatus() {
        val t = Transport(server.url("/").toUrl())
        server.shutdown()
        val failure = t.handshake("pk", "f", "v", "production").exceptionOrNull() as HandshakeFailure.Other
        assertEquals(null, failure.status)
        assertTrue(failure.cause != null)
    }

    @Test fun batchGoesToEventsWithAllHeadersAndExactBytes() {
        server.enqueue(MockResponse().setResponseCode(202))
        val body = "{\"events\":[{\"n\":\"é/\"}]}".toByteArray(Charsets.UTF_8)
        transport.sendBatch(body, "pk", "tok", "sigsig", "1700000000", "idem-1", false)
        val req = server.takeRequest()
        assertEquals("/v1/events", req.path)
        assertEquals("pk", req.getHeader("x-api-key"))
        assertEquals("tok", req.getHeader("x-site-token"))
        assertEquals("sigsig", req.getHeader("x-signature"))
        assertEquals("1700000000", req.getHeader("x-timestamp"))
        assertEquals("idem-1", req.getHeader("x-idempotency-key"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
        assertArrayEquals(body, req.body.readByteArray())
    }

    @Test fun testRunsGoToDebugEvents() {
        server.enqueue(MockResponse().setResponseCode(202))
        transport.sendBatch("{}".toByteArray(), "pk", "t", "s", "1", "i", true)
        assertEquals("/v1/debug/events", server.takeRequest().path)
    }

    @Test fun baseUrlWithTrailingSlashAndPathIsHandled() {
        val t = Transport(java.net.URL(server.url("/").toString() + "prefix/"))
        server.enqueue(MockResponse().setResponseCode(202))
        t.sendBatch("{}".toByteArray(), "pk", "t", "s", "1", "i", false)
        assertEquals("/prefix/v1/events", server.takeRequest().path)
    }

}
