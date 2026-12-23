package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeliveryStatusCodeTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun send(response: MockResponse, transport: Transport = Transport(server.url("/").toUrl())): Delivery {
        server.enqueue(response)
        return transport.sendBatch("{}".toByteArray(), "pk", "tok", "sig", "1", "idem", false)
    }

    private fun status(code: Int) = send(MockResponse().setResponseCode(code))

    @Test fun twoXxIsAccepted() {
        for (code in listOf(200, 201, 204, 299)) assertEquals("$code", code, (status(code) as Delivery.Accepted).status)
        val d = send(MockResponse().setResponseCode(202).setBody("""{"eventsQueued":1}""")) as Delivery.Accepted
        assertEquals(202, d.status)
        assertEquals(1, d.report!!.eventsQueued)
        assertEquals(
            "ingest answered 200 instead of 202 \u2014 treating the batch as accepted; check for a captive portal or a proxy",
            Transport.nonAcceptedStatusMessage(200),
        )
    }

    @Test fun nonReportTwoXxIsAcceptedWithoutReport() {
        val d = send(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html>portal</html>"))
        assertEquals(Delivery.Accepted(200, null), d)
        assertEquals(Delivery.Accepted(202, null), send(MockResponse().setResponseCode(202).setBody("<html>x</html>")))
    }

    @Test fun clientErrorsAreDropped() {
        for (code in listOf(400, 403, 404, 410, 422, 451)) assertEquals("$code", Delivery.Dropped(code), status(code))
    }

    @Test fun redirectsAreNotFollowedAndAreDropped() {
        for (code in listOf(301, 302, 307)) {
            val d = send(MockResponse().setResponseCode(code).setHeader("Location", server.url("/elsewhere").toString()))
            assertEquals("$code", Delivery.Dropped(code), d)
        }
        assertEquals(3, server.requestCount) // Location never followed
    }

    @Test fun informationalAndNonHttpStatusesClassify() {
        assertEquals(Delivery.Dropped(100), Transport.classify(100, "", null))
        assertEquals(Delivery.Retry(null), Transport.classify(-1, "", null))
        assertEquals(Delivery.Retry(null), Transport.classify(0, "", 5))
    }

    @Test fun payloadTooLargeShrinks() = assertEquals(Delivery.Shrink, status(413))
    @Test fun unauthorizedIsUnauthorized() = assertEquals(Delivery.Unauthorized, status(401))

    @Test fun retryableStatusesRetry() {
        for (code in listOf(408, 429, 500, 502, 503, 504)) assertEquals("$code", Delivery.Retry(null), status(code))
    }

    @Test fun retryAfterSecondsIsParsed() {
        val d = send(MockResponse().setResponseCode(429).setHeader("Retry-After", "42"))
        assertEquals(Delivery.Retry(42), d)
        assertEquals(Delivery.Retry(42), send(MockResponse().setResponseCode(503).setHeader("Retry-After", "42")))
    }

    @Test fun retryAfterIsClampedToNineHundredSeconds() {
        assertEquals(Delivery.Retry(900), send(MockResponse().setResponseCode(503).setHeader("Retry-After", "999999")))
    }

    @Test fun retryAfterHttpDateIsParsedRelativeToNow() {
        val transport = Transport(server.url("/").toUrl(), nowMillis = { 1_445_412_480_000L }) // Wed, 21 Oct 2015 07:28:00 GMT
        val d = send(MockResponse().setResponseCode(429).setHeader("Retry-After", "Wed, 21 Oct 2015 07:28:30 GMT"), transport)
        assertEquals(Delivery.Retry(30), d)
        val past = send(MockResponse().setResponseCode(429).setHeader("Retry-After", "Wed, 21 Oct 2015 07:00:00 GMT"), transport)
        assertEquals(Delivery.Retry(0), past)
    }

    @Test fun garbageRetryAfterIsIgnored() {
        assertEquals(Delivery.Retry(null), send(MockResponse().setResponseCode(429).setHeader("Retry-After", "soon")))
        assertEquals(Delivery.Retry(null), send(MockResponse().setResponseCode(429).setHeader("Retry-After", "NaN")))
    }

    @Test fun timeoutRetries() {
        val transport = Transport(server.url("/").toUrl(), readTimeoutMs = 200)
        val d = send(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE), transport)
        assertEquals(Delivery.Retry(null), d)
    }

    @Test fun connectionDropRetries() {
        assertEquals(Delivery.Retry(null), send(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)))
    }

    @Test fun unreachableHostRetries() {
        val url = server.url("/").toUrl()
        server.shutdown()
        assertNull((Transport(url).sendBatch("{}".toByteArray(), "pk", "t", "s", "1", "i", false) as Delivery.Retry).retryAfterSeconds)
    }

}
