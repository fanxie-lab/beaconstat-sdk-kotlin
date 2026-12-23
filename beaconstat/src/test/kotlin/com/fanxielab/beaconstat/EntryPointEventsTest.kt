package com.fanxielab.beaconstat

import android.content.Intent
import android.net.Uri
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
class EntryPointEventsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() {
        Beaconstat.resetForTest()
        h = CoreHarness(tmp.root)
        Beaconstat.coreFactory = { h.newCore() }
        Beaconstat.configure(h.context, PK, SECRET, h.options { batchSize = 10_000 })
        h.awaitIdle()
        h.queuedFlushBarrier()
    }

    @After fun tearDown() {
        Beaconstat.resetForTest()
        h.close()
    }

    private fun CoreHarness.queuedFlushBarrier() = awaitIdle()

    private fun emitted(name: String): List<Event> { h.awaitIdle(); return h.queued().filter { it.name == name } }
    private fun Event.callerProps() = (properties ?: emptyMap()).filterKeys { it != "_bcs.session.id" }

    @Test fun anHttpsLinkIsAnAppLinkWithSchemeAndHostOnly() {
        Beaconstat.opened(Uri.parse("https://Kiveo.app/b/123?x=secret#frag"))
        val e = emitted("_bcs.android.opened_from_link").single()
        assertEquals(
            mapOf("_bcs.android.entry_type" to "app_link", "_bcs.android.url_scheme" to "https", "_bcs.android.url_host" to "kiveo.app"),
            e.callerProps(),
        )
        val everything = h.queued().joinToString { "${it.name} ${it.time} ${it.properties}" }
        assertFalse(everything.contains("secret")); assertFalse(everything.contains("/b/123")); assertFalse(everything.contains("frag"))
    }

    @Test fun aCustomSchemeIsADeepLinkByDefault() {
        Beaconstat.opened(Uri.parse("kiveo://add"))
        val e = emitted("_bcs.android.opened_from_link").single()
        assertEquals("deep_link", e.callerProps()["_bcs.android.entry_type"])
        assertEquals("kiveo", e.callerProps()["_bcs.android.url_scheme"])
    }

    @Test fun anExplicitEntryTypeWins() {
        Beaconstat.opened(Uri.parse("kiveo://add"), EntryType.AppLink)
        assertEquals("app_link", emitted("_bcs.android.opened_from_link").single().callerProps()["_bcs.android.entry_type"])
    }

    @Test fun anIntentWithACustomSchemeIsADeepLink() {
        Beaconstat.opened(Intent(Intent.ACTION_VIEW, Uri.parse("kiveo://add")))
        assertEquals("deep_link", emitted("_bcs.android.opened_from_link").single().callerProps()["_bcs.android.entry_type"])
    }

    @Test fun anIntentWithAnHttpsDataIsAnAppLink() {
        Beaconstat.opened(Intent(Intent.ACTION_VIEW, Uri.parse("https://kiveo.app/x")))
        assertEquals("app_link", emitted("_bcs.android.opened_from_link").single().callerProps()["_bcs.android.entry_type"])
    }

    @Test fun anIntentWithoutDataEmitsNothing() {
        Beaconstat.opened(Intent(Intent.ACTION_MAIN))
        assertTrue(emitted("_bcs.android.opened_from_link").isEmpty())
    }

    @Test fun aUriWithoutAHostOmitsTheHostKey() {
        Beaconstat.opened(Uri.parse("mailto:a@b.c"))
        val p = emitted("_bcs.android.opened_from_link").single().callerProps()
        assertFalse(p.containsKey("_bcs.android.url_host"))
        assertEquals("mailto", p["_bcs.android.url_scheme"])
    }

    @Test fun shortcutCarriesItsId() {
        Beaconstat.openedFromShortcut("add_book")
        assertEquals(mapOf("_bcs.android.shortcut_type" to "add_book"), emitted("_bcs.android.opened_from_shortcut").single().callerProps())
    }

    @Test fun widgetWithoutKindHasNoProperties() {
        Beaconstat.openedFromWidget()
        assertTrue(emitted("_bcs.android.opened_from_widget").single().callerProps().isEmpty())
    }

    @Test fun widgetWithKind() {
        Beaconstat.openedFromWidget("streak")
        assertEquals(mapOf("_bcs.android.widget_kind" to "streak"), emitted("_bcs.android.opened_from_widget").single().callerProps())
    }

    @Test fun pushReceivedCarriesCategoryAndSilence() {
        Beaconstat.pushReceived("reminder", true)
        assertEquals(
            mapOf("_bcs.android.push_category" to "reminder", "_bcs.android.push_was_silent" to "true"),
            emitted("_bcs.android.push_received").single().callerProps(),
        )
    }

    @Test fun pushOpenedSkipsNullCategory() {
        Beaconstat.pushOpened(null, "snooze")
        assertEquals(mapOf("_bcs.android.push_action_id" to "snooze"), emitted("_bcs.android.push_opened").single().callerProps())
    }

    @Test fun aShortcutIdCarryingATargetIsCutToItsLabel() {
        Beaconstat.openedFromShortcut("openChat:user@example.com")
        assertEquals(mapOf("_bcs.android.shortcut_type" to "openChat"), emitted("_bcs.android.opened_from_shortcut").single().callerProps())
        assertFalse(h.allLogs().any { it.contains("example.com") })
    }

    @Test fun anUnsafeReservedValueDropsThePropertyNotTheEventAndLogsTheKeyOnly() {
        Beaconstat.openedFromWidget("my widget \u00e9")
        assertTrue(emitted("_bcs.android.opened_from_widget").single().callerProps().isEmpty())
        assertTrue(h.logs.contains("dropping unsafe value for reserved key: _bcs.android.widget_kind (reason: unsafe_reserved_value)"))
        assertFalse(h.allLogs().any { it.contains("my widget") })
    }

    @Test fun aReservedValueLongerThan64CharactersIsDropped() {
        Beaconstat.pushOpened("a".repeat(65), "b".repeat(64))
        assertEquals(mapOf("_bcs.android.push_action_id" to "b".repeat(64)), emitted("_bcs.android.push_opened").single().callerProps())
        assertTrue(h.logs.contains("dropping unsafe value for reserved key: _bcs.android.push_category (reason: unsafe_reserved_value)"))
    }

    @Test fun aValidLabelIsKeptUnchanged() {
        Beaconstat.pushReceived("com.example.Reminder_v2-x", null)
        assertEquals(mapOf("_bcs.android.push_category" to "com.example.Reminder_v2-x"), emitted("_bcs.android.push_received").single().callerProps())
        assertFalse(h.allLogs().any { it.contains("unsafe_reserved_value") })
    }

    @Test fun urlHostIsNotSanitised() {
        Beaconstat.opened(Uri.parse("myapp://bücher.example/path"))
        assertEquals("bücher.example", emitted("_bcs.android.opened_from_link").single().callerProps()["_bcs.android.url_host"])
    }

    @Test fun sanitizeRules() {
        assertEquals("openChat", ReservedValue.sanitize("openChat:user@example.com"))
        assertEquals("a", ReservedValue.sanitize("  a /b?c#d"))
        assertEquals("x", ReservedValue.sanitize("x#frag"))
        assertEquals(null, ReservedValue.sanitize(""))
        assertEquals(null, ReservedValue.sanitize("   "))
        assertEquals(null, ReservedValue.sanitize(":leading"))
        assertEquals(null, ReservedValue.sanitize("has space"))
        assertEquals(null, ReservedValue.sanitize("café"))
        assertEquals(null, ReservedValue.sanitize("a".repeat(65)))
        assertEquals("a".repeat(64), ReservedValue.sanitize("a".repeat(64)))
    }

    @Test fun nothingIsEmittedWhileOptedOut() {
        Beaconstat.optOut(); h.awaitIdle()
        Beaconstat.openedFromWidget(); Beaconstat.openedFromShortcut("a")
        assertTrue(h.queued().isEmpty())
    }
}
