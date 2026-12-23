package com.fanxielab.beaconstat

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Time source with a server-skew correction. Port of Swift's `SystemClock`.
 *
 * Event timestamps use the wall clock plus the skew measured at the last handshake, so a device clock
 * hours off still produces times the server accepts. Durations (the session timeout) use [elapsedMillis],
 * which neither the skew nor the user changing the clock can move. Thread-safe.
 */
internal class Clock(
    private val wallMillis: () -> Long = System::currentTimeMillis,
    private val elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    /** serverTime - deviceTime, in milliseconds. */
    @Volatile private var skewMillis: Long = 0

    fun nowMillis(): Long = wallMillis() + skewMillis

    fun nowIso8601(): String = iso8601(nowMillis())

    /** Monotonic milliseconds, for measuring durations only. */
    fun elapsed(): Long = elapsedMillis()

    /** Applies the skew from a handshake's `serverTime`; false (and no change) when it cannot be parsed. */
    fun applyServerTime(iso: String): Boolean {
        val server = parse(iso) ?: return false
        skewMillis = server - wallMillis()
        return true
    }

    companion object {
        /** `2026-12-23T12:00:00.000Z`: UTC, millisecond precision, as Swift's `.withFractionalSeconds`. */
        private val FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

        fun iso8601(millis: Long): String = FORMAT.format(Instant.ofEpochMilli(millis))

        fun parse(iso: String): Long? = try {
            OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}
