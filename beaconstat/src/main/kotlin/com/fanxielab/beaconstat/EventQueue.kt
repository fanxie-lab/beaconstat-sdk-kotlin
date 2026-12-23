package com.fanxielab.beaconstat

/** Events that are dropped only when nothing cheaper is left (each is emitted at most once and cannot be rebuilt). */
internal val PROTECTED_EVENTS = setOf(
    "_bcs.install_detected",
    "_bcs.session_started",
    "_bcs.android.app_updated",
)

internal sealed class EnqueueResult {
    object Queued : EnqueueResult()
    data class Refused(val reason: String) : EnqueueResult()
}

/**
 * Durable queue. Every event stays on disk until [acknowledge]d; [checkout] only marks events
 * in flight (memory-only), so a process killed mid-send replays the same events, with the same
 * ids and so the same idempotency key. Thread-safe.
 */
internal class EventQueue(
    private val file: java.io.File,
    maxEvents: Int,
    private val log: (String) -> Unit,
) {
    private var maxEvents = maxOf(1, maxEvents) // guarded by lock
    private val lock = Any()
    private val events: MutableList<Event>
    private val inFlight = HashSet<String>()
    private var reportedNotPersisted = false

    init {
        val loaded = QueueFile.load(file)
        if (loaded.unreadable) {
            log("queued events were unreadable (${loaded.bytes} bytes) and have been discarded: ${loaded.error} (reason: queue_unreadable)")
        } else if (loaded.malformed > 0) {
            log("${loaded.malformed} malformed queued event(s) could not be read and have been discarded; the other ${loaded.events.size} were kept (reason: queue_unreadable)")
        }
        events = loaded.events.toMutableList()
    }

    val pendingCount: Int get() = synchronized(lock) { events.count { it.id !in inFlight } }

    fun enqueue(event: Event): EnqueueResult = synchronized(lock) {
        val size = encodedSize(event)
        if (size > MAX_EVENT_BYTES) {
            log("dropping '${event.name}': $size bytes is too large to ever send (limit $MAX_EVENT_BYTES) (reason: event_too_large)")
            return EnqueueResult.Refused("event_too_large")
        }
        events.add(event)
        evictIfOverCap("queue full")
        persist()
        EnqueueResult.Queued
    }

    /**
     * Applies a new cap on reconfigure, in place, so the queue instance is never replaced while a send
     * still holds a checked-out batch. Enforces the new cap now rather than at the next enqueue.
     * Port of Swift's `setMaxQueued`.
     */
    fun setMaxEvents(newValue: Int) = synchronized(lock) {
        val clamped = maxOf(1, newValue)
        if (clamped == maxEvents) return@synchronized
        maxEvents = clamped
        if (events.size <= maxEvents) return@synchronized
        evictIfOverCap("maxQueuedEvents lowered to $maxEvents")
        persist()
    }

    /** Next batch of pending events; marks them in flight. Never empty while anything is pending. */
    fun checkout(maxEvents: Int = MAX_EVENTS_PER_BATCH, maxBytes: Int = MAX_BATCH_BYTES): List<Event> =
        synchronized(lock) {
            val limit = minOf(maxOf(0, maxEvents), MAX_EVENTS_PER_BATCH)
            val selected = ArrayList<Event>()
            var bytes = 0
            for (e in events) {
                if (selected.size >= limit) break
                if (e.id in inFlight) continue
                val size = encodedSize(e)
                if (selected.isNotEmpty() && bytes + size > maxBytes) break
                selected.add(e)
                bytes += size
                if (bytes >= maxBytes) break
            }
            selected.forEach { inFlight.add(it.id) }
            selected
        }

    fun acknowledge(ids: Collection<String>) = synchronized(lock) {
        val set = ids.toSet()
        if (events.removeAll { it.id in set }) persist()
        inFlight.removeAll(set)
    }

    /** Makes events selectable again; they never left their position, so order is preserved. */
    fun release(ids: Collection<String>) {
        synchronized(lock) { inFlight.removeAll(ids.toSet()) }
    }

    fun purge() = synchronized(lock) {
        events.clear()
        inFlight.clear()
        persist()
    }

    private fun evictIfOverCap(reason: String) {
        var overflow = events.size - maxEvents
        if (overflow <= 0) return
        var droppedOrdinary = 0
        val it = events.iterator()
        while (it.hasNext() && overflow > 0) {
            val e = it.next()
            if (e.id in inFlight || e.name in PROTECTED_EVENTS) continue
            it.remove(); overflow--; droppedOrdinary++
        }
        var droppedProtected = 0
        if (overflow > 0) {
            val it2 = events.iterator()
            while (it2.hasNext() && overflow > 0) {
                val e = it2.next()
                if (e.id in inFlight) continue
                it2.remove(); overflow--; droppedProtected++
            }
        }
        if (droppedOrdinary > 0) log("$reason — dropped $droppedOrdinary oldest event(s) (reason: queue_full)")
        if (droppedProtected > 0) {
            log("$reason — dropped $droppedProtected oldest high-value event(s) (install/session/update); the queue holds nothing cheaper to drop, so raise maxQueuedEvents or flush more often (reason: queue_full)")
        }
    }

    private fun persist() {
        val error = QueueFile.save(file, events) ?: return
        log("${events.size} queued event(s) could not be persisted: ${error.message ?: error.javaClass.simpleName} (reason: queue_not_persisted)")
        if (reportedNotPersisted) return
        reportedNotPersisted = true
        log("the event queue is no longer durable — writes to disk are failing, so queued events will not survive termination")
    }

    private companion object {
        const val MAX_EVENTS_PER_BATCH = 100
        const val MAX_BATCH_BYTES = 80 * 1024
        const val MAX_EVENT_BYTES = 64 * 1024

        val ENVELOPE_BYTES = PayloadEncoder.encode(EventBatch("", emptyMap(), emptyList())).size

        /** Bytes the event adds to a batch body (ids off, as on the wire). */
        fun encodedSize(e: Event): Int =
            PayloadEncoder.encode(EventBatch("", emptyMap(), listOf(e))).size - ENVELOPE_BYTES
    }
}
