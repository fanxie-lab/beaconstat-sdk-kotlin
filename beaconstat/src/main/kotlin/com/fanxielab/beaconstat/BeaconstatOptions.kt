package com.fanxielab.beaconstat

/** Where a run's data goes. */
public enum class TestMode {
    /** Test routing for debuggable builds and emulators, production otherwise. */
    Automatic,

    /** Always production, even for debuggable builds and emulators. */
    ForceProduction,

    /** Always test routing. */
    ForceTest,
}

/**
 * Configuration for the SDK. Task 9 adds the remaining options, clamping and limits; this holds the
 * fields the environment and routing code reads.
 */
public class BeaconstatOptions {
    /** See [TestMode]. Default [TestMode.Automatic]. */
    public var testMode: TestMode = TestMode.Automatic

    /** Whether `accessibility.*` environment keys are collected. Default `false`. */
    public var collectAccessibility: Boolean = false
}
