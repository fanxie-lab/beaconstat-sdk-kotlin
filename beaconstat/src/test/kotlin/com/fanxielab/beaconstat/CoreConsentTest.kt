package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

/** Ports BeaconstatCoreConsentLifecycleTests and the opt-out cases of BeaconstatCoreSessionTests. */
@RunWith(RobolectricTestRunner::class)
class CoreConsentTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    @Test fun optOutPurgesTheQueueTokenAndIdentityButKeepsTheConsentRecord() {
        h.eventsResponse = { MockResponse().setResponseCode(503) }
        val core = h.configured()
        val oldId = h.identity().installId
        assertEquals(2, h.queued().size)
        assertEquals(TOKEN, TokenStore(h.tokenFile).get())

        core.optOut(); h.awaitIdle()
        assertTrue(h.queued().isEmpty())
        assertFalse(h.tokenFile.exists())
        val id = h.identity()
        assertTrue(id.optedOut)
        assertNotEquals(oldId, id.installId)
        assertFalse(id.installDetectedSent)
        assertNull(id.lastVersionName); assertNull(id.lastVersionCode); assertNull(id.previousSessionAt)
        assertTrue(h.logs.contains("opted out — purged queue and local identity, stopped timers, monitors and observers"))
        assertFalse(h.lifecycle.started || h.network.started)

        h.requests.clear()
        core.track("nope"); core.flush(); core.onBackground(); core.onNetworkAvailable(); h.awaitIdle()
        h.scheduler.advanceBy(3_600_000)
        assertTrue(h.requests.isEmpty())
        assertTrue(h.queued().isEmpty())
    }

    @Test fun isOptedOutChangesSynchronously() {
        val core = h.newCore()
        assertFalse(core.isOptedOut)
        core.optOut()
        assertTrue(core.isOptedOut)
        core.optIn()
        assertFalse(core.isOptedOut)
        h.awaitIdle()
    }

    @Test fun optInStartsAFreshInstall() {
        val core = h.configured()
        val oldFingerprint = h.handshakes().single().json.getString("fingerprint")
        core.optOut(); h.awaitIdle()
        h.requests.clear()
        core.optIn(); h.awaitIdle()
        assertFalse(h.identity().optedOut)
        assertNotEquals(oldFingerprint, h.handshakes().single().json.getString("fingerprint"))
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), h.sentNames())
        assertEquals("true", h.sentEvents().first().props()["_bcs.is_first_session"])
        assertTrue(h.lifecycle.started)
    }

    @Test fun anOptOutDuringASendDoesNotResurrectTheBatch() {
        h.eventsResponse = { MockResponse().setResponseCode(503).setHeadersDelay(300, TimeUnit.MILLISECONDS) }
        val core = h.newCore()
        core.configure(PK, SECRET, h.options())
        val deadline = System.currentTimeMillis() + 5_000
        while (h.batches().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5) // the batch is in flight
        core.optOut(); h.awaitIdle()
        assertTrue(h.queued().isEmpty())
        h.scheduler.advanceBy(3_600_000)
        assertEquals(1, h.batches().size)
    }

    @Test fun aPersistedOptOutIsHonouredOnTheNextLaunch() {
        IdentityStore(h.identityFile).save(Identity("id-1", true, "1.0", 1, null, optedOut = true))
        val core = h.configured()
        assertTrue(core.isOptedOut)
        core.track("a"); core.flush(); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
        assertTrue(h.logs.contains("opted out — configured, but collecting and sending nothing until optIn()"))
    }

    @Test fun configureWhileOptedOutPurgesAStaleQueueFile() {
        IdentityStore(h.identityFile).save(Identity("id-1", true, "1.0", 1, null, optedOut = true))
        QueueFile.save(h.queueFile, listOf(Event("e1", "stale", "2026-01-01T00:00:00.000Z", null)))
        h.configured()
        assertTrue(h.queued().isEmpty())
    }

    @Test fun optInBeforeConfigureCollectsNothingYet() {
        val core = h.newCore()
        core.optIn(); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
        h.configured(core = core)
        assertEquals(1, h.handshakes().size)
    }

    @Test fun optOutBeforeConfigureIsPersistedAndConfigureStaysSilent() {
        val core = h.newCore()
        core.optOut()
        h.configured(core = core)
        assertTrue(h.requests.isEmpty())
        assertTrue(h.identity().optedOut)
    }
}
