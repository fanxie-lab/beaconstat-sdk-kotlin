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

/** Ports LoggerPrivacyTests: no property value, credential or token ever reaches the log sink. */
@RunWith(RobolectricTestRunner::class)
class LoggerPrivacyTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var h: CoreHarness

    @Before fun setUp() { h = CoreHarness(tmp.root) }
    @After fun tearDown() { h.close() }

    private val secrets = listOf(
        "secret-email@example.com", "VALUE_RENAMED_9f3", "VALUE_BAD_KEY_77", "VALUE_RESERVED_42",
        "VALUE_DUP_A", "VALUE_DUP_B", "x".repeat(1025),
    )

    private fun assertNoSecretLogged() {
        val lines = h.allLogs()
        assertTrue("expected diagnostics with debugLogging on", lines.size > 5)
        for (line in lines) {
            for (s in secrets + listOf(SECRET, TOKEN)) assertFalse("leaked into: $line", line.contains(s))
        }
    }

    @Test fun noPropertyValueCredentialOrTokenIsEverLogged() {
        h.eventsResponse = {
            MockResponse().setResponseCode(202).setBody(
                """{"eventsQueued":1,"rejections":[{"index":0,"reason":"invalid_time"}],
                "adjustments":[{"index":2,"field":"properties","key":"email","reason":"invalid_value"},
                {"field":"environment","from":"A","to":"a","reason":"renamed"}],"adjustmentsTruncated":1}""",
            )
        }
        val core = h.configured(h.options { batchSize = 1000 })
        core.track(
            "Sign Up",
            mapOf(
                "email" to secrets[0], "camelKey" to secrets[1], "bad key!" to secrets[2], "_bcs.session.id" to secrets[3],
                "dup-key" to secrets[4], "dup key" to secrets[5], "long" to secrets[6],
            ),
        )
        core.emitReserved("_bcs.android.opened_from_widget", mapOf("_bcs.android.widget_kind" to secrets[0], "_bcs.x" to secrets[2]))
        core.onBackground(); h.awaitIdle()
        assertTrue(h.logs.any { it.startsWith("dropped property \"long\"") })
        assertNoSecretLogged()
    }

    @Test fun errorPathsDoNotLogCredentialsOrValues() {
        var n = 0
        h.handshakeResponse = { if (n++ == 0) MockResponse().setResponseCode(500).setBody(TOKEN) else handshakeOk() }
        h.eventsResponse = { MockResponse().setResponseCode(listOf(413, 503, 400, 401)[minOf(3, h.batches().size - 1)]).setBody(SECRET) }
        val core = h.configured(h.options { batchSize = 1000 })
        core.track("e", mapOf("k" to secrets[0])); core.flush(); h.awaitIdle()
        h.scheduler.advanceBy(600_000)
        core.optOut(); core.optIn(); h.awaitIdle()
        assertNoSecretLogged()
    }

    @Test fun debugLinesAreNotEvenBuiltWhenLoggingIsOffButWarningsStillAre() {
        val seen = mutableListOf<Pair<LogLevel, String>>()
        val logger = Logger(enabled = false, LogOutput { level, message -> seen.add(level to message) })
        var built = false
        logger.debug { built = true; "never" }
        logger.warn("always")
        assertFalse(built)
        assertEquals(listOf(LogLevel.Warning to "always"), seen)
        assertEquals("Beaconstat", Logger.TAG)
    }
}
