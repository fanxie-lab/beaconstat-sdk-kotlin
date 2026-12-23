package com.fanxielab.beaconstat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IngestReportTest {
    @Test fun decodesTheFullAcceptedBody() {
        val body = """{"success":true,"eventsQueued":2,"rejected":1,
            "rejections":[{"index":1,"reason":"time_out_of_range"}],
            "adjustments":[
              {"index":0,"field":"name","from":"Bad Name","to":"bad_name","reason":"renamed"},
              {"index":0,"field":"properties","key":"k","reason":"value_too_long"},
              {"field":"environment","from":"x","to":"production","reason":"renamed"}],
            "adjustmentsTruncated":4}"""
        val r = IngestReport.parse(body)!!
        assertEquals(2, r.eventsQueued)
        assertEquals(listOf(IngestReport.Rejection(1, "time_out_of_range")), r.rejections)
        assertEquals(3, r.adjustments.size)
        assertEquals(IngestReport.Adjustment(0, "name", null, "Bad Name", "bad_name", "renamed"), r.adjustments[0])
        assertEquals("k", r.adjustments[1].key)
        assertNull(r.adjustments[2].index)
        assertEquals(4, r.adjustmentsTruncated)
        assertEquals(0, r.unreadableEntries)
    }

    @Test fun olderServerBodyDecodesToAnEmptyReport() {
        val r = IngestReport.parse("""{"success":true,"eventsQueued":3,"rejected":0}""")!!
        assertEquals(3, r.eventsQueued)
        assertEquals(emptyList<IngestReport.Rejection>(), r.rejections)
        assertEquals(0, r.unreadableEntries)
    }

    @Test fun oneMalformedEntryCostsOnlyItself() {
        val body = """{"rejections":[{"index":0,"reason":"a"},{"index":"x"},{"index":2,"reason":"c"}],
            "adjustments":[{"field":"name","reason":"renamed"},"junk"]}"""
        val r = IngestReport.parse(body)!!
        assertEquals(2, r.rejections.size)
        assertEquals(1, r.adjustments.size)
        assertEquals(2, r.unreadableEntries)
    }

    @Test fun nonArrayFieldCountsOnce() {
        val r = IngestReport.parse("""{"rejections":"nope"}""")!!
        assertEquals(1, r.unreadableEntries)
    }

    @Test fun emptyAndNonJsonBodiesGiveNoReport() {
        assertNull(IngestReport.parse(""))
        assertNull(IngestReport.parse("<html>portal</html>"))
    }

    @Test fun jsonThatIsNotAReportIsOneUnreadableEntry() {
        val r = IngestReport.parse("[1,2]")
        assertNotNull(r)
        assertEquals(1, r!!.unreadableEntries)
    }
}
