package com.fanxielab.beaconstat

import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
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
import org.robolectric.Shadows.shadowOf

/** Ports BeaconstatCoreLifecycleTests, BeaconstatCoreBackgroundFlushTests, LifecycleObserverTests, ReachabilityTests. */
@RunWith(RobolectricTestRunner::class)
class CoreLifecycleTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    @Test fun backgroundEmitsAppBackgroundedWithTheSessionIdAndFlushes() {
        val core = h.configured(h.options { batchSize = 1000; flushInterval = 86_400 })
        val sid = h.sentEvents().first().props()["_bcs.session.id"]
        h.requests.clear()
        core.onBackground(); h.awaitIdle()
        val e = h.sentEvents().single()
        assertEquals("_bcs.android.app_backgrounded", e.getString("name"))
        assertEquals(mapOf("_bcs.session.id" to sid), e.props())
    }

    @Test fun backgroundDoesNotFlushWhenFlushOnBackgroundIsOff() {
        val core = h.configured(h.options { batchSize = 1000; flushInterval = 86_400; flushOnBackground = false })
        h.requests.clear()
        core.onBackground(); h.awaitIdle()
        assertTrue(h.batches().isEmpty())
        assertEquals(listOf("_bcs.android.app_backgrounded"), h.queued().map { it.name })
    }

    @Test fun aRepeatedBackgroundSignalEmitsOnce() {
        val core = h.configured(h.options { batchSize = 1000 })
        core.onBackground(); core.onBackground(); h.awaitIdle()
        assertEquals(1, h.sentNames().count { it == "_bcs.android.app_backgrounded" })
        core.onForeground(); core.onBackground(); h.awaitIdle()
        assertEquals(2, h.sentNames().count { it == "_bcs.android.app_backgrounded" })
    }

    @Test fun networkAvailableFlushes() {
        val core = h.configured(h.options { batchSize = 1000; flushInterval = 86_400 })
        h.requests.clear()
        core.track("queued"); h.awaitIdle()
        assertTrue(h.batches().isEmpty())
        core.onNetworkAvailable(); h.awaitIdle()
        assertEquals(listOf("queued"), h.sentNames())
    }

    @Test fun observersAreWiredToTheCoreAndStoppedByShutdown() {
        val core = h.configured(h.options { batchSize = 1000; flushInterval = 86_400 })
        assertTrue(h.lifecycle.started && h.network.started)
        h.requests.clear()
        h.lifecycle.onBackground!!.invoke(); h.awaitIdle()
        assertEquals(listOf("_bcs.android.app_backgrounded"), h.sentNames())
        core.track("q"); h.awaitIdle()
        h.network.onAvailable!!.invoke(); h.awaitIdle()
        assertEquals("q", h.sentNames().last())

        core.shutdown(); h.awaitIdle()
        assertFalse(h.lifecycle.started || h.network.started)
        core.track("after"); core.flush(); h.awaitIdle()
        h.scheduler.advanceBy(86_400_000)
        assertFalse(h.sentNames().contains("after"))
        assertTrue(h.logs.any { it.startsWith("shutdown") })
    }

    @Test fun aSecondaryProcessGetsAnInertCoreAndOneWarning() {
        h.isMainProcess = false
        val core = h.configured()
        core.track("a"); core.flush(); core.onBackground(); core.configure(PK, SECRET, h.options()); h.awaitIdle()
        assertTrue(h.requests.isEmpty())
        assertFalse(h.lifecycle.started)
        assertEquals(1, h.warnings.size)
        assertFalse(h.identityFile.exists())
    }

    @Test fun processLifecycleSourceMapsStartAndStop() {
        val owner = object : LifecycleOwner {
            // lifecycle 2.1.0 API (the SDK's floor): no createUnsafe, getLifecycle() is a Java method.
            val registry = LifecycleRegistry(this)
            override fun getLifecycle(): Lifecycle = registry
        }
        var fg = 0; var bg = 0
        val source = ProcessLifecycleSource { owner.getLifecycle() }
        source.start(onForeground = { fg++ }, onBackground = { bg++ })
        shadowOf(Looper.getMainLooper()).idle()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(1, fg); assertEquals(1, bg)
        source.stop()
        shadowOf(Looper.getMainLooper()).idle()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(1, fg)
    }

    @Test fun reachabilityFiresOnlyOnALostToAvailableTransition() {
        var fired = 0
        val gate = ReconnectGate(initiallyConnected = true) { fired++ }
        gate.available() // the registration replay while already online
        assertEquals(0, fired)
        gate.lost(); gate.available()
        assertEquals(1, fired)
        val offline = ReconnectGate(initiallyConnected = false) { fired++ }
        offline.available()
        assertEquals(2, fired)
    }
}
