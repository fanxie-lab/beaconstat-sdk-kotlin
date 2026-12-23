package com.fanxielab.beaconstat

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import java.util.Locale
import java.util.TimeZone

/** What kind of build and install this run is. Each flag is independent; none implies another. */
internal data class RunContext(val isDebuggable: Boolean, val isEmulator: Boolean, val isPlayStore: Boolean) {
    companion object {
        private const val PLAY_STORE = "com.android.vending"

        fun from(context: Context): RunContext = RunContext(
            isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            isEmulator = looksLikeEmulator(),
            isPlayStore = installer(context) == PLAY_STORE,
        )

        private fun installer(context: Context): String? = try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= 30) {
                pm.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
            }
        } catch (_: Exception) {
            null
        }

        private fun looksLikeEmulator(): Boolean = looksLikeEmulator(
            Build.FINGERPRINT.orEmpty(), Build.MODEL.orEmpty(), Build.MANUFACTURER.orEmpty(),
            Build.HARDWARE.orEmpty(), Build.PRODUCT.orEmpty(),
        )

        /**
         * Pure decision over the Build fields. A "generic"/"unknown" fingerprint alone is not enough
         * (custom ROMs and GSI builds use it on real hardware); a stronger signal is required.
         */
        fun looksLikeEmulator(
            fingerprint: String, model: String, manufacturer: String,
            hardware: String, product: String,
        ): Boolean =
            hardware == "goldfish" || hardware == "ranchu" ||
                product.contains("sdk_gphone") || product == "google_sdk" || product.contains("emulator") ||
                model.contains("Emulator") || model.contains("Android SDK built for") || model.contains("sdk_gphone") ||
                manufacturer.contains("Genymotion") ||
                fingerprint.contains("emulator")
    }
}

/**
 * Builds the wire `environment` map. All values are strings; absent keys are omitted, never `""`.
 * [stable] holds what cannot change during a run; [perSession] is read at each session start.
 */
internal class EnvironmentCollector(
    private val context: Context,
    private val run: RunContext = RunContext.from(context),
) {
    fun stable(): Map<String, String> {
        val d = linkedMapOf<String, String>()
        d["device.platform"] = "android"
        d["device.manufacturer"] = Build.MANUFACTURER.lowercase(Locale.ROOT)
        d["device.model"] = Build.MODEL
        d["device.os_name"] = "Android"
        d["device.os_version"] = Build.VERSION.RELEASE
        d["device.system_major_version"] = Build.VERSION.RELEASE.substringBefore('.')
        d["device.api_level"] = Build.VERSION.SDK_INT.toString()
        Build.SUPPORTED_ABIS.firstOrNull()?.let { d["device.architecture"] = it }
        d["sdk.name"] = BeaconstatVersion.NAME
        d["sdk.version"] = BeaconstatVersion.VERSION
        d["run_context.is_debug"] = run.isDebuggable.toString()
        d["run_context.is_emulator"] = run.isEmulator.toString()
        d["run_context.is_play_store"] = run.isPlayStore.toString()
        appInfo(d)

        val config = context.resources.configuration
        d.putAll(localeKeys(config.locales.get(0) ?: Locale.getDefault()))
        d["user_preference.layout_direction"] =
            if (config.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) "rtl" else "ltr"
        d["timezone"] = TimeZone.getDefault().id
        return d.filterValues { it.isNotEmpty() }
    }

    fun perSession(collectAccessibility: Boolean): Map<String, String> {
        val config = context.resources.configuration
        val d = linkedMapOf<String, String>()
        d["device.screen_width"] = config.screenWidthDp.toString()
        d["device.screen_height"] = config.screenHeightDp.toString()
        d["device.screen_scale"] = Math.round(context.resources.displayMetrics.density).toString()
        d["device.form_factor"] = if (config.smallestScreenWidthDp >= 600) "tablet" else "phone"
        d["device.orientation"] = if (config.screenHeightDp >= config.screenWidthDp) "portrait" else "landscape"
        val night = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        d["user_preference.color_scheme"] = if (night == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
        if (collectAccessibility) {
            d["accessibility.reduce_motion"] = (animatorScale() == 0f).toString()
            if (Build.VERSION.SDK_INT >= 31) d["accessibility.bold_text"] = (config.fontWeightAdjustment.let { it != Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED && it > 0 }).toString()
            d["accessibility.preferred_content_size"] = contentSizeToken(config.fontScale)
        }
        return d
    }

    private fun appInfo(d: MutableMap<String, String>) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName?.takeIf { it.isNotEmpty() }?.let { d["app.version"] = it }
            d["app.build"] = info.longVersionCode.toString()
        } catch (_: Exception) {
            // Omit the keys; never throw into the host app.
        }
    }

    private fun animatorScale(): Float = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (_: Exception) {
        1f
    }

    companion object {
        /**
         * `locale`, `user_preference.language` and `user_preference.region`, read from the BCP 47 tag so
         * legacy ISO codes come out modern, as on iOS: Hebrew is `he` (not `iw`), Indonesian `id` (not
         * `in`), Yiddish `yi` (not `ji`). `locale` keeps the Apple identifier shape: `en_US`, `zh-Hans_CN`.
         */
        fun localeKeys(locale: Locale): Map<String, String> {
            val parts = locale.toLanguageTag().split('-')
            val language = parts.first().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() && it != "und" } ?: return emptyMap()
            var i = 1
            val script = parts.getOrNull(i)?.takeIf { it.length == 4 && it.all(Char::isLetter) }?.also { i++ }
            val region = parts.getOrNull(i)
                ?.takeIf { (it.length == 2 && it.all(Char::isLetter)) || (it.length == 3 && it.all(Char::isDigit)) }
                ?.uppercase(Locale.ROOT)
            val d = linkedMapOf<String, String>()
            d["locale"] = buildString {
                append(language)
                script?.let { append('-').append(it) }
                region?.let { append('_').append(it) }
            }
            d["user_preference.language"] = language
            region?.let { d["user_preference.region"] = it }
            return d
        }

        /**
         * Maps `Configuration.fontScale` to the content-size tokens shared with Apple's
         * `accessibility.preferred_content_size`:
         *
         * | fontScale | token |
         * |---|---|
         * | < 0.75 | XS |
         * | < 0.85 | S |
         * | < 0.95 | M |
         * | < 1.05 | L |
         * | < 1.15 | XL |
         * | < 1.30 | XXL |
         * | < 1.50 | XXXL |
         * | < 1.70 | AX1 |
         * | < 1.90 | AX2 |
         * | < 2.10 | AX3 |
         * | < 2.30 | AX4 |
         * | ≥ 2.30 | AX5 |
         */
        fun contentSizeToken(fontScale: Float): String = when {
            fontScale < 0.75f -> "XS"
            fontScale < 0.85f -> "S"
            fontScale < 0.95f -> "M"
            fontScale < 1.05f -> "L"
            fontScale < 1.15f -> "XL"
            fontScale < 1.3f -> "XXL"
            fontScale < 1.5f -> "XXXL"
            fontScale < 1.7f -> "AX1"
            fontScale < 1.9f -> "AX2"
            fontScale < 2.1f -> "AX3"
            fontScale < 2.3f -> "AX4"
            else -> "AX5"
        }
    }
}
