package com.fanxielab.beaconstat

/** Resolves whether a run routes to the test endpoint (`/v1/debug/events`) and what the handshake reports. */
internal object TestModeResolver {
    fun routesToTest(mode: TestMode, run: RunContext): Boolean = when (mode) {
        TestMode.ForceProduction -> false
        TestMode.ForceTest -> true
        TestMode.Automatic -> run.isDebuggable || run.isEmulator
    }

    /** `"development"` when routed to test, `"production"` exactly when [routesToTest] is false. */
    fun environmentType(mode: TestMode, run: RunContext): String =
        if (routesToTest(mode, run)) "development" else "production"
}
