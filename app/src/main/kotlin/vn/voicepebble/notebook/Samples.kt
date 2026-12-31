package vn.voicepebble.notebook

import vn.voicepebble.bench.core.Clip
import vn.voicepebble.bench.core.Pack
import java.io.File
import java.io.RandomAccessFile

/** The recordings that come with a test build. They are data with a licence each, listed with their hashes in one table. */
internal interface Samples {
    /** Unpacks and checks all of them. Slow, never on the main thread. Throws if one is not what the table says. */
    fun open(): Pack
    /** Names, sources and licences of the recordings. */
    fun credits(): String = ""
}

/**
 * A recording in the place of [AndroidMic]: it gives the samples when a microphone would have them, at the speed of the
 * sound, and [Capture] cannot tell the difference. Behind the end there is silence, as in a quiet room, until
 * somebody stops it. [over] is told once when the recording has been played. [from]: where to go on after a pause.
 * No microphone is opened.
 */
internal class Player(private val file: File, private val from: Long, private val nanos: () -> Long, private val over: () -> Unit) : Microphone {
    private val total = maxOf(0, file.length() / 2 - from)
    private var input: RandomAccessFile? = null
    private var began = 0L
    private var given = 0L
    private val bytes = ByteArray(FRAME * 2)

    override fun start() {
        input = RandomAccessFile(file, "r").apply { seek(from * 2) }
        began = nanos()
    }

    override fun read(buffer: ShortArray, offset: Int): Int {
        val due = (nanos() - began) / 1_000 * SAMPLE_RATE / 1_000_000
        val count = minOf(due - given, (buffer.size - offset).toLong(), FRAME.toLong()).toInt()
        // In whole frames, as Capture asks for them.
        if (count < minOf(FRAME, buffer.size - offset)) return 0
        val real = minOf(count.toLong(), maxOf(0, total - given)).toInt()
        if (real > 0) checkNotNull(input).readFully(bytes, 0, real * 2)
        for (i in 0 until count) buffer[offset + i] =
            if (i < real) ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)).toShort() else 0
        val before = given
        given += count
        if (before < total && given >= total) over()
        return count
    }

    override fun interrupted() = false
    override fun close() { input?.close() }
}

/** How a sample is called in the list: what is in it, not a name for files. */
internal fun Clip.label() = when {
    silent -> "Không có lời"
    key == "long-en1" -> "Nhiều câu, nói liền"
    key.startsWith("long") || key == "mix-real1" -> "Nói liền"
    key.startsWith("pause") -> "Có quãng nghỉ"
    key.startsWith("mix-tts") -> "Nhiều câu"
    else -> "Câu ngắn"
}

/** One long breath first, then several sentences, then the short ones. */
internal fun List<Clip>.playable(language: String) = filter { it.lang == language && !it.silent }
    .sortedBy { listOf("Nói liền", "Nhiều câu, nói liền", "Nhiều câu", "Có quãng nghỉ", "Câu ngắn").indexOf(it.label()) }
