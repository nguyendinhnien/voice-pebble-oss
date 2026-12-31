package vn.voicepebble.bench.core

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Missing file, wrong digest or an engine that cannot run here. Holds for the direction, not for one sentence. */
class ModelUnavailable(val missing: Boolean) : Exception(if (missing) "missing" else "broken")

/** Stage times are null when the engine cannot separate them. Reports then say "Chưa rõ" instead of zero. */
class Translation(
    val text: String,
    val tokenizeNs: Long? = null,
    val inferNs: Long? = null,
    val decodeNs: Long? = null,
    /** The engine stopped at its length limit, so the end of the sentence is missing. It looks like a whole one otherwise. */
    val truncated: Boolean = false,
)

/** Used by one worker at a time. Any exception other than [ModelUnavailable] concerns this input only. */
interface Translator : AutoCloseable {
    /** Poll [stop] between steps. Returning null means the engine gave up because of it. */
    fun translate(text: String, stop: () -> Boolean): Translation?
}

interface Engines {
    /** Goes into every result. A build with real = false is never evidence about translation. */
    val name: String
    val real: Boolean
    fun open(direction: Direction): Translator
}

/** Adds up the time spent inside the engine, for results that were used and for those that were not. */
class Timed(private val inner: Engines, private val clock: () -> Long = System::nanoTime) : Engines by inner {
    @Volatile var busyNs = 0L; private set // Written on the worker only.
    override fun open(direction: Direction): Translator = inner.open(direction).let { engine ->
        object : Translator by engine {
            override fun translate(text: String, stop: () -> Boolean): Translation? {
                val from = clock()
                try { return engine.translate(text, stop) } finally { busyNs += clock() - from }
            }
        }
    }
}

/**
 * For an engine that only another thread can stop. While [during] runs, the condition is asked every [everyMs] and
 * [cancel] called when it holds. After [during] has returned no [cancel] can follow, so it never hits the next sentence.
 */
class Watch(private val everyMs: Long = 10, private val cancel: () -> Unit) : AutoCloseable {
    private val thread = Executors.newSingleThreadScheduledExecutor { Thread(it, "bench-mt-stop").apply { isDaemon = true } }
    private val lock = Any()

    fun <T> during(stop: () -> Boolean, action: () -> T): T {
        var open = true // Guarded by [lock].
        val asking = thread.scheduleWithFixedDelay({ synchronized(lock) { if (open && stop()) cancel() } }, everyMs, everyMs, TimeUnit.MILLISECONDS)
        try { return action() } finally {
            synchronized(lock) { open = false }
            asking.cancel(false)
        }
    }

    override fun close() { thread.shutdownNow() }
}
