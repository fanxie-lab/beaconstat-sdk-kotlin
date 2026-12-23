package com.fanxielab.beaconstat

import android.app.Application
import android.content.Context
import java.io.File
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal fun interface Cancellable {
    fun cancel()
}

/**
 * Where the core's work runs. [execute] and [schedule] run on ONE thread, the core's (Swift's serial
 * queue); [io] runs blocking network calls elsewhere, and their results hop back through [execute].
 */
internal interface CoreScheduler {
    fun execute(task: Runnable)
    fun schedule(delayMillis: Long, task: Runnable): Cancellable
    fun io(task: Runnable)

    /** Stops accepting work once queued tasks have run. */
    fun close() {}
}

/** Production scheduler: one daemon thread for the core, a small pool for HTTP (at most two calls in flight). */
internal class ExecutorCoreScheduler : CoreScheduler {
    private val core = ScheduledThreadPoolExecutor(1, daemon("beaconstat-core")).apply { removeOnCancelPolicy = true }
    private val network = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, LinkedBlockingQueue(), daemon("beaconstat-io"))
        .apply { allowCoreThreadTimeOut(true) }

    override fun execute(task: Runnable) = core.execute(task)

    override fun schedule(delayMillis: Long, task: Runnable): Cancellable {
        val future = core.schedule(task, delayMillis, TimeUnit.MILLISECONDS)
        return Cancellable { future.cancel(false) }
    }

    override fun io(task: Runnable) = network.execute(task)

    override fun close() {
        core.shutdown()
        network.shutdown()
    }

    private companion object {
        fun daemon(name: String) = ThreadFactory { r -> Thread(r, name).apply { isDaemon = true } }
    }
}

/**
 * The SDK's files, resolved on first use. `Context.filesDir`/`noBackupFilesDir` create their directory,
 * so production passes lambdas that the core thread evaluates, never the caller of `configure`.
 */
internal class CoreFiles(identity: () -> File, queue: () -> File, token: () -> File) {
    constructor(identity: File, queue: File, token: File) : this({ identity }, { queue }, { token })

    val identity: File by lazy(identity)
    val queue: File by lazy(queue)
    val token: File by lazy(token)
}

/** The wire `environment`: [stable] once per configure, [perSession] at configure and each foreground. */
internal interface EnvironmentSource {
    fun stable(): Map<String, String>
    fun perSession(collectAccessibility: Boolean): Map<String, String>
}

/** Everything the core touches outside itself, injectable so tests drive time, I/O and the OS. */
internal class CoreDeps(
    val context: Context,
    val files: CoreFiles,
    val clock: Clock,
    val random: () -> Double,
    val scheduler: CoreScheduler,
    val environment: EnvironmentSource,
    /** Evaluated on the core thread (it reads the package manager). */
    val runContext: () -> RunContext,
    val lifecycle: LifecycleSource,
    val network: NetworkSource,
    val logOutput: LogOutput = Logger.ANDROID,
    val isMainProcess: Boolean = true,
    val packageName: String = context.packageName,
    val transportFactory: (URL) -> Transport = { Transport(it) },
) {
    companion object {
        /** Production wiring. Cheap and I/O-free: anything that touches the disk or binder runs later, on the core thread. */
        fun create(context: Context): CoreDeps {
            val app = context.applicationContext ?: context
            val run by lazy { RunContext.from(app) }
            val collector by lazy { EnvironmentCollector(app, run) }
            return CoreDeps(
                context = app,
                files = CoreFiles({ StoragePaths.identity(app) }, { StoragePaths.queue(app) }, { StoragePaths.token(app) }),
                clock = Clock(),
                random = { ThreadLocalRandom.current().nextDouble() },
                scheduler = ExecutorCoreScheduler(),
                environment = object : EnvironmentSource {
                    override fun stable() = collector.stable()
                    override fun perSession(collectAccessibility: Boolean) = collector.perSession(collectAccessibility)
                },
                runContext = { run },
                lifecycle = ProcessLifecycleSource(),
                network = ConnectivityNetworkSource(app),
                isMainProcess = Application.getProcessName() == app.packageName,
                packageName = app.packageName,
            )
        }
    }
}
