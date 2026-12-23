package com.fanxielab.beaconstat

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import android.net.Uri
import android.content.Intent
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

@RunWith(RobolectricTestRunner::class)
class PublicApiSmokeTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun setUp() { Beaconstat.resetForTest() }

    @After fun tearDown() { Beaconstat.resetForTest() }

    @Test fun everyPublicCallIsSafeBeforeConfigure() {
        Beaconstat.track("a"); Beaconstat.track("a", mapOf("k" to null, "j" to "v"))
        Beaconstat.flush(); Beaconstat.optOut(); Beaconstat.optIn(); Beaconstat.shutdown()
        Beaconstat.opened(Uri.parse("https://x.y/z")); Beaconstat.opened(Intent())
        Beaconstat.openedFromShortcut("s"); Beaconstat.openedFromWidget(); Beaconstat.openedFromWidget("k")
        Beaconstat.pushReceived(); Beaconstat.pushReceived("c", false); Beaconstat.pushOpened(); Beaconstat.pushOpened("c", "a")
        assertFalse(Beaconstat.isOptedOut)
    }

    @Test fun theRealProductionWiringConfiguresTracksAndFlushes() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"siteToken":"$TOKEN","serverTime":"$SERVER_TIME"}"""))
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"eventsQueued":3}"""))
        server.start()
        try {
            val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            Beaconstat.configure(context, PK, SECRET, BeaconstatOptions().apply {
                endpoint = server.url("/").toString(); allowInsecureEndpoint = true; debugLogging = true
            })
            Beaconstat.track("smoke", mapOf("k" to "v"))
            Beaconstat.flush()
            val handshake = server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("/v1/handshake", handshake?.path)
            val batch = server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(batch?.path!!.endsWith("/v1/events") || batch.path!!.endsWith("/v1/debug/events"))  // Robolectric apps are debuggable
            assertTrue(batch!!.body.readUtf8().contains("\"smoke\""))
        } finally {
            Beaconstat.shutdown()
            server.shutdown()
        }
    }
}
