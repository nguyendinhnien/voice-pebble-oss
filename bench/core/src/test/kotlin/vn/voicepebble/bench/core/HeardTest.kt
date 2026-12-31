package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * What a person had already read when the machine changed it. All partials are invented ("mô phỏng"). A pair is a text
 * and how long it stood on screen.
 */
class HeardTest {
    private val lab = Lab()
    private val app get() = lab.app
    private fun say(vararg partials: Pair<String, Long>, lab: Lab = this.lab) {
        lab.app.begin("a", EnVi)
        for ((text, ms) in partials) { lab.speak(0, text); lab.now += ms }
    }
    private fun marks(lab: Lab = this.lab) = lab.line().marks?.parts.orEmpty().filter { it.kind == Kind.Word }.map { it.before to it.after }
    private fun heard(lab: Lab = this.lab) = lab.line().reading(Role.Heard)?.text

    @Test fun onlyContinued() {
        say("Keep the" to 320, "Keep the pen" to 320, "Keep the pen here" to 1300)
        assertNull(lab.line().marks)
        app.finish(0, "Keep the pen here.")
        assertNull(lab.line().marks)
        assertNull("nothing changed, nothing kept", heard())
        assertTrue(lab.events.isEmpty())
    }

    @Test fun replacedInAPartialAndClosedUnchanged() {
        say("Keep a" to 320, "Keep a pen" to 320, "Keep the pen here" to 1300)
        assertNull("still provisional", lab.line().marks)
        assertTrue(lab.events.isEmpty())
        app.finish(0, "Keep the pen here.")
        assertEquals(listOf("a" to "the"), marks())
        assertEquals(Role.Heard, lab.line().marks!!.since)
        val event = lab.events.single()
        assertEquals(1, event.marks!!.count)
        assertEquals("on screen nothing was replaced at this moment", 0, event.parts.changes)
        assertEquals("Keep a pen", heard())
        val part = lab.line().marks!!.parts.single()
        assertEquals("the", lab.line().text.substring(part.afterStart, part.afterEnd))
    }

    // Two ways to be heard. Both limits are parameters.

    @Test fun twoPartialsAndSixHundredMilliseconds() {
        say("Keep a" to 300, "Keep a pen" to 300, "Keep the pen" to 0); app.finish(0, "Keep the pen")
        assertEquals(1, lab.line().marks!!.count)
        val short = Lab()
        say("Keep a" to 300, "Keep a pen" to 299, "Keep the pen" to 0, lab = short); short.app.finish(0, "Keep the pen")
        assertNull("599 ms", short.line().marks)
        val single = Lab()
        say("Keep a" to 600, "Keep the" to 0, lab = single); single.app.finish(0, "Keep the")
        assertNull("600 ms in one partial", single.line().marks)
    }

    /** The recognizer sends nothing while its text stays the same, so a short sentence often has one partial only. */
    @Test fun onePartialForTwelveHundredMilliseconds() {
        say("Keep a pen" to 1200); app.finish(0, "Keep the pen.")
        assertEquals(listOf("a" to "the"), marks())
        assertEquals("Keep a pen", heard())
        val short = Lab()
        say("Keep a pen" to 1199, lab = short); short.app.finish(0, "Keep the pen.")
        assertNull(short.line().marks)
        val other = Lab(Limits(stable = Stability(partials = 3, ms = 200, alone = 9000)))
        say("K a" to 100, "K a b" to 100, "K a b c" to 100, lab = other); other.app.finish(0, "K x b c")
        assertEquals("the thresholds are parameters", 1, other.line().marks!!.count)
    }

    @Test fun aWordThatOnlyFlashedIsNoChange() {
        say("Keep a pen" to 500, "Keep the pen" to 320, "Keep the pen here" to 320)
        app.finish(0, "Keep the pen here.")
        assertTrue(marks().isEmpty())
        assertNull(heard())
    }

    /** The same text again is no second showing. */
    @Test fun repeatingAPartialDoesNotMakeItHeard() {
        say("Keep a pen" to 300, "Keep a pen" to 300, "Keep a pen" to 300)
        app.finish(0, "Keep the pen")
        assertTrue(marks().isEmpty())
    }

    // The older text

    /**
     * Word by word the person first heard "one two three four", but at no moment did that stand on screen. It must
     * never be offered. The screen before the first change is.
     */
    @Test fun aSentenceThatNeverStoodOnScreenIsNeverOffered() {
        say("one" to 400, "one two" to 1300, "one too three" to 1300, "one too tree" to 1300, "one too tree four" to 1300)
        app.finish(0, "one too tree for")
        assertEquals("each word counts on its own", 1, lab.line().marks!!.count)
        assertEquals(listOf("two three four" to "too tree for"), marks())
        assertEquals("one two", heard())
        app.stop(); app.ended()
        assertFalse(lab.line().readings.any { it.text == "one two three four" })
        app.use(0, Role.Heard)
        assertEquals("one two", lab.line().text)
    }

    @Test fun withoutAnOlderScreenThereIsNothingToGoBackTo() {
        app.begin("a", EnVi); app.finish(0, "never partial"); app.stop(); app.ended()
        assertNull(heard())
        app.use(0, Role.Heard)
        assertEquals("never partial", lab.line().text)
        assertEquals(Author.Machine, lab.line().author)
    }

    /** Random partials: a kept older text is always one that was shown, and a mark always sits on words of the final. */
    @Test fun olderTextsAreRealScreensAndMarksFit() {
        val random = java.util.Random(11)
        var kept = 0
        repeat(6000) { round ->
            val lab = Lab()
            lab.app.begin("a", EnVi)
            val shown = HashSet<String>()
            fun text() = List(1 + random.nextInt(5)) { "abcd"[random.nextInt(4)].toString() }.joinToString(" ")
            repeat(1 + random.nextInt(7)) {
                lab.speak(0, text()); shown += lab.line().text
                lab.now += random.nextInt(1500)
            }
            val last = lab.line().text
            lab.app.finish(0, text())
            val line = lab.line()
            val older = line.reading(Role.Heard)
            if (older != null) { kept++; assertTrue("$round ${older.text}", older.text in shown) }
            assertEquals("$round a change always has its older screen", line.heard.isNotEmpty() || Role.Cut in line.roles, older != null)
            assertEquals("$round and a lost beginning the last one", last.takeIf { beginning(last, line.text) != null }, line.reading(Role.Cut)?.text)
            val words = words(line.text)
            for (part in line.marks?.parts.orEmpty()) {
                assertEquals(part.after, line.text.substring(part.afterStart, part.afterEnd))
                assertTrue(part.afterStart == line.text.length || words.any { it.start == part.afterStart })
                assertNotEquals(part.before, part.after)
            }
            assertTrue(last in shown)
        }
        assertTrue("$kept", kept > 1000)
    }

    // What counts

    @Test fun everyWordHasItsOwnBaseline() {
        say("Keep" to 320, "Keep a" to 320, "Keep a pen" to 320, "Keep a pen near" to 320, "Keep the pen near me" to 700, "Keep the pan near me now" to 320)
        app.finish(0, "Keep the pan near me now.")
        assertEquals("a and pen were heard, the end only grew", listOf("a pen" to "the pan"), marks())
        assertEquals("changed side by side counts once", 1, lab.line().marks!!.count)
        assertEquals("Keep a pen near", heard())
    }

    @Test fun aKeptWordSeparatesTwoChanges() {
        say("a b c" to 1300); app.finish(0, "x b y")
        assertEquals(listOf("a" to "x", "c" to "y"), marks())
    }

    @Test fun lostWordsCountAlsoWhenThePartialLostThem() {
        say("Please keep the pen" to 1300, "keep the pen" to 700)
        app.finish(0, "Keep the pen.")
        assertEquals(listOf("Please" to ""), marks())
        assertEquals("a gap has no width", 0, lab.line().marks!!.parts.single().let { it.afterEnd - it.afterStart })
        assertEquals("Please keep the pen", heard())
        say("Keep the pen now" to 1300); app.finish(0, "Keep the pen")
        assertEquals("at the end too", listOf("now" to ""), marks())
        say("Please keep the pen" to 1300, "keep the pen" to 700, "Please keep the pen" to 0)
        app.finish(0, "Please keep the pen.")
        assertTrue("it came back", marks().isEmpty())
        assertNull(heard())
    }

    @Test fun wordsPutInFrontOfHeardOnesCount() {
        say("Keep pen" to 1300); app.finish(0, "Keep the pen")
        assertEquals(listOf("" to "the"), marks())
        assertEquals("Keep pen", heard())
        say("Keep pen" to 1300, "Keep the pen" to 3000); app.finish(0, "Keep the pen")
        assertEquals("also when they stay long before the close", listOf("" to "the"), marks())
        say("Keep pen" to 1300, "Keep the pen" to 100, "Keep pen" to 100); app.finish(0, "Keep pen")
        assertTrue("came and went", marks().isEmpty())
        say("Keep pen" to 100); app.finish(0, "Keep the pen")
        assertTrue("nothing around it was heard yet", marks().isEmpty())
    }

    @Test fun replacedAndLongerCountsOnce() {
        say("Keep a pen" to 1300); app.finish(0, "Keep the pen here.")
        assertEquals(listOf("a" to "the"), marks())
    }

    @Test fun marksInsideNumbersMatter() {
        say("còn 1,5 lít" to 1300); app.finish(0, "Còn 15 lít.")
        assertEquals(listOf("1,5" to "15"), marks())
        say("còn 1,5 lít" to 1300); app.finish(0, "Còn 1,5 lít.")
        assertNull(lab.line().marks)
    }

    /** A change like any other, with a mark and an event, but in a counter of its own. */
    @Test fun onlyTheToneMarkMoved() {
        say("hoà bình" to 1300); app.finish(0, "hòa bình")
        assertEquals("the label tells one place", listOf(1, 0, 1), lab.line().marks!!.let { listOf(it.places, it.count, it.tones) })
        assertEquals(listOf(Kind.Tone), lab.line().marks!!.parts.map { it.kind })
        assertEquals(listOf(Net(Kind.Tone, "hoà", 0, 1)), lab.line().heard)
        assertEquals("hoà bình", heard())
        assertEquals(1, lab.events.size)
        app.stop(); app.second(0, "hoà bình"); app.ended()
        val parts = lab.line().compare(Role.Second)!!.parts
        assertEquals(0 to 1, parts.changes to parts.tones)
        assertEquals("the second pass moved it back", listOf(0 to 1, 0 to 1), lab.events.map { it.parts.changes to it.parts.tones })
        assertEquals("hoà bình", lab.line().text)
        app.microphoneClosed(); app.passesOver()
        assertEquals("told as one place too", listOf(Summary("a", 1, 0, 1)), lab.summaries)
        assertEquals("hóa is another word", 1, difference("hòa", "hóa").changes)
        assertEquals("and so is hoa", 1, difference("hòa", "hoa").changes)
        assertEquals("composed or not", 0, difference("hòa", "ho\u0300a").size)
    }

    @Test fun nothingHeardMeansNoBaseline() {
        say("Keep a" to 100)
        app.finish(0, "Hold the pen")
        assertNull(lab.line().marks)
        assertTrue(lab.events.isEmpty())
        app.finish(1, "never partial")
        assertNull(lab.line(1).marks)
    }

    @Test fun hearingNeverDelaysTheTranslationOfAFinal() {
        say("Keep a pen" to 0)
        app.finish(0, "Keep the pen")
        assertEquals(Wait.Running, lab.line().wait)
        lab.drain()
        assertEquals(0, lab.now)
        assertFalse(lab.line().translation!!.stale)
    }

    // Across Stop

    @Test fun marksFromBeforeStopStayWhenNothingChangedSince() {
        say("Happy Knew" to 320, "Happy Knew Year" to 320, "Happy New Year" to 320)
        app.finish(0, "Happy New Year!")
        app.stop()
        app.second(0, "Happy, New Year"); app.ended()
        assertEquals("not added up over the passes", listOf("Knew" to "New"), marks())
        assertEquals(Role.Heard, lab.line().marks!!.since)
        assertEquals("found again behind the new comma", 7, lab.line().marks!!.parts.single().afterStart)
        assertEquals(1, lab.events.size)
        app.second(0, "Happy New Ear")
        assertEquals("changed since Stop, so Stop is the baseline", listOf("Year!" to "Ear"), marks())
        assertEquals(Role.Stop, lab.line().marks!!.since)
        assertEquals("Happy Knew Year", heard())
        assertEquals("the screen at Stop is kept apart", "Happy New Year!", lab.line().reading(Role.Stop)!!.text)
    }

    /** The rule lives in Line.quietAtStop only. UI/UX was asked about it. */
    @Test fun openAtStopAndClosedWithTheSameWordsIsNoChange() {
        say("Keep a pen" to 1300, "Keep the pen" to 700)
        app.stop()
        app.finish(0, "Keep the pen."); app.ended()
        assertNull(lab.line().marks)
        assertTrue(lab.events.isEmpty())
        assertEquals("can still be opened", "Keep a pen", heard())
    }

    @Test fun afterAProcessDeathTheMarksAreTheSame() {
        say("Keep a pen" to 1300); app.finish(0, "Keep the pen"); lab.speak(1, "một hai"); app.stop()
        app.finish(1, "một ba"); app.ended(); lab.idle()
        val marks = app.transcript!!.lines.map { it.marks }
        assertEquals(listOf(Role.Heard, Role.Stop), marks.map { it!!.since })
        val next = Lab(lab.limits, lab.vault)
        repeat(2) { next.app.restore("a", EnVi, next.vault.load("a")); next.idle() }
        assertEquals(marks, next.app.transcript!!.lines.map { it.marks })
        next.app.second("a", 1, "một bốn")
        assertEquals("Stop is not moved by opening the draft again", "hai", next.line(1).marks!!.parts.single().before)
    }
}
