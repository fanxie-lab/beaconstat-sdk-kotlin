package com.fanxielab.beaconstat

import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal const val PK = "bcs_pub_abcdef0123456789"
internal const val SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
internal const val SERVER_TIME = "2026-12-23T12:00:00.000Z"
internal const val TOKEN = "bcs_tok_secret_1"

/**
 * Deterministic scheduler: core and I/O tasks run on real threads (MockWebServer needs real I/O),
 * delayed tasks wait on a virtual clock that only [advanceBy] moves.
 */
internal class TestScheduler : CoreScheduler {
    private val core: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "test-core").apply { isDaemon = true } }
    private val io: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "test-io").apply { isDaemon = true } }
    private val pending = AtomicInteger()
    private val lock = Any()
    private val timers = ArrayList<Timer>()
    private var now = 0L
    private var seq = 0L

    private inner class Timer(val due: Long, val order: Long, val delay: Long, val task: Runnable) : Cancellable {
        override fun cancel() { synchronized(lock) { timers.remove(this) } }
    }

    @Volatile var onExecute: (() -> Unit)? = null

    override fun execute(task: Runnable) {
        onExecute?.invoke()
        pending.incrementAndGet()
        core.execute { try { task.run() } finally { pending.decrementAndGet() } }
    }

    override fun io(task: Runnable) {
        pending.incrementAndGet()
        io.execute { try { task.run() } finally { pending.decrementAndGet() } }
    }

    override fun schedule(delayMillis: Long, task: Runnable): Cancellable = synchronized(lock) {
        Timer(now + delayMillis, seq++, delayMillis, task).also { timers.add(it) }
    }

    /** Delays (ms, from when they were scheduled) of the timers still pending. */
    fun pendingDelays(): List<Long> = synchronized(lock) { timers.map { it.delay } }

    fun awaitIdle(timeoutMs: Long = 20_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (pending.get() != 0) {
            check(System.currentTimeMillis() < deadline) { "scheduler did not become idle" }
            Thread.sleep(2)
        }
    }

    /** Moves virtual time forward, firing due timers in order, each followed by everything it causes. */
    fun advanceBy(ms: Long) {
        awaitIdle()
        val target = synchronized(lock) { now + ms }
        while (true) {
            val next = synchronized(lock) {
                timers.filter { it.due <= target }.minWithOrNull(compareBy({ it.due }, { it.order }))?.also {
                    timers.remove(it)
                    now = it.due
                }
            } ?: break
            execute(next.task)
            awaitIdle()
        }
        synchronized(lock) { now = target }
    }

    override fun close() {
        core.shutdownNow(); io.shutdownNow()
        core.awaitTermination(2, TimeUnit.SECONDS)
    }
}

internal class FakeLifecycle : LifecycleSource {
    @Volatile var started = false
    var onForeground: (() -> Unit)? = null
    var onBackground: (() -> Unit)? = null
    override fun start(onForeground: () -> Unit, onBackground: () -> Unit) {
        started = true; this.onForeground = onForeground; this.onBackground = onBackground
    }
    override fun stop() { started = false }
}

internal class FakeNetwork : NetworkSource {
    @Volatile var started = false
    var onAvailable: (() -> Unit)? = null
    override fun start(onAvailable: () -> Unit) { started = true; this.onAvailable = onAvailable }
    override fun stop() { started = false }
}

internal class Recorded(val path: String, val headers: Map<String, String>, val body: String) {
    val json: JSONObject get() = JSONObject(body)
    fun events(): List<JSONObject> = json.getJSONArray("events").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
}

internal fun JSONObject.props(): Map<String, String> {
    val p = optJSONObject("properties") ?: return emptyMap()
    return p.keys().asSequence().associateWith { p.getString(it) }
}

internal fun handshakeOk(token: String = TOKEN, serverTime: String = SERVER_TIME): MockResponse =
    MockResponse().setBody("""{"siteToken":"$token","serverTime":"$serverTime"}""")

internal fun offline(): MockResponse = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)

internal class CoreHarness(val dir: File) : Closeable {
    val context: android.content.Context = ApplicationProvider.getApplicationContext()
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<Recorded>()
    @Volatile var handshakeResponse: () -> MockResponse = { handshakeOk() }
    @Volatile var eventsResponse: (Recorded) -> MockResponse = { MockResponse().setResponseCode(202).setBody("""{"eventsQueued":1}""") }
    val scheduler = TestScheduler()
    @Volatile var wall: Long = Instant.parse(SERVER_TIME).toEpochMilli()
    @Volatile var elapsed: Long = 10_000_000L
    @Volatile var randomValue: Double = 0.5
    val logs = CopyOnWriteArrayList<String>()
    val warnings = CopyOnWriteArrayList<String>()
    val lifecycle = FakeLifecycle()
    val network = FakeNetwork()
    val env = linkedMapOf("device.platform" to "android", "app.version" to "1.0", "app.build" to "1")
    var isMainProcess = true
    var runContext = RunContext(isDebuggable = false, isEmulator = false, isPlayStore = false)

    val identityFile = File(dir, "files/beaconstat/identity.json")
    val queueFile = File(dir, "nobackup/beaconstat/queue.json")
    val tokenFile = File(dir, "nobackup/beaconstat/token")

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rec = Recorded(
                    request.path ?: "",
                    request.headers.names().associateWith { request.getHeader(it)!! },
                    request.body.readUtf8(),
                )
                requests.add(rec)
                return if (rec.path.endsWith("/handshake")) handshakeResponse() else eventsResponse(rec)
            }
        }
        server.start()
    }

    fun deps(): CoreDeps = CoreDeps(
        context = context,
        files = CoreFiles(identityFile, queueFile, tokenFile),
        clock = Clock(wallMillis = { wall }, elapsedMillis = { elapsed }),
        random = { randomValue },
        scheduler = scheduler,
        environment = object : EnvironmentSource {
            override fun stable(): Map<String, String> = LinkedHashMap(env)
            override fun perSession(collectAccessibility: Boolean): Map<String, String> = mapOf("device.orientation" to "portrait")
        },
        runContext = { runContext },
        lifecycle = lifecycle,
        network = network,
        logOutput = LogOutput { level, message -> if (level == LogLevel.Warning) warnings.add(message) else logs.add(message) },
        isMainProcess = isMainProcess,
        packageName = "com.example.app",
    )

    fun newCore(): BeaconstatCore = BeaconstatCore(deps())

    fun options(block: BeaconstatOptions.() -> Unit = {}): BeaconstatOptions = BeaconstatOptions().apply {
        endpoint = server.url("/").toString()
        allowInsecureEndpoint = true
        debugLogging = true
        flushInterval = 30
        block()
    }

    fun configured(options: BeaconstatOptions = options(), core: BeaconstatCore = newCore()): BeaconstatCore {
        core.configure(PK, SECRET, options)
        awaitIdle()
        return core
    }

    fun awaitIdle() = scheduler.awaitIdle()

    fun handshakes(): List<Recorded> = requests.filter { it.path.endsWith("/handshake") }
    fun batches(): List<Recorded> = requests.filter { !it.path.endsWith("/handshake") }
    fun sentEvents(): List<JSONObject> = batches().flatMap { it.events() }
    fun sentNames(): List<String> = sentEvents().map { it.getString("name") }
    fun queued(): List<Event> = QueueFile.load(queueFile).events
    fun identity(): Identity = (IdentityStore(identityFile).load() as IdentityLoad.Found).identity
    fun allLogs(): List<String> = logs + warnings

    override fun close() {
        scheduler.close()
        server.shutdown()
    }
}
