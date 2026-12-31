package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * Speech without a pause. A person has to read the translation while they speak: before the recognizer closes the segment and
 * before Stop. The time of the engine is part of it, because a translation under way must outlive the next word.
 */
class ContinuousTest {
    private val wait = 1_000L
    private val cost = 250L // Longer than most gaps between two changes of the text, so that nearly every translation meets a change.
    private fun lab(limits: Limits = Limits(maxWaitMs = wait)) = Lab(limits)

    /** Lets the time pass as the engine would use it: a call that began ends [cost] later, and the text may change meanwhile. */
    private class Slow(val lab: Lab, val cost: Long) {
        private var due: Long? = null
        val shown = ArrayList<Triple<Long, Int, String>>() // when, segment, text
        fun until(end: Long) {
            while (lab.now < end) {
                while (lab.main.step() || lab.disk.step()) Unit
                if (due == null && lab.worker.tasks.isNotEmpty()) due = lab.now + cost
                if (due == lab.now) { due = null; lab.worker.step(); while (lab.main.step() || lab.disk.step()) Unit; note(); continue }
                lab.pass(minOf(10, end - lab.now))
            }
            while (lab.main.step() || lab.disk.step()) Unit
        }
        fun note() { for (line in lab.app.transcript!!.lines) line.translation?.let { t -> if (shown.none { it.second == line.segment && it.third == t.text }) shown += Triple(lab.now, line.segment, t.text) } }
    }

    /** A new word every 320 ms, as often as the recognizer refreshes its text, for ten seconds. */
    private fun talk(lab: Lab): Slow {
        val slow = Slow(lab, cost)
        lab.app.begin("a", ViEn)
        for (n in 1..32) { slow.until(n * 320L); lab.speak(0, (1..n).joinToString(" ") { "từ$it" }) }
        slow.until(10_300)
        return slow
    }

    @Test fun tenSecondsWithoutAPauseAreTranslatedBeforeTheSegmentClosesAndBeforeStop() {
        val lab = lab()
        val slow = talk(lab)
        assertFalse(lab.line().closed)
        assertEquals(Phase.Recording, lab.app.transcript!!.phase)
        assertTrue("nothing was translated while the person spoke", slow.shown.isNotEmpty())
        assertTrue("first at ${slow.shown[0].first}", slow.shown[0].first <= 320 + wait + 320 + cost)
        val times = listOf(320L) + slow.shown.map { it.first } + 10_300L
        assertTrue("longest time without a new one: $times", times.zipWithNext { a, b -> b - a }.max() <= wait + 320 + cost)
        assertTrue("not one call for every word: ${lab.engines.calls.size}", lab.engines.calls.size <= 10)
        assertTrue("shown as the translation of older words", lab.line().translation!!.stale)
    }

    /** Why the rule is there. The measuring app keeps this behaviour. */
    @Test fun withoutTheLongestWaitNothingIsTranslatedUntilThePersonPauses() {
        val lab = lab(Limits())
        assertTrue(talk(lab).shown.isEmpty())
        assertTrue(lab.engines.calls.isEmpty())
        lab.pass(400); lab.drain()
        assertEquals(1, lab.engines.calls.size)
    }

    @Test fun onlyWordsThatNoLongerChangeGoToTheEngine() {
        val lab = lab()
        val slow = Slow(lab, 50)
        lab.app.begin("a", ViEn)
        lab.speak(0, "một"); slow.until(300)
        lab.speak(0, "một hai"); slow.until(600)
        lab.speak(0, "một hai bà"); slow.until(900)
        lab.speak(0, "một hai ba bố"); slow.until(1_100)
        lab.speak(0, "một hai ba bốn nă"); slow.until(1_200)
        assertEquals("ba and bốn have just changed", listOf(ViEn to "một hai"), lab.engines.calls)
        assertEquals(Scripted.expected(ViEn, "một hai") to true, lab.line().translation!!.let { it.text to it.stale })
        slow.until(1_700)
        assertEquals("then the text rests and all of it is translated", Scripted.expected(ViEn, "một hai ba bốn nă") to false, lab.line().translation!!.let { it.text to it.stale })
    }

    private fun underWay(lab: Lab, first: String): Lab {
        lab.app.begin("a", ViEn)
        lab.speak(0, first); lab.pass(400)
        while (lab.main.step()) Unit
        assertTrue("under way", lab.app.busy)
        return lab
    }

    @Test fun aTranslationUnderWaySurvivesMoreWords() {
        val lab = underWay(lab(), "mai gửi bản.")
        lab.speak(0, "mai gửi bản thử")
        lab.drain()
        assertEquals(Scripted.expected(ViEn, "mai gửi bản.") to true, lab.line().translation!!.let { it.text to it.stale })
        lab.idle()
        assertEquals(Scripted.expected(ViEn, "mai gửi bản thử") to false, lab.line().translation!!.let { it.text to it.stale })
    }

    @Test fun aTranslationOfWordsThatAreNoLongerThereIsNeverShown() {
        for (words in listOf("mai gửi bán thử", "mai không gửi bản", "mai gửi", "gửi bản")) {
            val lab = underWay(lab(), "mai gửi bản")
            // The engine does not listen to being stopped and hands its result in all the same.
            lab.engines.obeysStop = false
            lab.speak(0, words)
            lab.worker.step(); lab.main.step()
            assertNull(words, lab.line().translation)
            lab.idle()
            assertEquals(Scripted.expected(ViEn, words), lab.line().translation!!.text)
        }
    }

    @Test fun aClosedSegmentAlwaysWins() {
        for (end in listOf("mai gửi bản thử", "mai gửi bản thử nhé", "mai gửi")) {
            val lab = lab()
            lab.engines.obeysStop = false
            lab.app.begin("a", ViEn)
            lab.speak(0, "mai gửi"); lab.pass(300); lab.speak(0, "mai gửi bản"); lab.pass(350); lab.speak(0, "mai gửi bản thử"); lab.pass(380); lab.speak(0, "mai gửi bản thử")
            lab.speak(0, "mai gửi bản thử nh")
            while (lab.main.step()) Unit
            assertTrue(lab.app.busy)
            lab.app.finish(0, end)
            lab.worker.step(); lab.main.step()
            assertNull("the first words do not come over a closed sentence", lab.line().translation?.takeIf { it.text != Scripted.expected(ViEn, end) })
            lab.idle()
            assertEquals(Scripted.expected(ViEn, end) to false, lab.line().translation!!.let { it.text to it.stale })
        }
    }

    /** The words went to the engine as the first words of a version, and that very version closes: they are not all of it. */
    @Test fun theFirstWordsAreNotTakenForTheWholeSentence() {
        val lab = lab()
        lab.engines.obeysStop = false
        lab.app.begin("a", ViEn)
        lab.speak(0, "mai gửi"); lab.pass(350); lab.speak(0, "mai gửi bản"); lab.pass(350); lab.speak(0, "mai gửi bản thử"); lab.pass(350); lab.speak(0, "mai gửi bản thử nhé")
        while (lab.main.step()) Unit
        assertTrue(lab.app.busy)
        lab.app.finish(0, "mai gửi bản thử nhé")
        lab.idle()
        assertEquals("mai gửi bản thử nhé", lab.line().text)
        assertEquals(Scripted.expected(ViEn, "mai gửi bản thử nhé"), lab.line().current.target!!.text)
        // The same without a close: the text rests while its first words are still in the engine.
        lab.app.begin("b", ViEn)
        lab.speak(0, "mai gửi"); lab.pass(350); lab.speak(0, "mai gửi bản"); lab.pass(350); lab.speak(0, "mai gửi bản thử"); lab.pass(350); lab.speak(0, "mai gửi bản thử nhé")
        lab.pass(400)
        lab.idle()
        assertEquals(Scripted.expected(ViEn, "mai gửi bản thử nhé") to false, lab.line().translation!!.let { it.text to it.stale })
    }

    @Test fun aClosedSegmentGoesFirstAndStopsTheOneBeingSpoken() {
        val lab = underWay(lab(), "câu đang nói")
        lab.speak(0, "câu đang nói dở")
        lab.app.finish(1, "câu đã chốt")
        lab.worker.step(); while (lab.main.step()) Unit
        lab.worker.step(); while (lab.main.step()) Unit
        assertEquals("câu đã chốt", lab.engines.calls.last().second)
        assertEquals(Scripted.expected(ViEn, "câu đã chốt"), lab.line(1).translation!!.text)
    }

    @Test fun whatAPersonWroteStaysWhenTheFirstWordsComeBackLate() {
        val lab = underWay(lab(), "mai gửi bản")
        lab.engines.obeysStop = false
        lab.speak(0, "mai gửi bản thử")
        lab.app.edit(0, "mai gửi bản thử của tôi")
        lab.app.editTranslation(0, "bản dịch của tôi")
        lab.idle()
        assertEquals("mai gửi bản thử của tôi", lab.line().text)
        assertEquals("bản dịch của tôi" to Author.Person, lab.line().translation!!.let { it.text to it.author })
    }

    /** What TinyASR said for five recordings of one long breath, at the moments of the sound, as on a phone that is fast enough. */
    @Test fun realSpeechIsTranslatedWhileItIsSpoken() {
        for ((name, direction) in listOf("long-en1" to EnVi, "long-en2" to EnVi, "long-vi1" to ViEn, "long-vi2" to ViEn, "mix-real1" to ViEn)) {
            val rows = javaClass.getResource("/continuous/$name.tsv")!!.readText().trimEnd().lines().filter { !it.startsWith("#") }.map { it.split("\t") }
            val lab = lab()
            val slow = Slow(lab, cost)
            lab.app.begin("a", direction)
            var stop = 0L
            for (row in rows) {
                slow.until(row[0].toLong())
                when (row[1]) {
                    "P" -> lab.speak(row[2].toInt(), row[3])
                    "C" -> lab.app.finish(row[2].toInt(), row[3])
                    else -> { stop = row[0].toLong(); lab.app.stop() }
                }
                slow.note()
                lab.check()
            }
            // The segment that was spoken for at least eight seconds.
            val spans = rows.filter { it[1] == "P" }.groupBy({ it[2].toInt() }, { it[0].toLong() })
            val long = spans.filter { it.value.last() - it.value.first() >= 8_000 }
            assertTrue("$name has such a segment", long.isNotEmpty())
            for ((segment, times) in long) {
                val close = rows.single { it[1] == "C" && it[2] == "$segment" }[0].toLong()
                val seen = slow.shown.filter { it.second == segment }.map { it.first }
                assertTrue("$name: before it closed and before Stop", seen.any { it < close && it < stop })
                assertTrue("$name: first after ${seen[0] - times[0]} ms", seen[0] - times[0] <= wait + cost + 700)
                val points = listOf(times.first()) + seen.filter { it < times.last() } + times.last()
                val quiet = points.zipWithNext { a, b -> b - a }.max()
                println("$name segment $segment: spoken ${times.first()}..${times.last()}, closed $close, first translation ${seen[0]}, before the close ${seen.count { it < close }}, longest without a new one $quiet, calls ${lab.engines.calls.size}")
                assertTrue("$name: $quiet ms without a new one", quiet <= 2_600)
            }
        }
    }

    /** The seeded stories of RaceTest with this rule on: any order of words, passes, a person, failures and a slow disk. */
    @Test fun anyOrderOfEventsKeepsTheRules() {
        for (seed in 1L..1_500L) {
            val random = java.util.Random(seed)
            val lab = Lab(Limits(finals = 1 + random.nextInt(3), maxWaitMs = 200L + random.nextInt(400)))
            val world = story(lab, random)
            try {
                while (true) {
                    val options = world.choices()
                    if (options.isEmpty()) break
                    options[random.nextInt(options.size)].act()
                    lab.check()
                    for (line in lab.app.transcript?.lines.orEmpty()) if (line.closed) line.current.target?.let {
                        if (it.author == Author.Machine) assertEquals("whole", Scripted.expected(line.direction!!, line.text), it.text)
                    }
                }
                lab.idle(); lab.check()
            } catch (e: Throwable) { throw AssertionError("seed $seed: ${e.message}", e) }
        }
    }
}
