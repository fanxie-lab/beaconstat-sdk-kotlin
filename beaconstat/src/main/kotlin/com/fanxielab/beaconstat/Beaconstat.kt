package com.fanxielab.beaconstat

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeaconStat analytics for Android. Every call is safe from any thread, returns immediately and never
 * throws. Calls made before [configure] do nothing.
 */
public object Beaconstat {
    private val lock = Any()
    @Volatile private var core: BeaconstatCore? = null
    private val warnedUnconfigured = AtomicBoolean(false)
    private var pendingConsent: Boolean? = null // guarded by lock: an opt-out/in made before any core exists

    private fun coreFor(context: Context): BeaconstatCore = core ?: synchronized(lock) {
        core ?: coreFactory(context.applicationContext ?: context).also { created ->
            // Apply the pending choice BEFORE publishing the core: once `core` is visible other threads
            // skip this lock, and their own optOut/optIn/configure must come after the pending one.
            when (pendingConsent) {
                true -> created.optOut()
                false -> created.optIn()
                null -> Unit
            }
            pendingConsent = null
            core = created
        }
    }

    /** Builds the core on first [configure]. Tests swap it for one with fake dependencies. */
    internal var coreFactory: (Context) -> BeaconstatCore = { BeaconstatCore(CoreDeps.create(it)) }

    internal fun coreVisibleForTest(): Boolean = core != null

    internal fun resetForTest() {
        val old = synchronized(lock) { core.also { core = null; pendingConsent = null } }
        old?.close()
        warnedUnconfigured.set(false)
        coreFactory = { BeaconstatCore(CoreDeps.create(it)) }
    }

    /**
     * Starts the SDK. Keeps only `context.applicationContext`. Safe to call from `Application.onCreate`
     * or later, on any thread; configuring again restarts with the new options. An endpoint that is not
     * `https` (unless `allowInsecureEndpoint`) is rejected with one logged warning and the SDK stays inert.
     */
    @JvmStatic
    @JvmOverloads
    public fun configure(
        context: Context,
        publicKey: String,
        hmacSecret: String,
        options: BeaconstatOptions = BeaconstatOptions(),
    ) {
        try {
            coreFor(context).configure(publicKey, hmacSecret, options)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Logger(false).warn("configure failed (${e.javaClass.simpleName}) — the SDK stays inert")
        }
    }

    /** Records a custom event. Null property values are skipped. Dropped before [configure] and while opted out. */
    @JvmStatic
    @JvmOverloads
    public fun track(name: String, properties: Map<String, String?> = emptyMap()) {
        val c = core
        if (c == null) {
            warnNotConfigured("track")
            return
        }
        c.track(name, properties)
    }

    /** Sends queued events now. */
    @JvmStatic
    public fun flush() {
        core?.flush()
    }

    /** Stops timers and observers; queued events stay on disk. [configure] brings the SDK back. */
    @JvmStatic
    public fun shutdown() {
        core?.shutdown()
    }

    /**
     * Stops all collection, deletes queued events and the local install id, and remembers the choice
     * (also across restores from backup).
     *
     * Before [configure], the choice is held in memory and applied when [configure] runs, so
     * [isOptedOut] is already `true`; it is not written to disk until then. Use [optOut] with a
     * `Context` to persist it immediately.
     */
    @JvmStatic
    public fun optOut() {
        val c = core
        if (c != null) c.optOut() else setPending(true)
    }

    /** Like [optOut], and persists the choice immediately, before [configure]. */
    @JvmStatic
    public fun optOut(context: Context) {
        guardedCall("optOut") { coreFor(context).optOut() }
    }

    /**
     * Resumes collection after [optOut]. Before [configure] it is held in memory and applied when
     * [configure] runs. It is an explicit decision, so it also overrides an opt-out stored by an
     * earlier run (as in the Swift SDK), and it cancels an earlier pending [optOut].
     */
    @JvmStatic
    public fun optIn() {
        val c = core
        if (c != null) c.optIn() else setPending(false)
    }

    /** Like [optIn], and persists the choice immediately, before [configure]. */
    @JvmStatic
    public fun optIn(context: Context) {
        guardedCall("optIn") { coreFor(context).optIn() }
    }

    /**
     * Whether the user has opted out. A call to [optOut]/[optIn] is reflected immediately, including
     * one made before [configure]. The choice persisted by an earlier run is loaded on the SDK's own
     * thread, because public calls never block on I/O, so this can read `false` for a few milliseconds
     * after [configure] on a run where an opt-out is stored. Events are not collected in that window.
     */
    @JvmStatic
    public val isOptedOut: Boolean
        get() = core?.isOptedOut ?: synchronized(lock) { pendingConsent } ?: false

    private fun setPending(optedOut: Boolean) {
        val first = synchronized(lock) {
            // Re-check: a core may have appeared while we waited for the lock.
            core?.let { if (optedOut) it.optOut() else it.optIn(); return }
            (pendingConsent == null).also { pendingConsent = optedOut }
        }
        if (first) {
            Logger(true).debug { "opt-${if (optedOut) "out" else "in"} before configure() — applies when configure() runs; use optOut(context)/optIn(context) to persist it now" }
        }
    }

    private inline fun guardedCall(call: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Logger(false).warn("$call failed (${e.javaClass.simpleName}) — ignored")
        }
    }

    /**
     * Records that the app was opened from [uri]. Only the scheme and lowercase host are sent, never the
     * path, query or fragment. [entryType] `null` (default) picks [EntryType.AppLink] for `http`/`https`
     * and [EntryType.DeepLink] for any other scheme.
     */
    @JvmStatic
    @JvmOverloads
    public fun opened(uri: Uri, entryType: EntryType? = null) {
        val c = core ?: return
        val props = LinkedHashMap<String, String?>()
        val scheme = try {
            uri.scheme?.lowercase()
        } catch (_: Exception) {
            null
        }
        props["_bcs.android.entry_type"] = (entryType ?: if (scheme == "http" || scheme == "https") EntryType.AppLink else EntryType.DeepLink).wireValue
        try {
            props["_bcs.android.url_scheme"] = scheme
            props["_bcs.android.url_host"] = uri.host?.lowercase()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            // A malformed Uri still counts as an entry, without scheme or host.
        }
        c.emitReserved("_bcs.android.opened_from_link", props)
    }

    /** Like [opened] with `intent.data`. No effect without data. */
    @JvmStatic
    public fun opened(intent: Intent) {
        val uri = try {
            intent.data
        } catch (_: Exception) {
            null
        } ?: return
        opened(uri)
    }

    /** Records that the app was opened from the launcher shortcut with this [id]. */
    @JvmStatic
    public fun openedFromShortcut(id: String) {
        core?.emitReserved("_bcs.android.opened_from_shortcut", mapOf("_bcs.android.shortcut_type" to id))
    }

    /** Records that the app was opened from a home-screen widget; [kind] names the widget. */
    @JvmStatic
    @JvmOverloads
    public fun openedFromWidget(kind: String? = null) {
        core?.emitReserved("_bcs.android.opened_from_widget", mapOf("_bcs.android.widget_kind" to kind))
    }

    /** Records a push or local notification the app received. Call it only if you want this tracked. */
    @JvmStatic
    @JvmOverloads
    public fun pushReceived(category: String? = null, wasSilent: Boolean? = null) {
        core?.emitReserved(
            "_bcs.android.push_received",
            mapOf("_bcs.android.push_category" to category, "_bcs.android.push_was_silent" to wasSilent?.toString()),
        )
    }

    /** Records that the user opened the app from a notification, or tapped one of its actions. Call it only if you want this tracked. */
    @JvmStatic
    @JvmOverloads
    public fun pushOpened(category: String? = null, actionId: String? = null) {
        core?.emitReserved(
            "_bcs.android.push_opened",
            mapOf("_bcs.android.push_category" to category, "_bcs.android.push_action_id" to actionId),
        )
    }

    private fun warnNotConfigured(call: String) {
        if (warnedUnconfigured.compareAndSet(false, true)) {
            Logger(false).warn("$call() called before configure() — dropped (this is logged once)")
        }
    }
}
