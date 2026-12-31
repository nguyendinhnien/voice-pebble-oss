package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/** Who may change the draft, and when. */
class HoldTest {
    private val lab = Lab()
    private val app get() = lab.app
    private fun texts() = app.transcript!!.lines.map { it.text }
    private fun stopped() {
        app.begin("a", ViEn)
        app.finish(0, "câu một", Time(0, 600)); app.finish(1, "câu hai", Time(3000, 3600)); app.stop(); app.ended()
    }

    @Test fun scrollingDoesNotHoldTheDraft() {
        stopped()
        repeat(3) { app.act(Act.Scroll) }
        assertTrue(app.transcript!!.lines.none { it.held })
        app.second(0, "câu mốt")
        assertEquals(listOf("câu mốt", "câu hai"), texts())
    }

    @Test fun everythingElseHoldsTheWholeDraft() {
        for (act in Act.entries - Act.Scroll) {
            stopped()
            app.act(act)
            app.second(0, "khác một"); app.second(1, "khác hai"); lab.idle()
            assertEquals("$act", listOf("câu một", "câu hai"), texts())
            assertEquals("kept as a suggestion", listOf("khác một", "khác hai"), app.transcript!!.lines.map { it.suggestion!!.text })
            assertTrue(lab.events.isEmpty())
            assertEquals("the translation follows the screen", Scripted.expected(ViEn, "câu một"), lab.line(0).translation!!.text)
        }
    }

    /** Asked for by name: a touch on segment 1 while the second pass brings segment 3. */
    @Test fun touchInSegmentOneProtectsSegmentThree() {
        app.begin("a", ViEn)
        for ((i, text) in listOf("câu một", "câu hai", "câu ba").withIndex()) app.finish(i, text, Time(i * 3000L, i * 3000L + 600))
        app.stop(); app.ended()
        app.touch(0, Caret(1, 1))
        app.passed("a", listOf(say("câu một", 0) + say("câu hai", 3000) + say("câu bà", 6000)))
        assertEquals("placed for certain, still only a suggestion", listOf("câu một", "câu hai", "câu ba"), texts())
        assertEquals("câu bà", lab.line(2).suggestion!!.text)
        assertTrue(app.transcript!!.loose.isEmpty())
    }

    /** The comparison is open while recording goes on. */
    @Test fun newSegmentsAppearWhileComparing() {
        app.begin("a", ViEn)
        app.finish(0, "câu một"); app.act(Act.Compare)
        lab.speak(1, "câu"); lab.speak(1, "câu hai đang nói")
        assertEquals("partials of new speech too", "câu hai đang nói", lab.line(1).text)
        app.finish(1, "Câu hai đang nói."); lab.idle()
        assertEquals("Câu hai đang nói.", lab.line(1).text)
        assertFalse(lab.line(1).translation!!.stale)
    }

    @Test fun touchingOneSegmentHoldsTheOthersToo() {
        stopped()
        app.touch(1, Caret(2, 2)); app.second(0, "khác")
        assertEquals("câu một", lab.line(0).text)
        stopped()
        app.look(1, Role.Stop); app.second(0, "khác")
        assertEquals("comparing holds as well", "câu một", lab.line(0).text)
        stopped()
        app.edit(0, "tôi sửa"); app.second(1, "khác")
        assertEquals(listOf("tôi sửa", "câu hai"), texts())
    }

    /** Protecting old words must not swallow new speech, not even in the sentence that is being spoken. */
    @Test fun wordsSpokenAfterTheHoldStillAppear() {
        app.begin("a", ViEn)
        app.finish(0, "câu một"); lab.speak(1, "đang nói")
        app.act(Act.Copy)
        lab.speak(1, "đang nói dở"); assertEquals("đang nói dở", lab.line(1).text)
        assertEquals("the old one is protected at once, the open one is not", listOf(true, false), app.transcript!!.lines.map { it.held })
        app.finish(1, "đang nói dở dang."); app.second(1, "đang nói dở giang")
        assertEquals("đang nói dở dang." to true, lab.line(1).text to lab.line(1).held)
        assertTrue("words at the end are no change", lab.line(1).marks == null && lab.events.isEmpty())
        lab.speak(2, "câu"); lab.speak(2, "câu mới"); app.finish(2, "Câu mới.")
        assertEquals("Câu mới.", lab.line(2).text)
        lab.idle()
        assertTrue(app.transcript!!.lines.none { it.wants })
    }

    @Test fun aHoldSurvivesAProcessDeath() {
        stopped(); app.act(Act.Select); lab.idle()
        val next = Lab(lab.limits, lab.vault)
        next.app.restore("a", ViEn, next.vault.load("a"))
        next.app.second("a", 0, "khác")
        assertEquals("câu một", next.line(0).text)
    }

    // The sentence being spoken while someone reads, copies or writes. Nothing of it may go without a word.

    private val whole = "mai gửi bản vẽ cho khách"
    private fun speaking() = Lab(caution = Caution()).apply { app.begin("a", ViEn); app.finish(0, "câu một"); speak(1, "mai gửi"); pass(1300); idle() }
    private val elsewhere = listOf<Pair<String, (Lab) -> Unit>>(
        "compare" to { it.app.look(0, Role.Finish) }, "copy" to { it.app.act(Act.Copy) }, "select" to { it.app.touch(0, Caret(0, 3)) },
        "write" to { it.app.edit(0, "câu một sửa", Caret(3, 3, 0..2)) }, "translate" to { it.app.editTranslation(0, "one") },
    )
    private fun Lab.reopened() = Lab(limits, vault, caution = Caution()).also { it.app.restore("a", ViEn, vault.load("a")); it.idle() }

    @Test fun theSentenceBeingSpokenIsSavedWhole() {
        for ((what, act) in elsewhere) for (pause in listOf(false, true)) {
            val lab = speaking()
            act(lab)
            lab.app.touch(0, Caret(3, 3))
            lab.speak(1, "mai gửi bản vẽ"); lab.pass(700)
            assertEquals(what, "mai gửi bản vẽ", lab.line(1).text)
            if (pause) { lab.app.pause(); lab.speak(1, "mai gửi bản vẽ cho ai"); assertEquals("only the close is still on its way", "mai gửi bản vẽ", lab.line(1).text) }
            lab.app.finish(1, whole); lab.idle()
            assertEquals("$what $pause", whole to null, lab.line(1).text to lab.line(1).marks)
            assertEquals("the recording was not started again", if (pause) Phase.Paused else Phase.Recording, lab.app.transcript!!.phase)
            lab.app.stop(); lab.app.ended(); lab.idle()
            assertTrue("$what: nothing is left behind, so nobody is asked", lab.app.askToSave() is Saving.Go)
            lab.idle()
            assertEquals(whole to "en<$whole>", lab.reopened().line(1).run { text to translation!!.text })
            assertEquals("the caret did not move", Caret(3, 3), lab.line(0).caret)
        }
    }

    /** Other words at the close are marked at the close, and from then on the sentence is protected like the others. */
    @Test fun aChangeAtTheCloseIsMarkedAndThenProtected() {
        for ((what, act) in elsewhere) {
            val lab = speaking()
            act(lab)
            lab.app.finish(1, "mai gọi bản vẽ"); lab.app.stop(); lab.app.ended(); lab.app.second(1, "mai gợi bản vẽ"); lab.idle()
            assertEquals(what, listOf("gửi" to "gọi"), lab.line(1).marks!!.parts.map { it.before to it.after })
            assertEquals("mai gọi bản vẽ" to "mai gợi bản vẽ", lab.line(1).run { text to suggestion!!.text })
        }
    }

    /** Stop comes before the close: protected as it stands, and the draft says what is missing until someone decides. */
    @Test fun stoppedBeforeTheCloseTheEndIsReported() {
        for ((what, act) in elsewhere) {
            val lab = speaking()
            act(lab); lab.app.stop()
            assertEquals("$what: wait for it", Rest.Working to emptyMap<Int, String>(), lab.state())
            lab.app.finish(1, whole)
            assertEquals("not joined by itself", "mai gửi" to whole, lab.line(1).run { text to suggestion!!.text })
            lab.app.ended(); lab.idle()
            val told = Rest.Unapplied to mapOf(1 to "bản vẽ cho khách")
            assertEquals("$what: or compare", told, lab.state())
            assertEquals("also in a new process", told, lab.reopened().state())
            if (what in listOf("write", "translate")) {
                lab.app.use(1, Role.Finish); assertEquals("after a change it can only be copied", told, lab.state())
                lab.app.touch(0, Caret(0, 0)); lab.app.edit(1, "sáng mai gửi bản vẽ cho khách")
            } else lab.app.use(1, Role.Finish)
            assertEquals("$what: now it is there", Rest.Nothing to emptyMap<Int, String>(), lab.state())
        }
    }
    private fun Lab.state() = app.transcript!!.run { rest to missing }

    /** Without a touch the words at the end are simply added, as before. */
    @Test fun anUntouchedDraftGetsItsEnd() {
        val lab = speaking().apply { app.stop() }
        assertEquals(Rest.Working, lab.app.transcript!!.rest)
        lab.app.finish(1, whole); lab.app.ended(); lab.idle()
        assertEquals(whole to Rest.Nothing, lab.line(1).text to lab.app.transcript!!.rest)
        val negated = speaking().apply { app.stop(); app.finish(1, "mai không gửi bản vẽ"); app.ended(); idle() }
        assertEquals("kept away for its negation, so its end is missing too", Rest.Unapplied to mapOf(1 to "bản vẽ"), negated.state())
    }

    /** Somebody writes in the very sentence that is being spoken. Their words stay, and what is spoken on is not on screen. */
    @Test fun writingInTheSentenceBeingSpoken() {
        for (end in listOf(whole, "", null)) {
            val lab = speaking()
            lab.app.edit(1, "ngày mai gửi", Caret(4, 4, 0..4))
            assertNull(lab.line(1).missing)
            lab.speak(1, "mai gửi bản vẽ cho khách"); lab.idle()
            assertEquals("ngày mai gửi" to Caret(4, 4, 0..4), lab.line(1).text to lab.line(1).caret)
            assertEquals("told while it is spoken", "bản vẽ cho khách", lab.line(1).missing)
            if (end != null) lab.app.finish(1, end)
            lab.app.stop(); lab.app.ended(); lab.idle()
            assertEquals("ngày mai gửi" to whole, lab.line(1).run { text to reading(Role.Finish)!!.text })
            assertEquals("$end", Rest.Unapplied to mapOf(1 to "bản vẽ cho khách"), lab.state())
            assertEquals(lab.state(), lab.reopened().state())
        }
        val lab = speaking()
        lab.app.edit(1, "ngày mai gửi"); lab.idle()
        assertEquals("stored although the sentence is open", "ngày mai gửi", lab.reopened().line(1).text)
    }

    // Saving while the end is not known or not in the draft

    /** The person says yes to one preview. Anything that moves before that asks again. */
    @Test fun savingNeedsAYesToExactlyWhatWasShown() {
        val lab = speaking().apply { app.stop() }
        val first = (lab.app.askToSave() as Saving.Ask).preview
        assertEquals(Triple("câu một\nmai gửi", Rest.Working, emptyMap<Int, String>()), first.run { Triple(text, rest, missing) })
        assertEquals("asking twice changes nothing", Saving.Ask(first), lab.app.askToSave())
        lab.app.finish(1, whole) // It comes while the finger is still down.
        assertEquals("the text is the same, what is missing is not", first.text, (lab.app.askToSave(first) as Saving.Ask).preview.text)
        lab.app.ended(); lab.idle()
        val second = (lab.app.askToSave(first) as Saving.Ask).preview
        assertEquals(Rest.Unapplied to mapOf(1 to "bản vẽ cho khách"), second.rest to second.missing)
        lab.app.edit(0, "câu một sửa", Caret(0, 0, 0..2))
        assertEquals("not while the input method composes", Saving.Composing, lab.app.askToSave(second))
        lab.app.touch(0, Caret(0, 0))
        val third = (lab.app.askToSave(second) as Saving.Ask).preview
        assertEquals("other words, other question", "câu một sửa\nmai gửi", third.text)
        assertEquals(Saving.Go(third), lab.app.askToSave(third))
    }

    @Test fun savedBeforeTheEndCameStaysAsConfirmed() {
        val lab = speaking().apply { app.stop() }
        val seen = (lab.app.askToSave() as Saving.Ask).preview
        assertEquals(Saving.Go(seen), lab.app.askToSave(seen))
        lab.app.saved(); lab.app.finish(1, whole); lab.app.ended(); lab.idle()
        assertEquals("mai gửi" to 1, lab.line(1).text to lab.app.refused)
        assertEquals("câu một\nmai gửi", lab.vault.load("a").export(Content.Source))
    }

    /** A suggestion nobody answered and a translation on its way are no reason to ask. */
    @Test fun nobodyIsAskedWithoutNeed() {
        val lab = speaking().apply { app.finish(1, whole); app.stop(); app.ended(); app.second(1, "mai gửi bản vẽ cho khác") }
        assertTrue(lab.line(1).suggestion != null && lab.line(1).wants)
        assertTrue(lab.app.askToSave() is Saving.Go)
    }

    /** The process dies, or the recognizer fails, before the sound was worked through. Nobody knows what was in it. */
    @Test fun anEndThatNeverCameIsNotForgotten() {
        val killed = speaking().apply { app.stop(); idle() }.reopened()
        val recording = speaking().reopened()
        val failed = speaking().apply { app.stop(); app.ended(failed = true); idle() }
        for ((what, lab) in listOf("killed after Stop" to killed, "killed while recording" to recording, "failed" to failed, "failed, then a new process" to failed.reopened())) {
            assertEquals(what, Rest.Failed, lab.app.transcript!!.rest)
            val ask = lab.app.askToSave() as Saving.Ask; lab.idle()
            assertEquals("$what, still after a second death", Rest.Failed, lab.reopened().app.transcript!!.rest)
            assertEquals("no endless waiting", Saving.Go(ask.preview), lab.app.askToSave(ask.preview))
        }
        val fine = speaking().apply { app.stop(); app.finish(1, whole); app.ended(); idle() }
        assertEquals("over is over", Rest.Nothing, fine.reopened().app.transcript!!.rest)
    }

    /** Speech that only grows, any order of reading, writing, pausing and stopping: each last word is on screen or reported. */
    @Test fun noEndIsLostWithoutAWord() {
        val random = java.util.Random(23)
        val seen = IntArray(3)
        repeat(4000) { round ->
            val lab = Lab(caution = Caution())
            lab.app.begin("a", ViEn)
            val said = HashMap<Int, String>()
            for (s in 0..2) {
                var text = "từ$s-0"
                fun meddle() { when (random.nextInt(9)) {
                    0 -> lab.app.act(Act.Copy); 1 -> lab.app.look(random.nextInt(s + 1), Role.Finish); 2 -> lab.app.edit(random.nextInt(s + 1), "viết $round")
                    3 -> lab.app.touch(random.nextInt(s + 1), Caret(0, 1)); 4 -> { lab.app.pause(); lab.app.resume() }; 5 -> lab.pass(1300)
                } }
                lab.speak(s, text); meddle()
                repeat(random.nextInt(4)) { n -> text += " từ$s-${n + 1}"; lab.speak(s, text); meddle() }
                text += " cuối$s"
                if (s == 2 && random.nextBoolean()) lab.app.stop()
                // Sometimes only a partial brought the last word. After Stop none is accepted any more.
                if (random.nextInt(8) == 0 && lab.app.transcript!!.phase == Phase.Recording) { lab.speak(s, text); if (random.nextBoolean()) lab.app.finish(s, "") } else lab.app.finish(s, text)
                said[s] = "cuối$s"
                meddle()
            }
            lab.app.stop(); lab.app.ended(); lab.idle()
            val now = lab.app.transcript!!
            for (line in now.lines) {
                val last = said[line.segment] ?: continue
                // Writing over a sentence that was complete on screen is a choice, not a loss.
                val shown = line.typed && !line.behind
                val state = if (last in line.text) 0 else if (last in line.missing.orEmpty()) 1 else if (shown) 2 else -1
                assertTrue("$round ${line.segment} $line", state >= 0)
                seen[state]++
            }
            assertEquals("$round", now.missing to now.rest, lab.reopened().app.transcript!!.run { missing to rest })
            assertEquals("$round", now.missing.isEmpty(), lab.app.transcript!!.save() is Saving.Go || now.lines.any { it.caret?.composing != null })
        }
        assertTrue(seen.toList().toString(), seen.all { it > 300 })
    }

    // Late results

    /** The recognizer may still work through its backlog after Pause. */
    @Test fun lateResultAfterPause() {
        app.begin("a", ViEn)
        lab.speak(0, "câu một"); lab.speak(1, "câu ha")
        val take = app.transcript!!.take
        app.pause()
        app.partial(take, 1, "câu hai rồi")
        assertEquals("a late partial is dropped", "câu ha", lab.line(1).text)
        app.finish("a", 1, "câu hai")
        assertEquals("a late commit counts", "câu hai", lab.line(1).text)
        assertTrue(lab.line(1).closed)
        assertEquals("and does not start the recording again", Phase.Paused, app.transcript!!.phase)
        assertEquals(take + 1, app.transcript!!.take)
        app.finish("a", 1, "câu khác")
        assertEquals("one commit for each segment", "câu hai", lab.line(1).text)
        app.finish("b", 0, "của bản ghi khác")
        assertEquals("another recording", "câu một", lab.line(0).text)
        assertEquals(2, app.refused)
        app.edit(0, "tôi sửa"); app.finish("a", 0, "máy chốt")
        assertEquals("the text it was made for is gone", "tôi sửa", lab.line(0).text)
        assertEquals(Phase.Paused, app.transcript!!.phase)
        app.resume(); lab.speak(2, "câu ba")
        assertEquals(listOf("tôi sửa", "câu hai", "câu ba"), texts())
    }

    @Test fun resultsForADraftThatIsGone() {
        stopped(); app.discard()
        app.finish("a", 0, "muộn"); app.second("a", 0, "muộn"); app.passed("a", listOf(listOf(Spoken("muộn", 0, 300))))
        assertNull(app.transcript)
        assertEquals(3, app.refused)
        app.begin("b", ViEn); app.finish("a", 0, "muộn")
        assertTrue(app.transcript!!.lines.isEmpty())
    }

    // The whole second pass

    private fun say(text: String, at: Long) = text.split(" ").mapIndexed { i, w -> Spoken(w, at + i * 300, at + i * 300 + 300) }

    @Test fun secondPassLandsInOneFrame() {
        stopped()
        var frames = 0
        val watched = Interpreter(lab.main, lab.worker, lab.disk, { _, _ -> Cancel {} }, lab.engines, MemoryVault(),
            object : Listener { override fun state(transcript: Transcript) { frames++ } }, limits = Limits(caution = Caution(Ask.Never, Ask.Never)))
        watched.begin("a", ViEn); watched.finish("a", 0, "câu một", Time(0, 600)); watched.finish("a", 1, "câu hai", Time(3000, 3600)); watched.stop()
        val before = frames
        watched.passed("a", listOf(say("câu mốt", 0) + say("câu hái", 3000)))
        assertEquals(1, frames - before)
        assertEquals(listOf("câu mốt", "câu hái"), watched.transcript!!.lines.map { it.text })
    }

    @Test fun uncertainPiecesOnlyReachTheComparison() {
        stopped()
        app.passed("a", listOf(say("câu hai", 3000)))
        assertEquals("the first segment is missing, nothing moves up", listOf("câu một", "câu hai"), texts())
        assertEquals(listOf(Suggestion(listOf(0), "", setOf(Doubt.Empty))), app.transcript!!.loose)
        app.begin("b", ViEn); app.finish(0, "không có mốc giờ"); app.stop(); app.ended()
        app.passed("b", listOf(say("bản khác hẳn", 0)))
        assertEquals(listOf("không có mốc giờ"), texts())
        assertEquals(setOf(Doubt.Unplaced), app.transcript!!.loose.single().why)
    }

    @Test fun aHeldDraftGetsTheSecondPassAsSuggestions() {
        stopped(); app.act(Act.Share)
        app.passed("a", listOf(say("câu mốt", 0), say("câu hái", 3000)))
        assertEquals(listOf("câu một", "câu hai"), texts())
        assertEquals(listOf("câu mốt", "câu hái"), app.transcript!!.lines.map { it.suggestion!!.text })
    }

    @Test fun secondPassAloneMakesTheSegments() {
        app.begin("a", ViEn); app.stop(); app.ended()
        app.passed("a", listOf(say("câu một", 0), emptyList(), say("câu hai", 3000))); lab.idle()
        assertEquals(listOf("câu một", "câu hai"), texts())
        assertEquals(2, lab.engines.calls.size)
        assertEquals("nothing was replaced", 0, lab.events.size)
    }
}
