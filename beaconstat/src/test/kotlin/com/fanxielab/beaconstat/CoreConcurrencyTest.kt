package com.fanxielab.beaconstat

import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Review Focus 2. Ports ConcurrencySoakTests: events accepted == events delivered + events still queued. */
@RunWith(RobolectricTestRunner::class)
class CoreConcurrencyTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    private val threads = 8
    private val perThread = 500
    private val SOAK_IDLE_MS = 180_000L

    /** Markers delivered (202'd batches only when [countSent]) followed by those still queued. */
    private fun markers(countSent: Boolean): List<String> {
        val delivered = if (countSent) h.sentEvents().mapNotNull { it.props()["marker"] } else emptyList()
        val queued = h.queued().mapNotNull { it.properties?.get("marker") }
        return delivered + queued
    }

    private fun race(core: BeaconstatCore, alsoReconfigure: Boolean): List<Throwable> {
        val errors = CopyOnWriteArrayList<Throwable>()
        val go = CountDownLatch(1)
        val workers = (0 until threads).map { t ->
            Thread {
                go.await()
                try {
                    for (i in 0 until perThread) {
                        core.track("soak", mapOf("marker" to "t${t}_$i"))
                        if (i % 100 == 0) core.flush()
                        if (t == 0 && i == perThread / 2 && alsoReconfigure) core.configure(PK, SECRET, soakOptions())
                    }
                } catch (e: Throwable) { errors.add(e) }
            }.apply { start() }
        }
        go.countDown()
        workers.forEach { it.join(60_000) }
        // 4000 enqueues each rewrite the queue file; slow CI runners need more than the default wait.
        h.scheduler.awaitIdle(SOAK_IDLE_MS); core.flush(); h.scheduler.awaitIdle(SOAK_IDLE_MS)
        return errors
    }

    private fun soakOptions() = h.options { batchSize = 50; maxQueuedEvents = 10_000; maxRetries = 0 }

    private fun assertConserved(countSent: Boolean = true) {
        val all = markers(countSent)
        assertEquals(threads * perThread, all.size)
        assertEquals("an event was sent or queued twice", all.size, all.toSet().size)
        for (t in 0 until threads) {
            val order = all.filter { it.startsWith("t${t}_") }.map { it.substringAfter('_').toInt() }
            assertEquals("thread $t order", (0 until perThread).toList(), order)
        }
    }

    @Test fun tracksFromEightThreadsRacingConfigureAreQueuedExactlyOnceInOrder() {
        val core = h.newCore()
        core.configure(PK, SECRET, soakOptions()) // returns at once; the tracks race its execution
        val errors = race(core, alsoReconfigure = true)
        assertTrue(errors.toString(), errors.isEmpty())
        assertConserved()
    }

    @Test fun nothingIsLostOrDuplicatedWhenEverySendFails() {
        h.eventsResponse = { MockResponse().setResponseCode(503) }
        val core = h.newCore()
        core.configure(PK, SECRET, soakOptions())
        val errors = race(core, alsoReconfigure = false)
        assertTrue(errors.toString(), errors.isEmpty())
        assertConserved(countSent = false) // every send failed, so everything is still queued
    }

    @Test fun onlyOneBatchIsEverInFlight() {
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        h.eventsResponse = {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            Thread.sleep(5)
            inFlight.decrementAndGet()
            MockResponse().setResponseCode(202)
        }
        val core = h.newCore()
        core.configure(PK, SECRET, h.options { batchSize = 5; maxQueuedEvents = 10_000 })
        val workers = (0 until 4).map { t ->
            Thread {
                repeat(100) { i ->
                    core.track("x", mapOf("marker" to "t${t}_$i"))
                    core.flush(); core.onNetworkAvailable()
                    Thread.sleep(2) // keep producing while batches are in flight
                }
            }.apply { start() }
        }
        workers.forEach { it.join(60_000) }
        h.awaitIdle()
        assertEquals(1, maxInFlight.get())
        val ids = h.sentEvents().mapNotNull { it.props()["marker"] }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(400, ids.size)
    }

    /** Final review M2: building the core and configuring it resolve no storage path on the caller's thread. */
    @Test fun storagePathsAreResolvedOnTheCoreThreadOnly() {
        val resolvedOn = CopyOnWriteArrayList<String>()
        fun tracked(f: java.io.File): () -> java.io.File = { resolvedOn.add(Thread.currentThread().name); f }
        val base = h.deps()
        val deps = CoreDeps(
            context = base.context,
            files = CoreFiles(tracked(h.identityFile), tracked(h.queueFile), tracked(h.tokenFile)),
            clock = base.clock, random = base.random, scheduler = base.scheduler, environment = base.environment,
            runContext = base.runContext, lifecycle = base.lifecycle, network = base.network,
            logOutput = base.logOutput, isMainProcess = true, packageName = base.packageName,
        )
        val core = BeaconstatCore(deps)
        core.configure(PK, SECRET, h.options())
        h.awaitIdle()
        assertEquals(3, resolvedOn.size) // each path once
        assertTrue(resolvedOn.all { it == "test-core" })
        assertEquals(listOf("_bcs.session_started", "_bcs.install_detected"), h.sentNames())
    }
}
