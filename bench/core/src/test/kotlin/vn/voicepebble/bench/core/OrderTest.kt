package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * The end of the live pass (F) and the second pass (S) in any order, late, twice or with a wrong key. The numbers H01 to H14
 * are those of INTERACTION.md at 7d58dd1, "Ca đo bổ sung với chữ giả". All texts are invented. A closed microphone and a
 * stopped recording clock can only be seen on the phone, here it is the phase that must not move.
 */
class OrderTest {
    private val a = "Lan lúc 8"
    private val b = "Linh lúc 9"
    private val s = "Lan lúc 10"
    private val negated = "Không gửi tệp"
    private val dated = "Sáng mai gửi tệp"
    private val tail = "gửi tệp"

    private fun recording(text: String = a, direction: Direction = ViEn) = Lab(caution = Caution()).apply { app.begin("a", direction); speak(0, text); pass(1300); idle() }
    private fun stopped(text: String = a, direction: Direction = ViEn) = recording(text, direction).apply { app.stop() }
    private fun Lab.f(text: String = b) = apply { app.finish(0, text); idle() }
    private fun Lab.s(text: String = s) = apply { app.second(0, text); idle() }
    private fun Lab.over() = apply { app.ended(); app.microphoneClosed(); app.passesOver(); idle() }
    /** On screen, end of the live pass, second pass. */
    private fun Lab.texts() = line().let { line -> listOf(line.text, line.reading(Role.Finish)?.text, line.reading(Role.Second)?.text) }
    private fun Lab.asked() = engines.calls.map { it.second }
    /** Nothing was put on screen, marked, told or translated since [text]. */
    private fun Lab.untouched(text: String) {
        assertEquals(text, line().text)
        assertTrue("no mark, no event, no summary", line().marks == null && events.isEmpty() && summaries.isEmpty())
        assertEquals("no second translation", listOf(text), asked())
        assertEquals(setOf(line().shown), steps.filter { it.first == Step.Enqueued }.map { it.second.version }.toSet())
        assertFalse("no label of something that was applied", line().headless)
    }

    @Test fun h01FinishThenSecond() {
        val lab = stopped().f().s().over()
        assertEquals(listOf(b, b, s), lab.texts())
        assertEquals("name and number are marked", listOf("Lan" to "Linh", "8" to "9"), lab.line().marks!!.parts.filter { it.kind == Kind.Word }.map { it.before to it.after })
        assertEquals("translated once, the suggestion never", listOf(a, b), lab.asked())
        assertEquals("told once", listOf(a to b), lab.events.map { it.before to it.after })
        assertEquals("S is only there to compare", s to a, lab.line().run { suggestion!!.text to reading(Role.Stop)!!.text })
        val upper = stopped().f("LAN lúc 8").over()
        assertNull("capitals alone are no change", upper.line().marks)
    }

    @Test fun h02SecondThenFinish() {
        val lab = stopped().s().f().over()
        assertEquals(listOf(a, b, s), lab.texts())
        lab.untouched(a)
        lab.app.use(0, Role.Second); lab.idle()
        assertEquals("translated once it is chosen", listOf(a, s), lab.asked())
        // Also an end that nothing speaks against, and also without any caution.
        for (late in listOf("$a nhé", a, "không $a")) for (caution in listOf(Caution(), Caution(Ask.Never, Ask.Always))) {
            val other = Lab(caution = caution).apply { app.begin("a", ViEn); speak(0, a); pass(1300); app.stop() }.s().f(late).over()
            assertEquals(listOf(a, late, s), other.texts()); other.untouched(a)
        }
    }

    @Test fun h03AWrongSecondIsNotInTheWay() {
        val wrong = listOf<Pair<String, (Lab) -> Unit>>(
            "another recording" to { it.app.second("b", 0, s) },
            "the whole pass of another recording" to { it.app.passed("b", listOf(listOf(Spoken("Lan", 0, 300)))) },
            "a segment that is not there" to { it.app.second("a", 7, s) },
            "another version of the text at Stop" to { it.app.second("a", 0, s, stop = it.line().shown + 5) },
        )
        for ((what, call) in wrong) {
            val lab = stopped()
            val before = lab.app.transcript
            call(lab); lab.idle()
            assertEquals(what, before, lab.app.transcript)
            assertEquals("$what is counted, not used", 1, lab.app.refused)
            lab.f().over()
            assertEquals("$what does not make the right one late", listOf(b, b, null), lab.texts())
        }
        val lab = stopped()
        lab.app.second("a", 7, s); lab.app.finish(7, "câu sau"); lab.idle()
        assertEquals("nor the first end of a segment nobody saw yet", "câu sau", lab.line(7).text)
        val right = stopped()
        right.app.second("a", 0, s, stop = right.line().shown); right.app.finish("a", 0, b, stop = 99); right.idle()
        assertEquals("the other way round", listOf(a, null, s), right.texts())
    }

    /** The app notes for each call what was on screen when it was sent. The recognizer cannot tell any of it. */
    @Test fun h03AResultKeepsTheVersionItWasSentFor() {
        val lab = recording()
        val live = lab.app.send(Role.Finish)!!
        lab.speak(0, "$a nhé"); lab.idle()
        lab.app.stop()
        val end = lab.app.send(Role.Finish)!!
        assertEquals("sent before and after Stop", listOf(mapOf(0 to 1) to emptyMap(), mapOf(0 to 2) to mapOf(0 to 2)), listOf(live, end).map { it.shown to it.stops })
        lab.app.finish(end, 0, b); lab.idle()
        val pass = lab.app.send(Role.Second)!!
        lab.app.edit(0, "Lan lúc tám"); lab.idle()
        val now = lab.line().shown
        lab.app.passed(pass, listOf(listOf(Spoken("Lan", 0, 300))))
        assertEquals("the late one still says 3, not what is there now", listOf(Answer(end.id, Role.Finish, 0, 2, 2, true), Answer(pass.id, Role.Second, 0, 3, now, true)), lab.app.answers)
        assertTrue("and that is another one", now > 3 && lab.app.refused == 0)
        assertEquals("Lan lúc tám", lab.line().text)
    }

    @Test fun h03AResultOfAnotherRequestIsRefused() {
        fun pieces() = listOf(listOf(Spoken("Linh", 0, 300), Spoken("lúc", 300, 500), Spoken("10", 500, 900)))
        fun Lab.closed() = apply { app.finish(app.send(Role.Finish), 0, b, Time(0, 900)); idle() }
        val cases = listOf<Pair<String, (Lab) -> Request?>>(
            "none was noted" to { null },
            "an older second pass" to { lab -> lab.app.send(Role.Second).also { lab.app.send(Role.Second) } },
            "one that was answered" to { lab -> lab.app.send(Role.Second).also { lab.app.passed(it, emptyList()) } },
            "a request of the live pass" to { it.app.send(Role.Finish) },
            "the same name, another recording" to { lab ->
                lab.app.send(Role.Second).also { lab.app.begin("a", ViEn); lab.speak(0, a); lab.app.stop(); lab.closed() }
            },
            "another version at Stop" to { lab -> lab.app.send(Role.Second)!!.let { Request(it.id, it.session, it.role, it.take, it.shown, mapOf(0 to 9)) } },
        )
        for ((what, make) in cases) {
            val lab = stopped().closed()
            val request = make(lab)
            val (before, refused) = lab.app.transcript to lab.app.refused
            lab.app.passed(request, pieces()); lab.idle()
            assertEquals(what, before to refused + 1, lab.app.transcript to lab.app.refused)
            assertTrue(what, lab.app.answers.none { it.role == Role.Second && it.used && it.request != request?.id })
            assertFalse(what, lab.app.answers.lastOrNull { it.role == Role.Second }?.let { it.used && it.request == request?.id && what != "one that was answered" } ?: false)
            if (what == "another version at Stop") continue // It took the only number that is waited for.
            lab.app.passed(lab.app.send(Role.Second), pieces()); lab.idle()
            assertEquals("$what is not in the way of the right one", "Linh lúc 10", lab.line().reading(Role.Second)!!.text)
        }
    }

    /** The same for the live pass: sound of an earlier recording never writes into this one, and nothing sent before Stop is lost. */
    @Test fun h03TheLivePassHasRequestsToo() {
        val lab = recording()
        val old = lab.app.send(Role.Finish)
        lab.app.partial(old, 0, "$a nhé"); lab.idle()
        assertEquals("$a nhé", lab.line().text)
        lab.app.stop(); lab.app.finish(old, 0, "$a nhé Linh", Time(0, 900)); lab.idle()
        assertEquals("sent before Stop, back after it", "$a nhé Linh", lab.line().text)
        lab.app.begin("a", ViEn)
        lab.app.partial(old, 0, "cũ"); lab.app.finish(old, 0, "cũ"); lab.app.finish(null, 0, "cũ"); lab.idle()
        assertEquals("nothing of the old one", emptyList<Line>() to 4 - 1, lab.app.transcript!!.lines to lab.app.refused)
        val paused = lab.app.send(Role.Finish)
        lab.app.partial(paused, 0, a); lab.app.pause(); lab.app.resume()
        lab.app.partial(paused, 0, "của lượt trước"); lab.idle()
        assertEquals("a partial of an older take", a, lab.line().text)
        lab.app.discard()
        assertNull(lab.app.send(Role.Finish))
    }

    /** Nothing was recognized, or nobody can tell where it belongs. Neither is a valid second pass for the segment. */
    @Test fun h03ASecondWithoutAResultIsNotInTheWay() {
        for (call in listOf<(Lab) -> Unit>({ it.app.second(0, " ") }, { it.app.passed("a", emptyList()) }, { it.app.passed("a", listOf(listOf(Spoken("Lan", 0, 300)))) })) {
            val lab = stopped()
            call(lab)
            assertFalse("still waiting for its end", lab.line().closed)
            assertEquals(b, lab.f().over().line().text)
        }
    }

    // See SqlVaultTest.resultsAfterSavingLeaveTheNoteAlone for what is in the file.

    @Test fun h04SavedBeforeTheSecond() = savedInBetween(b) { it.f() }.let { lab ->
        val before = lab.app.transcript
        lab.s()
        assertEquals(before to 1, lab.app.transcript to lab.app.refused)
        assertEquals(listOf(b, b, null), lab.texts())
        assertEquals(listOf(a, b), lab.asked())
    }

    @Test fun h05SavedBeforeTheFinish() = savedInBetween(a) { it.s() }.let { lab ->
        val before = lab.app.transcript
        lab.f()
        assertEquals(before to 1, lab.app.transcript to lab.app.refused)
        lab.untouched(a)
    }

    /** Nobody waits for the other pass and nobody has to answer the suggestion. */
    private fun savedInBetween(text: String, first: (Lab) -> Unit): Lab = stopped().also { lab ->
        first(lab)
        lab.app.act(Act.Save); lab.idle()
        assertEquals(text, lab.vault.load("a").export(Content.Source))
        assertEquals("en<$text>", lab.vault.load("a").export(Content.Target))
        lab.app.saved()
    }

    /** Applied, to measure the fault. What stood there is kept, the label stands next to it and the reversal is a count. */
    private fun beheaded(text: String, words: String, reversed: Boolean, pause: Boolean) {
        for (stood in listOf(1300L, 320L)) {
            val lab = Lab(caution = Caution()).apply { app.begin("a", ViEn); speak(0, text); pass(stood) }
            if (pause) lab.app.pause()
            val phase = lab.app.transcript!!.phase
            lab.f(tail)
            val line = lab.line()
            assertEquals(tail to text, line.text to line.reading(Role.Cut)!!.text)
            assertEquals("Đã bỏ phần đầu", words to true, line.cut to line.headless)
            assertEquals(reversed, Doubt.Negation in line.ending)
            assertTrue(Doubt.Lost in line.ending && line.compare(Role.Finish, Role.Cut)!!.parts.replaced)
            if (stood > 1200) assertEquals(words, line.marks!!.parts.single().before)
            assertEquals("the recording goes on or stays paused", phase, lab.app.transcript!!.phase)
            assertEquals("en<$tail>", line.translation!!.text)
            lab.app.stop(); lab.over()
            assertEquals("Stop changes nothing about it", words to emptyList<Any>(), lab.line().cut to listOfNotNull(lab.line().suggestion))
            val again = Lab(lab.limits, lab.vault, caution = Caution()).apply { app.restore("a", ViEn, vault.load("a")); idle() }
            assertEquals("nor does a new process", Triple(words, true, lab.line().ending), again.line().run { Triple(cut, headless, ending) })
        }
    }

    @Test fun h06RecordingLosesANegation() = beheaded(negated, "Không", reversed = true, pause = false)
    @Test fun h07RecordingLosesTheBeginning() = beheaded(dated, "Sáng mai", reversed = false, pause = false)
    @Test fun h08PausedLosesTheBeginning() { beheaded(negated, "Không", reversed = true, pause = true); beheaded(dated, "Sáng mai", reversed = false, pause = true) }

    /** The screen before the close and what was first heard may be two texts. Both are kept. */
    @Test fun h06WhatWasFirstHeardIsKeptApart() {
        val lab = recording("Không giữ tệp").apply { speak(0, negated); pass(1300) }.f(tail)
        assertEquals(listOf("Không giữ tệp", negated, tail), listOf(Role.Heard, Role.Cut, Role.Finish).map { lab.line().reading(it)!!.text })
        lab.app.use(0, Role.Cut); lab.idle()
        assertEquals("evidence to read, no text to go back to", tail to false, lab.line().text to lab.app.transcript!!.offers(0, lab.line().roles[Role.Cut]!!))
        lab.app.use(0, Role.Heard); lab.idle()
        assertEquals("what was first heard is one", "Không giữ tệp", lab.line().text)
        val partial = recording(negated).apply { speak(0, tail) }.f(tail)
        assertEquals("a partial had lost it already", Triple("Không", true, null), partial.line().run { Triple(cut, Doubt.Negation in ending, reading(Role.Cut)) })
    }

    @Test fun h09AfterStopALostNegationIsKept() {
        for ((direction, text, end) in listOf(Triple(ViEn, negated, tail), Triple(EnVi, "Please do not wait", "Wait"))) {
            val lab = stopped(text, direction).f(end).over()
            assertEquals(listOf(text, end, null), lab.texts()); lab.untouched(text)
            assertEquals("a fault although it was kept away", setOf(Doubt.Negation, Doubt.Lost), lab.line().ending.intersect(setOf(Doubt.Negation, Doubt.Lost)))
            assertEquals("marked in the comparison", listOf(text.removeSuffix(end).removeSuffix(end.lowercase()).trim()), lab.line().compare(Role.Finish)!!.parts.filter { it.kind == Kind.Word }.map { it.before })
        }
    }

    @Test fun h10AfterStopALostBeginningIsKept() {
        val lab = stopped(dated).f(tail).over()
        assertEquals(listOf(dated, tail, null), lab.texts()); lab.untouched(dated)
        assertTrue(Doubt.Lost in lab.line().doubts && Doubt.Negation !in lab.line().ending)
    }

    @Test fun h11AfterStopANewNegationIsKept() {
        for (end in listOf("Lan không lúc 8", "không phải Lan lúc 8", "Lan lúc 8".replace("lúc", "chưa"))) {
            val lab = stopped().f(end).over()
            assertEquals(listOf(a, end, null), lab.texts()); lab.untouched(a)
            assertTrue("a fault without a lost beginning", Doubt.Negation in lab.line().ending && Doubt.Lost !in lab.line().ending)
        }
    }

    /** Also when it only follows the last word seen: the whole end is a suggestion, and saving asks. Nothing is cut off. */
    @Test fun h11ANegationAddedAtTheEndIsKeptToo() {
        for ((direction, seen, end, more) in listOf(
            listOf(ViEn, a, "$a không", "không"), listOf(ViEn, a, "$a không, Linh lúc 9", "không, Linh lúc 9"),
            listOf(EnVi, "We ship it", "We ship it, not today", "not today"), listOf(EnVi, "He said they", "He said they don’t", "don’t"),
        )) {
            seen as String; end as String
            val lab = stopped(seen, direction as Direction).f(end).over()
            assertEquals(listOf(seen, end, null), lab.texts()); lab.untouched(seen)
            assertEquals("the suggestion is whole and says why", end to setOf(Doubt.Negation), lab.line().run { suggestion!!.text to doubts })
            assertEquals("H12c: there are words that are not in the draft", Rest.Unapplied to mapOf(0 to more), lab.app.transcript!!.run { rest to missing })
            val asked = lab.app.askToSave() as Saving.Ask
            assertEquals(Saving.Go(asked.preview), lab.app.askToSave(asked.preview))
            assertEquals("only what was on screen", seen, asked.preview.text)
            lab.app.saved(); lab.idle()
            assertEquals("the suggestion was never translated", listOf(seen), lab.asked())
        }
    }

    /** The control: other words behind the last one are added as before, also a name and a number. */
    @Test fun h11OtherWordsAtTheEndAreAdded() {
        for (end in listOf("$a nhé", "$a cùng Linh", "$a 30", "$a.")) {
            val lab = stopped().f(end).over()
            assertEquals(listOf(end, end, null), lab.texts())
            assertTrue("no change of what was seen, nothing to ask", lab.line().marks == null && lab.app.askToSave() is Saving.Go)
        }
        val going = recording().f("$a không")
        assertEquals("while recording speech goes on", "$a không", going.line().text)
        assertEquals("and that is no fault", emptySet<Doubt>(), going.line().ending)
        val corrected = recording().apply { speak(0, "Loan lúc 8"); pass(1300) }.f("Loan lúc 8 không")
        assertEquals("a name that had been read was changed, and only that counts", setOf(Doubt.Name), corrected.line().ending)
        val paused = recording().apply { app.pause() }.f("$a không")
        assertEquals("$a không", paused.line().text)
        assertEquals("without any rule", "$a không", Lab(caution = Caution(Ask.Never)).apply { app.begin("a", ViEn); speak(0, a); app.stop() }.f("$a không").line().text)
    }

    /** Someone asks to save before the end is there. Their yes was for another state, so they are asked again. */
    @Test fun h11SavingInBetween() {
        val lab = stopped()
        val early = (lab.app.askToSave() as Saving.Ask).preview
        assertEquals(Rest.Working, early.rest)
        lab.f("$a không").over()
        val now = (lab.app.askToSave(early) as Saving.Ask).preview
        assertEquals(Triple(a, Rest.Unapplied, mapOf(0 to "không")), Triple(now.text, now.rest, now.missing))
        assertEquals(Saving.Go(now), lab.app.askToSave(now))
        val saved = stopped()
        saved.app.askToSave((saved.app.askToSave() as Saving.Ask).preview); saved.app.saved()
        saved.f("$a không")
        assertEquals("after saving it belongs to nothing", listOf(a, null, null) to 1, saved.texts() to saved.app.refused)
    }

    @Test fun h11ADraftWrittenInByHandStays() {
        for (typed in listOf("Lan lúc tám", "$a nhé")) {
            val lab = stopped()
            lab.app.edit(0, typed); lab.idle()
            lab.f("$a không").over()
            assertEquals(typed, lab.line().text)
            assertEquals("told all the same", mapOf(0 to "không"), lab.app.transcript!!.missing)
            lab.app.use(0, Role.Finish); lab.idle()
            assertEquals("and never put in by a late call", typed, lab.line().text)
            assertFalse(lab.asked().contains("$a không"))
        }
        val own = stopped().apply { app.edit(0, "$a không"); idle() }.f("$a không").over()
        assertEquals("typed by hand already, so nothing is missing", Rest.Nothing, own.app.transcript!!.rest)
    }

    private val again = "không gọi nữa"
    private fun Lab.new(text: String = again, segment: Int = 1) = apply { app.finish(segment, text, Time(segment * 1000L, segment * 1000L + 900)); idle() }

    /** The end brings a segment nobody saw before Stop. With a negation it is only compared, all of it, and saving asks. */
    @Test fun h11aANewSegmentWithANegationIsKeptAway() {
        val lab = stopped().f(a).new().over()
        assertEquals("the draft is as it was", listOf(a, ""), lab.app.transcript!!.lines.map { it.text })
        assertEquals("all of it to compare, with the reason", again to setOf(Doubt.Negation), lab.line(1).run { suggestion!!.text to doubts })
        assertTrue("no change to mark, to tell or to count", lab.line(1).marks == null && lab.line(1).ending.isEmpty() && lab.events.isEmpty() && lab.summaries.isEmpty())
        val asked = (lab.app.askToSave() as Saving.Ask).preview
        assertEquals(Triple(a, Rest.Unapplied, mapOf(1 to again)), Triple(asked.text, asked.rest, asked.missing))
        assertEquals("never translated", listOf(a), lab.asked())
        assertEquals("nor reported as a text to wait for", listOf(0), lab.steps.map { it.second.segment }.distinct())
        val later = Lab(lab.limits, lab.vault, caution = Caution()).apply { app.restore("a", ViEn, vault.load("a")); idle() }
        assertEquals("a new process still knows", mapOf(1 to again) to emptyList<String>(), later.app.transcript!!.missing to later.asked())
        lab.app.use(1, Role.Finish); lab.idle()
        assertEquals("translated once it is chosen, and nothing is missing then", Triple("$a\n$again", Rest.Nothing, listOf(a, again)), lab.app.transcript!!.run { Triple(preview().text, rest, lab.asked()) })
    }

    @Test fun h11aWithoutANegationItIsAdded() {
        val lab = stopped().f(a).new("gọi Linh lúc 9").over()
        assertEquals("$a\ngọi Linh lúc 9", lab.app.transcript!!.preview().text)
        assertTrue("0 places", lab.app.transcript!!.lines.all { it.marks == null } && lab.events.isEmpty() && lab.app.askToSave() is Saving.Go)
        assertEquals(listOf(a, "gọi Linh lúc 9"), lab.asked())
    }

    /** Deleted by hand, twice, too late, and with the second pass first. */
    @Test fun h11aInEveryOrder() {
        for (early in listOf(false, true)) {
            val deleted = recording()
            if (early) deleted.app.edit(0, "")
            deleted.app.stop()
            if (!early) deleted.app.edit(0, "")
            deleted.f("$a nhé").new().over()
            assertEquals("deleted by hand stays deleted", "" to mapOf(0 to "nhé", 1 to again), deleted.app.transcript!!.run { preview().text to missing })
            assertTrue(deleted.asked().none { "không" in it || "nhé" in it })
        }
        val twice = stopped().f(a).new()
        val before = twice.app.transcript
        twice.new().new("gọi Linh")
        assertEquals("the segment is closed", before to 2, twice.app.transcript to twice.app.refused)
        val saved = stopped().f(a).apply { app.act(Act.Save); app.saved() }.new()
        assertEquals("after saving", 1 to 1, saved.app.transcript!!.lines.size to saved.app.refused)
        val first = stopped().f(a).new()
        first.app.second(1, "gọi nữa"); first.over()
        assertEquals("the second pass is there to compare too", listOf("", again, "gọi nữa"), first.line(1).let { l -> listOf(l.text, l.reading(Role.Finish)!!.text, l.reading(Role.Second)!!.text) })
        val lost = stopped().f(a).new()
        lost.app.finish("b", 2, again); lost.idle()
        assertEquals("a wrong key comes before every rule", 2 to 1, lost.app.transcript!!.lines.size to lost.app.refused)
    }

    private fun silent() = Lab(caution = Caution()).apply { app.begin("a", ViEn); app.stop() }

    /** Nobody saw a word before Stop, not even a guess, and nobody did anything. The first end fills the draft as it is. */
    @Test fun h11bTheFirstWordsFillAnEmptyDraft() {
        for (text in listOf(again, "gọi Linh lúc 9", "Không gửi")) {
            val lab = silent().f(text).over()
            assertEquals(text to Rest.Nothing, lab.app.transcript!!.run { preview().text to rest })
            assertTrue("nothing was changed", lab.line().run { marks == null && ending.isEmpty() && suggestion == null } && lab.events.isEmpty() && lab.summaries.isEmpty())
            assertEquals(listOf(text), lab.asked())
            assertTrue(lab.app.askToSave() is Saving.Go)
        }
        val more = silent().f("gọi Linh").new()
        assertEquals("only the first, now there is a draft to turn around", "gọi Linh" to mapOf(1 to again), more.app.transcript!!.run { preview().text to missing })
    }

    @Test fun h11bInEveryOrder() {
        val twice = silent().f(again)
        val before = twice.app.transcript
        twice.f(again).f("gọi Linh")
        assertEquals("once", before to 2, twice.app.transcript to twice.app.refused)
        val saved = silent().apply { app.askToSave(); app.saved() }.f(again)
        assertEquals("after saving", 0 to 1, saved.app.transcript!!.lines.size to saved.app.refused)
        // Whatever protects a draft protects an empty one, before Stop and after it.
        val acts = Act.entries.filter { it.holds }.map { act -> { lab: Lab -> lab.app.act(act) } } + { lab: Lab -> lab.app.edit(0, "tự gõ") } + { lab: Lab -> lab.app.touch(0) }
        for ((i, act) in acts.withIndex()) for (early in listOf(false, true)) {
            val lab = Lab(caution = Caution()).apply { app.begin("a", ViEn) }
            if (early) act(lab)
            lab.app.stop()
            if (!early) act(lab)
            lab.f(again).over()
            assertEquals("$i $early", "" to mapOf(0 to again), lab.app.transcript!!.run { preview().text to missing })
            assertTrue(lab.asked().isEmpty())
        }
        val scrolled = silent().apply { app.act(Act.Scroll) }.f(again)
        assertEquals("scrolling is nothing", again, scrolled.line().text)
        val cleared = recording().apply { app.edit(0, ""); app.stop() }.new()
        assertEquals("deleted by hand is not empty from the start", "", cleared.app.transcript!!.preview().text)
    }

    private val heard = listOf("gọi Linh lúc 9" to 0L, again to 2000L, "nhé" to 4000L)
    private fun Lab.pass(pieces: List<Pair<String, Long>> = heard, session: String = "a") = apply {
        app.passed(session, pieces.map { (text, at) -> text.split(" ").mapIndexed { i, word -> Spoken(word, at + i * 200, at + i * 200 + 200) } }); idle()
    }

    /** The live pass heard nothing. What only the second pass heard never fills the draft, the exception above is not for it. */
    @Test fun theSecondPassNeverFillsAnEmptyDraft() {
        for (touched in listOf(false, true)) {
            val lab = silent().apply { if (touched) app.act(Act.Caret) }.over().pass()
            val words = mapOf(0 to "gọi Linh lúc 9", 1 to again, 2 to "nhé")
            assertEquals("empty, and all of it to compare", "" to words, lab.app.transcript!!.run { preview().text to missing })
            assertEquals(words.values.toList(), lab.app.transcript!!.lines.map { it.suggestion!!.text })
            assertTrue("nothing translated, marked or told", lab.asked().isEmpty() && lab.events.isEmpty() && lab.summaries.isEmpty() && lab.app.transcript!!.lines.all { it.marks == null })
            val before = lab.app.transcript
            lab.pass()
            assertEquals("the same again changes nothing", before, lab.app.transcript)
            lab.pass(session = "b")
            assertEquals("nor another recording", before to 1, lab.app.transcript to lab.app.refused)
            val asked = (lab.app.askToSave() as Saving.Ask).preview
            assertEquals("saving an empty draft asks too", Rest.Unapplied to "", asked.rest to asked.text)
            assertEquals(Saving.Go(asked), lab.app.askToSave(asked))
            val later = Lab(lab.limits, lab.vault, caution = Caution()).apply { app.restore("a", ViEn, vault.load("a")); idle() }
            assertEquals("still there in a new process", Triple("", words, words.values.toList()), later.app.transcript!!.run { Triple(preview().text, missing, lines.map { it.suggestion!!.text }) })
            assertTrue(later.asked().isEmpty())
            for (one in listOf(lab, later)) {
                one.app.use(1, Role.Second); one.idle()
                assertEquals("only what was chosen, and only that is translated", Triple(again, setOf(0, 2), listOf(again)), one.app.transcript!!.run { Triple(preview().text, missing.keys, one.asked()) })
            }
        }
        val saved = silent().over().apply { app.saved() }.pass()
        assertEquals("after saving", 0 to 1, saved.app.transcript!!.lines.size to saved.app.refused)
    }

    @Test fun theSecondPassAndTheEndOfAnEmptyDraftInBothOrders() {
        val second = silent().pass().f("gọi Linh lúc 10").new("câu khác", 5).over()
        assertEquals("the end comes to compare only, also a segment of its own", "" to emptyList<String>(), second.app.transcript!!.preview().text to second.asked())
        assertEquals(listOf("gọi Linh lúc 10", again, "nhé", "câu khác"), second.app.transcript!!.missing.values.toList())
        assertEquals(listOf("", "gọi Linh lúc 10", "gọi Linh lúc 9"), second.texts())
        second.app.use(0, Role.Second); second.idle()
        assertEquals("one of the two was chosen", setOf(1, 2, 5), second.app.transcript!!.missing.keys)
        val first = silent().f("gọi Linh lúc 10").over()
        first.app.passed("a", listOf(listOf(Spoken("gọi", 0, 200), Spoken("Linh", 200, 400), Spoken("lúc", 400, 600), Spoken("9", 600, 900)))); first.idle()
        assertEquals("filled by the end, no time was given, so nobody can place the other", "gọi Linh lúc 10" to 1, first.app.transcript!!.run { preview().text to loose.size })
        val timed = silent()
        timed.app.finish(0, "gọi Linh lúc 10", Time(0, 900)); timed.over()
        timed.pass(heard.take(1))
        assertEquals("then a suggestion like all others", listOf("gọi Linh lúc 10", "gọi Linh lúc 10", "gọi Linh lúc 9"), timed.texts())
        assertEquals(listOf("gọi Linh lúc 10"), timed.asked())
        assertEquals("and no reason to ask before saving", Rest.Nothing, timed.app.transcript!!.rest)
    }

    /** Whatever arrives in whatever order: words of the second pass are on screen only if the live pass had the same or a person chose them. */
    @Test fun theSecondPassIsNeverOnScreenByItself() {
        for (seed in 1..3000) {
            val random = java.util.Random(seed.toLong())
            val lab = Lab(caution = Caution()).apply { app.begin("a", ViEn) }
            val live = HashSet<String>()
            val words = listOf("gọi Linh", "không gọi", "lúc 9", "Lan nhé", "gửi tệp")
            repeat(12) {
                val (segment, text) = random.nextInt(3) to words[random.nextInt(words.size)] + if (random.nextInt(3) == 0) " nữa" else ""
                when (random.nextInt(10)) {
                    0, 1 -> { lab.speak(segment, text); live += text }
                    2, 3 -> { lab.app.finish(segment, text, Time(segment * 1000L, segment * 1000L + 900)); live += text }
                    4 -> lab.app.second(segment, "hai $text")
                    5, 6 -> lab.pass((0..random.nextInt(3)).map { "hai ${words[random.nextInt(words.size)]}" to it * 1000L })
                    7 -> lab.app.stop()
                    8 -> { lab.app.stop(); lab.app.ended() }
                    9 -> lab.app.act(Act.entries[random.nextInt(Act.entries.size)])
                }
                for (line in lab.app.transcript!!.lines) assertTrue("$seed: ${line.text}", line.text.isEmpty() || line.text in live)
            }
            lab.idle()
            assertTrue("$seed", lab.asked().none { it.startsWith("hai ") })
        }
    }

    private val reading = listOf(Act.Select, Act.Caret, Act.Compose, Act.Compare, Act.Copy)

    /** Closed, or open at Stop: whatever was done, no pass replaces it. After a change by hand nothing can be put back either. */
    /**
     * Whatever a person did to the draft, before Stop or after it, a segment that first comes after Stop is only compared. The
     * words do not matter: without a negation it would have been added to a draft nobody had touched.
     */
    @Test fun h12cAProtectedDraftTakesNoNewSegment() {
        val acts = Act.entries.filter { it.holds }.associate { act -> "$act" to { lab: Lab -> lab.app.act(act) } } + mapOf(
            "caret" to { lab: Lab -> lab.app.touch(0, Caret(0, 0)) }, "write" to { lab: Lab -> lab.app.edit(0, "tự gõ") }, "delete" to { lab: Lab -> lab.app.edit(0, "") },
            "choose" to { lab: Lab -> lab.app.use(0, lab.app.transcript!!.line(0)?.shown ?: 0) }, "translate" to { lab: Lab -> lab.app.editTranslation(0, "mine") })
        for ((what, act) in acts) for (early in listOf(false, true)) for (words in listOf("gọi Linh lúc 9", again)) for (empty in listOf(false, true)) {
            if (empty && what == "choose") continue // There is nothing to choose from.
            val lab = if (empty) Lab(caution = Caution()).apply { app.begin("a", ViEn) } else recording().f(a)
            if (early) act(lab)
            lab.app.stop()
            if (!early) act(lab)
            lab.idle()
            val case = "$what early=$early empty=$empty $words"
            val draft = lab.app.transcript!!.preview().text
            val asked = lab.asked()
            val told = lab.events.size
            val at = if (empty) 0 else 1
            lab.new(words, at).new("$words nhé", at + 1).over()
            assertEquals(case, draft, lab.app.transcript!!.preview().text.trim())
            assertEquals(case, mapOf(at to words, at + 1 to "$words nhé"), (lab.app.askToSave() as Saving.Ask).preview.missing)
            assertEquals("$case: not translated", asked, lab.asked())
            assertTrue("$case: the reason is the person", lab.line(at).run { guarded && Doubt.Held in doubts } && lab.events.size == told)
            lab.app.second(at, "$words mới"); lab.idle()
            assertEquals("$case: nor the second pass", draft to asked, lab.app.transcript!!.preview().text.trim() to lab.asked())
        }
        for (touched in listOf(false, true)) {
            val lab = Lab(caution = Caution(second = Ask.Never)).apply { app.begin("a", ViEn); if (touched) app.act(Act.Caret); app.stop(); app.ended() }
            lab.app.passed("a", listOf(listOf(Spoken("gọi", 0, 200), Spoken("Linh", 300, 500)))); lab.idle()
            assertEquals("whatever the policy for the second pass", if (touched) "" else "gọi Linh", lab.app.transcript!!.preview().text)
        }
        val speaking = recording().f(a).apply { app.act(Act.Copy) }.new("gọi Linh lúc 9")
        assertEquals("while recording it goes on, H12b", "$a\ngọi Linh lúc 9", speaking.app.transcript!!.preview().text)
        val scrolled = stopped().f(a).apply { app.act(Act.Scroll) }.new("gọi Linh lúc 9")
        assertEquals("scrolling is nothing", "$a\ngọi Linh lúc 9", scrolled.app.transcript!!.preview().text)
    }

    @Test fun h12aALockedSegmentStays() {
        for (act in reading + Act.Edit) for (closed in listOf(false, true)) for (order in listOf("fs", "sf")) for (early in listOf(false, true)) {
            val lab = recording()
            if (closed) lab.f(a)
            fun act() { if (act == Act.Edit) lab.app.edit(0, "Lan lúc tám") else lab.app.act(act); lab.idle() }
            if (early) act()
            lab.app.stop()
            if (!early) act()
            for (one in order) if (one == 'f') lab.f() else lab.s()
            lab.over()
            val shown = if (act == Act.Edit) "Lan lúc tám" else a
            assertEquals("$act $closed $order $early", listOf(shown, if (closed) a else b, s), lab.texts())
            assertEquals(listOf(a, shown).distinct(), lab.asked())
            for (role in listOf(Role.Finish, Role.Second)) {
                lab.app.use(0, role); lab.idle()
                assertEquals("$act: its own choice", if (act == Act.Edit) shown else lab.line().reading(role)!!.text, lab.line().text)
            }
        }
    }

    private val first = "mai gửi"
    private val whole = "mai gửi bản vẽ cho khách"
    private val watching = listOf<Pair<String, (Lab) -> Unit>>("compare" to { it.app.look(0, Role.Finish) }, "copy" to { it.app.act(Act.Copy) })
    private fun speaking() = Lab(caution = Caution()).apply { app.begin("a", ViEn); app.finish(0, "câu cũ"); speak(1, first); pass(1300); idle() }
    private fun Lab.reopened() = Lab(limits, vault, caution = Caution()).also { it.app.restore("a", ViEn, vault.load("a")); it.idle() }

    /** Someone reads or copies the segment before while this one is spoken or waits for its close. It goes on until it closes. */
    @Test fun h12bReadingAnotherWhileSpeaking() {
        for ((what, act) in watching) for (pause in listOf(false, true)) {
            val lab = speaking()
            act(lab)
            lab.speak(1, "mai gửi bản vẽ"); lab.idle()
            assertEquals("$what: partials go on, without a mark", "mai gửi bản vẽ" to null, lab.line(1).text to lab.line(1).marks)
            if (pause) {
                val take = lab.app.transcript!!.take
                lab.app.pause()
                lab.app.partial(take, 1, "mai gửi bản vẽ mới"); lab.app.finish("b", 1, "của phiên khác")
                assertEquals("only its own close", "mai gửi bản vẽ" to Phase.Paused, lab.line(1).text to lab.app.transcript!!.phase)
            }
            lab.app.finish(1, whole); lab.idle()
            assertEquals("words at the end are no change", null to 0, lab.line(1).marks to lab.events.size)
            assertTrue("protected as soon as it closed", lab.line(1).held)
            lab.app.stop(); lab.app.ended(); lab.app.finish(1, "mai gởi"); lab.app.second(1, "mai gửi bản vẻ cho khách")
            assertEquals(whole, ((lab.app.askToSave() as Saving.Go).preview.text).lines()[1]); lab.idle()
            assertEquals("once and whole", "câu cũ\n$whole", lab.reopened().app.transcript!!.lines.export(Content.Source))
        }
        val changed = speaking().apply { app.act(Act.Copy); app.finish(1, "mai gọi bản vẽ"); idle() }
        assertEquals("only what was replaced is marked", listOf("gửi" to "gọi"), changed.line(1).marks!!.parts.map { it.before to it.after })
        val inside = speaking().apply { app.edit(1, "mai sẽ gửi"); app.finish(1, whole); idle() }
        assertEquals("written in this very segment", "mai sẽ gửi" to "bản vẽ cho khách", inside.line(1).text to inside.line(1).missing)
    }

    /** Stop comes before the close. The draft keeps what was on screen, and saving asks as long as the end is not in it. */
    @Test fun h12cTheEndIsNotInTheDraft() {
        for ((what, act) in watching) {
            val lab = speaking()
            act(lab); lab.app.stop(); lab.idle()
            val early = (lab.app.askToSave() as Saving.Ask).preview
            assertEquals(what, "câu cũ\n$first" to Rest.Working, early.text to early.rest)
            assertEquals("killed now, the next process knows", Rest.Failed, lab.reopened().app.transcript!!.rest)
            lab.app.finish(1, whole); lab.app.ended(); lab.app.second(1, "$whole nhé"); lab.idle()
            assertEquals("both only to compare", listOf(first, whole, "$whole nhé"), lab.line(1).run { listOf(text, reading(Role.Finish)!!.text, reading(Role.Second)!!.text) })
            assertEquals("no translation of the end", listOf("câu cũ", first), lab.asked())
            val late = (lab.app.askToSave(early) as Saving.Ask).preview
            assertEquals("a yes from before does not count", Rest.Unapplied to mapOf(1 to "bản vẽ cho khách"), late.rest to late.missing)
            assertEquals(Saving.Go(late), lab.app.askToSave(late))
        }
    }

    @Test fun h13ACommitThatBelongsToNothing() {
        for (pause in listOf(false, true)) {
            val lab = recording()
            if (pause) lab.app.pause()
            val before = lab.app.transcript
            lab.app.finish("b", 0, b); lab.idle()
            assertEquals("another recording", before to 1, lab.app.transcript to lab.app.refused)
            lab.f(a).f(b)
            assertEquals("already closed", listOf(a, a, null), lab.texts())
            assertEquals(2 to before!!.phase, lab.app.refused to lab.app.transcript!!.phase)
            lab.untouched(a)
            val empty = recording().apply { if (pause) app.pause() }.f("").f(b)
            assertEquals("closed without a result", listOf(a, null, null), empty.texts())
            empty.untouched(a)
        }
        val over = stopped().apply { app.ended() }.f(b)
        assertEquals("after the whole live pass", listOf(a, null, null), over.texts())
    }

    @Test fun h14BothAgreeWithTheScreen() {
        for (order in listOf("fs", "sf")) for (heard in listOf(false, true)) {
            val lab = Lab(caution = Caution()).apply { app.begin("a", ViEn); if (heard) { speak(0, "Lan lúc 7"); pass(1300) }; speak(0, a); idle(); app.stop() }
            for (one in order) if (one == 'f') lab.f(a) else lab.s(a)
            lab.over()
            assertEquals(listOf(a, a, a), lab.texts())
            assertTrue("no new change", lab.line().marks == null && lab.events.isEmpty() && lab.summaries.isEmpty() && lab.line().suggestion == null)
            assertEquals("one version, one translation", 1, lab.asked().count { it == a })
            assertEquals("what was first heard is still there", "Lan lúc 7".takeIf { heard }, lab.line().reading(Role.Heard)?.text)
        }
    }

    /** The first of the three walks above the table: an old button, two late results and a new process after typing elsewhere. */
    @Test fun walkThroughReuseAfterTyping() {
        val lab = Lab(caution = Caution())
        lab.app.begin("a", ViEn)
        lab.speak(0, "câu một"); lab.app.finish(0, "câu một"); lab.speak(1, a); lab.app.stop(); lab.idle()
        lab.app.look(1, Role.Stop)
        val button = lab.line(1).roles[Role.Stop]!!
        lab.app.edit(0, "câu một sửa", Caret(3, 3, 0..2))
        lab.app.use(1, button); lab.app.finish(1, b); lab.app.second(1, s); lab.app.ended(); lab.idle()
        assertEquals(Caret(3, 3, 0..2), lab.line(0).caret)
        lab.app.touch(0, Caret(3, 3)); lab.idle()
        val again = Lab(lab.limits, lab.vault, caution = Caution()).apply { app.restore("a", ViEn, vault.load("a")); idle() }
        for (one in listOf(lab, again)) {
            for (role in listOf(Role.Stop, Role.Finish, Role.Second)) { one.app.use(1, role); one.idle() }
            assertEquals(listOf("câu một sửa", a), one.app.transcript!!.lines.map { it.text })
            assertEquals("still there to read and copy", listOf(a, b, s), listOf(Role.Stop, Role.Finish, Role.Second).map { one.line(1).reading(it)!!.text })
            assertEquals("only one segment says that it was changed", listOf(true, false), one.app.transcript!!.lines.map { it.typed })
        }
    }

    /** Someone is writing. Neither the words nor the caret nor the composing part move, in either order. */
    @Test fun neitherOrderReachesTheInputMethod() {
        val caret = Caret(3, 5, 3 until 5)
        for (order in listOf("fs", "sf")) for (at in 0..1) {
            val lab = stopped()
            for ((i, one) in order.withIndex()) {
                if (i == at) lab.app.touch(0, caret)
                if (one == 'f') lab.f() else lab.s()
            }
            val shown = if (order == "fs" && at == 1) b else a
            assertEquals(listOf(shown, b, s), lab.texts())
            assertEquals(caret, lab.line().caret)
            assertEquals(listOf(a, shown).distinct(), lab.asked())
        }
    }
}
