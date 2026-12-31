package vn.voicepebble.notebook

import vn.voicepebble.bench.core.Request
import vn.voicepebble.bench.core.Role
import vn.voicepebble.bench.core.Segments
import vn.voicepebble.bench.core.Time
import vn.voicepebble.bench.core.asrEvents
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** The live pass of the recognizer for one language. Both calls give its events as JSON. Used by one worker. */
internal interface Ears : AutoCloseable {
    fun push(samples: FloatArray, count: Int): String?
    fun end(): String?
}

/** Where to go on in a recording: the first sample and the number of the first segment that is not closed yet. */
internal data class Place(val sample: Long = 0, val segment: Int = 0)

/**
 * Listens to the sound of a draft while it is written, see [Capture]. Like [Transcription] of v0.1: one worker for the
 * engine, notifications are joined and the sound never is, because what was not read yet stays in the file. Unlike it,
 * every segment is handed over by itself with its times. [ask] notes what was on screen when the engine was asked.
 */
internal class Hearing(
    private val file: File,
    private val worker: Executor,
    private val open: () -> Ears,
    private val from: Place,
    private val ask: (Role) -> Request?,
    private val heard: Heard,
) {
    internal interface Heard {
        fun partial(request: Request?, segment: Int, text: String)
        fun closed(request: Request?, segment: Int, text: String, time: Time)
        /** The engine broke off. The sound stays in the file, and [finish] listens to it again from the last closed segment. */
        fun broken()
    }

    private val due = AtomicLong()
    private val scheduled = AtomicBoolean()
    private val cancelled = AtomicBoolean()
    private var ears: Ears? = null // Only the worker changes this and everything below.
    private var failed = false
    private var base = from.sample
    /** Everything before this sample has been heard. Others only read it, to know how far behind the engine is. */
    @Volatile var cursor = from.sample; private set
    private var closed = from
    private var segments = Segments(from.segment)
    private val bytes = ByteArray(6400)
    private val pcm = FloatArray(bytes.size / 2)

    fun prepare(done: (Boolean) -> Unit) = worker.execute {
        try { ears(); done(!cancelled.get()) } catch (_: Throwable) { shut(); done(false) }
    }

    fun available(samples: Long) {
        due.set(samples)
        if (cancelled.get() || !scheduled.compareAndSet(false, true)) return
        worker.execute {
            scheduled.set(false)
            if (cancelled.get() || failed) return@execute
            try { drain(due.get()) } catch (_: Throwable) { failed = true; shut(); if (!cancelled.get()) heard.broken() }
        }
    }

    /** After the file is complete. [done] gets whether all of the sound was heard. The engine is closed before that. */
    fun finish(done: (Boolean) -> Unit) = worker.execute {
        var complete = false
        for (attempt in 0..1) {
            if (cancelled.get() || complete) break
            try {
                if (failed) again()
                drain(file.length() / 2)
                if (cancelled.get()) break
                val request = ask(Role.Finish)
                tell(ears().end(), request)
                complete = true
            } catch (_: Throwable) { failed = true; shut() }
        }
        shut()
        if (!cancelled.get()) done(complete)
    }

    fun cancel(whenClosed: () -> Unit) {
        cancelled.set(true)
        worker.execute { shut(); whenClosed() }
    }

    private fun ears() = ears ?: open().also { ears = it }
    private fun shut() { val old = ears; ears = null; if (old != null) runCatching { old.close() } }

    private fun again() {
        failed = false
        base = closed.sample
        cursor = closed.sample
        segments = Segments(closed.segment)
    }

    private fun drain(end: Long) {
        if (cursor >= end) return
        RandomAccessFile(file, "r").use { input ->
            input.seek(cursor * 2)
            while (cursor < end && !cancelled.get()) {
                val count = minOf(end - cursor, pcm.size.toLong()).toInt()
                input.readFully(bytes, 0, count * 2)
                for (i in 0 until count) pcm[i] = ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)) / 32768f
                val request = ask(Role.Finish)
                val said = ears().push(pcm, count)
                cursor += count
                tell(said, request)
            }
        }
    }

    private fun tell(said: String?, request: Request?) {
        if (said == null || cancelled.get()) return
        segments.on(asrEvents(said, base * 1000 / SAMPLE_RATE), { segment, text -> heard.partial(request, segment, text) }, { segment, text, time ->
            closed = Place(minOf(cursor, time.to * SAMPLE_RATE / 1000), segment + 1)
            heard.closed(request, segment, text, time)
        })
    }
}
