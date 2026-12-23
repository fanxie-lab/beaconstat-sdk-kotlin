package com.fanxielab.beaconstat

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

@RunWith(RobolectricTestRunner::class)
class BeaconstatOptionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    @Test fun inRangeOptionsPassThroughUnchangedAndSilently() {
        val c = BeaconstatOptions().clamped()
        assertTrue(c.notices.isEmpty())
        assertEquals(50, c.values.batchSize)
        assertEquals(300L, c.values.sessionTimeout)
        assertEquals(500, c.values.maxQueuedEvents)
        assertEquals(3, c.values.maxRetries)
        assertEquals(null, c.values.flushInterval)
    }

    @Test fun everyNumericOptionClampsToItsRangeWithOneNoticeEach() {
        val low = BeaconstatOptions().apply {
            batchSize = 0; flushInterval = 1; sessionTimeout = 0; maxQueuedEvents = 0; maxRetries = -1
        }.clamped()
        assertEquals(1, low.values.batchSize)
        assertEquals(5L, low.values.flushInterval)
        assertEquals(1L, low.values.sessionTimeout)
        assertEquals(1, low.values.maxQueuedEvents)
        assertEquals(0, low.values.maxRetries)
        assertEquals(5, low.notices.size)

        val high = BeaconstatOptions().apply {
            batchSize = 99_999; flushInterval = 999_999; sessionTimeout = 999_999; maxQueuedEvents = 99_999; maxRetries = 99
        }.clamped()
        assertEquals(10_000, high.values.batchSize)
        assertEquals(86_400L, high.values.flushInterval)
        assertEquals(86_400L, high.values.sessionTimeout)
        assertEquals(10_000, high.values.maxQueuedEvents)
        assertEquals(10, high.values.maxRetries)
        assertEquals(5, high.notices.size)
    }

    @Test fun batchSizeNeverExceedsTheClampedQueueCapacity() {
        val c = BeaconstatOptions().apply { maxQueuedEvents = 20; batchSize = 50 }.clamped()
        assertEquals(20, c.values.batchSize)
        assertEquals(1, c.notices.size)
    }

    @Test fun clampingDoesNotMutateTheHostsInstance() {
        val o = BeaconstatOptions().apply { maxRetries = 99 }
        o.clamped()
        assertEquals(99, o.maxRetries)
    }

    @Test fun limitsPublishTheRanges() {
        assertEquals(1..10_000, BeaconstatOptions.Limits.batchSize)
        assertEquals(5L..86_400L, BeaconstatOptions.Limits.flushInterval)
        assertEquals(1L..86_400L, BeaconstatOptions.Limits.sessionTimeout)
        assertEquals(1..10_000, BeaconstatOptions.Limits.maxQueuedEvents)
        assertEquals(0..10, BeaconstatOptions.Limits.maxRetries)
    }

    @Test fun clampsAreLoggedAtConfigure() {
        h.configured(h.options { maxRetries = 99 })
        assertTrue(h.logs.any { it.contains("maxRetries") && it.contains("clamped") })
    }

    @Test fun flushIntervalDefaultsTo30SecondsWhenDebuggable() {
        h.runContext = RunContext(isDebuggable = true, isEmulator = false, isPlayStore = false)
        h.configured(h.options { flushInterval = null })
        assertTrue(h.scheduler.pendingDelays().contains(30_000L))
    }

    @Test fun flushIntervalDefaultsTo4HoursOtherwise() {
        h.configured(h.options { flushInterval = null })
        assertTrue(h.scheduler.pendingDelays().contains(14_400_000L))
    }

    @Test fun anHttpEndpointWithoutTheOptInIsRejectedAndTheSdkStaysInert() {
        h.configured(h.options { allowInsecureEndpoint = false })
        val core = h.newCore()
        core.configure(PK, SECRET, h.options { allowInsecureEndpoint = false })
        core.track("x"); core.flush(); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
        assertTrue(h.queued().isEmpty())
        assertTrue(h.warnings.any { it.contains("https") })
    }

    @Test fun reconfiguringWithARejectedEndpointStopsSendingToTheOldOne() {
        val core = h.configured()
        core.track("before"); core.flush(); h.awaitIdle()
        val seen = h.requests.size
        assertTrue(seen > 0)
        core.configure(PK, SECRET, h.options { allowInsecureEndpoint = false })
        h.awaitIdle()
        core.track("after"); core.flush(); h.scheduler.advanceBy(60_000)
        h.awaitIdle()
        assertEquals(seen, h.requests.size)
        assertFalse(h.lifecycle.started)
    }

    @Test fun anHttpEndpointWithTheOptInIsAccepted() {
        h.configured()
        assertFalse(h.requests.isEmpty())
    }

    @Test fun aNonHttpOrUnparseableEndpointIsRejectedEvenWithTheOptIn() {
        for (bad in listOf("ftp://example.com", "file:///tmp/x", "not a url", "https://", "")) {
            val core = h.newCore()
            core.configure(PK, SECRET, h.options { endpoint = bad })
            core.track("x"); core.flush(); h.awaitIdle()
            assertTrue("endpoint '$bad'", h.requests.isEmpty())
        }
    }

    @Test fun anHttpsEndpointNeedsNoOptIn() {
        val o = BeaconstatOptions().apply { endpoint = "https://127.0.0.1:1/" }
        assertEquals(null, EndpointCheck.problem(o.endpoint, o.allowInsecureEndpoint))
    }
}
