package vn.voicepebble.bench

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Fault
import vn.voicepebble.bench.core.Flaw

/** What is decided about the recognizer without it. Loading it for real is in src/asrTest. */
class AsrRulesTest {
    @Test fun onlyTheVersionThisCodeWasWrittenFor() {
        speaks(10)
        for (other in listOf(9, 11, 0)) assertEquals("other engine API: $other instead of 10", assertThrows(Fault::class.java) { speaks(other) }.message)
    }

    /** All of these are messages of the engine: model.rs, ffi.rs, onnx.rs, vad.rs. */
    @Test fun theEngineNamesTheFileAtFault() {
        val said = listOf("not a tinyasr model file (TZF1/TZF2/TZF3/TZF4/TZF5/TZF6/TZF7)", "model file: unsupported integer width", "no recognizer model").associateWith { Flaw.Model } +
            listOf("no VAD model", "not an ONNX model", "ONNX model: unsupported field type", "silero_vad.onnx: weights not found (Silero VAD v5 or v6 expected)").associateWith { Flaw.Vad }
        assertEquals(said, said.mapValues { refused(it.key).flaw })
    }

    @Test fun wordsHaveToComeOutOfBothPasses() {
        spoke("a" to "b")
        for ((passes, which) in listOf(("" to "b") to "live pass", (" " to "") to "live pass", ("a" to "\n") to "second pass"))
            assertEquals("no words came out: $which", assertThrows(Fault::class.java) { spoke(passes) }.message)
    }
}
