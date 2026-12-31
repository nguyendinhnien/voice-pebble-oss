package vn.voicepebble.notebook

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** API boundary for TINYASR-API.md. Only cancel may cross threads. */
internal interface Speech : AutoCloseable {
    fun start()
    fun push(samples: ShortArray, count: Int): String?
    fun finish(): String
    fun secondPass(file: File): String
    fun cancel()
}

internal interface Results {
    fun partial(key: Take, text: String)
    fun unavailable(key: Take)
    fun finished(key: Pass, text: String?, complete: Boolean, error: String? = null)
}

private data class Available(val key: Take, val samples: Long)

// One worker for native calls. Coalesce notifications, never audio: the unread tail stays on disk.
internal class Transcription(
    private val file: File,
    private val worker: Executor,
    private val factory: () -> Speech,
    private val results: Results,
) {
    private val pending = AtomicReference<Available?>()
    private val scheduled = AtomicBoolean()
    private val cancelled = AtomicBoolean()
    @Volatile private var engine: Speech? = null
    private var cursor = 0L
    private var streamFailed = false
    private var started = false
    private val bytes = ByteArray(6400)
    private val pcm = ShortArray(bytes.size / 2)

    fun prepare(done: (Boolean) -> Unit) {
        worker.execute {
            try {
                if (!started) {
                    instance().start()
                    if (streamFailed) cursor = 0L
                    streamFailed = false
                    started = true
                }
                done(!cancelled.get())
            } catch (_: Exception) {
                closeEngine()
                done(false)
            }
        }
    }

    fun available(key: Take, samples: Long) {
        pending.set(Available(key, samples))
        schedule()
    }

    private fun schedule() {
        if (cancelled.get() || !scheduled.compareAndSet(false, true)) return
        worker.execute {
            try {
                val update = pending.getAndSet(null) ?: return@execute
                if (cancelled.get() || streamFailed) return@execute
                try {
                    drain(update.samples) { results.partial(update.key, it) }
                } catch (_: Exception) {
                    streamFailed = true
                    started = false
                    closeEngine()
                    if (!cancelled.get()) results.unavailable(update.key)
                }
            } finally {
                scheduled.set(false)
                if (pending.get() != null) schedule()
            }
        }
    }

    private fun instance() = engine ?: factory().also { engine = it }

    private fun drain(end: Long, onChange: (String) -> Unit) {
        if (cursor >= end || cancelled.get()) return
        val speech = instance()
        if (cancelled.get()) return
        if (!started) {
            speech.start()
            started = true
        }
        RandomAccessFile(file, "r").use { input ->
            input.seek(cursor * 2)
            while (cursor < end && !cancelled.get()) {
                val count = minOf(end - cursor, pcm.size.toLong()).toInt()
                input.readFully(bytes, 0, count * 2)
                for (i in 0 until count) {
                    pcm[i] = ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                }
                cursor += count
                speech.push(pcm, count)?.let(onChange)
            }
        }
    }

    // Called only after the last capture worker has released AudioRecord and closed its file.
    fun finish(key: Pass, recovered: Boolean) {
        pending.set(null)
        worker.execute {
            try {
                if (cancelled.get()) return@execute
                val total = file.length() / 2
                if (total == 0L) {
                    results.finished(key, null, true, "Chưa có âm thanh. Bạn có thể nhập văn bản.")
                    return@execute
                }
                if (!recovered && !streamFailed) {
                    try {
                        drain(total) {}
                        if (cancelled.get()) return@execute
                        val provisional = instance().finish()
                        if (!cancelled.get()) results.finished(key, provisional, false)
                    } catch (_: Exception) {
                        closeEngine()
                    }
                }
                if (cancelled.get()) return@execute
                val text = instance().secondPass(file)
                if (!cancelled.get()) results.finished(key, text, true,
                    if (text.isBlank()) "Lượt hai chưa nhận dạng được. Bạn có thể sửa hoặc nhập văn bản." else null)
            } catch (_: Exception) {
                if (!cancelled.get()) results.finished(key, null, true, "Lượt hai chưa nhận dạng được. Vẫn giữ bản nháp.")
            } finally {
                closeEngine()
            }
        }
    }

    private fun closeEngine() {
        val old = engine
        engine = null
        if (old != null) runCatching { old.close() }
    }

    fun cancel(whenClosed: () -> Unit) {
        cancelled.set(true)
        pending.set(null)
        engine?.cancel()
        worker.execute {
            closeEngine()
            whenClosed()
        }
    }
}
