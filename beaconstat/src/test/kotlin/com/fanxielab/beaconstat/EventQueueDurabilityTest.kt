package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventQueueDurabilityTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = tmp.root.resolve("queue.json")

    @Test fun unacknowledgedCheckoutReplaysSameIdsAndIdempotencyKey() {
        val f = file()
        val q1 = queue(f)
        repeat(3) { q1.enqueue(ev("e$it", mapOf("a" to "b"))) }
        val before = q1.checkout()
        // process dies before the 202: no acknowledge
        val after = queue(f).checkout()
        assertThat(after.map { it.id }).containsExactlyElementsIn(before.map { it.id }).inOrder()
        assertThat(IdempotencyKey.forBatch(after)).isEqualTo(IdempotencyKey.forBatch(before))
    }

    @Test fun truncatedFileLoadsEmptyLogsOnceAndNextEnqueueRewrites() {
        val f = file()
        val q = queue(f)
        q.enqueue(ev("a", mapOf("k" to "v")))
        q.enqueue(ev("b"))
        val full = f.readBytes()
        f.writeBytes(full.copyOf(10))
        val sink = LogSink()
        val reloaded = queue(f, sink = sink)
        assertThat(reloaded.pendingCount).isEqualTo(0)
        assertThat(sink.lines).hasSize(1)
        assertThat(sink.lines[0]).matches("queued events were unreadable \\(10 bytes\\) and have been discarded: .+ \\(reason: queue_unreadable\\)")
        val e = ev("c")
        reloaded.enqueue(e)
        assertThat(queue(f).checkout()).containsExactly(e)
    }

    @Test fun aPartlyMalformedFileKeepsTheGoodEventsAndSaysHowManyWereDiscarded() {
        val f = file()
        val good = ev("good")
        f.writeText("""{"events":[${good.toJson()},{"name":1},"junk"],"version":1}""")
        val sink = LogSink()
        val q = queue(f, sink = sink)
        assertThat(q.checkout()).containsExactly(good)
        assertThat(sink.lines).containsExactly(
            "2 malformed queued event(s) could not be read and have been discarded; the other 1 were kept (reason: queue_unreadable)",
        )
    }

    @Test fun aFileWhoseEventsAreAllMalformedUsesTheWholeFileLine() {
        val f = file()
        f.writeText("""{"events":[{"name":1}],"version":1}""")
        val sink = LogSink()
        assertThat(queue(f, sink = sink).pendingCount).isEqualTo(0)
        assertThat(sink.lines.single()).matches("queued events were unreadable \\(\\d+ bytes\\) and have been discarded: .+ \\(reason: queue_unreadable\\)")
    }

    @Test fun missingFileIsSilentlyEmpty() {
        val sink = LogSink()
        assertThat(queue(file(), sink = sink).pendingCount).isEqualTo(0)
        assertThat(sink.lines).isEmpty()
    }

    @Test fun writeAtomicallyRoundTripsAndLeavesNoTempFiles() {
        val f = tmp.root.resolve("d/x.bin")
        assertThat(readOrNull(f)).isNull()
        assertThat(writeAtomically(f, byteArrayOf(1, 2, 3))).isTrue()
        assertThat(writeAtomically(f, byteArrayOf(4, 5))).isTrue()
        assertThat(readOrNull(f)).isEqualTo(byteArrayOf(4, 5))
        assertThat(f.parentFile!!.list()!!.toList()).containsExactly("x.bin")
    }

    @Test fun aTempFileLeftByAKilledWriteIsOverwrittenNotMultiplied() {
        val f = tmp.root.resolve("d/x.bin")
        f.parentFile!!.mkdirs()
        f.parentFile!!.resolve("x.bin.tmp").writeBytes(ByteArray(1000) { 7 }) // a write killed before its rename
        assertThat(writeAtomically(f, byteArrayOf(1))).isTrue()
        assertThat(readOrNull(f)).isEqualTo(byteArrayOf(1))
        assertThat(f.parentFile!!.list()!!.toList()).containsExactly("x.bin")
    }

    @Test fun fromJsonTreatsBlankIdAsMissing() {
        val e = Event.fromJson("""{"id":"  ","name":"n","time":"t"}""")!!
        assertThat(e.id.trim()).isNotEmpty()
        assertThat(e.id).matches("[0-9a-f-]{36}")
    }

    @Test fun fromJsonRejectsNonStringPropertyValues() {
        assertThat(Event.fromJson("""{"id":"i","name":"n","time":"t","properties":{"a":1}}""")).isNull()
        assertThat(Event.fromJson("""{"id":"i","name":"n","time":"t","properties":{"a":true}}""")).isNull()
        assertThat(Event.fromJson("""{"id":"i","name":"n","time":"t","properties":{"a":null}}""")).isNull()
        assertThat(Event.fromJson("""{"id":"i","name":"n","time":"t","properties":{"a":"1"}}""")).isNotNull()
    }
}
