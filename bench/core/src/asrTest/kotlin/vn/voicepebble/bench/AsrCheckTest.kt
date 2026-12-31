package vn.voicepebble.bench

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.*
import java.io.InputStream

/** The check before a plan with the real recognizer. The translation models are for the phone only, so a stand-in takes their place. */
class AsrCheckTest {
    private fun tries(files: (String) -> InputStream): Map<Preflight.Part, (() -> Unit) -> Unit> {
        fun hear(lang: String) = hearing(files, lang) { Preflight.sample(Host.pack.clips, lang).let { Preflight.excerpt(it, Host.sound(it)) } }
        fun say(direction: Direction) = Preflight.saying(FakeEngines { }, direction) { "x" }
        return mapOf(Preflight.Part.HearVi to hear("vi"), Preflight.Part.HearEn to hear("en"), Preflight.Part.ToEn to say(Direction.ViEn), Preflight.Part.ToVi to say(Direction.EnVi))
    }

    @Test fun allPartsWork() {
        val good = Preflight.run(tries(Host::open))
        println("host, with a stand-in for translation\n  " + Preflight.lines(good).joinToString("\n  "))
        assertTrue(Preflight.ready(good))
    }

    @Test fun aRecognizerThatHearsNothingHasFailed() {
        val fault = assertThrows(Fault::class.java) { hearing(Host::open, "en") { ShortArray(32_000) }({}) }
        assertEquals("no words came out: live pass", fault.message)
    }

    @Test fun oneShortFileStopsThePlan() {
        val bad = Preflight.run(tries { name -> if (name == Speech.en.asset) Host.open(name).use { it.readNBytes(1_000_000) }.inputStream() else Host.open(name) })
        println("host, with a stand-in for translation\n  " + Preflight.lines(bad).joinToString("\n  "))
        assertFalse(Preflight.ready(bad))
        assertEquals("the others are tried all the same", listOf("ĐẠT", "TRƯỢT", "ĐẠT", "ĐẠT"), Preflight.lines(bad).map { it.substringBefore(" ·") })
        assertTrue(Preflight.lines(bad)[1], "too short: asr/en-ru-uk.tzf.z" in Preflight.lines(bad)[1])
    }
}
