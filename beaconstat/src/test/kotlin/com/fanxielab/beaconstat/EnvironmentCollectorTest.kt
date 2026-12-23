package com.fanxielab.beaconstat

import android.app.Application
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import android.content.pm.PackageInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnvironmentCollectorTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val run = RunContext(isDebuggable = true, isEmulator = false, isPlayStore = true)

    private fun collector(r: RunContext = run) = EnvironmentCollector(app, r)

    @Test fun stableKeysHaveTheSpecifiedSources() {
        val info = PackageInfo().apply {
            packageName = app.packageName
            versionName = "2.4.1"
            @Suppress("DEPRECATION") versionCode = 77
        }
        shadowOf(app.packageManager).installPackage(info)
        val s = collector().stable()
        assertThat(s["device.platform"]).isEqualTo("android")
        assertThat(s["device.manufacturer"]).isEqualTo(Build.MANUFACTURER.lowercase())
        assertThat(s["device.model"]).isEqualTo(Build.MODEL)
        assertThat(s["device.os_name"]).isEqualTo("Android")
        assertThat(s["device.os_version"]).isEqualTo(Build.VERSION.RELEASE)
        assertThat(s["device.system_major_version"]).isEqualTo(Build.VERSION.RELEASE.substringBefore('.'))
        assertThat(s["device.api_level"]).isEqualTo("${Build.VERSION.SDK_INT}")
        assertThat(s["device.api_level"]).isEqualTo("34")
        assertThat(s["device.architecture"]).isEqualTo(Build.SUPPORTED_ABIS[0])
        assertThat(s["app.version"]).isEqualTo("2.4.1")
        assertThat(s["app.build"]).isEqualTo("77")
        assertThat(s["sdk.name"]).isEqualTo("beaconstat-android")
        assertThat(s["sdk.version"]).isEqualTo(BeaconstatVersion.VERSION)
        assertThat(s["timezone"]).isNotNull()
        assertThat(s["locale"]).isNotNull()
        assertThat(s["user_preference.layout_direction"]).isEqualTo("ltr")
        assertThat(s.values.any { v -> v.isEmpty() }).isFalse()
    }

    @Test fun runContextKeysReflectTheInjectedContextIndependently() {
        val s = collector(RunContext(isDebuggable = true, isEmulator = true, isPlayStore = true)).stable()
        assertThat(s["run_context.is_debug"]).isEqualTo("true")
        assertThat(s["run_context.is_emulator"]).isEqualTo("true")
        assertThat(s["run_context.is_play_store"]).isEqualTo("true")
        val t = collector(RunContext(isDebuggable = false, isEmulator = false, isPlayStore = false)).stable()
        assertThat(t["run_context.is_debug"]).isEqualTo("false")
        assertThat(t["run_context.is_emulator"]).isEqualTo("false")
        assertThat(t["run_context.is_play_store"]).isEqualTo("false")
    }

    @Test @Config(qualifiers = "en-rUS") fun localeKeysFollowTheConfiguration() {
        val s = collector().stable()
        assertThat(s["locale"]).isEqualTo("en_US")
        assertThat(s["user_preference.language"]).isEqualTo("en")
        assertThat(s["user_preference.region"]).isEqualTo("US")
    }

    @Suppress("DEPRECATION") // the legacy codes are only reachable through the old constructors
    @Test fun legacyLanguageCodesAreReportedInTheirModernFormAsOnIos() {
        val he = EnvironmentCollector.localeKeys(Locale("iw", "IL"))
        assertThat(he["locale"]).isEqualTo("he_IL")
        assertThat(he["user_preference.language"]).isEqualTo("he")
        assertThat(he["user_preference.region"]).isEqualTo("IL")
        val id = EnvironmentCollector.localeKeys(Locale("in", "ID"))
        assertThat(id["locale"]).isEqualTo("id_ID")
        assertThat(id["user_preference.language"]).isEqualTo("id")
        val yi = EnvironmentCollector.localeKeys(Locale("ji"))
        assertThat(yi).containsExactly("locale", "yi", "user_preference.language", "yi")
    }

    @Test fun localeKeysForScriptsRegionsAndTheRootLocale() {
        assertThat(EnvironmentCollector.localeKeys(Locale.forLanguageTag("zh-Hans-CN"))["locale"]).isEqualTo("zh-Hans_CN")
        assertThat(EnvironmentCollector.localeKeys(Locale.forLanguageTag("es-419"))["user_preference.region"]).isEqualTo("419")
        assertThat(EnvironmentCollector.localeKeys(Locale.ROOT)).isEmpty()
    }

    @Test @Config(qualifiers = "iw-rIL") fun aHebrewDeviceReportsHe() {
        val s = collector().stable()
        assertThat(s["locale"]).isEqualTo("he_IL")
        assertThat(s["user_preference.language"]).isEqualTo("he")
    }

    @Test @Config(qualifiers = "ar-rEG-ldrtl") fun rtlLocaleReportsRtl() {
        assertThat(collector().stable()["user_preference.layout_direction"]).isEqualTo("rtl")
    }

    @Test @Config(qualifiers = "sw600dp-w1280dp-h800dp-land-night-xhdpi") fun tabletSessionKeys() {
        val p = collector().perSession(collectAccessibility = false)
        assertThat(p["device.form_factor"]).isEqualTo("tablet")
        assertThat(p["device.orientation"]).isEqualTo("landscape")
        assertThat(p["user_preference.color_scheme"]).isEqualTo("dark")
        assertThat(p["device.screen_width"]).isEqualTo("1280")
        assertThat(p["device.screen_height"]).isEqualTo("800")
        assertThat(p["device.screen_scale"]).isEqualTo("2")
    }

    @Test @Config(qualifiers = "sw411dp-w411dp-h891dp-port-notnight-xxhdpi") fun phoneSessionKeys() {
        val p = collector().perSession(collectAccessibility = false)
        assertThat(p["device.form_factor"]).isEqualTo("phone")
        assertThat(p["device.orientation"]).isEqualTo("portrait")
        assertThat(p["user_preference.color_scheme"]).isEqualTo("light")
        assertThat(p["device.screen_width"]).isEqualTo("411")
        assertThat(p["device.screen_height"]).isEqualTo("891")
        assertThat(p["device.screen_scale"]).isEqualTo("3")
    }

    @Test fun accessibilityKeysAbsentWhenNotCollected() {
        val p = collector().perSession(collectAccessibility = false)
        assertThat(p.keys.filter { k -> k.startsWith("accessibility.") }).isEmpty()
    }

    @Test fun accessibilityKeysPresentWhenCollected() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val p = collector().perSession(collectAccessibility = true)
        assertThat(p["accessibility.reduce_motion"]).isEqualTo("false")
        assertThat(p["accessibility.bold_text"]).isEqualTo("false")
        assertThat(p["accessibility.preferred_content_size"]).isEqualTo("L")
    }

    @Test fun reduceMotionWhenAnimatorScaleIsZero() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertThat(collector().perSession(true)["accessibility.reduce_motion"]).isEqualTo("true")
    }

    @Test fun boldTextFollowsFontWeightAdjustment() {
        val cfg = android.content.res.Configuration(app.resources.configuration)
        cfg.fontWeightAdjustment = 300
        @Suppress("DEPRECATION") app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
        assertThat(collector().perSession(true)["accessibility.bold_text"]).isEqualTo("true")
    }

    @Test @Config(sdk = [30]) fun boldTextOmittedBelowApi31() {
        val p = collector().perSession(true)
        assertThat(p).doesNotContainKey("accessibility.bold_text")
        assertThat(p).containsKey("accessibility.reduce_motion")
    }

    @Test fun fontScaleTokenTable() {
        val cases = listOf(
            0.74f to "XS",
            0.75f to "S",
            0.94f to "M",
            0.95f to "L",
            1.0f to "L",
            1.05f to "XL",
            1.15f to "XXL",
            1.3f to "XXXL",
            1.5f to "AX1",
            1.7f to "AX2",
            1.9f to "AX3",
            2.1f to "AX4",
            2.3f to "AX5",
        )
        for ((scale, token) in cases) {
            assertThat(EnvironmentCollector.contentSizeToken(scale)).isEqualTo(token)
        }
    }

    @Test fun preferredContentSizeFollowsFontScale() {
        val cfg = android.content.res.Configuration(app.resources.configuration)
        cfg.fontScale = 1.3f
        @Suppress("DEPRECATION") app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
        assertThat(collector().perSession(true)["accessibility.preferred_content_size"]).isEqualTo("XXXL")
    }

    @Test fun emulatorDecision() {
        val gsi = RunContext.looksLikeEmulator("generic/aosp/gsi:14/x", "Pixel 8", "google", "tensor", "aosp_arm64")
        assertThat(gsi).isFalse()
        assertThat(RunContext.looksLikeEmulator("unknown", "Moto", "motorola", "qcom", "moto")).isFalse()
        assertThat(RunContext.looksLikeEmulator("google/sdk_gphone64_arm64/x", "sdk_gphone64_arm64", "Google", "ranchu", "sdk_gphone64_arm64")).isTrue()
        assertThat(RunContext.looksLikeEmulator("x", "Pixel", "google", "goldfish", "p")).isTrue()
        assertThat(RunContext.looksLikeEmulator("x", "Pixel", "google", "tensor", "sdk_phone64_x86_64_emulator")).isTrue()
        assertThat(RunContext.looksLikeEmulator("x", "Pixel", "google", "tensor", "emulator64_arm64")).isTrue()
    }
}
