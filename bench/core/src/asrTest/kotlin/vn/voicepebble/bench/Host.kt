package vn.voicepebble.bench

import org.junit.Assert.*
import vn.voicepebble.bench.core.*
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The staged assets of the APK. A file that is not there is a failure, never a skipped test. */
internal object Host {
    private val assets = File(System.getProperty("asr.assets")!!)
    val pack = Packs.check(File(assets, "clips"))
    fun open(name: String): InputStream = File(assets, name).inputStream()
    fun sound(clip: Clip) = ByteBuffer.wrap(File(pack.folder, clip.file).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { pcm -> ShortArray(pcm.remaining()).also { pcm.get(it) } }
}

/** The real memory of the bridge, counted. */
internal class Counted : Memory {
    val out = ArrayList<ByteBuffer>()
    var taken = 0
    override fun take(size: Int) = Asr.memory.take(size)?.also { out += it; taken++ }
    override fun give(buffer: ByteBuffer) { assertTrue("given back twice", out.removeIf { it === buffer }); Asr.memory.give(buffer) }
}
