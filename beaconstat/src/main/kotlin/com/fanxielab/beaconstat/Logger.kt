package com.fanxielab.beaconstat

internal enum class LogLevel { Debug, Warning }

internal fun interface LogOutput {
    fun log(level: LogLevel, message: String)
}

/**
 * Diagnostics. Port of Swift's `Logger`: debug lines appear only with `debugLogging`, and the message
 * is not even built otherwise; warnings always appear.
 *
 * **Privacy invariant** (enforced by `LoggerPrivacyTest`): no property value, environment value,
 * credential or site token is ever passed here. Call sites log event names, property keys, reason codes,
 * statuses and counts.
 */
internal class Logger(internal val enabled: Boolean, private val sink: LogOutput = ANDROID) {
    inline fun debug(message: () -> String) {
        if (enabled) emit(LogLevel.Debug, message())
    }

    fun warn(message: String) = emit(LogLevel.Warning, message)

    @PublishedApi internal fun emit(level: LogLevel, message: String) {
        try {
            sink.log(level, message)
        } catch (_: Throwable) {
            // Logging must never take the host down.
        }
    }

    companion object {
        const val TAG = "Beaconstat"

        val ANDROID = LogOutput { level, message ->
            when (level) {
                LogLevel.Debug -> android.util.Log.d(TAG, message)
                LogLevel.Warning -> android.util.Log.w(TAG, message)
            }
        }
    }
}
