package com.fanxielab.beaconstat

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONException
import org.json.JSONObject

internal data class HandshakeResponse(val siteToken: String, val serverTime: String)

/** The delivery decision for one batch. Port of Swift's `HTTPStatusClassifier`. */
internal sealed interface Delivery {
    /** 2xx. [report] is only present for a readable 202 body. */
    data class Accepted(val status: Int, val report: IngestReport?) : Delivery

    /** 4xx that resending cannot fix (400, 403, 404, 422, 451...), or an unexpected 1xx/3xx. */
    data class Dropped(val status: Int) : Delivery

    /** 413: a smaller batch may work. */
    data object Shrink : Delivery

    /** 401: stop sending. */
    data object Unauthorized : Delivery

    /** 408, 429, 5xx, timeouts and I/O errors. */
    data class Retry(val retryAfterSeconds: Long?) : Delivery
}

/** Why a handshake failed. Swift's core halts on 401 and retries everything else. */
internal sealed class HandshakeFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized : HandshakeFailure("handshake answered 401")

    /** [status] is null when there was no HTTP answer (I/O error, timeout, unreadable body). */
    class Other(val status: Int?, cause: Throwable?) : HandshakeFailure("handshake failed (status=$status)", cause)
}

/**
 * Thin `HttpURLConnection` transport. Signing and timestamps are computed by the caller; the body
 * is written once from the bytes given and never re-encoded.
 */
internal class Transport(
    private val baseUrl: URL,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    fun handshake(
        publicKey: String,
        fingerprint: String,
        productVersion: String,
        environmentType: String,
    ): Result<HandshakeResponse> {
        val body = JsonWriter.write(
            mapOf(
                "environmentType" to environmentType,
                "fingerprint" to fingerprint,
                "productVersion" to productVersion,
            ),
        ).toByteArray(Charsets.UTF_8)
        return try {
            val response = post("v1/handshake", body, mapOf("x-api-key" to publicKey), readBody = { it == 200 })
            if (response.status == 401) {
                Result.failure(HandshakeFailure.Unauthorized())
            } else if (response.status != 200) {
                Result.failure(HandshakeFailure.Other(response.status, null))
            } else {
                val json = JSONObject(response.body)
                val token = json.opt("siteToken") as? String
                val time = json.opt("serverTime") as? String
                if (token == null || time == null) {
                    Result.failure(HandshakeFailure.Other(200, null))
                } else {
                    Result.success(HandshakeResponse(token, time))
                }
            }
        } catch (e: IOException) {
            Result.failure(HandshakeFailure.Other(null, e))
        } catch (e: JSONException) {
            Result.failure(HandshakeFailure.Other(200, e))
        } catch (e: RuntimeException) {
            Result.failure(HandshakeFailure.Other(null, e))
        }
    }

    /**
     * [idempotencyKey] is stable across retries of the same batch. It travels as a header (the
     * ingest DTO rejects unknown body fields) and sits outside the signed payload.
     */
    fun sendBatch(
        body: ByteArray,
        publicKey: String,
        siteToken: String,
        signature: String,
        timestamp: String,
        idempotencyKey: String,
        isTest: Boolean,
    ): Delivery {
        val path = if (isTest) "v1/debug/events" else "v1/events"
        val headers = mapOf(
            "x-api-key" to publicKey,
            "x-site-token" to siteToken,
            "x-signature" to signature,
            "x-timestamp" to timestamp,
            "x-idempotency-key" to idempotencyKey,
        )
        val response = try {
            post(path, body, headers, readBody = { it == 202 })
        } catch (_: IOException) {
            return Delivery.Retry(null)
        } catch (_: RuntimeException) {
            return Delivery.Retry(null)
        }
        return classify(response.status, response.body, response.retryAfterSeconds)
    }

    internal companion object {
        /** Swift's log line for a 2xx that is not 202; the core logs it (Transport has no logger). */
        fun nonAcceptedStatusMessage(status: Int): String =
            "ingest answered $status instead of 202 \u2014 treating the batch as accepted; " +
                "check for a captive portal or a proxy"

        fun classify(status: Int, body: String, retryAfterSeconds: Long?): Delivery = when (status) {
            // The contract says 202; any other 2xx is accepted too (a portal's 200 must not loop).
            in 200..299 -> Delivery.Accepted(status, if (status == 202) IngestReport.parse(body) else null)
            401 -> Delivery.Unauthorized
            413 -> Delivery.Shrink
            408, 429 -> Delivery.Retry(retryAfterSeconds)
            in 400..499 -> Delivery.Dropped(status)
            in 500..599 -> Delivery.Retry(retryAfterSeconds)
            // Not an HTTP answer at all (HttpURLConnection reports -1): a network error.
            in Int.MIN_VALUE..99 -> Delivery.Retry(null)
            // 1xx-adjacent leftovers and 3xx (redirects are not followed): never retried forever.
            else -> Delivery.Dropped(status)
        }
    }

    private class Response(val status: Int, val body: String, val retryAfterSeconds: Long?)

    private fun post(
        path: String,
        body: ByteArray,
        headers: Map<String, String>,
        readBody: (Int) -> Boolean,
    ): Response {
        val connection = URL(joinPath(path)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) connection.setRequestProperty(k, v)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val text = if (readBody(status)) {
                connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            } else {
                (if (status >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() }
                ""
            }
            return Response(status, text, parseRetryAfter(connection.getHeaderField("Retry-After")))
        } finally {
            connection.disconnect()
        }
    }

    private fun joinPath(path: String): String {
        val base = baseUrl.toString()
        return if (base.endsWith("/")) base + path else "$base/$path"
    }

    /** Seconds (integer) or an HTTP date relative to now; never negative, clamped to 900. */
    private fun parseRetryAfter(value: String?): Long? {
        val trimmed = value?.trim()
        if (trimmed.isNullOrEmpty()) return null
        val seconds = trimmed.toLongOrNull()?.takeIf { trimmed.all { c -> c.isDigit() || c == '-' } }
        val parsed = seconds ?: try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            format.timeZone = TimeZone.getTimeZone("GMT")
            (format.parse(trimmed)!!.time - nowMillis()) / 1000
        } catch (_: ParseException) {
            return null
        }
        return parsed.coerceIn(0, RetryPolicy.MAX_RETRY_AFTER_SECONDS)
    }
}
