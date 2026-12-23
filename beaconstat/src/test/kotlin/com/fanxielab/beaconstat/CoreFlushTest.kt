package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Ports BeaconstatCoreFlushTests and HeadOfLineBlockingTests. */
@RunWith(RobolectricTestRunner::class)
class CoreFlushTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    private fun names(r: Recorded) = r.events().map { it.getString("name") }

    @Test fun flushesWhenThePendingCountReachesBatchSize() {
        val core = h.configured(h.options { batchSize = 5 })
        h.requests.clear()
        repeat(4) { core.track("e$it") }
        h.awaitIdle()
        assertTrue(h.batches().isEmpty())
        core.track("e4"); h.awaitIdle()
        assertEquals(listOf("e0", "e1", "e2", "e3", "e4"), names(h.batches().single()))
    }

    @Test fun flushesOnThePeriodicTimer() {
        val core = h.configured(h.options { flushInterval = 60 })
        h.requests.clear()
        core.track("timed"); h.awaitIdle()
        h.scheduler.advanceBy(59_000)
        assertTrue(h.batches().isEmpty())
        h.scheduler.advanceBy(1_000)
        assertEquals(listOf("timed"), names(h.batches().single()))
        core.track("timed2"); h.awaitIdle()
        h.scheduler.advanceBy(60_000) // the timer repeats
        assertEquals(listOf("timed2"), names(h.batches()[1]))
    }

    @Test fun installAndUpdateEventsFlushImmediately() {
        h.configured(h.options { batchSize = 1000; flushInterval = 86_400 })
        assertTrue(h.sentNames().contains("_bcs.install_detected"))
        h.requests.clear()
        h.env["app.version"] = "2.0"
        h.configured(h.options { batchSize = 1000; flushInterval = 86_400 }, h.newCore())
        assertTrue(h.sentNames().contains("_bcs.android.app_updated"))
    }

    @Test fun theDrainLoopSendsTheNextBatchAfterA202() {
        h.handshakeResponse = { MockResponse().setResponseCode(503) }
        val core = h.configured(h.options { batchSize = 1000; maxQueuedEvents = 1000 })
        repeat(150) { core.track("bulk") }
        h.awaitIdle()
        h.handshakeResponse = { handshakeOk() }
        core.flush(); h.awaitIdle()
        assertEquals(listOf(100, 52), h.batches().map { it.events().size })
        assertTrue(h.queued().isEmpty())
    }

    @Test fun a413HalvesTheByteBudgetAndRetriesTheSameEvents() {
        var first = true
        h.eventsResponse = { if (first) { first = false; MockResponse().setResponseCode(413) } else MockResponse().setResponseCode(202) }
        h.configured()
        val envBytes = JsonWriter.write(h.env + mapOf("device.orientation" to "portrait")).toByteArray().size
        val halved = (80 * 1024 - envBytes) / 2
        assertTrue(h.logs.contains("batch too large (413) — halving the budget to $halved bytes and retrying the same events in smaller pieces"))
        assertEquals(2, h.queued().size)
        h.scheduler.advanceBy(5_000)
        assertEquals(2, h.batches().size)
        assertEquals(names(h.batches()[0]), names(h.batches()[1]))
        assertTrue(h.queued().isEmpty())
    }

    @Test fun a413OnASingleEventDropsItRatherThanLooping() {
        h.eventsResponse = { MockResponse().setResponseCode(413) }
        val core = h.configured()
        h.scheduler.advanceBy(600_000)
        h.requests.clear()
        core.track("x"); core.flush(); h.awaitIdle()
        h.scheduler.advanceBy(600_000)
        assertTrue(h.queued().isEmpty())
        assertTrue(h.logs.any { it.contains("cannot be made smaller") && it.endsWith("(reason: batch_rejected)") })
    }

    @Test fun a401RequeuesAndHaltsUntilConfigure() {
        var status = 401
        h.eventsResponse = { MockResponse().setResponseCode(status) }
        val core = h.configured()
        assertTrue(h.logs.contains("unauthorized — requeueing and halting until reconfigured"))
        assertEquals(2, h.queued().size)
        core.flush(); core.onNetworkAvailable(); h.awaitIdle()
        h.scheduler.advanceBy(600_000)
        assertEquals(1, h.batches().size)

        status = 202
        core.configure(PK, SECRET, h.options()); h.awaitIdle()
        assertEquals(names(h.batches()[0]), names(h.batches().last()))
        assertTrue(h.queued().isEmpty())
    }

    @Test fun aNonRetryable4xxDropsThePoisonBatch() {
        var status = 400
        h.eventsResponse = { MockResponse().setResponseCode(status) }
        val core = h.configured()
        assertTrue(h.logs.contains("batch was rejected and retrying cannot help — dropping it rather than blocking every event behind it (reason: batch_rejected)"))
        assertTrue(h.queued().isEmpty())
        status = 202
        core.track("next"); core.flush(); h.awaitIdle()
        assertEquals(listOf("next"), names(h.batches().last()))
    }

    @Test fun anUnexpected3xxIsDroppedWithItsOwnReason() {
        h.eventsResponse = { MockResponse().setResponseCode(302) }
        h.configured()
        assertTrue(h.logs.contains("batch got an unexpected status (302) — dropping it rather than blocking every event behind it (reason: unexpected_status)"))
        assertTrue(h.queued().isEmpty())
    }

    @Test fun serverErrorsKeepTheEventsAndRetryWithBackoff() {
        var status = 503
        h.eventsResponse = { MockResponse().setResponseCode(status) }
        h.configured()
        assertEquals(2, h.queued().size)
        assertEquals(listOf(1_500L), h.scheduler.pendingDelays().filter { it < 30_000 })
        status = 202
        h.scheduler.advanceBy(2_000)
        assertTrue(h.queued().isEmpty())
    }

    @Test fun aSpentRoundSchedulesTheNextOneJitteredAndCappedByFlushInterval() {
        h.eventsResponse = { MockResponse().setResponseCode(503) }
        h.configured(h.options { maxRetries = 1; flushInterval = 60 })
        h.scheduler.advanceBy(1_500) // the one retry
        assertEquals(2, h.batches().size)
        assertTrue(h.logs.contains("retries exhausted with 2 event(s) queued — trying again in 45s rather than waiting for the periodic flush"))
        assertTrue(h.scheduler.pendingDelays().contains(45_000L))
    }

    @Test fun aSpentRoundUsesTheFiveMinuteBaseWhenFlushIntervalIsLonger() {
        h.eventsResponse = { MockResponse().setResponseCode(503) }
        h.configured(h.options { maxRetries = 1; flushInterval = 14_400 })
        h.scheduler.advanceBy(1_500)
        assertTrue(h.scheduler.pendingDelays().contains(225_000L)) // 150 s + 0.5 * 150 s
    }

    @Test fun theIngestReportIsLoggedInSwiftFormats() {
        h.eventsResponse = {
            MockResponse().setResponseCode(202).setBody(
                """{"eventsQueued":1,"rejections":[{"index":0,"reason":"time_out_of_range"},{"index":9,"reason":"invalid_event"},{"index":"x"}],
                "adjustments":[
                  {"index":1,"field":"name","from":"Bad Name","to":"bad_name","reason":"renamed"},
                  {"index":1,"field":"name","reason":"too_long"},
                  {"index":1,"field":"properties","key":"weird key!","reason":"invalid_characters"},
                  {"index":1,"field":"properties","from":"camelKey","to":"camel_key","reason":"renamed"},
                  {"field":"environment","key":"_bcs.x","reason":"reserved_key_not_allowed"},
                  {"field":"environment","from":"Env","to":"env","reason":"renamed"},
                  {"index":0,"field":"other","reason":"why"}],
                "adjustmentsTruncated":3}""",
            )
        }
        h.configured()
        val expected = listOf(
            "could not read 1 entries of the ingest report",
            "server dropped event \"_bcs.session_started\": time_out_of_range",
            "server dropped event \"#9\": invalid_event",
            "server renamed event \"Bad Name\" → \"bad_name\"",
            "server dropped event \"_bcs.install_detected\": too_long",
            "server dropped property \"weird key!\" on \"_bcs.install_detected\": invalid_characters",
            "server renamed property \"camelKey\" → \"camel_key\" on \"_bcs.install_detected\"",
            "server dropped environment key \"_bcs.x\": reserved_key_not_allowed",
            "server renamed environment key \"Env\" → \"env\"",
            "server adjusted other: why",
            "ingest report truncated: 3 more adjustments not shown",
        )
        val start = h.logs.indexOf(expected.first())
        assertTrue("report lines missing: ${h.logs}", start >= 0)
        assertEquals(expected, h.logs.subList(start, start + expected.size))
        assertTrue(h.queued().isEmpty())
    }

    @Test fun anUntruncatedReportSaysNothingAboutTruncation() {
        h.eventsResponse = { MockResponse().setResponseCode(202).setBody("""{"eventsQueued":2,"adjustmentsTruncated":0}""") }
        h.configured()
        assertFalse(h.logs.any { it.startsWith("ingest report truncated") || it.startsWith("could not read") })
    }

    @Test fun aNon202SuccessIsAcknowledgedWithAWarningLine() {
        h.eventsResponse = { MockResponse().setResponseCode(200).setBody("<html>portal</html>") }
        h.configured()
        assertTrue(h.logs.contains(Transport.nonAcceptedStatusMessage(200)))
        assertTrue(h.queued().isEmpty())
        assertEquals(1, h.batches().size)
    }

    @Test fun theBatchByteBudgetLeavesRoomForTheEnvironment() {
        h.handshakeResponse = { offline() }
        val core = h.configured(h.options { batchSize = 1000; maxQueuedEvents = 1000 })
        val big = "v".repeat(1000)
        repeat(90) { i -> core.track("big", mapOf("k" to big + i)) }
        h.awaitIdle()
        h.handshakeResponse = { handshakeOk() }
        core.flush(); h.awaitIdle()
        assertTrue(h.batches().size >= 2)
        for (b in h.batches()) assertTrue(b.body.toByteArray().size <= 80 * 1024)
    }

    /** Final review B2: a reconfigure that lowers maxQueuedEvents applies to the existing queue at once. */
    @Test fun aReconfigureLoweringMaxQueuedEventsEvictsTheExistingQueueNow() {
        h.handshakeResponse = { offline() }
        val core = h.configured(h.options { batchSize = 100; maxQueuedEvents = 100 })
        repeat(6) { core.track("e$it") }
        h.awaitIdle()
        assertEquals(8, h.queued().size) // session_started, install_detected, e0..e5
        core.configure(PK, SECRET, h.options { batchSize = 1; maxQueuedEvents = 3 }); h.awaitIdle()
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected", "e5"), h.queued().map { it.name })
        assertTrue(h.logs.contains("maxQueuedEvents lowered to 3 — dropped 5 oldest event(s) (reason: queue_full)"))
    }
}
