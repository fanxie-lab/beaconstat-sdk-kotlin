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

        private fun looksLikeEmulator(): Boolean {
            val fp = Build.FINGERPRINT.orEmpty()
            return fp.startsWith("generic") || fp.startsWith("unknown") || fp.contains("emulator") ||
                Build.MODEL.contains("Emulator") || Build.MODEL.contains("Android SDK built for") ||
                Build.MODEL.contains("sdk_gphone") ||
                Build.MANUFACTURER.contains("Genymotion") ||
                Build.HARDWARE == "goldfish" || Build.HARDWARE == "ranchu" ||
                Build.PRODUCT.contains("sdk_gphone") || Build.PRODUCT == "google_sdk"
        }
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
        val locale = config.locales.get(0) ?: Locale.getDefault()
        d["locale"] = locale.toString()
        locale.language.takeIf { it.isNotEmpty() }?.let { d["user_preference.language"] = it }
        locale.country.takeIf { it.isNotEmpty() }?.let { d["user_preference.region"] = it }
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
         * Maps `Configuration.fontScale` to the content-size tokens shared with Apple's
         * `accessibility.preferred_content_size`:
         *
         * | fontScale | token |
         * |---|---|
         * | < 0.85 | XS |
         * | < 0.95 | S |
         * | < 1.05 | M |
         * | < 1.15 | L |
         * | < 1.30 | XL |
         * | < 1.50 | XXL |
         * | < 1.80 | XXXL |
         * | < 2.00 | AX1 |
         * | < 2.20 | AX2 |
         * | < 2.40 | AX3 |
         * | < 2.60 | AX4 |
         * | ≥ 2.60 | AX5 |
         */
        fun contentSizeToken(fontScale: Float): String = when {
            fontScale < 0.85f -> "XS"
            fontScale < 0.95f -> "S"
            fontScale < 1.05f -> "M"
            fontScale < 1.15f -> "L"
            fontScale < 1.3f -> "XL"
            fontScale < 1.5f -> "XXL"
            fontScale < 1.8f -> "XXXL"
            fontScale < 2.0f -> "AX1"
            fontScale < 2.2f -> "AX2"
            fontScale < 2.4f -> "AX3"
            fontScale < 2.6f -> "AX4"
            else -> "AX5"
        }
    }
}
