package com.fanxielab.beaconstat

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Network coming back. [start]'s callback fires on a lost → available transition, on any thread. */
internal interface NetworkSource {
    fun start(onAvailable: () -> Unit)
    fun stop()
}

/** The transition rule, separate from the platform callback so it can be tested. Thread-safe. */
internal class ReconnectGate(initiallyConnected: Boolean, private val onReconnect: () -> Unit) {
    private var connected = initiallyConnected
    private val lock = Any()

    fun available() {
        val fire = synchronized(lock) { (!connected).also { connected = true } }
        if (fire) onReconnect()
    }

    fun lost() {
        synchronized(lock) { connected = false }
    }
}

/**
 * `ConnectivityManager.registerDefaultNetworkCallback`. Registration replays `onAvailable` for a network
 * that is already up; [ReconnectGate] swallows that, as Swift's `NWPathReachability` only reports an
 * unsatisfied → satisfied change.
 */
internal class ConnectivityNetworkSource(private val context: Context) : NetworkSource {
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val lock = Any()

    override fun start(onAvailable: () -> Unit) {
        synchronized(lock) {
            if (callback != null) return
            try {
                val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
                val gate = ReconnectGate(cm.activeNetwork != null, onAvailable)
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = gate.available()
                    override fun onLost(network: Network) = gate.lost()
                }
                cm.registerDefaultNetworkCallback(cb)
                callback = cb
            } catch (_: Exception) {
                // No ACCESS_NETWORK_STATE (stripped by the host) or a platform failure: the periodic
                // timer and the other triggers still flush.
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            val cb = callback ?: return
            callback = null
            try {
                context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
    }
}
