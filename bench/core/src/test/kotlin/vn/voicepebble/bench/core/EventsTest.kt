package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/** The JSON has the shape of engine/include/tinyasr.h. The words are invented. */
class EventsTest {
    private fun word(text: String, from: Double, to: Double, more: String = "") = """{"text":"$text","start":$from,"end":$to$more}"""

    @Test fun nothingIsLost() {
        val json = """[{"type":"commit","words":[${word("Mai", 0.52, 0.9)},${word("gửi.", 0.9, 1.24)}]},
            {"type":"eou","at":3.10,"p":0.930},
            {"type":"partial","open":[${word("Chiều", 3.2, 3.5)}],"tail":[${word("họp", 3.5, 3.71)},${word("x", 3.71, 3.8, ",\"join\":true")}]}]"""
        assertEquals(listOf(
            AsrEvent.Commit(listOf(Spoken("Mai", 520, 900), Spoken("gửi.", 900, 1240))),
            AsrEvent.Turn(3100, 0.93),
            AsrEvent.Partial(listOf(Spoken("Chiều", 3200, 3500), Spoken("họp", 3500, 3710), Spoken("x", 3710, 3800, true))),
        ), asrEvents(json))
        assertEquals("a second stream starts later in the same recording", 10_520L, (asrEvents(json, 10_000)[0] as AsrEvent.Commit).words[0].from)
        assertTrue(asrEvents("[]").isEmpty())
        assertThrows("needs a model that is not loaded", IllegalStateException::class.java) { asrEvents("""[{"type":"replace","words":[]}]""") }
    }

    @Test fun everyCommitIsASegment() {
        val lab = Lab()
        lab.app.begin("a", ViEn)
        val segments = Segments()
        fun hear(json: String) = segments.on(asrEvents(json), { s, text -> lab.speak(s, text) }, { s, text, time -> lab.app.finish(s, text, time) })
        hear("""[{"type":"partial","open":[],"tail":[${word("Mai", 0.5, 0.9)}]}]""")
        assertEquals("Mai", lab.line(0).text)
        hear("""[{"type":"commit","words":[${word("Mai", 0.5, 0.9)},${word("gửi.", 0.9, 1.2)}]},{"type":"partial","open":[${word("Chiều", 3.0, 3.4)}],"tail":[]}]""")
        assertEquals(listOf("Mai gửi." to true, "Chiều" to false), lab.app.transcript!!.lines.map { it.text to it.closed })
        assertEquals(Time(500, 1200), lab.line(0).time)
        hear("""[{"type":"partial","open":[],"tail":[]}]""")
        assertEquals("an empty partial takes nothing away", "Chiều", lab.line(1).text)
        hear("""[{"type":"commit","words":[]},{"type":"commit","words":[${word("Chiều", 3.0, 3.4)}]}]""")
        assertEquals(2, segments.open)
        lab.app.stop(); lab.app.ended()
        lab.app.passed("a", listOf(asrPiece("[${word("Mai", 0.5, 0.9)},${word("gửi,", 0.9, 1.2)},${word("chiều.", 3.0, 3.4)}]")))
        assertEquals(listOf("Mai gửi,", "chiều."), lab.app.transcript!!.lines.map { it.text })
    }
}
