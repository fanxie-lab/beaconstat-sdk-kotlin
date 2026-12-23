package com.fanxielab.beaconstat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    @Test fun equalJitterStaysWithinHalfToFullCeiling() {
        for (attempt in 1..3) {
            val ceiling = minOf(Math.pow(2.0, attempt.toDouble()), 30.0) * 1000
            val low = RetryPolicy(3) { 0.0 }.delayMillisFor(attempt, null)!!
            val high = RetryPolicy(3) { 0.999999 }.delayMillisFor(attempt, null)!!
            assertEquals(ceiling / 2, low.toDouble(), 1.0)
            assertTrue("attempt $attempt high=$high", high <= ceiling && high >= ceiling * 0.99)
        }
    }

    @Test fun backoffIsCappedAtThirtySeconds() {
        val delay = RetryPolicy(20) { 0.999999 }.delayMillisFor(12, null)!!
        assertTrue(delay <= 30_000)
        assertTrue(delay >= 29_000)
    }

    @Test fun retryAfterIsHonouredOverTheScheduleAndJittered() {
        val low = RetryPolicy(3) { 0.0 }.delayMillisFor(1, 60)!!
        val high = RetryPolicy(3) { 0.999999 }.delayMillisFor(1, 60)!!
        assertEquals(60_000L, low)
        assertTrue(high in 60_000L..70_000L)
    }

    @Test fun absurdRetryAfterClampsToNineHundredSeconds() {
        val delay = RetryPolicy(3) { 0.0 }.delayMillisFor(1, 999_999)!!
        assertEquals(900_000L, delay)
        assertTrue(RetryPolicy(3) { 0.999999 }.delayMillisFor(1, 999_999)!! <= 910_000L)
    }

    @Test fun roundIsSpentAfterMaxRetries() {
        val policy = RetryPolicy(3) { 0.5 }
        assertTrue(policy.delayMillisFor(3, null) != null)
        assertNull(policy.delayMillisFor(4, null))
        assertNull(policy.delayMillisFor(0, null))
        assertEquals(300_000L, RetryPolicy.NEXT_ROUND_MILLIS)
    }
}
