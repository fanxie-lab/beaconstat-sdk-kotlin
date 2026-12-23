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
}
