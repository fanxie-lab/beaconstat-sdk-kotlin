package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TestModeResolverTest {
    private val debuggable = RunContext(isDebuggable = true, isEmulator = false, isPlayStore = false)
    private val emulator = RunContext(isDebuggable = false, isEmulator = true, isPlayStore = false)
    private val neither = RunContext(isDebuggable = false, isEmulator = false, isPlayStore = true)

    @Test fun automaticRoutesToTestForDebuggableOrEmulator() {
        assertThat(TestModeResolver.routesToTest(TestMode.Automatic, debuggable)).isTrue()
        assertThat(TestModeResolver.routesToTest(TestMode.Automatic, emulator)).isTrue()
        assertThat(TestModeResolver.routesToTest(TestMode.Automatic, neither)).isFalse()
    }

    @Test fun forceProductionNeverRoutesToTest() {
        for (run in listOf(debuggable, emulator, neither)) {
            assertThat(TestModeResolver.routesToTest(TestMode.ForceProduction, run)).isFalse()
        }
    }

    @Test fun forceTestAlwaysRoutesToTest() {
        for (run in listOf(debuggable, emulator, neither)) {
            assertThat(TestModeResolver.routesToTest(TestMode.ForceTest, run)).isTrue()
        }
    }

    @Test fun environmentTypeIsProductionExactlyWhenNotRoutedToTest() {
        for (mode in TestMode.values()) for (run in listOf(debuggable, emulator, neither)) {
            val routed = TestModeResolver.routesToTest(mode, run)
            val type = TestModeResolver.environmentType(mode, run)
            assertThat(type == "production").isEqualTo(!routed)
            if (routed) assertThat(type).isEqualTo("development")
        }
    }
}
