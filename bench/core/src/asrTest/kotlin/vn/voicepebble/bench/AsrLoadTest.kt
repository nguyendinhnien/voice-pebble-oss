package vn.voicepebble.bench

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.*

/**
 * The recognizer of the app on this computer: the same Kotlin, the same bridge, the engine from the same sources, and the
 * files that go into the APK. What it hears is of the host and says nothing about the speed of a phone.
 */
abstract class AsrLoadTest(private val lang: String, private val key: String) {
    /** One recording that is in the APK, all of it, through the live pass and through the second one. */
    @Test fun hearsInBothPasses() {
        val memory = Counted()
        Recognizer(Host::open, lang, memory).use { recognizer ->
            assertEquals("the engine has its own copy, so both files are given back", 2 to 0, memory.taken to memory.out.size)
            val clip = Host.pack.clips.single { it.key == key && it.lang == lang }
            val sound = Host.sound(clip)
            val (live, second) = recognizer.both(sound)
            val paced = recognizer.paced(sound)
            println("host $lang ${clip.key}\n  reference: ${clip.reference}\n  live:      $live\n  second:    $second\n  live, with a clock: $paced")
            for ((pass, text) in listOf("live" to live, "second" to second, "live, with a clock" to paced)) {
                val wrong = judge(clip.reference, text, "").errorsBefore
                assertTrue("$pass pass: $wrong wrong words", text.isNotBlank() && wrong * 2 < clip.reference.split(" ").size)
            }
        }
    }

    /** The live pass as the app with live translation opens it. */
    private fun Recognizer.paced(sound: ShortArray): String = live().use { stream ->
        val words = ArrayList<String>()
        val segments = Segments()
        fun hear(json: String?) = segments.on(json?.let(::asrEvents).orEmpty(), { _, _ -> }, { _, text, _ -> words += text })
        for (at in sound.indices step 3200) minOf(3200, sound.size - at).let { count -> hear(stream.feed(FloatArray(count) { sound[at + it] / 32768f }, count)) }
        hear(stream.end())
        words.joinToString(" ")
    }
}

class VietnameseTest : AsrLoadTest("vi", "mix-real2")
class EnglishTest : AsrLoadTest("en", "ctl-lunch")
