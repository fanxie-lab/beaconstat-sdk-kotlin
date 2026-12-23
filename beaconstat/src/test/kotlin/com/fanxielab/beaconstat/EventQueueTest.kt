package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = tmp.root.resolve("sub/queue.json")

    @Test fun enqueuePersistsImmediately() {
        val f = file()
        val e = ev("a", mapOf("k" to "v"))
        assertThat(queue(f).enqueue(e)).isEqualTo(EnqueueResult.Queued)
        val again = queue(f)
        assertThat(again.pendingCount).isEqualTo(1)
        assertThat(again.checkout()).containsExactly(e)
    }

    @Test fun checkoutMarksInFlightAckDeletesReleaseRestoresOrder() {
        val f = file()
        val q = queue(f)
        val es = (1..4).map { ev("e$it") }
        es.forEach { q.enqueue(it) }
        val first = q.checkout(maxEvents = 2)
        assertThat(first).containsExactly(es[0], es[1]).inOrder()
        assertThat(q.pendingCount).isEqualTo(2)
        assertThat(q.checkout(maxEvents = 1)).containsExactly(es[2])
        q.release(listOf(es[2].id, es[0].id))
        // released events are selectable again, in original order
        assertThat(q.checkout(maxEvents = 10)).containsExactly(es[0], es[2], es[3]).inOrder()
        q.acknowledge(listOf(es[0].id, es[1].id))
        assertThat(queue(f).pendingCount).isEqualTo(2) // es[2], es[3] remain on disk
    }

    @Test fun checkoutStopsAt100Events() {
        val q = queue(file())
        repeat(150) { q.enqueue(ev("e$it")) }
        assertThat(q.checkout()).hasSize(100)
        assertThat(q.pendingCount).isEqualTo(50)
    }

    @Test fun purgeEmptiesQueueAndFile() {
        val f = file()
        val q = queue(f)
        q.enqueue(ev("a"))
        q.checkout()
        q.purge()
        assertThat(q.pendingCount).isEqualTo(0)
        assertThat(queue(f).pendingCount).isEqualTo(0)
    }

    @Test fun failedWriteLogsEachFailureAndDurabilityNoticeOnceAndKeepsMemoryState() {
        val blocker = tmp.newFile("blocker")
        val sink = LogSink()
        val q = EventQueue(blocker.resolve("queue.json"), 500, sink.log)
        q.enqueue(ev("a"))
        q.enqueue(ev("b"))
        assertThat(q.pendingCount).isEqualTo(2)
        assertThat(sink.lines.count { it.contains("(reason: queue_not_persisted)") }).isEqualTo(2)
        assertThat(sink.lines.first()).startsWith("1 queued event(s) could not be persisted: ")
        assertThat(sink.lines.count { it == "the event queue is no longer durable — writes to disk are failing, so queued events will not survive termination" }).isEqualTo(1)
    }
}
