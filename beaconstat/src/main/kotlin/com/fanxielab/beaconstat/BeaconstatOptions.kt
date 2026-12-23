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
 * Configuration for the SDK. Defaults and ranges are Swift 1.3's. Numeric options are clamped into
 * [Limits], never rejected, and each clamp is logged once (debug level) at `configure`. The SDK reads
 * a snapshot taken at `configure`, so changing an instance afterwards has no effect.
 */
public class BeaconstatOptions {
    /** The accepted range of each numeric option. */
    public object Limits {
        /** Also capped by [maxQueuedEvents]: above it the size trigger could never fire. */
        public val batchSize: IntRange = 1..10_000
        public val flushInterval: LongRange = 5L..86_400L
        public val sessionTimeout: LongRange = 1L..86_400L
        public val maxQueuedEvents: IntRange = 1..10_000
        public val maxRetries: IntRange = 0..10
    }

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

    /**
     * Ingest base URL. Default `https://ingest.beaconstat.com`. A non-`https` URL, or one that is not
     * `http(s)` at all or does not parse, is rejected: the SDK logs one warning and stays inert.
     */
    public var endpoint: String = "https://ingest.beaconstat.com"

    /**
     * Allows an `http://` [endpoint] (local development against a test server). The site token and the
     * request signature then travel in cleartext, so never ship it. Default `false`.
     */
    public var allowInsecureEndpoint: Boolean = false

    /** `productVersion` on the wire. `null` (default): the app's `versionName`, else `"0.0.0"`. */
    public var productVersion: String? = null

    /** Whether each event's `id` is sent in the body. Default `false`. */
    public var sendEventIds: Boolean = false

    /** See [TestMode]. Default [TestMode.Automatic]. */
    public var testMode: TestMode = TestMode.Automatic

    /** Whether `accessibility.*` environment keys are collected. Default `false`. */
    public var collectAccessibility: Boolean = false
}

internal class ClampedOptions(val values: BeaconstatOptions, val notices: List<String>)

/** A copy with every numeric option inside [BeaconstatOptions.Limits] and one notice per change. Port of Swift's `Configuration.clamped`. */
internal fun BeaconstatOptions.clamped(): ClampedOptions {
    val o = BeaconstatOptions()
    val notices = ArrayList<String>()

    fun <T : Comparable<T>> clamp(value: T, min: T, max: T, name: String): T {
        val v = value.coerceIn(min, max)
        if (v != value) notices.add("$name $value is outside $min…$max — clamped to $v")
        return v
    }

    o.flushInterval = flushInterval?.let { clamp(it, BeaconstatOptions.Limits.flushInterval.first, BeaconstatOptions.Limits.flushInterval.last, "flushInterval") }
    o.sessionTimeout = clamp(sessionTimeout, BeaconstatOptions.Limits.sessionTimeout.first, BeaconstatOptions.Limits.sessionTimeout.last, "sessionTimeout")
    o.maxQueuedEvents = clamp(maxQueuedEvents, BeaconstatOptions.Limits.maxQueuedEvents.first, BeaconstatOptions.Limits.maxQueuedEvents.last, "maxQueuedEvents")
    o.maxRetries = clamp(maxRetries, BeaconstatOptions.Limits.maxRetries.first, BeaconstatOptions.Limits.maxRetries.last, "maxRetries")
    // batchSize last: its ceiling is the clamped maxQueuedEvents.
    o.batchSize = clamp(batchSize, BeaconstatOptions.Limits.batchSize.first, minOf(BeaconstatOptions.Limits.batchSize.last, o.maxQueuedEvents), "batchSize")

    o.flushOnBackground = flushOnBackground
    o.debugLogging = debugLogging
    o.endpoint = endpoint
    o.allowInsecureEndpoint = allowInsecureEndpoint
    o.productVersion = productVersion
    o.sendEventIds = sendEventIds
    o.testMode = testMode
    o.collectAccessibility = collectAccessibility
    return ClampedOptions(o, notices)
}

internal object EndpointCheck {
    /** Why [endpoint] cannot be used, or `null` when it can. Never echoes the URL's path or query. */
    fun problem(endpoint: String, allowInsecure: Boolean): String? {
        val url = try {
            java.net.URL(endpoint)
        } catch (_: Exception) {
            return "endpoint is not a valid URL"
        }
        val scheme = url.protocol.lowercase()
        if (url.host.isNullOrEmpty()) return "endpoint has no host"
        if (scheme == "https") return null
        if (scheme != "http") return "endpoint scheme must be https"
        return if (allowInsecure) null else "endpoint must be https (set allowInsecureEndpoint only for local development)"
    }
}
