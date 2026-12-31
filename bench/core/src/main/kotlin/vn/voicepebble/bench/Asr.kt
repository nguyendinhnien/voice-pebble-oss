package vn.voicepebble.bench

import vn.voicepebble.bench.core.*
import java.io.InputStream
import java.nio.ByteBuffer

/** bench/native/asr.c. Handles are plain pointers, so everything runs on the one recognizer thread. */
object Asr {
    /** The version of the C API this code was written for. */
    const val API = 10

    init { System.loadLibrary("vpbench") }

    @JvmStatic external fun version(): Int
    @JvmStatic external fun allocate(size: Int): ByteBuffer?
    @JvmStatic external fun release(buffer: ByteBuffer)
    /** 0: refused, and [why] has the reason of the engine in UTF-8, up to the first zero. */
    @JvmStatic external fun load(model: ByteBuffer, vad: ByteBuffer, why: ByteArray): Long
    @JvmStatic external fun unload(model: Long)
    @JvmStatic external fun begin(model: Long, live: Boolean, lang: String, clock: Boolean, why: ByteArray): Long
    @JvmStatic external fun feed(handle: Long, live: Boolean, samples: FloatArray, count: Int): ByteArray?
    @JvmStatic external fun end(handle: Long, live: Boolean): ByteArray?
    @JvmStatic external fun next(handle: Long): ByteArray?
    @JvmStatic external fun destroy(handle: Long, live: Boolean)

    val memory = object : Memory {
        override fun take(size: Int) = allocate(size)
        override fun give(buffer: ByteBuffer) = release(buffer)
    }
}

/** One loaded recognizer for one language. [files] opens a file of the APK. Whatever goes wrong here is a [Fault]. */
class Recognizer(files: (String) -> InputStream, private val lang: String, memory: Memory = Asr.memory) : AutoCloseable {
    private val model: Long

    init {
        speaks(Asr.version())
        model = loading(Speech.model(lang), Speech.vad, files, memory) { model, vad -> asking(::refused) { Asr.load(model, vad, it) } }
    }

    fun open(live: Boolean, clock: Boolean = false) = Stream(live, clock)
    /**
     * The live pass of the app with live translation. Its tests and the measurements on a computer open it here too, so that what they hear is
     * what is packaged. With a clock the engine hears the open sentence again less often when that takes long, and does not fall behind.
     */
    fun live() = open(live = true, clock = true)
    override fun close() = Asr.unload(model)

    inner class Stream(private val live: Boolean, clock: Boolean) : AutoCloseable {
        private val handle = asking({ Fault(Flaw.Session, it) }) { Asr.begin(model, live, lang, clock, it) }
        fun feed(samples: FloatArray, count: Int) = Asr.feed(handle, live, samples, count)?.decodeToString()
        fun end() = Asr.end(handle, live)?.decodeToString()
        fun next() = Asr.next(handle)?.decodeToString()
        override fun close() = Asr.destroy(handle, live)
    }

    /** The words of a whole recording in the live pass and in the second one, as fast as it goes. For the check before a plan. */
    fun both(sound: ShortArray): Pair<String, String> {
        fun Stream.all(hear: (String?) -> Unit) {
            for (at in sound.indices step 3200) minOf(3200, sound.size - at).let { count -> hear(feed(FloatArray(count) { sound[at + it] / 32768f }, count)) }
            hear(end())
        }
        val live = ArrayList<String>()
        open(true).use { stream -> Segments().let { segments -> stream.all { segments.on(it?.let(::asrEvents).orEmpty(), { _, _ -> }, { _, text, _ -> live += text }) } } }
        val second = ArrayList<String>()
        open(false).use { stream -> stream.all { }; while (true) second += asrPiece(stream.next() ?: break).sentence() }
        return live.joinToString(" ") to second.joinToString(" ")
    }
}

internal fun speaks(version: Int) { if (version != Asr.API) throw Fault(Flaw.Version, "$version instead of ${Asr.API}") }

/** The model is read before the VAD. Everything the engine says about the VAD has ONNX or VAD in it, see its onnx.rs, vad.rs and ffi.rs. */
internal fun refused(why: String) = Fault(if (Regex("onnx|vad", RegexOption.IGNORE_CASE).containsMatchIn(why)) Flaw.Vad else Flaw.Model, why)

private fun asking(fault: (String) -> Fault, call: (ByteArray) -> Long): Long {
    val why = ByteArray(256)
    val handle = call(why)
    if (handle == 0L) throw fault(why.decodeToString(0, why.indexOf(0).coerceAtLeast(0)).ifEmpty { "no reason given" })
    return handle
}

/** Loads the recognizer for [lang] and lets it hear a recording twice, see [Preflight]. */
fun hearing(files: (String) -> InputStream, lang: String, sound: () -> ShortArray): (loaded: () -> Unit) -> Unit = { loaded ->
    Recognizer(files, lang).use { recognizer ->
        loaded()
        spoke(recognizer.both(sound()))
    }
}

internal fun spoke(passes: Pair<String, String>) {
    if (passes.first.isBlank()) throw Fault(Flaw.Silent, "live pass")
    if (passes.second.isBlank()) throw Fault(Flaw.Silent, "second pass")
}
