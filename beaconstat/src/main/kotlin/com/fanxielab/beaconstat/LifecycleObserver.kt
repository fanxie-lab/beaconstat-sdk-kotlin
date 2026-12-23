package com.fanxielab.beaconstat

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner

/** The app entering and leaving the foreground. Callbacks may arrive on any thread. */
internal interface LifecycleSource {
    fun start(onForeground: () -> Unit, onBackground: () -> Unit)
    fun stop()
}

/**
 * `ProcessLifecycleOwner`: `ON_START` is the app coming to the foreground, `ON_STOP` it leaving (after
 * the last activity stops, debounced by the library). Registration happens on the main thread, posted
 * when called from elsewhere; the observer state is touched only there.
 */
internal class ProcessLifecycleSource(
    private val lifecycle: () -> Lifecycle = { ProcessLifecycleOwner.get().lifecycle },
) : LifecycleSource {
    private val main = Handler(Looper.getMainLooper())
    private var observer: LifecycleEventObserver? = null // main thread only

    override fun start(onForeground: () -> Unit, onBackground: () -> Unit) = onMain {
        if (observer != null) return@onMain
        val o = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> onForeground()
                Lifecycle.Event.ON_STOP -> onBackground()
                else -> Unit
            }
        }
        observer = o
        lifecycle().addObserver(o)
    }

    override fun stop() = onMain {
        observer?.let { lifecycle().removeObserver(it) }
        observer = null
    }

    private fun onMain(block: () -> Unit) {
        val safe = Runnable {
            try {
                block()
            } catch (_: Throwable) {
                // Never take the host down over an observer.
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) safe.run() else main.post(safe)
    }
}
