package com.fanxielab.beaconstat

/** Backoff schedule for flush retries. Port of Swift's `RetryPolicy`. */
internal class RetryPolicy(private val maxRetries: Int, private val random: () -> Double) {

    /**
     * Delay in milliseconds before retry [attempt] (1-based), or null when the round is spent
     * (`attempt < 1` or `attempt > maxRetries`).
     *
     * A [retryAfterSeconds] from the server wins over the schedule, clamped to 900 s and still
     * jittered (+0..min(20 %, 10 s)). Otherwise equal jitter: `b/2 + random * b/2` with
     * `b = min(2^attempt, 30)` seconds.
     */
    fun delayMillisFor(attempt: Int, retryAfterSeconds: Long?): Long? {
        if (attempt < 1 || attempt > maxRetries) return null
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            val honoured = minOf(retryAfterSeconds, MAX_RETRY_AFTER_SECONDS).toDouble()
            return toMillis(honoured + random() * minOf(honoured * 0.2, 10.0))
        }
        val ceiling = minOf(Math.pow(BASE_SECONDS, attempt.toDouble()), CAP_SECONDS)
        return toMillis(ceiling / 2 + random() * (ceiling / 2))
    }

    private fun toMillis(seconds: Double): Long = (seconds * 1000).toLong()

    internal companion object {
        const val NEXT_ROUND_MILLIS: Long = 300_000L
        const val CAP_SECONDS: Double = 30.0
        const val MAX_RETRY_AFTER_SECONDS: Long = 900
        private const val BASE_SECONDS: Double = 2.0
    }
}
