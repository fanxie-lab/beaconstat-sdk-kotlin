package com.fanxielab.beaconstat

/** How the app was opened from a link. */
public enum class EntryType(internal val wireValue: String) {
    /** A custom-scheme link such as `kiveo://add`. */
    DeepLink("deep_link"),

    /** A verified `https` app link. */
    AppLink("app_link"),
}
