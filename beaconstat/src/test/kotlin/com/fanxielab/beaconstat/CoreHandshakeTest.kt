package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Ports BeaconstatCoreHandshakeTests, BeaconstatCoreHandshakeRecoveryTests, BeaconstatCoreAppUpdatedTests. */
@RunWith(RobolectricTestRunner::class)
class CoreHandshakeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    @Test fun launchEventsAreSentInOneSignedBatchAfterTheHandshake() {
        h.configured()
        assertEquals(1, h.handshakes().size)
        val hs = h.handshakes().single().json
        assertEquals("production", hs.getString("environmentType"))
        assertEquals(fingerprint("com.example.app", h.identity().installId), hs.getString("fingerprint"))
        assertEquals("1.0", hs.getString("productVersion"))

        val batch = h.batches().single()
        assertEquals("/v1/events", batch.path)
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), batch.events().map { it.getString("name") })
        assertEquals(TOKEN, batch.headers["x-site-token"])
        assertEquals(PK, batch.headers["x-api-key"])
        val ts = batch.headers["x-timestamp"]!!
        assertEquals(Signer.sign(batch.body.toByteArray(), PK, SECRET, ts), batch.headers["x-signature"])
        assertTrue(batch.headers["x-idempotency-key"]!!.matches(Regex("[0-9a-f]{64}")))
        assertEquals(0, h.requests.indexOf(h.handshakes().single()))
        assertEquals(TOKEN, TokenStore(h.tokenFile).get())
    }

    @Test fun anOfflineColdLaunchKeepsTheLaunchEventsOnDisk() {
        h.handshakeResponse = { offline() }
        h.configured()
        assertTrue(h.batches().isEmpty())
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), h.queued().map { it.name })
    }

    @Test fun everyFlushTriggerRetriesAFailedHandshake() {
        h.handshakeResponse = { MockResponse().setResponseCode(503) }
        val core = h.configured(h.options { batchSize = 3 })
        assertEquals(1, h.handshakes().size)

        core.flush(); h.awaitIdle()
        assertEquals(2, h.handshakes().size)

        core.onNetworkAvailable(); h.awaitIdle()
        assertEquals(3, h.handshakes().size)

        core.track("a"); h.awaitIdle() // 3 pending (session, install, a) == batchSize
        assertEquals(4, h.handshakes().size)

        h.scheduler.advanceBy(30_000) // retry backoff and the periodic timer
        assertTrue(h.handshakes().size >= 5)

        h.handshakeResponse = { handshakeOk() }
        core.flush(); h.awaitIdle()
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected", "a"), h.sentNames())
        assertTrue(h.queued().isEmpty())
    }

    @Test fun aFailedHandshakeSchedulesABackoffRetryWithNoExternalTrigger() {
        var fail = true
        h.handshakeResponse = { if (fail) MockResponse().setResponseCode(500) else handshakeOk() }
        h.configured(h.options { flushInterval = 86_400 })
        fail = false
        h.scheduler.advanceBy(4_000) // attempt 1: 1..2 s with equal jitter
        assertEquals(2, h.handshakes().size)
        assertEquals(2, h.sentEvents().size)
    }

    @Test fun aPersistedSiteTokenKeepsTheSdkSendingWhenTheHandshakeFails() {
        TokenStore(h.tokenFile).set("bcs_tok_saved")
        h.handshakeResponse = { MockResponse().setResponseCode(503) }
        h.configured()
        val batch = h.batches().single()
        assertEquals("bcs_tok_saved", batch.headers["x-site-token"])
        assertEquals(2, batch.events().size)
    }

    @Test fun anUnreadableIdentityMakesTheRunSilentWithOneLogLine() {
        h.identityFile.parentFile!!.mkdirs()
        h.identityFile.writeText("{\"installId\":\"abc\",\"optedOut\":")
        val before = h.identityFile.readBytes()
        val core = h.configured()
        core.track("a"); core.flush(); core.onBackground(); core.onNetworkAvailable(); h.awaitIdle()
        h.scheduler.advanceBy(3_600_000)
        assertTrue(h.requests.isEmpty())
        assertArrayEquals(before, h.identityFile.readBytes())
        assertEquals(1, h.allLogs().count { it.contains("identity") })
        assertFalse(h.lifecycle.started)
    }

    /** Final review B4: a failed first save makes the run silent only until a later save succeeds. */
    @Test fun aRunSilencedByAFailedIdentitySaveRecoversWhenALaterSaveSucceeds() {
        val dir = h.identityFile.parentFile!!
        dir.parentFile!!.mkdirs()
        dir.writeText("not a directory") // identity.json cannot be written
        val core = h.configured()
        core.track("lost"); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
        assertTrue(h.warnings.any { it.contains("no durable install id") })

        dir.delete() // the disk recovers
        core.configure(PK, SECRET, h.options()); h.awaitIdle()
        core.track("kept"); core.flush(); h.awaitIdle()
        assertEquals(1, h.handshakes().size)
        assertTrue(h.sentNames().containsAll(listOf("_bcs.session_started", "_bcs.install_detected", "kept")))
        assertFalse(h.sentNames().contains("lost"))
        assertTrue(h.identityFile.isFile)
    }

    @Test fun aRunSilencedByAFailedIdentitySaveRecoversOnOptIn() {
        val dir = h.identityFile.parentFile!!
        dir.parentFile!!.mkdirs()
        dir.writeText("not a directory")
        val core = h.configured()
        assertTrue(h.requests.isEmpty())

        dir.delete()
        core.optIn(); h.awaitIdle()
        core.track("kept"); core.flush(); h.awaitIdle()
        assertTrue(h.sentNames().contains("kept"))
    }

    @Test fun anUnauthorizedHandshakeHaltsUntilConfigureRunsAgain() {
        h.handshakeResponse = { MockResponse().setResponseCode(401) }
        val core = h.configured()
        assertTrue(h.logs.contains("handshake unauthorized — halting until reconfigured"))
        core.flush(); core.onNetworkAvailable(); h.awaitIdle()
        h.scheduler.advanceBy(600_000)
        assertEquals(1, h.handshakes().size)

        h.handshakeResponse = { handshakeOk() }
        core.configure(PK, SECRET, h.options()); h.awaitIdle()
        assertEquals(2, h.handshakes().size)
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), h.sentNames())
    }

    @Test fun concurrentTriggersCollapseIntoOneHandshake() {
        h.handshakeResponse = { handshakeOk().setHeadersDelay(300, TimeUnit.MILLISECONDS) }
        val core = h.newCore()
        core.configure(PK, SECRET, h.options())
        repeat(5) { core.flush(); core.onNetworkAvailable() }
        h.awaitIdle()
        assertEquals(1, h.handshakes().size)
    }

    @Test fun installDetectedIsEmittedOnceAndNeverAgain() {
        h.configured()
        assertTrue(h.identity().installDetectedSent)
        h.requests.clear()
        h.configured(core = h.newCore()) // next launch, same files
        assertEquals(listOf("_bcs.session_started"), h.sentNames())
    }

    @Test fun aVersionChangeEmitsAppUpdatedNeverOnFirstInstall() {
        h.configured()
        assertFalse(h.sentNames().contains("_bcs.android.app_updated"))
        assertEquals("1.0", h.identity().lastVersionName)
        assertEquals(1L, h.identity().lastVersionCode)

        h.requests.clear()
        h.env["app.version"] = "1.1"; h.env["app.build"] = "7"
        h.configured(core = h.newCore())
        val updated = h.sentEvents().single { it.getString("name") == "_bcs.android.app_updated" }
        val p = updated.props()
        assertEquals("1.0", p["_bcs.android.previous_version"])
        assertEquals("1", p["_bcs.android.previous_build"])
        assertTrue(p.containsKey("_bcs.session.id"))
        assertEquals("1.1", h.identity().lastVersionName)

        h.requests.clear()
        h.configured(core = h.newCore()) // same version again: nothing
        assertFalse(h.sentNames().contains("_bcs.android.app_updated"))
    }

    @Test fun forceTestRoutesToTheDebugPathAndReportsDevelopment() {
        h.configured(h.options { testMode = TestMode.ForceTest })
        assertEquals("development", h.handshakes().single().json.getString("environmentType"))
        assertEquals("/v1/debug/events", h.batches().single().path)
    }

    @Test fun debuggableAutomaticRunRoutesToTest() {
        h.runContext = RunContext(isDebuggable = true, isEmulator = false, isPlayStore = false)
        h.configured()
        assertEquals("development", h.handshakes().single().json.getString("environmentType"))
        assertEquals("/v1/debug/events", h.batches().single().path)
    }

    /** Review Focus 4: a device clock 6 h behind is corrected by the handshake's serverTime. */
    @Test fun eventTimesUseTheServerSkewWhenTheDeviceClockIsHoursOff() {
        val server = Instant.parse(SERVER_TIME).toEpochMilli()
        h.wall = server - 6 * 3_600_000L
        val core = h.configured(h.options { batchSize = 1000 })
        h.wall += 1_500 // time passes on the device
        repeat(3) { core.track("after_handshake") }
        core.flush(); h.awaitIdle()
        val times = h.sentEvents().filter { it.getString("name") == "after_handshake" }.map { Instant.parse(it.getString("time")).toEpochMilli() }
        assertEquals(3, times.size)
        for (t in times) assertTrue("time $t not within 1 s of server time", abs(t - (server + 1_500)) <= 1_000)
        assertTrue(h.sentEvents().all { it.getString("time").matches(Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z")) })
    }

    @Test fun theHandshakeNeverRunsWithoutAConfigure() {
        val core = h.newCore()
        core.track("a"); core.flush(); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
    }
}
