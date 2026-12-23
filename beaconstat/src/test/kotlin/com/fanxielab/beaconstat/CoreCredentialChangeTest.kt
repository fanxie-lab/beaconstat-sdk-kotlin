package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private const val PK2 = "bcs_pub_fedcba9876543210"

/** A 401 that is not about the current credentials must not halt the run (final review B5 + I1). */
@RunWith(RobolectricTestRunner::class)
class CoreCredentialChangeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    private fun accepted() = MockResponse().setResponseCode(202).setBody("""{"eventsQueued":1}""")
    private fun unauthorized() = MockResponse().setResponseCode(401)

    /**
     * (a) A cached token, a device clock 6 h off and a version change at launch: the app_updated flush
     * must wait for the handshake that syncs server time, not go out with a stale timestamp, 401 and halt.
     */
    @Test fun aCachedTokenWithASkewedClockWaitsForTheHandshakeOnAVersionChange() {
        val serverNow = Instant.parse(SERVER_TIME).toEpochMilli()
        h.configured() // first launch stores the token and version 1.0
        assertEquals(TOKEN, TokenStore(h.tokenFile).get())
        h.requests.clear()

        h.wall = serverNow - 6 * 3_600_000L
        h.eventsResponse = { rec ->
            val ts = Instant.parse(rec.headers["x-timestamp"]!!).toEpochMilli()
            if (abs(ts - serverNow) > 300_000) unauthorized() else accepted()
        }
        h.env["app.version"] = "1.1"; h.env["app.build"] = "2"
        val core = h.configured(core = h.newCore())

        assertEquals(1, h.handshakes().size)
        assertEquals(0, h.requests.indexOf(h.handshakes().single()))
        assertTrue(h.sentNames().contains("_bcs.android.app_updated"))
        assertTrue(h.queued().isEmpty())
        assertFalse(h.logs.any { it.contains("unauthorized") })

        core.track("later"); core.flush(); h.awaitIdle()
        assertTrue(h.sentNames().contains("later"))
    }

    /** (b) A batch in flight under the old key 401s after a reconfigure with a new key: the new one is not halted. */
    @Test fun aStale401FromThePreviousKeyDoesNotHaltTheNewConfiguration() {
        val core = h.configured(h.options { batchSize = 1000 })
        h.requests.clear()
        h.eventsResponse = { rec ->
            if (rec.headers["x-api-key"] == PK) unauthorized().setHeadersDelay(300, TimeUnit.MILLISECONDS) else accepted()
        }
        core.track("a"); core.flush()
        core.configure(PK2, SECRET, h.options { batchSize = 1000 }) // while "a" is in flight under PK
        h.awaitIdle()

        val oldBatch = h.batches().first()
        assertEquals(PK, oldBatch.headers["x-api-key"])
        val resent = h.batches().last()
        assertEquals(PK2, resent.headers["x-api-key"])
        assertEquals(listOf("a"), resent.events().map { it.getString("name") })
        assertTrue(h.queued().isEmpty())
        assertFalse(h.logs.contains("unauthorized — requeueing and halting until reconfigured"))

        core.track("b"); core.flush(); h.awaitIdle()
        assertEquals(listOf("b"), h.batches().last().events().map { it.getString("name") })
    }

    /** (c) A configure while the previous configuration's handshake is in flight; that handshake then 401s. */
    @Test fun aConfigureDuringAnInFlightHandshakeIsNotHaltedByItsAnswer() {
        h.handshakeResponse = { unauthorized().setHeadersDelay(300, TimeUnit.MILLISECONDS) }
        val core = h.newCore()
        core.configure(PK, SECRET, h.options())
        Thread.sleep(100) // the PK handshake is on the wire
        h.handshakeResponse = { handshakeOk() }
        core.configure(PK2, SECRET, h.options())
        h.awaitIdle()

        assertEquals(listOf(PK, PK2), h.handshakes().map { it.headers["x-api-key"] })
        assertFalse(h.logs.contains("handshake unauthorized — halting until reconfigured"))
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), h.sentNames())
        assertTrue(h.batches().all { it.headers["x-api-key"] == PK2 })

        core.track("after"); core.flush(); h.awaitIdle()
        assertTrue(h.sentNames().contains("after"))
    }

    /** A new key starts from no token: the old key's token is cleared, not sent under the new key. */
    @Test fun aNewPublicKeyNeverSendsUnderTheOldKeysToken() {
        val core = h.configured(h.options { batchSize = 1000 })
        h.requests.clear()
        h.handshakeResponse = { MockResponse().setResponseCode(503) }
        core.track("a")
        core.configure(PK2, SECRET, h.options { batchSize = 1000 })
        h.awaitIdle()
        core.flush(); h.awaitIdle()

        assertNull(TokenStore(h.tokenFile).get())
        assertTrue(h.batches().isEmpty())
        assertTrue(h.queued().any { it.name == "a" })
    }

    /** The same key keeps its stored token across a reconfigure. */
    @Test fun theSameKeyKeepsItsTokenOnReconfigure() {
        val core = h.configured()
        h.handshakeResponse = { MockResponse().setResponseCode(503) }
        core.configure(PK, SECRET, h.options()); h.awaitIdle()
        assertEquals(TOKEN, TokenStore(h.tokenFile).get())
    }
}
