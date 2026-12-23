package com.fanxielab.beaconstat

import java.net.URL

/**
 * The delivery half of [BeaconstatCore]: handshake, batching, signing, sending, acknowledging and
 * retrying. Port of the delivery extension of Swift's `BeaconstatCore`. Split out by responsibility;
 * it shares the core's thread and every method must be called on it.
 */
internal class Courier(
    private val core: BeaconstatCore,
    private val deps: CoreDeps,
    tokenStoreLazy: Lazy<TokenStore>,
) {
    private val tokenStore by tokenStoreLazy
    private val logger get() = core.logger
    private val clock = deps.clock

    private var transport: Transport? = null
    var environment: Map<String, String> = emptyMap()
        private set
    private var routesToTest = false
    private var environmentType = "production"
    private var siteToken: String? = null
    /** At most one handshake in flight, so the many triggers that ask for one collapse into one request. */
    private var handshaking = false
    /** Exactly one batch in flight: the queue permits concurrent checkouts, so this is the guard. */
    private var flushing = false
    private var stoppedForAuth = false
    private var retryCount = 0
    private var retryTimer: Cancellable? = null
    private var flushTimer: Cancellable? = null
    /** Encoded-size budget for the events of one batch; halves on a 413 (Swift H3). */
    private var batchByteBudget = MAX_BATCH_BYTES
    /** Bumped when credentials or identity change, so a late handshake answer for the old ones is ignored. */
    private var generation = 0
    /** The key the stored token was obtained for, as far as this process knows. Survives `shutdown()`. */
    private var lastPublicKey: String? = null

    fun configure(c: CoreConfig, url: URL, environment: Map<String, String>, routesToTest: Boolean, environmentType: String) {
        this.environment = environment
        // environment and productVersion share the request body with the events (Swift EventQueue.swift:32-34).
        val environmentBytes = JsonWriter.write(environment).toByteArray(Charsets.UTF_8).size
        batchByteBudget = maxOf(MIN_BATCH_BYTES, MAX_BATCH_BYTES - environmentBytes)
        // A token belongs to the key it was issued for: a new key must not send under the old one's token.
        if (lastPublicKey != null && lastPublicKey != c.publicKey) tokenStore.clear()
        lastPublicKey = c.publicKey
        // Read back the token an earlier handshake persisted: an offline launch can still send (Swift C1).
        siteToken = tokenStore.get()
        stoppedForAuth = false // a reconfigure recovers from a 401
        retryCount = 0
        retryTimer?.cancel(); retryTimer = null
        this.routesToTest = routesToTest
        this.environmentType = environmentType
        transport = deps.transportFactory(url)
        generation++
    }

    /** `shutdown()`: the next `configure` starts from the stored token again. */
    fun reset() {
        transport = null
        siteToken = null
        generation++
    }

    fun forgetToken() {
        siteToken = null
        tokenStore.clear()
        generation++
    }

    fun refreshEnvironment(fresh: Map<String, String>) {
        environment = LinkedHashMap(environment).apply { putAll(fresh) }
    }

    // ---- Timers ----

    fun startFlushTimer(intervalMillis: Long) {
        flushTimer?.cancel()
        flushTimer = timer(intervalMillis, repeating = true) { flush() }
    }

    fun stopTimers() {
        flushTimer?.cancel(); flushTimer = null
        retryTimer?.cancel(); retryTimer = null
        retryCount = 0
    }

    /** A cancellable timer whose action runs on the core thread; a cancelled one never fires, even if already due. */
    private fun timer(delayMillis: Long, repeating: Boolean, action: () -> Unit): Cancellable {
        var cancelled = false
        var handle: Cancellable? = null
        fun arm() {
            handle = deps.scheduler.schedule(delayMillis, Runnable {
                core.guarded {
                    if (!cancelled) {
                        if (repeating) arm()
                        action()
                    }
                }
            })
        }
        arm()
        return Cancellable { cancelled = true; handle?.cancel() }
    }

    // ---- Handshake ----

    /**
     * Obtains a site token. Any flush trigger may call it: without [force] it does nothing while a token
     * is held, and at most one runs at a time. [force] is the once-per-configure handshake, which runs
     * even with a cached token so server time is synced and the fingerprint registered.
     */
    fun requestHandshake(force: Boolean = false) {
        if (handshaking || stoppedForAuth || !core.isSendingAllowed()) return
        if (!force && siteToken != null) return
        val c = core.config ?: return
        val t = transport ?: return
        val installId = core.installId() ?: return
        val fp = fingerprint(deps.packageName, installId)
        val productVersion = productVersion(c)
        val envType = environmentType
        val gen = generation
        handshaking = true
        deps.scheduler.io {
            val result = try {
                t.handshake(c.publicKey, fp, productVersion, envType)
            } catch (e: Throwable) {
                Result.failure(HandshakeFailure.Other(null, e))
            }
            core.post { onHandshake(result, gen) }
        }
    }

    private fun onHandshake(result: Result<HandshakeResponse>, gen: Int) {
        handshaking = false
        if (!core.isSendingAllowed()) return // opted out mid-handshake
        if (gen != generation) {
            // Answer for credentials or an identity that no longer apply.
            if (core.config != null) requestHandshake(force = true)
            return
        }
        result.onSuccess { response ->
            siteToken = response.siteToken
            tokenStore.set(response.siteToken)
            if (!clock.applyServerTime(response.serverTime)) {
                logger.debug { "handshake serverTime could not be read — event times keep the device clock" }
            }
            retryCount = 0
            retryTimer?.cancel(); retryTimer = null
            // A token just arrived: send what accumulated without one.
            flush()
        }.onFailure { error ->
            when (error) {
                is HandshakeFailure.Unauthorized -> {
                    logger.debug { "handshake unauthorized — halting until reconfigured" }
                    stoppedForAuth = true
                }
                else -> {
                    val status = (error as? HandshakeFailure.Other)?.status
                    val what = if (status != null) "status $status" else "no response"
                    logger.debug { "handshake failed ($what) — will retry on backoff, the periodic flush, reconnect, or the next batch" }
                    if (siteToken != null) {
                        // A token from an earlier run still works: send what waited for this handshake.
                        // A failed send schedules its own retry.
                        flush()
                    } else {
                        scheduleRetry(retryAfterSeconds = null) // Retry-After is not honoured for handshakes
                    }
                }
            }
        }
    }

    // ---- Flush ----

    /** Sends one batch (≤ 100 events, ≤ the byte budget). One in flight at a time. */
    fun flush() {
        if (flushing || stoppedForAuth || !core.isSendingAllowed()) return
        // A handshake in flight is about to change the token or the clock skew; its success path flushes.
        if (handshaking) return
        val c = core.config ?: return
        val t = transport ?: return
        val q = core.queueOrNull() ?: return
        val token = siteToken
        if (token == null) {
            // No token yet, or this launch's handshake failed: re-handshake on this trigger, but only
            // with something to send, so an idle offline app does not poll.
            if (q.pendingCount > 0) requestHandshake()
            return
        }
        // Select → encode → sign → checkout, as one uninterrupted step on this thread. checkout() marks
        // the events in flight without touching the disk; an encode failure releases them untouched.
        val batch = q.checkout(MAX_EVENTS_PER_BATCH, batchByteBudget)
        if (batch.isEmpty()) return
        val ids = batch.map { it.id }
        val body = try {
            PayloadEncoder.encode(EventBatch(productVersion(c), environment, batch), c.sendEventIds)
        } catch (_: Exception) {
            q.release(ids)
            logger.debug { "could not encode a batch of ${batch.size} event(s) — leaving it queued" }
            return
        }
        // Derived from the event ids, so a retry of this batch carries the same key (Swift H6).
        val idempotencyKey = IdempotencyKey.forBatch(batch)
        val timestamp = clock.nowIso8601()
        val signature = Signer.sign(body, c.publicKey, c.hmacSecret, timestamp)
        val isTest = routesToTest
        val gen = generation
        flushing = true
        deps.scheduler.io {
            val delivery = try {
                t.sendBatch(body, c.publicKey, token, signature, timestamp, idempotencyKey, isTest)
            } catch (_: Throwable) {
                Delivery.Retry(null)
            }
            core.post {
                flushing = false
                // Opted out mid-flight: the purge already dropped this batch; nothing to acknowledge.
                if (core.isOptedOut) return@post
                if (gen != generation && delivery !is Delivery.Accepted) {
                    // Sent under credentials or a token that no longer apply (a reconfigure or shutdown
                    // came in meanwhile): the answer says nothing about the current ones, so a 401 must
                    // not halt them. Put the events back for the current configuration to send.
                    logger.debug { "a batch sent under the previous configuration was not accepted — requeueing it for the current one" }
                    core.queueOrNull()?.release(ids)
                    flush()
                    return@post
                }
                handleDelivery(delivery, batch, ids)
            }
        }
    }

    /** Every path either acknowledges (gone for good) or releases (selectable again) the batch. */
    private fun handleDelivery(delivery: Delivery, batch: List<Event>, ids: List<String>) {
        val q = core.queueOrNull()
        when (delivery) {
            is Delivery.Accepted -> {
                if (delivery.status != 202) logger.debug { Transport.nonAcceptedStatusMessage(delivery.status) }
                delivery.report?.let { report -> ingestReportLines(report, batch).forEach { line -> logger.debug { line } } }
                q?.acknowledge(ids)
                retryCount = 0
                retryTimer?.cancel(); retryTimer = null
                if ((q?.pendingCount ?: 0) > 0) flush() // drain
            }
            is Delivery.Dropped ->
                if (delivery.status in 400..499) {
                    dropPoisonBatch(ids, "was rejected and retrying cannot help", "batch_rejected")
                } else {
                    dropPoisonBatch(ids, "got an unexpected status (${delivery.status})", "unexpected_status")
                }
            Delivery.Shrink -> handlePayloadTooLarge(ids)
            Delivery.Unauthorized -> {
                logger.debug { "unauthorized — requeueing and halting until reconfigured" }
                q?.release(ids)
                stoppedForAuth = true
            }
            is Delivery.Retry -> {
                val why = delivery.retryAfterSeconds?.let { "server asked to retry after ${it}s" } ?: "retryable status or network error"
                logger.debug { "flush failed ($why) — requeueing for retry" }
                q?.release(ids)
                scheduleRetry(delivery.retryAfterSeconds)
            }
        }
    }

    private fun dropPoisonBatch(ids: List<String>, reason: String, code: String) {
        logger.debug { "batch $reason — dropping it rather than blocking every event behind it (reason: $code)" }
        val q = core.queueOrNull()
        q?.acknowledge(ids)
        retryCount = 0
        if ((q?.pendingCount ?: 0) > 0) flush()
    }

    /**
     * 413: the same events in smaller pieces may be accepted. The budget halves toward a floor; at the
     * floor, or for a single event, the batch is dropped, so a proxy that 413s everything cannot loop.
     */
    private fun handlePayloadTooLarge(ids: List<String>) {
        if (ids.size <= 1 || batchByteBudget <= MIN_BATCH_BYTES) {
            dropPoisonBatch(ids, "was rejected as too large (413) and cannot be made smaller", "batch_rejected")
            return
        }
        batchByteBudget = maxOf(MIN_BATCH_BYTES, batchByteBudget / 2)
        logger.debug { "batch too large (413) — halving the budget to $batchByteBudget bytes and retrying the same events in smaller pieces" }
        core.queueOrNull()?.release(ids)
        scheduleRetry(retryAfterSeconds = null)
    }

    private fun scheduleRetry(retryAfterSeconds: Long?) {
        val c = core.config ?: return
        retryCount++
        val delay = RetryPolicy(c.maxRetries, deps.random).delayMillisFor(retryCount, retryAfterSeconds)
        if (delay == null) {
            retryCount = 0
            scheduleNextRound(c)
            return
        }
        scheduleRetryTimer(delay)
    }

    /**
     * The round's attempts are spent. Start a fresh round in minutes rather than waiting up to 4 h for
     * the periodic flush, jittered so a fleet does not return together, and never later than the flush
     * interval (Swift `exhaustedRoundDelay(cappedBy:)`). `maxRetries = 0` means no retry timer at all.
     */
    private fun scheduleNextRound(c: CoreConfig) {
        if (c.maxRetries <= 0) return
        val pending = core.queueOrNull()?.pendingCount ?: 0
        if (pending == 0) return
        val ceiling = minOf(RetryPolicy.NEXT_ROUND_MILLIS, maxOf(1_000L, core.flushIntervalMillis(c)))
        val delay = (ceiling / 2 + deps.random() * (ceiling / 2)).toLong()
        logger.debug { "retries exhausted with $pending event(s) queued — trying again in ${delay / 1000}s rather than waiting for the periodic flush" }
        scheduleRetryTimer(delay)
    }

    private fun scheduleRetryTimer(delayMillis: Long) {
        retryTimer?.cancel()
        retryTimer = timer(delayMillis, repeating = false) { flush() }
    }

    private fun productVersion(c: CoreConfig): String = c.productVersion ?: environment["app.version"] ?: "0.0.0"

    private companion object {
        const val MAX_EVENTS_PER_BATCH = 100
        const val MAX_BATCH_BYTES = 80 * 1024
        const val MIN_BATCH_BYTES = 4 * 1024
    }
}
