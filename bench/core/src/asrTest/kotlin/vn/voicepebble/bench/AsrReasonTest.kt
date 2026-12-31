package vn.voicepebble.bench

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.*
import java.io.File
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

/** Files that arrive whole and are still wrong. The engine says what it thinks of them, and that is what the report has. */
class AsrReasonTest {
    /** [asset] holds these bytes instead, filled up to the size it should have, and packed. */
    private fun refusal(asset: Packed, bytes: () -> InputStream): Fault {
        val packed = File.createTempFile("packed", ".z")
        try {
            object : GZIPOutputStream(packed.outputStream()) { init { def.setLevel(Deflater.BEST_SPEED) } }.use { out ->
                val copied = bytes().use { it.copyTo(out) }
                val zeros = ByteArray(1 shl 16)
                for (at in copied until asset.bytes step zeros.size.toLong()) out.write(zeros, 0, minOf(zeros.size.toLong(), asset.bytes - at).toInt())
            }
            val memory = Counted()
            val fault = assertThrows(Fault::class.java) { Recognizer({ if (it == asset.asset) packed.inputStream() else Host.open(it) }, "vi", memory) }
            println("host refusal: ${reason(fault)}")
            assertEquals("both files are given back, each once", 2 to 0, memory.taken to memory.out.size)
            return fault
        } finally { packed.delete() }
    }

    /** Exactly the bytes that c3007c4 gave to the engine, only filled up. */
    @Test fun theModelStillPacked() = refusal(Speech.vi) { Host.open(Speech.vi.asset) }
        .let { assertEquals("engine refused the model: not a tinyasr model file (TZF1/TZF2/TZF3/TZF4/TZF5/TZF6/TZF7)" to Flaw.Model, it.message to it.flaw) }
    @Test fun theVadStillPacked() = refusal(Speech.vad) { Host.open(Speech.vad.asset) }
        .let { assertEquals("engine refused the VAD: ONNX model: unsupported field type" to Flaw.Vad, it.message to it.flaw) }

    @Test fun versionAndLanguage() {
        assertEquals(Asr.API, Asr.version())
        Recognizer(Host::open, "xx").use { recognizer ->
            for (live in listOf(true, false)) {
                val fault = assertThrows(Fault::class.java) { recognizer.open(live) }
                println("host refusal: ${reason(fault)}")
                assertEquals(Flaw.Session, fault.flaw)
                assertTrue("the engine says why", fault.message!!.length > Flaw.Session.code.length + 5 && "no reason" !in fault.message!!)
            }
        }
    }
}
