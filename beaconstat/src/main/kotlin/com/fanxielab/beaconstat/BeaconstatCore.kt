package com.fanxielab.beaconstat

import java.net.URL
import java.util.UUID

/** The options as they were when `configure` was called: the host may keep mutating its instance. */
internal class CoreConfig(
    val publicKey: String,
    val hmacSecret: String,
    val endpoint: String,
    val batchSize: Int,
    val flushInterval: Long?,
    val flushOnBackground: Boolean,
    val sessionTimeoutMillis: Long,
    val maxQueuedEvents: Int,
    val maxRetries: Int,
    val debugLogging: Boolean,
    val productVersion: String?,
    val sendEventIds: Boolean,
    val testMode: TestMode,
    val collectAccessibility: Boolean,
    val allowInsecureEndpoint: Boolean = false,
    /** One line per option that was clamped, logged at configure. */
    val clampNotices: List<String> = emptyList(),
) {
    constructor(publicKey: String, hmacSecret: String, options: BeaconstatOptions) : this(publicKey, hmacSecret, options.clamped())

    private constructor(publicKey: String, hmacSecret: String, c: ClampedOptions) : this(
        publicKey, hmacSecret, c.values.endpoint, c.values.batchSize, c.values.flushInterval, c.values.flushOnBackground,
        c.values.sessionTimeout * 1000, c.values.maxQueuedEvents, c.values.maxRetries, c.values.debugLogging,
        c.values.productVersion, c.values.sendEventIds, c.values.testMode, c.values.collectAccessibility,
        c.values.allowInsecureEndpoint, c.notices,
    )
}

/**
 * The orchestrator behind the public facade: a mailbox (the durable [EventQueue]) with a courier.
 * Port of Swift's `BeaconstatCore`.
 *
 * ## Confinement
 * Every mutable field below the consent block is read and written only inside tasks running on the
 * core thread ([CoreScheduler.execute] / [CoreScheduler.schedule]). Network calls run on
 * [CoreScheduler.io] and hop back before touching anything. Public methods snapshot their arguments,
 * post, and return; none throws, blocks on I/O, or cares which thread it is called from.
 *
 * Select → encode → sign → checkout ([Courier.flush]) runs as one task with no suspension point, and
 * exactly one batch is in flight at a time, so nothing is ever sent twice concurrently.
 *
 * ## Consent
 * The opt-out flag is the one piece of state written on the caller's thread, so [isOptedOut] never lags
 * the `optOut()`/`optIn()` that changed it (Swift M4).
 */
internal class BeaconstatCore(private val deps: CoreDeps) {
    private val clock = deps.clock
    // Lazy: resolving the storage paths touches the disk, so it happens on the core thread, not the caller's.
    private val identityStore by lazy { IdentityStore(deps.files.identity) }
    private val tokenStore = lazy { TokenStore(deps.files.token) }

    private val consentLock = Any()
    @Volatile private var optedOut = false
    private var consentSetByCaller = false // guarded by consentLock

    // ---- Core-thread state ----
    @Volatile internal var logger = Logger(false, deps.logOutput)
        private set
    internal var config: CoreConfig? = null
        private set
    private var runContext: RunContext? = null
    private var queue: EventQueue? = null
    private var sessions: SessionManager? = null
    private val courier = Courier(this, deps, tokenStore)
    private var collecting = false
    private var observersStarted = false
    private var inBackground = false
    private var identity: Identity? = null
    private var identityUnreadable = false
    private var identityDurable = false
    /** No usable identity this run: nothing is collected or sent (spec: never register a fingerprint that changes next launch). */
    private var silent = false
    private var reportedSilent = false
    private var warnedSecondaryProcess = false

    init {
        if (deps.isMainProcess) post { primeIdentity() }
    }

    val isOptedOut: Boolean get() = optedOut

    // ---- Public entry points: snapshot, post, return ----

    fun configure(publicKey: String, hmacSecret: String, options: BeaconstatOptions) = guarded {
        val snapshot = CoreConfig(publicKey, hmacSecret, options)
        post { configureOnCore(snapshot) }
    }

    fun track(name: String, properties: Map<String, String?> = emptyMap()) = guarded {
        val props = LinkedHashMap(properties)
        post { if (canCollect()) trackOnCore(name, props) }
    }

    /** SDK-emitted `_bcs.*` events (entry points): only the keys the reserved table allows on [name] survive. */
    fun emitReserved(name: String, properties: Map<String, String?> = emptyMap()) = guarded {
        val props = LinkedHashMap(properties)
        post { if (canCollect()) emitReservedOnCore(name, props) }
    }

    fun flush() = post { courier.flush() }

    fun onForeground() = post { handleForeground() }

    fun onBackground() = post { handleBackground() }

    fun onNetworkAvailable() = post { courier.flush() }

    /** Stops timers and observers; queued events stay on disk. `configure` brings the SDK back. */
    fun shutdown() = post {
        stopCollection()
        config = null
        courier.reset()
        logger.debug { "shutdown — timers cancelled, monitors stopped" }
    }

    /** Shuts down and stops the core's threads once queued work has run. The core is unusable afterwards. */
    fun close() {
        shutdown()
        deps.scheduler.close()
    }

    fun optOut() {
        synchronized(consentLock) { optedOut = true; consentSetByCaller = true }
        post {
            if (!deps.isMainProcess) return@post
            queue?.purge()
            stopCollection()
            purgeLocalIdentity()
            logger.debug { "opted out — purged queue and local identity, stopped timers, monitors and observers" }
        }
    }

    fun optIn() {
        synchronized(consentLock) { optedOut = false; consentSetByCaller = true }
        post {
            if (!deps.isMainProcess) return@post
            if (identity?.optedOut == true) commitIdentity { it.copy(optedOut = false) }
            if (config == null) {
                logger.debug { "opted in before configure — collection starts at configure()" }
                return@post
            }
            startCollection()
        }
    }

    // ---- Configure and the collection lifecycle ----

    private fun configureOnCore(c: CoreConfig) {
        if (!deps.isMainProcess) {
            if (!warnedSecondaryProcess) {
                warnedSecondaryProcess = true
                logger.warn("configure() called outside the app's main process — the SDK runs only in the main process, so it stays inert here")
            }
            return
        }
        logger = Logger(c.debugLogging, deps.logOutput)
        for (notice in c.clampNotices) logger.debug { "options: $notice" }
        val problem = EndpointCheck.problem(c.endpoint, c.allowInsecureEndpoint)
        if (problem != null) {
            logger.warn("configure rejected: $problem — the SDK stays inert")
            // A reconfigure must not leave the previous endpoint running.
            stopCollection()
            config = null
            courier.reset()
            return
        }
        val url = URL(c.endpoint)
        val run = runContext ?: deps.runContext().also { runContext = it }
        val environment = LinkedHashMap(deps.environment.stable())
        environment.putAll(deps.environment.perSession(c.collectAccessibility))
        config = c
        courier.configure(
            c, url, environment,
            routesToTest = TestModeResolver.routesToTest(c.testMode, run),
            environmentType = TestModeResolver.environmentType(c.testMode, run),
        )
        // An existing queue takes the new cap in place: a batch may still be checked out of it.
        queue?.setMaxEvents(c.maxQueuedEvents) ?: run { queue = EventQueue(deps.files.queue, c.maxQueuedEvents) { line -> logger.debug { line } } }
        sessions?.setTimeout(c.sessionTimeoutMillis) ?: run { sessions = SessionManager(clock, c.sessionTimeoutMillis) }
        if (optedOut) {
            // Belt and braces: drop anything a crash left between an opt-out's flag write and its purge.
            queue?.purge()
            logger.debug { "opted out — configured, but collecting and sending nothing until optIn()" }
            return
        }
        collecting = false // a reconfigure restarts with the new options
        startCollection()
    }

    internal fun flushIntervalMillis(c: CoreConfig): Long {
        val seconds = c.flushInterval ?: if (runContext?.isDebuggable == true) 30 else 14_400
        // Belt and braces behind Task 9's clamp: a zero interval would spin.
        return seconds.coerceIn(5, 86_400) * 1000
    }

    private fun startCollection() {
        val c = config ?: return
        if (optedOut || collecting) return
        if (!ensureIdentity()) {
            goSilent()
            return
        }
        // A save that failed earlier this run (disk full, say) and now succeeded ends the silence. An
        // unreadable identity.json never gets here: ensureIdentity() keeps refusing it.
        silent = false
        collecting = true
        courier.startFlushTimer(flushIntervalMillis(c))
        if (!observersStarted) {
            deps.lifecycle.start(onForeground = ::onForeground, onBackground = ::onBackground)
            deps.network.start(::onNetworkAvailable)
            observersStarted = true
        }
        // The handshake is requested first so the launch events' own flushes wait for it: a batch signed
        // before the server time is synced, or under a token from older credentials, would 401 and halt
        // the run. The request runs off this thread, so the launch events are still enqueued before any
        // answer arrives and an offline launch keeps them on disk (Swift C1).
        courier.requestHandshake(force = true)
        startSessionIfNeeded()
        checkAppUpdate()
        emitInstallDetectedIfNeeded()
    }

    private fun stopCollection() {
        collecting = false
        courier.stopTimers()
        if (observersStarted) {
            deps.lifecycle.stop()
            deps.network.stop()
            observersStarted = false
        }
        // While the observers are off, transitions go unseen; arm the flag so the next departure counts.
        inBackground = false
    }

    private fun goSilent() {
        silent = true
        if (reportedSilent) return
        reportedSilent = true
        logger.warn(
            if (identityUnreadable) {
                "identity.json exists but is unreadable — staying silent this run (no handshake, nothing collected or sent) rather than replacing the install id"
            } else {
                "no durable install id — identity storage is unavailable; skipping handshake this run rather than reporting a phantom install"
            },
        )
    }

    internal fun canCollect(): Boolean = !optedOut && !silent && config != null && deps.isMainProcess

    internal fun isSendingAllowed(): Boolean = !optedOut && !silent

    // ---- Identity (identity.json) ----

    private fun primeIdentity() {
        when (val loaded = identityStore.load()) {
            is IdentityLoad.Found -> {
                identity = loaded.identity
                identityDurable = true
                synchronized(consentLock) { if (!consentSetByCaller) optedOut = loaded.identity.optedOut }
            }
            IdentityLoad.Missing -> Unit
            IdentityLoad.Unreadable -> identityUnreadable = true
        }
    }

    /** True when there is an install id on disk. Mints one on a first run. Never writes over an unreadable file. */
    private fun ensureIdentity(): Boolean {
        if (identityUnreadable) return false
        val current = identity ?: Identity(newId(), false, null, null, null, optedOut).also { identity = it }
        if (!identityDurable) identityDurable = identityStore.save(current)
        return identityDurable
    }

    /** Saves an update. On failure the in-memory copy still changes unless [commitOnFailure] is false. */
    private fun commitIdentity(commitOnFailure: Boolean = true, update: (Identity) -> Identity): Boolean {
        if (identityUnreadable) return false
        val next = update(identity ?: return false)
        val saved = identityStore.save(next)
        if (saved || commitOnFailure) identity = next
        if (saved) identityDurable = true
        return saved
    }

    /**
     * A "delete my data" clears the device: queue (done by the caller), token, session, and the install
     * id with everything tied to it. The consent record itself is kept, under a fresh id, so an `optIn()`
     * starts a brand-new install.
     */
    private fun purgeLocalIdentity() {
        courier.forgetToken()
        sessions?.reset()
        if (identityUnreadable) return // never write over it (the run is silent anyway)
        val fresh = Identity(newId(), false, null, null, null, optedOut = true)
        identity = fresh
        identityDurable = identityStore.save(fresh)
    }

    internal fun installId(): String? = identity?.installId

    // ---- Events ----

    private fun trackOnCore(rawName: String, properties: Map<String, String?>) {
        if (rawName.startsWith(RESERVED_PREFIX)) {
            logger.debug { "dropped event \"$rawName\": reserved_name" }
            return
        }
        val name = when (val n = normaliseName(rawName)) {
            is NameResult.Dropped -> {
                logger.debug { "dropped event \"$rawName\": ${n.reason}" }
                return
            }
            is NameResult.Ok -> n.value.also { if (it != rawName) logger.debug { "renamed event \"$rawName\" → \"$it\"" } }
        }
        // 49 leaves room for _bcs.session.id (the server caps 50 keys per event).
        enqueueWithSession(name, cleanProperties(name, properties) { false })
    }

    private fun emitReservedOnCore(name: String, properties: Map<String, String?>) {
        enqueueWithSession(name, cleanProperties(name, sanitizeHostValues(properties)) { isReservedKeyAllowedOnEvent(name, it) })
    }

    /**
     * Host-supplied values on reserved keys go through [ReservedValue.sanitize], so a shortcut id such as
     * `openChat:user@example.com` cannot put PII or unbounded cardinality on a reserved dimension (Swift
     * M2). Null values stay omitted; unsalvageable ones are dropped and logged by key only.
     */
    private fun sanitizeHostValues(properties: Map<String, String?>): Map<String, String?> {
        if (properties.keys.none { it in ReservedValue.HOST_SUPPLIED_KEYS }) return properties
        val out = LinkedHashMap(properties)
        for (key in properties.keys.filter { it in ReservedValue.HOST_SUPPLIED_KEYS }.sorted()) {
            val value = properties[key] ?: continue
            val label = ReservedValue.sanitize(value)
            if (label == null) {
                out.remove(key)
                logger.debug { "dropping unsafe value for reserved key: $key (reason: unsafe_reserved_value)" }
            } else {
                out[key] = label
            }
        }
        return out
    }

    private fun cleanProperties(event: String, properties: Map<String, String?>, allowed: (String) -> Boolean): MutableMap<String, String> {
        val result = normaliseKeyMap(properties, allowed, maxKeys = 49)
        for (r in result.renamed) logger.debug { "renamed property \"${r.from}\" → \"${r.to}\" on \"$event\"" }
        for (d in result.dropped) logger.debug { "dropped property \"${d.key}\" on \"$event\": ${d.reason}" }
        return LinkedHashMap(result.values)
    }

    private fun enqueueWithSession(name: String, properties: MutableMap<String, String>) {
        startSessionIfNeeded()?.let { properties[SESSION_ID] = it }
        enqueue(name, properties)
    }

    private fun enqueue(name: String, properties: Map<String, String>, time: String = clock.nowIso8601()) {
        if (optedOut) return
        val q = queue ?: return
        q.enqueue(Event(newId(), name, time, properties.ifEmpty { null }))
        val c = config ?: return
        if (q.pendingCount >= c.batchSize) courier.flush()
    }

    // Courier access (core thread only).
    internal fun queueOrNull(): EventQueue? = queue

    // ---- Sessions and exactly-once launch events ----

    /** Starts a session when needed (emitting `_bcs.session_started`); returns the current session id. */
    private fun startSessionIfNeeded(): String? {
        val s = sessions ?: return null
        val start = s.startIfNeeded(identity?.previousSessionAt)
        if (start != null) {
            commitIdentity { it.copy(previousSessionAt = start.startedAt) }
            val props = linkedMapOf(SESSION_ID to start.id)
            if (start.isFirst) props["_bcs.is_first_session"] = "true"
            start.previousAt?.let { props["_bcs.previous_session_at"] = it }
            enqueue("_bcs.session_started", props, time = start.startedAt)
        }
        return s.currentSessionId()
    }

    /** `_bcs.android.app_updated` when `versionName`/`versionCode` changed since the last run; never on a first install. */
    private fun checkAppUpdate() {
        val id = identity ?: return
        val env = courier.environment
        val name = env["app.version"]
        val code = env["app.build"]?.toLongOrNull()
        val changed = id.lastVersionName != name || id.lastVersionCode != code
        if (!changed) return
        if (id.lastVersionName != null || id.lastVersionCode != null) {
            val props = LinkedHashMap<String, String>()
            sessions?.currentSessionId()?.let { props[SESSION_ID] = it }
            id.lastVersionName?.let { props["_bcs.android.previous_version"] = it }
            id.lastVersionCode?.let { props["_bcs.android.previous_build"] = it.toString() }
            enqueue("_bcs.android.app_updated", props)
            courier.flush() // high-value and time-sensitive: don't wait for batchSize or the timer
        }
        commitIdentity { it.copy(lastVersionName = name, lastVersionCode = code) }
    }

    private fun emitInstallDetectedIfNeeded() {
        if (identity?.installDetectedSent != false) return
        // Only claim an install we can durably remember claiming, or it repeats every launch (Swift H5).
        if (!commitIdentity(commitOnFailure = false) { it.copy(installDetectedSent = true) }) {
            logger.debug {
                "could not persist the install marker — skipping install_detected rather than re-emitting it on every launch (reason: install_marker_not_persisted)"
            }
            return
        }
        val props = LinkedHashMap<String, String>()
        sessions?.currentSessionId()?.let { props[SESSION_ID] = it }
        enqueue("_bcs.install_detected", props)
        courier.flush()
    }

    private fun handleBackground() {
        val c = config ?: return
        if (!canCollect()) return
        // At most one app_backgrounded per foreground period, even if the OS signals twice.
        if (!inBackground) {
            inBackground = true
            val props = LinkedHashMap<String, String>()
            startSessionIfNeeded()?.let { props[SESSION_ID] = it }
            enqueue("_bcs.android.app_backgrounded", props)
        }
        // Still flush on a repeat signal: it may be the last chance this process gets.
        if (c.flushOnBackground) courier.flush()
    }

    private fun handleForeground() {
        inBackground = false
        val c = config ?: return
        if (!canCollect()) return
        startSessionIfNeeded() // emits session_started only if the timeout passed
        // Volatile keys (orientation, screen, colour scheme, accessibility) are re-read here. The byte
        // budget is not recomputed, so an earlier 413's shrink is kept (Swift L1/H3).
        courier.refreshEnvironment(deps.environment.perSession(c.collectAccessibility))
    }

    // ---- Plumbing ----

    /** Runs [block] on the core thread; nothing it throws reaches the host. */
    internal fun post(block: () -> Unit) = guarded {
        deps.scheduler.execute { guarded(block) }
    }

    internal inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            try {
                logger.warn("internal error (${e.javaClass.simpleName}) — ignored")
            } catch (_: Throwable) {
            }
        }
    }

    internal companion object {
        const val SESSION_ID = "_bcs.session.id"

        fun newId(): String = UUID.randomUUID().toString().lowercase()
    }
}
