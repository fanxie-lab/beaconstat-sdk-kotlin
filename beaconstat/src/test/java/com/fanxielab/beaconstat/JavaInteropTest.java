package com.fanxielab.beaconstat;

import static org.junit.Assert.assertFalse;

import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Compiles the calls a Java host makes, with every default argument omitted. */
@RunWith(RobolectricTestRunner.class)
public class JavaInteropTest {
    @Test
    public void defaultsAreReachableFromJava() {
        android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
        BeaconstatOptions options = new BeaconstatOptions();
        options.setBatchSize(10);
        options.setEndpoint("ftp://rejected.invalid"); // inert: no network from this test
        Beaconstat.configure(context, "bcs_pub_x", "00", options);
        if (neverTrue()) {
            Beaconstat.configure(context, "bcs_pub_x", "00"); // default options: compile-only, would reach the real endpoint
        }
        Beaconstat.track("a");
        Beaconstat.track("a", java.util.Collections.singletonMap("k", "v"));
        Beaconstat.opened(Uri.parse("https://kiveo.app"));
        Beaconstat.opened(Uri.parse("kiveo://x"), EntryType.DeepLink);
        Beaconstat.opened(new Intent());
        Beaconstat.openedFromShortcut("s");
        Beaconstat.openedFromWidget();
        Beaconstat.openedFromWidget("k");
        Beaconstat.pushReceived();
        Beaconstat.pushReceived("c");
        Beaconstat.pushReceived("c", true);
        Beaconstat.pushOpened();
        Beaconstat.pushOpened("c");
        Beaconstat.pushOpened("c", "a");
        Beaconstat.flush();
        Beaconstat.optOut();
        Beaconstat.optIn();
        Beaconstat.optOut(context);
        Beaconstat.optIn(context);
        Beaconstat.shutdown();
        assertFalse(Beaconstat.isOptedOut());
    }

    private static boolean neverTrue() {
        return System.nanoTime() == Long.MIN_VALUE;
    }
}
