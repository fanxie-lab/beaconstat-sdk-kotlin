package com.fanxielab.beaconstat

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Ports BeaconstatCoreSessionTests and SessionManagerTests. */
@RunWith(RobolectricTestRunner::class)
class CoreSessionTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    private fun sessionStarts() = h.sentEvents().filter { it.getString("name") == "_bcs.session_started" }.map { it.props() }

    @Test fun theFirstColdStartIsTheFirstSession() {
        h.configured()
        val s = sessionStarts().single()
        assertTrue(s["_bcs.session.id"]!!.matches(Regex("[0-9a-f-]{36}")))
        assertEquals("true", s["_bcs.is_first_session"])
        assertFalse(s.containsKey("_bcs.previous_session_at"))
        assertEquals(h.sentEvents()[0].getString("time"), h.identity().previousSessionAt)
    }

    @Test fun everyColdStartStartsASessionCarryingThePreviousStart() {
        h.configured()
        val firstAt = h.identity().previousSessionAt!!
        val firstId = sessionStarts().single()["_bcs.session.id"]
        h.requests.clear()
        h.wall += 10_000; h.elapsed = 5_000 // a new process: elapsed time restarts
        h.configured(core = h.newCore())
        val s = sessionStarts().single()
        assertFalse(s.containsKey("_bcs.is_first_session"))
        assertEquals(firstAt, s["_bcs.previous_session_at"])
        assertNotEquals(firstId, s["_bcs.session.id"])
    }

    @Test fun aForegroundWithinTheTimeoutKeepsTheSession() {
        val core = h.configured(h.options { batchSize = 1000 })
        val sid = sessionStarts().single()["_bcs.session.id"]
        core.onBackground(); h.awaitIdle()
        h.elapsed += 300_000
        core.onForeground(); core.track("back"); core.flush(); h.awaitIdle()
        assertEquals(1, sessionStarts().size)
        assertEquals(sid, h.sentEvents().last().props()["_bcs.session.id"])
    }

    @Test fun aForegroundAfterTheTimeoutStartsANewSession() {
        val core = h.configured(h.options { batchSize = 1000 })
        val first = sessionStarts().single()
        core.onBackground(); h.awaitIdle()
        h.elapsed += 300_001; h.wall += 300_001
        core.onForeground(); core.track("back"); core.flush(); h.awaitIdle()
        val second = sessionStarts().last()
        assertEquals(2, sessionStarts().size)
        assertNotEquals(first["_bcs.session.id"], second["_bcs.session.id"])
        assertFalse(second.containsKey("_bcs.is_first_session"))
        assertEquals(h.sentEvents()[0].getString("time"), second["_bcs.previous_session_at"])
        assertEquals(second["_bcs.session.id"], h.sentEvents().last().props()["_bcs.session.id"])
    }

    @Test fun theSessionTimeoutOptionIsHonoured() {
        val core = h.configured(h.options { batchSize = 1000; sessionTimeout = 10 })
        h.elapsed += 10_001
        core.track("later"); core.flush(); h.awaitIdle()
        assertEquals(2, sessionStarts().size)
    }

    @Test fun everyEventCarriesTheSessionId() {
        val core = h.configured(h.options { batchSize = 1000 })
        core.track("a", mapOf("k" to "v")); core.track("b"); core.onBackground(); h.awaitIdle()
        val sid = sessionStarts().single()["_bcs.session.id"]
        assertTrue(h.sentEvents().size >= 5)
        for (e in h.sentEvents()) assertEquals(e.getString("name"), sid, e.props()["_bcs.session.id"])
    }

    @Test fun trackNormalisesNamesAndKeysAndDropsReservedNames() {
        val core = h.configured(h.options { batchSize = 1000 })
        core.track("checkoutStarted", mapOf("planName" to "pro", "_bcs.nope" to "x", "n" to null))
        core.track("_bcs.fake"); core.track("9lives"); core.flush(); h.awaitIdle()
        val e = h.sentEvents().last()
        assertEquals("checkout_started", e.getString("name"))
        assertEquals(setOf("plan_name", "_bcs.session.id"), e.props().keys)
        assertTrue(h.logs.contains("renamed event \"checkoutStarted\" → \"checkout_started\""))
        assertTrue(h.logs.contains("renamed property \"planName\" → \"plan_name\" on \"checkout_started\""))
        assertTrue(h.logs.contains("dropped property \"_bcs.nope\" on \"checkout_started\": reserved_key_not_allowed"))
        assertTrue(h.logs.contains("dropped event \"_bcs.fake\": reserved_name"))
        assertTrue(h.logs.contains("dropped event \"9lives\": starts_with_digit"))
        assertEquals(1, h.sentNames().count { it == "checkout_started" })
    }

    @Test fun userPropertiesAreCappedAt49PlusTheSessionId() {
        val core = h.configured(h.options { batchSize = 1000 })
        core.track("wide", (0 until 60).associate { "k%02d".format(it) to "v" }); core.flush(); h.awaitIdle()
        val p = h.sentEvents().last().props()
        assertEquals(50, p.size)
        assertTrue(p.containsKey("_bcs.session.id"))
    }

    @Test fun emitReservedKeepsOnlyKeysAllowedOnThatEvent() {
        val core = h.configured(h.options { batchSize = 1000 })
        core.emitReserved("_bcs.android.opened_from_widget", mapOf("_bcs.android.widget_kind" to "shelf", "_bcs.android.url_host" to "x"))
        core.flush(); h.awaitIdle()
        val e = h.sentEvents().last()
        assertEquals("_bcs.android.opened_from_widget", e.getString("name"))
        assertEquals(setOf("_bcs.android.widget_kind", "_bcs.session.id"), e.props().keys)
    }
}
