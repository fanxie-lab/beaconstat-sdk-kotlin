package com.fanxielab.beaconstat

/** Where a run's data goes. */
public enum class TestMode {
    /** Test routing for debuggable builds and emulators, production otherwise. */
    Automatic,

    /** Always production, even for debuggable builds and emulators. */
    ForceProduction,

    /** Always test routing. */
    ForceTest,
}

/**
 * Configuration for the SDK. Defaults are Swift 1.3's. Task 9 adds clamping and `Limits`; the core
 * reads these values as given.
 */
public class BeaconstatOptions {
    /** Pending events that trigger a flush. Default 50. */
    public var batchSize: Int = 50

    /** Seconds between periodic flushes. `null` (default): 30 s in debuggable builds, 14 400 s (4 h) otherwise. */
    public var flushInterval: Long? = null

    /** Whether leaving the foreground flushes the queue. Default `true`. */
    public var flushOnBackground: Boolean = true

    /** Seconds of inactivity after which the next activity starts a new session. Default 300. */
    public var sessionTimeout: Long = 300

    /** Most events kept on disk. Default 500. */
    public var maxQueuedEvents: Int = 500

    /** Backoff retries per failed round. Default 3. */
    public var maxRetries: Int = 3

    /** Debug-level diagnostics to Logcat (tag `Beaconstat`). Warnings are always logged. Default `false`. */
    public var debugLogging: Boolean = false

    /** Ingest base URL. Default `https://ingest.beaconstat.com`. */
    public var endpoint: String = "https://ingest.beaconstat.com"

    /** `productVersion` on the wire. `null` (default): the app's `versionName`, else `"0.0.0"`. */
    public var productVersion: String? = null

    /** Whether each event's `id` is sent in the body. Default `false`. */
    public var sendEventIds: Boolean = false

    /** See [TestMode]. Default [TestMode.Automatic]. */
    public var testMode: TestMode = TestMode.Automatic

    /** Whether `accessibility.*` environment keys are collected. Default `false`. */
    public var collectAccessibility: Boolean = false
}
