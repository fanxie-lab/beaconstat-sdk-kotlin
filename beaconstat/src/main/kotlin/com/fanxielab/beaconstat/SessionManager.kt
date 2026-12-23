package com.fanxielab.beaconstat

import java.util.UUID

internal data class SessionStart(val id: String, val isFirst: Boolean, val previousAt: String?, val startedAt: String)

/**
 * Session identity and the inactivity rule. Port of Swift's `SessionManager`. Not thread-safe: the core
 * touches it only on its own thread. A new process (new instance) always starts a new session.
 *
 * Inactivity is measured on the monotonic clock, so the skew a handshake applies (possibly hours) never
 * ends a session by itself.
 */
internal class SessionManager(private val clock: Clock, private var timeoutMillis: Long) {
    private var sessionId: String? = null
    private var lastActivity: Long = 0

    fun currentSessionId(): String? = sessionId

    fun setTimeout(millis: Long) {
        timeoutMillis = millis
    }

    /** Forgets the in-memory session (opt-out), so the next activity starts a fresh one. */
    fun reset() {
        sessionId = null
    }

    /**
     * Starts a session on cold start or after the timeout; otherwise refreshes last activity and
     * returns null. [previousAt] is the persisted start of the last session, null on the first.
     */
    fun startIfNeeded(previousAt: String?): SessionStart? {
        val now = clock.elapsed()
        if (sessionId != null && now - lastActivity <= timeoutMillis) {
            lastActivity = now
            return null
        }
        val id = UUID.randomUUID().toString().lowercase()
        sessionId = id
        lastActivity = now
        return SessionStart(id, isFirst = previousAt == null, previousAt = previousAt, startedAt = clock.nowIso8601())
    }
}
