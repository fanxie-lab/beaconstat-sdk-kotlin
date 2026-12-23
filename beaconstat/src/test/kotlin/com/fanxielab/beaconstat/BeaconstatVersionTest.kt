package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BeaconstatVersionTest {
    @Test
    fun nameAndVersion() {
        assertThat(BeaconstatVersion.NAME).isEqualTo("beaconstat-android")
        assertThat(BeaconstatVersion.VERSION).matches("""\d+\.\d+\.\d+""")
        assertThat(BeaconstatVersion.VERSION).isEqualTo("1.0.0")
    }
}
