package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventQueueEvictionTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = tmp.root.resolve("queue.json")

    @Test fun protectedNamesAreTheSwiftSetForAndroid() {
        assertThat(PROTECTED_EVENTS).containsExactly(
            "_bcs.install_detected", "_bcs.session_started", "_bcs.android.app_updated",
        )
    }

    @Test fun ordinaryEventsAreEvictedOldestFirstAndProtectedKept() {
        val sink = LogSink()
        val q = queue(file(), max = 3, sink = sink)
        val install = ev("_bcs.install_detected")
        val a = ev("a"); val b = ev("b"); val c = ev("c")
        q.enqueue(install); q.enqueue(a); q.enqueue(b)
        q.enqueue(c)
        assertThat(q.checkout()).containsExactly(install, b, c).inOrder()
        assertThat(sink.lines.single { it.contains("queue_full") }).doesNotContain("high-value")
    }

    @Test fun protectedEventsGoOnlyWhenNothingElseIsLeft() {
        val sink = LogSink()
        val q = queue(file(), max = 2, sink = sink)
        val p1 = ev("_bcs.install_detected"); val p2 = ev("_bcs.session_started"); val p3 = ev("_bcs.android.app_updated")
        q.enqueue(p1); q.enqueue(p2); q.enqueue(p3)
        assertThat(q.checkout()).containsExactly(p2, p3).inOrder()
        assertThat(sink.lines.any { it.contains("queue_full") }).isTrue()
    }

    @Test fun inFlightEventsAreNeverEvicted() {
        val q = queue(file(), max = 2)
        val a = ev("a"); val b = ev("b")
        q.enqueue(a); q.enqueue(b)
        assertThat(q.checkout()).containsExactly(a, b)
        val c = ev("c"); val d = ev("d")
        q.enqueue(c); q.enqueue(d)
        // a and b are in flight, so each new arrival is the only candidate and is sacrificed.
        assertThat(q.checkout()).isEmpty()
        q.release(listOf(a.id, b.id))
        assertThat(q.checkout()).containsExactly(a, b).inOrder()
    }

    @Test fun loweringTheCapEvictsNowWithTheSwiftLineAndPersists() {
        val sink = LogSink()
        val f = file()
        val q = queue(f, max = 10, sink = sink)
        val events = (0 until 5).map { ev("e$it") }
        events.forEach { q.enqueue(it) }
        q.setMaxEvents(10) // unchanged: no-op
        assertThat(sink.lines).isEmpty()
        q.setMaxEvents(3)
        assertThat(sink.lines).containsExactly("maxQueuedEvents lowered to 3 — dropped 2 oldest event(s) (reason: queue_full)")
        assertThat(queue(f).checkout()).containsExactlyElementsIn(events.drop(2)).inOrder()
        q.setMaxEvents(3) // unchanged again: nothing new
        assertThat(sink.lines).hasSize(1)
    }

    @Test fun raisingTheCapEvictsNothing() {
        val sink = LogSink()
        val q = queue(file(), max = 2, sink = sink)
        q.enqueue(ev("a")); q.enqueue(ev("b"))
        q.setMaxEvents(5)
        q.enqueue(ev("c")); q.enqueue(ev("d"))
        assertThat(q.pendingCount).isEqualTo(4)
        assertThat(sink.lines).isEmpty()
    }
}
