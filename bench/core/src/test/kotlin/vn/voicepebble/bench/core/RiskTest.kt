package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*
import vn.voicepebble.bench.core.Doubt.*

/** Changes that may alter the meaning stay a suggestion. All sentences are invented, every pass of the recognizer is simulated. */
class RiskTest {
    /** The rule before 31/12/2026. The bench still works out what it would have done. */
    private val strict = Caution(Ask.Risk, Ask.Risk)

    private fun assertRisk(before: String, after: String, vararg expected: Doubt) {
        assertEquals("$before > $after", expected.toSet(), risks(before, after))
        assertEquals("$after > $before", expected.toSet(), risks(after, before))
    }

    @Test fun lostOrNewNegation() {
        assertRisk("tôi không đồng ý", "tôi đồng ý", Negation)
        assertRisk("họ chưa trả lời", "họ đã trả lời", Negation)
        assertRisk("đừng gửi nữa", "đang gửi nữa", Negation)
        assertRisk("we did not agree", "we did agree", Negation)
        assertRisk("we can't come", "we can come", Negation)
        assertRisk("they don’t know", "they do know", Negation)
        assertRisk("anh đi", "anh đi không", Negation)
        assertTrue("only added", risks("anh đi", "anh đi không", added = false).isEmpty())
        assertEquals("taken away is not added", setOf(Negation), risks("anh đi không", "anh đi", added = false))
    }

    @Test fun changedNumber() {
        assertRisk("họp lúc ba giờ", "họp lúc bảy giờ", Number)
        assertRisk("còn 15 lít", "còn 1,5 lít", Number)
        assertRisk("giá hai trăm nghìn", "giá hai trăm triệu", Number)
        assertRisk("at three o'clock", "at free o'clock", Number)
        assertRisk("số ba", "số 3", Number)
        assertRisk("twenty-one people", "twenty people", Number)
        assertRisk("mua 3kg gạo", "mua ba ký gạo", Number)
    }

    @Test fun changedName() {
        assertRisk("gửi cho Hải nhé", "gửi cho Hà nhé", Name)
        assertRisk("ask Kirchner today", "ask Kirschner today", Name)
        assertRisk("họp với Lan", "họp với lần", Name)
        assertRisk("dùng staging", "dùng Staging mới")  // only new words at the end and another case
        assertRisk("chiều gặp Zalo", "chiều gặp gia lâm", Name)
        assertRisk("Mai gửi bản thử", "Mài gửi bản thử", Name)
        assertRisk("hoà gặp Hoà", "hòa gặp Hòa", Name)
    }

    @Test fun everythingElseMayChange() {
        assertRisk("chúng ta hop chiều nay", "chúng ta họp chiều nay")
        assertRisk("Mai gửi bản thử", "Mai, gửi bản thử!")
        assertRisk("mai gửi", "Mai gửi")
        assertRisk("nothing left here", "nothing left there")
        assertRisk("tôi không biết ro", "tôi không biết rõ")
        assertRisk("a knot in it", "a nut in it")
        assertTrue(risks("", "").isEmpty())
    }

    @Test fun severalAtOnce() = assertRisk("Lan không mua ba cái", "Lên đã mua bà cái", Negation, Number, Name)

    // In the draft

    private fun pass(live: String, second: String, lang: Direction = ViEn, caution: Caution = strict): Lab {
        val lab = Lab(caution = caution)
        fun say(text: String) = text.split(" ").mapIndexed { i, w -> Spoken(w, i * 300L, i * 300L + 300) }
        lab.app.begin("a", lang)
        lab.app.finish(0, live, Time(0, live.split(" ").size * 300L)); lab.app.stop(); lab.app.ended(); lab.idle()
        lab.app.passed("a", listOf(say(second))); lab.idle()
        return lab
    }

    /** The scenarios the Producer asked for, in both languages. */
    @Test fun riskyChangesOnlyReachTheComparison() {
        for ((live, second, why) in listOf(
            Triple("tôi không đồng ý với bản này", "tôi đồng ý với bản này", Negation),
            Triple("họp lúc ba giờ chiều nay nhé", "họp lúc bảy giờ chiều nay nhé", Number),
            Triple("gửi bản này cho Hải nhé", "gửi bản này cho Hà nhé", Name),
            Triple("we do not agree with this draft", "we do agree with this draft", Negation),
            Triple("let us meet at three today", "let us meet at eight today", Number),
            Triple("please send this to Anna today", "please send this to Hannah today", Name),
        )) {
            val lab = pass(live, second)
            assertEquals(live, lab.line().text)
            assertEquals(second, lab.line().suggestion!!.text)
            assertEquals(setOf(why), lab.line().doubts)
            assertTrue("nothing was replaced, nothing to report", lab.events.isEmpty() && lab.line().marks == null)
            assertEquals("the suggestion is not translated before someone looks", 1, lab.engines.calls.size)
            lab.app.use(0, Role.Second); lab.idle()
            assertEquals("the person decides", second, lab.line().text)
            assertTrue(lab.line().doubts.isEmpty())
        }
    }

    @Test fun harmlessChangesAreApplied() {
        val lab = pass("chúng ta hop chiều nay", "chúng ta họp chiều nay")
        assertEquals("chúng ta họp chiều nay", lab.line().text)
        assertNull(lab.line().suggestion)
        assertEquals(1, lab.events.size)
    }

    /** The case that started all this. A right word is not lost, but a wrong one is not repaired without asking either. */
    @Test fun neitherDirectionIsDecidedByTheMachine() {
        for ((live, second) in listOf("Happy New Year" to "Helpi New Year", "Helpi New Year" to "Happy New Year")) {
            val lab = pass(live, second, EnVi)
            assertEquals(live to second, lab.line().text to lab.line().suggestion!!.text)
        }
    }

    @Test fun reasonsSurviveAProcessDeath() {
        val lab = pass("tôi không đồng ý", "tôi đồng ý")
        val next = Lab(lab.limits, lab.vault, caution = strict)
        next.app.restore("a", ViEn, next.vault.load("a"))
        assertEquals(setOf(Negation), next.line().doubts)
        assertEquals("tôi không đồng ý", next.line().text)
        next.app.act(Act.Copy)
        assertEquals("the reason stays next to the protection", setOf(Negation, Held) to false, next.line().doubts to next.line().guarded)
    }

    /**
     * Opening the comparison protects the draft too. It must not hide the reason someone opened it for. Only a draft that was
     * protected before the result came needs no explanation.
     */
    @Test fun protectionNeverHidesTheReason() {
        for ((live, second, why) in risky) for (caution in listOf(strict, Caution())) {
            val after = pass(live, second, caution = caution)
            assertEquals(setOf(why) to false, after.line().doubts to after.line().guarded)
            after.app.look(0, Role.Second); after.idle()
            assertEquals("result first, then the comparison", Triple(setOf(why, Held), false, live), after.line().run { Triple(doubts, guarded, text) })

            val before = Lab(caution = caution)
            before.app.begin("a", ViEn)
            before.app.finish(0, live); before.app.stop(); before.app.ended()
            before.app.act(Act.Select)
            before.app.second(0, second); before.idle()
            assertEquals("touched first, then the result", Triple(setOf(why, Held), true, live), before.line().run { Triple(doubts, guarded, text) })

            for (lab in listOf(after, before)) {
                val next = Lab(lab.limits, lab.vault, caution = caution)
                next.app.restore("a", ViEn, next.vault.load("a"))
                assertEquals("after a process death", lab.line().guarded to lab.line().doubts, next.line().guarded to next.line().doubts)
            }
        }
        val plain = pass("ta hop nhé", "ta họp nhé", caution = Caution())
        plain.app.act(Act.Compare)
        assertEquals("nothing special about it", setOf(Held) to false, plain.line().doubts to plain.line().guarded)
    }

    /** A beginning that goes missing is only kept back after Stop. While recording or paused the close applies, with a mark. */
    @Test fun aLostBeginningInEveryPhase() {
        val told = listOf(Triple("Không gửi bản cũ", "Gửi bản cũ", "Không"), Triple("Sáng mai gửi tệp", "gửi tệp", "Sáng mai"))
        for ((seen, finish, words) in told) for (phase in Phase.entries) for (caution in listOf(Caution(), strict, Caution(Ask.Never, Ask.Never))) for (stood in listOf(1300L, 320L)) {
            val lab = Lab(caution = caution)
            lab.app.begin("a", ViEn)
            lab.speak(0, seen); lab.pass(stood)
            if (phase == Phase.Paused) lab.app.pause()
            if (phase == Phase.Stopped) lab.app.stop()
            lab.app.finish(0, finish); lab.idle()
            val line = lab.line()
            if (phase == Phase.Stopped) {
                assertEquals("$phase", seen to finish, line.text to line.suggestion!!.text)
                assertEquals("$phase", words == "Không", Negation in line.doubts)
                assertTrue(Lost in line.doubts && line.marks == null && lab.events.isEmpty())
                assertTrue("only marked in the comparison", line.compare(Role.Finish)!!.parts.replaced)
                assertEquals("not a fault, because it never got to the screen", null to false, line.cut to line.headless)
            } else {
                assertEquals("$phase", finish to null, line.text to line.suggestion)
                if (stood > 1200) assertEquals(Role.Heard to 1, line.marks!!.let { it.since to it.places }) else assertNull("too short to have been read", line.marks)
                assertEquals("shown and counted all the same", words to true, line.cut to line.headless)
                assertEquals("the opposite is a count of its own", words == "Không", Negation in line.ending)
                assertEquals("what stood there can be put back", seen, line.reading(Role.Cut)!!.text)
            }
        }
    }

    // The end of the live pass, for words that were on screen at Stop

    private fun stopped(seen: String, finish: String, lang: Direction = ViEn, caution: Caution = strict): Lab {
        val lab = Lab(caution = caution)
        lab.app.begin("a", lang)
        lab.speak(0, seen); lab.pass(700); lab.app.stop()
        lab.app.finish(0, finish); lab.app.ended(); lab.idle()
        return lab
    }

    private val risky = listOf(
        Triple("tôi không đồng ý", "tôi đồng ý", Negation),
        Triple("họp lúc ba giờ", "họp lúc bảy giờ", Number),
        Triple("gửi cho Hải nhé", "gửi cho Hà nhé", Name),
        Triple("we do not agree", "we do agree", Negation),
        Triple("let us meet at three", "let us meet at eight", Number),
        Triple("please ask Anna today", "please ask Hannah today", Name),
    )

    @Test fun riskyWordsSeenAtStopStay() {
        for ((seen, finish, why) in risky) {
            val lab = stopped(seen, finish)
            val line = lab.line()
            assertEquals(seen, line.text)
            assertEquals(finish, line.reading(Role.Finish)!!.text)
            assertEquals(finish to setOf(why), line.suggestion!!.text to line.doubts)
            assertTrue("nothing was replaced, nothing to report", lab.events.isEmpty() && line.marks == null)
            assertTrue("closed, stored and translated as it stands", line.closed && line.translation?.stale == false)
            assertEquals(seen, lab.vault.load("a").single().text)
            lab.app.use(0, Role.Finish); lab.idle()
            assertEquals("the person decides", finish, lab.line().text)
        }
    }

    @Test fun wordsBehindTheLastOneSeenAreAdded() {
        for ((seen, finish) in listOf(
            "họp lúc" to "họp lúc ba giờ", "gửi cho" to "gửi cho Hải", "we agree" to "we agree but later",
        )) {
            val lab = stopped(seen, finish)
            assertEquals(finish, lab.line().text)
            assertTrue(lab.line().suggestion == null && lab.line().doubts.isEmpty() && lab.events.isEmpty())
        }
    }

    /** The decision of 31/12/2026: a negation turns the sentence around wherever it stands. The rest of the end waits with it. */
    @Test fun aNegationBehindTheLastOneSeenIsKeptAway() {
        for ((seen, finish) in listOf("tôi đồng ý" to "tôi đồng ý nhưng không ký", "we agree" to "we agree but not today")) {
            val line = stopped(seen, finish).line()
            assertEquals(Triple(seen, finish, setOf(Doubt.Negation)), Triple(line.text, line.suggestion!!.text, line.doubts))
            assertEquals(finish.removePrefix(seen).trim(), line.missing)
        }
    }

    /** Never a sentence that no pass ever wrote: the old words stay alone and all of the new text is the suggestion. */
    @Test fun addedAndRiskyIsNotStitchedTogether() {
        for ((seen, finish, why) in risky) {
            val longer = "$finish rồi gửi lại today"
            val line = stopped(seen, longer).line()
            assertEquals(Triple(seen, longer, setOf(why)), Triple(line.text, line.suggestion!!.text, line.doubts))
            assertEquals(setOf(seen, longer), line.readings.map { it.text }.toSet())
        }
    }

    @Test fun otherWordsStillChangeAfterStop() {
        val lab = stopped("chúng ta hop chiều nay", "chúng ta họp chiều nay")
        assertEquals("chúng ta họp chiều nay", lab.line().text)
        assertEquals(1, lab.line().marks!!.places)
        assertEquals(1, lab.events.size)
    }

    /** While recording a segment closes as before: new words, with a mark and the older text to go back to. */
    @Test fun closingWhileRecordingOrPausedIsLeftAlone() {
        for ((seen, finish) in risky) for (paused in listOf(false, true)) {
            val lab = Lab(caution = Caution(Ask.Always, Ask.Always))
            lab.app.begin("a", ViEn)
            lab.speak(0, seen); lab.pass(1300)
            if (paused) lab.app.pause()
            lab.app.finish(0, finish)
            assertEquals(finish, lab.line().text)
            assertEquals(Role.Heard to 1, lab.line().marks!!.let { it.since to it.places })
            assertEquals(seen, lab.line().reading(Role.Heard)!!.text)
            assertNull(lab.line().suggestion)
        }
    }

    @Test fun eachPassHasItsOwnSwitch() {
        for ((seen, finish, why) in risky) for (ask in Ask.entries) {
            val kept = ask == Ask.Risk || ask == Ask.Always || ask == Ask.Negation && why == Negation
            assertEquals(if (kept) seen else finish, stopped(seen, finish, caution = Caution(finish = ask, second = Ask.Never)).line().text)
            assertEquals(if (kept) seen else finish, pass(seen, finish, caution = Caution(finish = Ask.Never, second = ask)).line().text)
        }
    }

    /** What the Producer decided for the measuring app on 31/12/2026. The sentences are invented. */
    @Test fun theDecidedRules() {
        assertEquals(Caution(finish = Ask.Negation, second = Ask.Always), Limits().caution)
        for ((seen, finish, why) in risky) {
            val line = stopped(seen, finish, caution = Caution()).line()
            if (why == Negation) {
                assertEquals("a negation still asks", seen to finish, line.text to line.suggestion!!.text)
                assertEquals(setOf(Negation), line.doubts)
            } else {
                assertEquals("names and numbers follow the finish", finish, line.text)
                assertEquals("the text at Stop is kept as it was and can be put back", seen, line.reading(Role.Stop)!!.text)
                assertEquals("with a mark", Role.Stop to 1, line.marks!!.let { it.since to it.places })
                assertTrue(line.suggestion == null && line.doubts.isEmpty())
            }
        }
        for ((live, second) in risky.map { it.first to it.second } + ("chúng ta hop nhé" to "chúng ta họp nhé") + ("chúng ta họp" to "Chúng ta họp.") + ("ta họp" to "ta họp nhé")) {
            val lab = pass(live, second, caution = Caution())
            assertEquals("the second pass only suggests, whatever it changes", live to second, lab.line().text to lab.line().suggestion!!.text)
            assertTrue(lab.events.isEmpty() && lab.line().marks == null)
            assertEquals("one translation, of the text on screen", listOf(ViEn to live), lab.engines.calls)
        }
        assertNull("the same words are no suggestion", pass("ta họp", "ta họp", caution = Caution()).line().suggestion)
    }

    /** The other conditions of the decision. */
    @Test fun aFinishThatMustNotReplaceTheText() {
        val seen = "gửi cho Hải lúc ba giờ"
        assertEquals("empty", seen, stopped(seen, " ", caution = Caution()).line().text)
        val cut = stopped(seen, "Hải lúc ba giờ", caution = Caution())
        assertEquals("the beginning is gone and nothing came for it", seen to setOf(Lost), cut.line().text to cut.line().doubts)
        assertEquals("a shorter text with other words is no cut", "gửi cho Hà", stopped(seen, "gửi cho Hà", caution = Caution()).line().text)
        for (act in listOf(Act.Save, Act.Edit, Act.Select, Act.Copy)) {
            val lab = Lab(caution = Caution())
            lab.app.begin("a", ViEn)
            lab.speak(0, seen); lab.app.stop()
            lab.app.act(act)
            lab.app.finish(0, "gửi cho Hà lúc bảy giờ"); lab.app.ended(); lab.idle()
            assertEquals("$act came first", Triple(seen, setOf(Number, Name, Held), true), lab.line().run { Triple(text, doubts, guarded) })
        }
        val other = Lab(caution = Caution())
        other.app.begin("b", ViEn)
        other.speak(0, seen); other.app.stop()
        other.app.finish("a", 0, "gửi cho Hà lúc bảy giờ")
        assertEquals("a result of another recording", seen to 1, other.line().text to other.app.refused)
        val closed = Lab(caution = Caution())
        closed.app.begin("a", ViEn)
        closed.app.finish(0, seen); closed.app.stop()
        closed.app.finish(0, "gửi cho Hà lúc bảy giờ")
        assertEquals("closed before Stop", seen, closed.line().text)
    }

    @Test fun theSecondPassAfterAKeptText() {
        fun later(second: String) = stopped("tôi không đồng ý", "tôi đồng ý với bản này").also { it.app.second(0, second); it.idle() }.line()
        val agrees = later("tôi không đồng ý với bản này")
        assertEquals("agrees with what was seen and has the rest", "tôi không đồng ý với bản này", agrees.text)
        assertEquals("nothing left to ask, the finish stays in the comparison", null to "tôi đồng ý với bản này", agrees.suggestion to agrees.reading(Role.Finish)!!.text)
        val differs = later("tôi đồng ý với bản này")
        assertEquals("two passes against the screen still only suggest", "tôi không đồng ý", differs.text)
        assertEquals("tôi đồng ý với bản này" to setOf(Negation), differs.suggestion!!.text to differs.doubts)
        assertEquals("one text, one version", differs.roles[Role.Finish], differs.roles[Role.Second])
    }

    @Test fun aKeptTextSurvivesAProcessDeath() {
        val lab = stopped("họp lúc ba giờ", "họp lúc bảy giờ chiều")
        val next = Lab(lab.limits, lab.vault, caution = strict)
        next.app.restore("a", ViEn, next.vault.load("a")); next.idle()
        assertEquals("họp lúc ba giờ", next.line().text)
        assertEquals("họp lúc bảy giờ chiều" to setOf(Number), next.line().suggestion!!.text to next.line().doubts)
        assertNull(next.line().marks)
    }

    // Placing words, simulated

    /** The same word again and again, inside a segment and on both sides of a cut. */
    @Test fun repeatedWordsStayWhereTheyWereSpoken() {
        fun say(text: String, at: Long) = text.split(" ").mapIndexed { i, w -> Spoken(w, at + i * 300, at + i * 300 + 300) }
        fun live(segment: Int, text: String, at: Long): Span = say(text, at).let { Span(segment, text, it.first().from, it.last().to) }
        for ((one, two) in listOf("rất rất rất vui" to "vui rất rất vui", "very very very good" to "good very very good")) {
            val gap = live(0, one, 0) to live(1, two, 1900)
            val whole = say(one, 40) + say(two, 1860)
            assertEquals(mapOf(0 to one, 1 to two), align(gap.toList(), whole).certain)
            // No pause at all between the two.
            val tight = listOf(live(0, one, 0), live(1, two, 1200))
            assertEquals(mapOf(0 to one, 1 to two), align(tight, say(one, 60) + say(two, 1260)).certain)
            // One repetition less in the second pass: every way to match keeps the words on their side.
            val short = align(tight, say(one.substringAfter(' '), 300) + say(two, 1200))
            assertEquals(mapOf(0 to one.substringAfter(' '), 1 to two), short.certain)
            assertTrue(short.doubtful.isEmpty())
        }
    }
}
