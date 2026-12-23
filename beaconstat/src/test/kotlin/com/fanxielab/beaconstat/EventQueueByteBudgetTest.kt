package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventQueueByteBudgetTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = tmp.root.resolve("queue.json")
    private fun big(n: Int, name: String = "big") = ev(name, mapOf("k" to "x".repeat(n)))

    @Test fun checkoutStopsAtByteBudget() {
        val q = queue(file())
        repeat(5) { q.enqueue(big(1000)) }
        val batch = q.checkout(maxBytes = 2500)
        assertThat(batch).hasSize(2) // ~1 KB each; a third would pass 2500
        assertThat(q.checkout(maxBytes = 2500)).hasSize(2)
    }

    @Test fun neverReturnsEmptyWhilePending() {
        val q = queue(file())
        q.enqueue(big(5000))
        q.enqueue(big(10))
        assertThat(q.checkout(maxBytes = 100)).hasSize(1)
        assertThat(q.checkout(maxBytes = 100)).hasSize(1)
        assertThat(q.checkout(maxBytes = 100)).isEmpty()
    }

    @Test fun defaultBudgetIs80Kb() {
        val q = queue(file())
        repeat(3) { q.enqueue(big(40 * 1024)) } // 40 KB each, under the 64 KB cap
        assertThat(q.checkout()).hasSize(1)
    }

    @Test fun eventsOver64KbAreRefusedWithLog() {
        val sink = LogSink()
        val q = queue(file(), sink = sink)
        val r = q.enqueue(big(64 * 1024 + 1, "secret_name"))
        assertThat(r).isEqualTo(EnqueueResult.Refused("event_too_large"))
        assertThat(q.pendingCount).isEqualTo(0)
        assertThat(sink.lines.single()).contains("event_too_large")
        assertThat(sink.lines.single()).doesNotContain("xxxx")
    }

    @Test fun legalMaximalEventIsAccepted() {
        val q = queue(file())
        val props = (1..50).associate { "key$it" to "x".repeat(1024) }
        assertThat(q.enqueue(ev("max", props))).isEqualTo(EnqueueResult.Queued)
    }
}
