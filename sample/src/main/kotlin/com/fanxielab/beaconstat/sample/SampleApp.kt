package com.fanxielab.beaconstat.sample

import android.app.Application
import com.fanxielab.beaconstat.Beaconstat
import com.fanxielab.beaconstat.BeaconstatOptions

class SampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val options = BeaconstatOptions().apply {
            debugLogging = true
        }
        // Placeholder keys. Use your own project's public key and hmacSecret (not the bcs_sec_ key).
        Beaconstat.configure(
            context = this,
            publicKey = "bcs_pub_placeholder",
            hmacSecret = "0000000000000000000000000000000000000000000000000000000000000000",
            options = options,
        )
    }
}
