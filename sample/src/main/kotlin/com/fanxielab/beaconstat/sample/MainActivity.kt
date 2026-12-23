package com.fanxielab.beaconstat.sample

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import com.fanxielab.beaconstat.Beaconstat

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val button = Button(this).apply {
            text = "Track an event"
            setOnClickListener {
                Beaconstat.track("sample_button_tapped", mapOf("screen" to "main"))
            }
        }
        setContentView(LinearLayout(this).apply { addView(button) })
        Beaconstat.opened(intent)
    }
}
