package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * What the person saw at Stop against what the machine says later. The partial texts are invented for these tests
 * ("mô phỏng"). The owner only confirmed the wrong word in the last version, not the partial or the step that broke it.
 */
class StopTest {
    private val lab = Lab()
    private val app get() = lab.app
    private val calls get() = lab.engines.calls.map { it.second }

    private fun seen(text: String) { app.begin("a", EnVi); lab.speak(0, text); app.stop() }
    private fun List<Part>.words() = filter { it.kind == Kind.Word }.map { it.before to it.after }
    private fun marked() = lab.line().marks?.parts.orEmpty().words()

    @Test fun oneWordReplacedAfterStopIsReportedOnce() {
        seen("Happy New Year")
        app.finish(0, "Helpi New Year"); app.ended()
        val event = lab.events.single()
        assertEquals(Author.Machine, event.author)
        assertEquals("Happy New Year" to "Helpi New Year", event.before to event.after)
        assertEquals(listOf("Happy" to "Helpi"), event.parts.words())
        app.second(0, "Helpi New Year"); app.finish(0, "Helpi New Year")
        lab.idle()
        assertEquals("both passes agree, no second report", 1, lab.events.size)
        assertEquals("still marked against the text at Stop", listOf("Happy" to "Helpi"), marked())
        assertEquals(Role.Stop, lab.line().marks!!.since)
    }

    @Test fun theOtherWayRound() {
        seen("Helpi New Year")
        app.finish(0, "Happy New Year")
        assertEquals(listOf("Helpi" to "Happy"), lab.events.single().parts.words())
        assertEquals(Outcome.WrongToRight, judge("Happy New Year", lab.line().reading(Role.Stop)!!.text, lab.line().text).outcome)
    }

    @Test fun secondPassMayReturnToTheTextAtStop() {
        seen("Happy New Year")
        app.finish(0, "Helpi New Year"); app.second(0, "Happy New Year"); app.ended()
        assertEquals(listOf(listOf("Happy" to "Helpi"), listOf("Helpi" to "Happy")), lab.events.map { it.parts.words() })
        assertNull("nothing left to mark", lab.events.last().marks)
        assertTrue(marked().isEmpty())
        lab.idle()
        assertEquals(listOf("Happy New Year"), calls)
        assertEquals("the live result is still there", "Helpi New Year", lab.line().reading(Role.Finish)!!.text)
    }

    @Test fun eachPassIsComparedWithStopOnItsOwn() {
        seen("một hai ba")
        app.finish(0, "một hải ba"); app.second(0, "một hai bà")
        assertEquals(listOf("ba" to "bà"), marked())
        assertEquals(listOf("hai" to "hải"), lab.line().compare(Role.Finish)!!.parts.words())
        assertEquals(listOf("ba" to "bà"), lab.line().compare(Role.Second)!!.parts.words())
    }

    @Test fun partialsAreNeverMarked() {
        app.begin("a", ViEn)
        for (text in listOf("mai", "mài gửi", "mai gửi", "sai hết rồi")) {
            lab.speak(0, text); lab.now += 2000; lab.speak(0, text)
            assertNull(lab.line().marks)
        }
        app.pause(); app.resume()
        assertTrue(lab.events.isEmpty())
        app.stop()
        assertTrue("Stop itself changes nothing on screen", lab.events.isEmpty())
    }

    @Test fun aSegmentThatIsStillOpenSendsNothingNotEvenForAPerson() {
        seen("Lan lúc 8")
        app.edit(0, "Loan lúc 8")
        assertTrue("still open", !lab.line().closed && lab.events.isEmpty())
        app.finish(0, "Lan lúc 9"); app.ended(); lab.idle()
        assertEquals("Loan lúc 8", lab.line().text)
        assertTrue("nothing on screen was replaced by the machine", lab.events.isEmpty())
    }

    @Test fun baselineIsTheFirstStop() {
        seen("một hai")
        app.finish(0, "một ba"); app.stop(); app.second(0, "một bốn"); app.stop()
        assertEquals("một hai", lab.line().reading(Role.Stop)!!.text)
        assertEquals(listOf("hai" to "bốn"), marked())
    }

    @Test fun wordsAfterTheLastOneSeenAreNotChanges() {
        seen("câu một")
        app.finish(0, "câu một nữa"); app.finish(1, "câu hai"); app.ended()
        lab.idle()
        assertTrue(lab.events.isEmpty())
        assertTrue(app.transcript!!.lines.all { it.marks == null })
        assertEquals(listOf("câu một nữa", "câu hai"), calls)
    }

    @Test fun emptyResultsKeepTheWordsAndCostNothing() {
        seen("còn đây")
        app.finish(0, " "); app.second(0, ""); app.ended()
        lab.idle()
        assertEquals("còn đây", lab.line().text)
        assertTrue(lab.events.isEmpty())
        assertEquals(listOf("còn đây"), calls)
        app.finish(7, ""); app.second(8, "  "); lab.idle()
        assertEquals("no segment made of nothing", 1, app.transcript!!.lines.size)
        assertEquals(1, calls.size)
    }

    private val caret = Caret(3, 5, 3 until 5)

    @Test fun touchedTextIsNeverReplaced() {
        for (first in listOf(true, false)) {
            val lab = Lab()
            val app = lab.app
            app.begin("a", ViEn); lab.speak(0, "bản đang thấy"); app.stop()
            app.finish(0, "bản đang thấy"); app.ended(); lab.idle()
            // The second pass arrives in the same moment as the first touch.
            if (first) { app.touch(0, caret); app.second(0, "bản lượt hai") } else { app.second(0, "bản lượt hai"); app.touch(0, caret) }
            lab.idle()
            assertEquals(if (first) "bản đang thấy" else "bản lượt hai", lab.line().text)
            assertEquals(caret, lab.line().caret)
            assertEquals(if (first) 0 else 1, lab.events.size)
            assertEquals("bản lượt hai", lab.line().reading(Role.Second)!!.text)
            assertEquals(listOf("đang thấy" to "lượt hai"), lab.line().compare(Role.Second)!!.parts.words())
            assertEquals("the translation follows the screen", Scripted.expected(ViEn, lab.line().text), lab.line().translation!!.text)
            assertEquals(if (first) 1 else 2, lab.engines.calls.size)
        }
    }

    @Test fun composingAnEditDuringTheSecondPass() {
        seen("quyt")
        app.finish(0, "quyt"); app.ended()
        app.edit(0, "quýt", caret)
        app.second(0, "quít"); app.finish(0, "quit")
        lab.idle()
        assertEquals("quýt", lab.line().text)
        assertEquals(caret, lab.line().caret)
        assertEquals("quít", lab.line().reading(Role.Second)!!.text)
        assertEquals("a segment is committed once", "quyt", lab.line().reading(Role.Finish)!!.text)
        assertEquals("a person's own change says so", listOf(Author.Person), lab.events.map { it.author })
        assertNull("no mark on the person's words", lab.line().marks)
        assertTrue("not while the input method still composes", calls.isEmpty())
        assertEquals(Wait.Settling, lab.line().wait)
        app.touch(0, Caret(4, 4)); lab.idle()
        assertEquals("suggestions are not translated", listOf("quýt"), calls)
    }

    @Test fun onlyTheReadingOnScreenIsTranslated() {
        seen("một hai")
        app.finish(0, "một ba"); app.second(0, "một bốn"); app.ended(); lab.idle()
        assertEquals("different texts, one call", listOf("một bốn"), calls)
        app.look(0, Role.Finish); lab.idle()
        assertEquals("opened for the first time", listOf("một bốn", "một ba"), calls)
        assertEquals("looking does not change the screen", "một bốn", lab.line().text)
        assertTrue("but it protects the draft", lab.line().held)
        assertEquals(Scripted.expected(EnVi, "một ba"), lab.line().reading(Role.Finish)!!.target!!.text)
        app.look(0, Role.Second); app.look(0, Role.Finish); lab.idle()
        app.use(0, Role.Finish); assertFalse(lab.line().translation!!.stale)
        app.use(0, Role.Second); assertFalse(lab.line().translation!!.stale)
        lab.idle()
        assertEquals("kept per version", 2, calls.size)
        app.use(0, Role.Stop); lab.idle()
        assertEquals(listOf("một bốn", "một ba", "một hai"), calls)
        assertEquals(3, lab.line().readings.size)
    }

    @Test fun equalPassesShareOneTranslation() {
        seen("một hai")
        app.finish(0, "một ba"); lab.idle()
        app.second(0, "một ba"); app.ended(); lab.idle()
        app.look(0, Role.Second); app.look(0, Role.Finish); app.use(0, Role.Finish); lab.idle()
        assertEquals(listOf("một ba"), calls)
        assertEquals(lab.line().roles[Role.Finish], lab.line().roles[Role.Second])
    }

    @Test fun lookingAwayStopsTheExtraWork() {
        seen("một hai")
        app.finish(0, "một ba"); app.ended(); lab.idle()
        app.finish(5, "bận"); app.look(0, Role.Stop); app.lookAway(); lab.idle()
        assertEquals(listOf("một ba", "bận"), calls)
        app.look(0, Role.Stop); app.use(0, Role.Stop); lab.idle()
        assertEquals("taken while it was being translated", listOf("một ba", "bận", "một hai"), calls)
        assertFalse(lab.line().translation!!.stale)
    }

    @Test fun goingBackAndTypingLosesNoReadingOfTheMachine() {
        seen("một hai")
        app.finish(0, "một ba"); app.second(0, "một bốn"); app.ended()
        app.use(0, Role.Stop); app.use(0, Role.Finish)
        app.edit(0, "tôi viết"); app.edit(0, "tôi viết lại"); app.edit(0, "một ba nữa")
        lab.idle()
        assertEquals(setOf("một hai", "một ba", "một bốn", "một ba nữa"),
            lab.line().readings.map { it.text }.toSet())
        assertEquals("một ba nữa", lab.line().text)
    }

    @Test fun machineResultAfterThePersonChoseAReading() {
        seen("một hai")
        app.finish(0, "một ba"); app.ended()
        app.use(0, Role.Stop)
        app.second(0, "một bốn"); lab.idle()
        assertEquals("một hai", lab.line().text)
        assertEquals(listOf("một hai"), calls)
        assertEquals("một bốn", lab.line().reading(Role.Second)!!.text)
    }

    @Test fun oneSummaryAfterTheMicrophoneAndBothPasses() {
        for (order in listOf(0, 1)) {
            val lab = Lab()
            val app = lab.app
            app.begin("a", EnVi)
            lab.speak(0, "Keep a pen"); lab.now += 1200
            app.finish(0, "Keep the pen")
            lab.speak(1, "một hai"); lab.speak(2, "ba bốn"); lab.speak(3, "năm"); app.stop()
            app.finish(1, "một hài"); app.finish(2, "bà bốn"); app.finish(3, "năm sáu"); app.ended()
            assertTrue("not at finish", lab.summaries.isEmpty())
            app.use(2, Role.Stop)
            if (order == 0) app.microphoneClosed() else app.passesOver()
            assertTrue(lab.summaries.isEmpty())
            app.second(1, "một hải")
            assertEquals("held since the first touch", "một hài", lab.line(1).text)
            if (order == 0) app.passesOver() else app.microphoneClosed()
            assertEquals("not where the person chose the text", listOf(Summary("a", 1, 1)), lab.summaries)
            app.passesOver(); app.microphoneClosed()
            assertEquals(1, lab.summaries.size)
        }
    }

    @Test fun noSummaryWhenNothingChanged() {
        seen("một hai")
        app.finish(0, "Một hai ba."); app.ended(); app.microphoneClosed(); app.passesOver()
        assertTrue(lab.summaries.isEmpty())
    }

    @Test fun noFixtureWordInTheModel() {
        val sources = java.io.File(System.getProperty("repo"), "bench").walkTopDown()
            .onEnter { it.name !in setOf("build", "test", ".gradle", "fixtures") }
            .filter { it.extension in setOf("kt", "java", "c", "h", "kts", "xml") }.toList()
        assertTrue(sources.size > 5)
        for (file in sources) assertFalse(file.name, Regex("happy|helpi", RegexOption.IGNORE_CASE).containsMatchIn(file.readText()))
    }
}
