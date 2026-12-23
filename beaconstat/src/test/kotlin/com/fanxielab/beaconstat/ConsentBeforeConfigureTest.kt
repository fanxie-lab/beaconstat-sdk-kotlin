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
class ConsentBeforeConfigureTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() {
        Beaconstat.resetForTest()
        h = CoreHarness(tmp.root)
        Beaconstat.coreFactory = { h.newCore() }
    }

    @After fun tearDown() {
        Beaconstat.resetForTest()
        h.close()
    }

    @Test fun anOptOutBeforeConfigureIsHonouredAtConfigure() {
        Beaconstat.optOut()
        assertTrue(Beaconstat.isOptedOut)
        Beaconstat.configure(h.context, PK, SECRET, h.options())
        h.awaitIdle()
        Beaconstat.track("x"); Beaconstat.flush(); h.awaitIdle()
        assertTrue(Beaconstat.isOptedOut)
        assertTrue(h.requests.isEmpty())
        assertTrue(h.queued().isEmpty())
    }

    @Test fun anOptOutWithAContextPersistsAcrossProcesses() {
        Beaconstat.optOut(h.context)
        h.awaitIdle()
        Beaconstat.resetForTest() // the process dies
        val next = CoreHarness(tmp.root) // a new process over the same files dir
        try {
            Beaconstat.coreFactory = { next.newCore() }
            Beaconstat.configure(next.context, PK, SECRET, next.options())
            next.awaitIdle()
            Beaconstat.track("x"); Beaconstat.flush(); next.awaitIdle()
            assertTrue(Beaconstat.isOptedOut)
            assertTrue(next.requests.isEmpty())
        } finally {
            Beaconstat.resetForTest()
            next.close()
        }
    }

    @Test fun optOutThenConfigureThenOptInCollectsAgain() {
        Beaconstat.optOut()
        Beaconstat.configure(h.context, PK, SECRET, h.options())
        h.awaitIdle()
        Beaconstat.optIn(); h.awaitIdle()
        assertFalse(Beaconstat.isOptedOut)
        Beaconstat.track("hello"); Beaconstat.flush(); h.awaitIdle()
        assertTrue(h.sentNames().contains("hello"))
    }

    @Test fun anOptInBeforeConfigureCancelsAPendingOptOut() {
        Beaconstat.optOut(); Beaconstat.optIn()
        assertFalse(Beaconstat.isOptedOut)
        Beaconstat.configure(h.context, PK, SECRET, h.options())
        h.awaitIdle()
        Beaconstat.track("hello"); Beaconstat.flush(); h.awaitIdle()
        assertEquals(true, h.sentNames().contains("hello"))
    }

    @Test fun aStoredOptOutIsOverriddenByAnExplicitOptInBeforeConfigure() {
        Beaconstat.optOut(h.context); h.awaitIdle()
        Beaconstat.resetForTest()
        val next = CoreHarness(tmp.root)
        try {
            Beaconstat.coreFactory = { next.newCore() }
            Beaconstat.optIn()
            Beaconstat.configure(next.context, PK, SECRET, next.options())
            next.awaitIdle()
            Beaconstat.track("back"); Beaconstat.flush(); next.awaitIdle()
            assertFalse(Beaconstat.isOptedOut)
            assertTrue(next.sentNames().contains("back"))
        } finally {
            Beaconstat.resetForTest()
            next.close()
        }
    }

    @Test fun thePendingChoiceReachesTheCoreBeforeTheCoreIsVisibleToOtherThreads() {
        val visibleAtPost = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        h.scheduler.onExecute = { visibleAtPost.add(Beaconstat.coreVisibleForTest()) }
        Beaconstat.optOut()
        Beaconstat.configure(h.context, PK, SECRET, h.options())
        h.awaitIdle()
        // Posts, in order: the core's identity prime, the pending opt-out, then configure's own.
        assertEquals(listOf(false, false, true), visibleAtPost.take(3))
    }
}
