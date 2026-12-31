package vn.voicepebble.bench.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/** Plan, sound, marks and the export of the bench app. Virtual time. */
class ReportTest {
    private fun clip(key: String, lang: String = "vi", seconds: Int = 4, silent: Boolean = false, reference: String = "một hai ba") =
        Clip(key, lang, "audio/$key.pcm", seconds * 32_000L, "", if (silent) 0 else 8_000, if (silent) 0 else seconds * 16_000L - 8_000, "s", "l", reference)
    private val clips = listOf(clip("a"), clip("b", silent = true), clip("c"), clip("d", "en"))

    @Test fun roundsPlayTheSameSoundInEveryArm() {
        assertEquals(listOf(6, 20, 70, 8), Plans.all.values.map { it.size })
        for (plan in listOf(Plans.full, Plans.clock)) for ((_, runs) in plan.filter { !it.cold && it.seconds > 0 }.groupBy { it.arm.direction to it.index }) {
            assertEquals(1, runs.map { playlist(clips, it.arm.direction.source, it.seconds, it.index) }.distinct().size)
            assertEquals("every arm once in a round", runs.size, runs.map { it.arm }.distinct().size)
        }
        for (plan in listOf(Plans.trial, Plans.screening, Plans.full)) for (d in Direction.entries)
            assertTrue("translation alone and both together are always measured", plan.map { it.arm }.containsAll(listOf(Arm(d, Mode.Texts), Arm(d, Mode.Finals))))
        assertEquals("every mode three times in each direction", setOf(3), Plans.full.filter { !it.cold }.groupBy { it.arm }.values.map { it.size }.toSet())
        assertEquals(listOf(5, 60, 300), listOf(Run(Arm(ViEn, Mode.Finals), true, 0, 20), Run(Arm(ViEn, Mode.Texts), false, 0, 0), Run(Arm(ViEn, Mode.Base), false, 0, 300)).map { it.rest })
        val order = Plans.clock.filter { it.arm.direction == ViEn }.map { it.arm.clock }
        assertEquals("neither goes always first", listOf(false, true, true, false), order)
        assertTrue("v0.1 has no clock, so nothing else uses one", (Plans.trial + Plans.screening + Plans.full).none { it.arm.clock })
        for (run in Plans.all.values.flatten()) assertEquals(run, Run.of(JSONObject(run.json().toString())))
    }

    @Test fun playlistKeepsTheLanguageAndLeavesSilence() {
        val turns = playlist(clips, "vi", 60, 1)
        assertEquals(listOf("b", "c", "a"), turns.take(3).map { it.clip.key })
        assertTrue(turns.zipWithNext().all { (a, b) -> b.at - a.end == 2500L } && turns.last().end <= 60_000)
        assertEquals(listOf("c"), coldPlaylist(clips, "vi", 1).map { it.clip.key })
        assertThrows(IllegalArgumentException::class.java) { playlist(clips.filter { it.silent }, "vi", 60, 0) }
    }

    private val locked = listOf(Sentence("vi-en.a1", ViEn, "bốn năm", "four five"), Sentence("vi-en.a2", ViEn, "", ""), Sentence("en-vi.a1", EnVi, "six", "sáu"))

    @Test fun textsAreTheReferencesAndTheLockedSentences() {
        val first = reading(clips, locked, ViEn, 0)
        assertEquals(listOf("clip/a", "clip/c", "vi-en.a1"), first.map { it.key })
        for (round in 1..5) assertEquals("the same texts in every round", first.toSet(), reading(clips, locked, ViEn, round).toSet())
        assertNotEquals(first, reading(clips, locked, ViEn, 1))
        val real = sentences(java.io.File(System.getProperty("repo"), "mt/eval/sentences.tsv").readText())
        assertEquals("the locked set of mt, two of them are empty on purpose", listOf(82, 40, 40), listOf(real.size) + Direction.entries.map { d -> reading(emptyList(), real, d, 0).size })
        assertThrows(BadPack::class.java) { sentences("head\nxx.a\tb\tc\td\n") }
    }

    /** One text after another, without sound, through the same model and the same marks as recognized speech. */
    @Test fun translationAloneIsReportedByText() {
        val lab = Lab()
        val recorder = Recorder("s")
        val texts = reading(clips, locked, ViEn, 0)
        lab.app.begin("s", ViEn)
        for ((i, text) in texts.withIndex()) {
            lab.app.finish("s", i, text.text)
            recorder.closed(i, lab.line(i).shown, lab.now * ms)
            recorder.trace(Step.Started, Key("s", i, 1, ViEn), lab.now * ms + 2 * ms, null)
            recorder.trace(Step.Finished, Key("s", i, 1, ViEn), lab.now * ms + 102 * ms, Translation("x", truncated = i == 1))
            recorder.trace(Step.Applied, Key("s", i, 1, ViEn), lab.now * ms + 103 * ms, null)
            lab.idle(); lab.now += 100L * (i + 1)
            recorder.presented(listOf(Drawn(i, 1, 1)), lab.now * ms)
        }
        recorder.finish(texts.indices.associateWith { 1 }, emptySet())
        val report = JSONObject(Report.run(Run(Arm(ViEn, Mode.Texts), false, 0, 0), emptyList(), 0, recorder, lab.app.transcript!!, texts).put("valid", true).toString())
        assertEquals(texts.map { it.key }, report.getJSONArray("segments").let { all -> List(all.length()) { all.getJSONObject(it).getString("clip") } })
        assertTrue(listOf("một", "bốn", "four", "en<").none { it in report.toString() })
        val sum = Report.summary(listOf(report, report)).getJSONObject(0)
        assertEquals("200 / 300 ms, n = 6", sum.getString("screen: p50 / p95"))
        assertEquals("103 / 103 ms, n = 6", sum.getString("engine: p50 / p95"))
        assertEquals("100 / 100 ms, n = 6", sum.getString("engine alone p50 / p95"))
        assertEquals("100 / 200 ms, n = 4", sum.getString("screen: references of recordings p50 / p95"))
        assertEquals("300 / 300 ms, n = 2", sum.getString("screen: locked sentences p50 / p95"))
        assertEquals("103 / 103 ms, n = 2", sum.getString("engine: locked sentences p50 / p95"))
        assertEquals(3, sum.getInt("different texts"))
        assertEquals("2 / 6", sum.getString("translations cut off at the length limit"))
        assertFalse("no recognizer here", sum.has("rtf of recognition"))
    }

    @Test fun theSummaryHasLoadHeatAndMemory() {
        fun report(busy: Long, pss: Long, vararg tenths: Int) = record().report.put("asr", JSONObject().put("audioUs", 1_000_000).put("busyUs", busy)).put("mtBusyUs", busy / 2)
            .put("frame", JSONObject().put("total", 50).put("slow", 2))
            .put("health", JSONObject().put("peakPssKb", pss).put("phone", org.json.JSONArray(tenths.map { JSONObject().put("batteryTenthC", it).put("thermalStatus", it / 200) })))
        val sum = Report.summary(listOf(report(200_000, 409_600, 310, 350), report(400_000, 512_000, 360, 420))).getJSONObject(0)
        assertEquals(listOf(0.3, 0.15), listOf("rtf of recognition", "rtf of translation").map { sum.getDouble(it) })
        assertEquals(listOf("500", "31.0 > 42.0", "2", "4 / 100"), listOf("peak memory MB", "battery C, first to highest", "highest thermal status", "slow frames").map { sum.get(it).toString() })
        assertEquals("1600 / 1600 ms, n = 4", sum.getString("speech end to final words p50 / p95"))
        val bare = Report.summary(listOf(record().report)).getJSONObject(0)
        assertEquals("never a zero for something unknown", listOf("Chưa rõ", "Chưa rõ", "Chưa rõ"), listOf("rtf of recognition", "peak memory MB", "slow frames").map { bare.get(it) })
        assertTrue(bare.keys().asSequence().map { it as String }.filter { "p50" in it && "/" in it }.all { "n = " in bare.getString(it) })
    }

    /** While recording the close applies even without its beginning. Then the file says how often, and how often it lost a negation. */
    @Test fun lostBeginningsAreCountedApart() {
        val lab = Lab(caution = Caution())
        val recorder = Recorder("s")
        lab.app.begin("s", ViEn)
        val told = listOf("Không gửi bản cũ" to "Gửi bản cũ", "Sáng mai gửi tệp" to "gửi tệp", "vẫn như cũ" to "vẫn như cũ", "không họp nữa" to "họp nữa")
        for ((i, pair) in told.withIndex()) {
            lab.speak(i, pair.first); lab.pass(1300)
            if (i == 3) lab.app.stop() // Kept, so nothing is lost on screen.
            lab.app.finish("s", i, pair.second, Time(i * 1000L, i * 1000L + 900))
            recorder.closed(i, lab.line(i).shown, lab.now * ms)
        }
        lab.app.ended(); lab.idle(); recorder.finish(told.indices.associateWith { lab.line(it).shown }, emptySet())
        val run = Plans.trial[1]
        val report = Report.run(run, listOf(Turn(clip("a"), 0)), 0, recorder, lab.app.transcript!!).put("valid", true)
        fun counts(part: String) = listOf("segments", "lostBeginning", "lostNegation", "changedNegation").map { report.getJSONObject(part).getInt(it) }
        assertEquals(listOf(3, 2, 1, 1) to listOf(1, 1, 1, 1), counts("closedWhileRecording") to counts("closedAfterStop"))
        val sum = Report.summary(listOf(report, report)).getJSONObject(0)
        assertEquals(listOf("4 / 6", "2 / 6", "2 / 2"), listOf("closed while recording, applied: beginning lost", "closed while recording, applied: lỗi đảo nghĩa, negation lost with it",
            "closed after Stop, not applied: lỗi đảo nghĩa, any negation changed").map { sum.getString(it) })
        val rows = Script.run(run, listOf(Turn(clip("a"), 0)), emptyList(), lab.app.transcript!!, recorder).getJSONArray("lines").let { all -> List(all.length()) { all.getJSONObject(it) } }
        assertEquals(listOf("Không" to true, "Sáng mai" to false, null, null), rows.map { row -> row.optJSONObject("lost beginning")?.let { it.getString("words") to it.getBoolean("lỗi đảo nghĩa") } })
        assertEquals("what was on screen is there to compare", listOf("Không gửi bản cũ", "Sáng mai gửi tệp"), rows.take(2).map { it.getJSONObject("lost beginning").getString("before") })
        assertEquals("""["Negation","Lost"]""", rows[3].getJSONObject("finish case").getJSONArray("why").toString())
        assertEquals("before", rows[3].getJSONObject("finish case").getString("on screen now"))
    }

    @Test fun theTimeInTheEngineCountsAlsoWhenItGaveUp() {
        var now = 0L
        val inner = object : Engines {
            override val name = "x"; override val real = false
            override fun open(direction: Direction) = object : Translator {
                override fun translate(text: String, stop: () -> Boolean): Translation? { now += 7; if (text == "bad") error("x"); return null }
                override fun close() {}
            }
        }
        val timed = Timed(inner) { now }
        val engine = timed.open(ViEn)
        engine.translate("a") { false }; now += 100
        assertThrows(IllegalStateException::class.java) { engine.translate("bad") { false } }
        assertEquals(14L to "x", timed.busyNs to timed.name)
    }

    /** What the rule after Stop keeps away, how often that was for nothing, and which version each result was made for. */
    @Test fun whatWasKeptAwayIsJudgedByTheReference() {
        val lab = Lab(caution = Caution())
        val recorder = Recorder("s")
        lab.app.begin("s", ViEn)
        // Two of each recording: the end is right, it is wrong. The fifth has no reference, the last one only goes on.
        val told = listOf(
            Triple("Lan lúc 8", "Lan lúc 8 không", "Lan lúc 8 không đi"), Triple("Lan lúc 8", "Lan lúc 8 không", "Lan lúc 8 có đi"),
            Triple("không họp nữa", "họp nữa", "thôi họp nữa"), Triple("không họp nữa", "họp nữa", "không họp nữa"),
            Triple("ký", "chưa ký", ""), Triple("gửi tệp", "gửi tệp cho Lan", "gửi tệp cho Lan"),
        )
        val turns = told.mapIndexed { i, it -> Turn(clip("k$i", seconds = 1, reference = it.third), i * 1000L) }
        for ((i, one) in told.withIndex()) lab.speak(i, one.first)
        lab.app.stop()
        val request = lab.app.send(Role.Finish)
        for ((i, one) in told.withIndex()) {
            lab.app.finish(request, i, one.second, Time(i * 1000L, i * 1000L + 900))
            recorder.closed(i, lab.line(i).shown, lab.now * ms)
        }
        lab.app.ended(); lab.idle(); recorder.finish(told.indices.associateWith { lab.line(it).shown }, emptySet())
        val run = Plans.trial[1]
        val report = Report.run(run, turns, 0, recorder, lab.app.transcript!!).put("valid", true).put("requests", Report.requests(lab.app))
        val kept = report.getJSONObject("closedAfterStop").getJSONObject("kept")
        assertEquals(listOf(5, 2, 4, 2, 2), listOf("segments", "negationOnlyAdded", "withReference", "needless", "exact").map { kept.getInt(it) })
        val sum = Report.summary(listOf(report, report)).getJSONObject(0)
        assertEquals(listOf("10, 4", "4 / 8", "4 / 8"), listOf("kept away after Stop: segments, only because of an added negation",
            "kept away for nothing (chặn dư), of those with a reference", "kept away without any wrong word, of those with a reference").map { sum.getString(it) })
        val rows = Script.run(run, turns, emptyList(), lab.app.transcript!!, recorder).getJSONArray("lines").let { all -> List(all.length()) { all.getJSONObject(it).getJSONObject("finish case") } }
        assertEquals(listOf(true, false, true, false, "Chưa rõ", JSONObject.NULL), rows.map { it.get("right in the words of the rule") })
        val answers = report.getJSONObject("requests")
        assertEquals("""{"request":1,"role":"Finish","segment":2,"sent":1,"met":1,"used":true}""".let(::JSONObject).toString(), answers.getJSONArray("answers").getJSONObject(2).toString())
        assertEquals(6 to 0, answers.getJSONArray("answers").length() to answers.getInt("refused"))
        for (word in listOf("Lan", "không", "họp", "ký", "tệp")) assertFalse("$word is a word", word in report.toString())
    }

    /** The file with words: every case of both passes with what each rule would do. The sentences are invented. */
    @Test fun theWordsAreInAFileOfTheirOwn() {
        val lab = Lab(caution = Caution())
        lab.app.begin("s", ViEn)
        lab.speak(0, "không gửi cho Hải"); lab.app.stop()
        lab.app.finish("s", 0, "đã gửi cho Hà", Time(500, 4500)); lab.app.ended(); lab.idle()
        lab.app.second("s", 0, "đã gửi cho Hà nhé"); lab.idle()
        fun cut(version: Int) = Recorder("s").apply { trace(Step.Finished, Key("s", 0, version, ViEn), 0, Translation("x", truncated = true)) }
        val out = Script.run(Plans.trial[1], listOf(Turn(clip("a"), 500)), emptyList(), lab.app.transcript!!, cut(1)).getJSONArray("lines").getJSONObject(0)
        assertEquals(listOf("a", "một hai ba", "không gửi cho Hải", "en<không gửi cho Hải>", "không gửi cho Hải", "đã gửi cho Hà", "đã gửi cho Hà nhé"),
            listOf("clip", "reference", "shown", "translation", "at stop", "finish", "second").map { out.getString(it) })
        assertTrue(out.isNull("heard first") && out.isNull("end not on screen"))
        val finish = out.getJSONObject("finish case")
        assertEquals("""["Negation","Name"]""", finish.getJSONArray("why").toString())
        assertEquals(listOf(false, true, true, true), Ask.entries.map { finish.getJSONObject("keeps before").getBoolean(it.name) })
        assertEquals("before" to "Chưa ghi", finish.getString("on screen now") to finish.getString("real name"))
        assertEquals(listOf(false, false, false, true), out.getJSONObject("second case").getJSONObject("keeps before").let { k -> Ask.entries.map { k.getBoolean(it.name) } })
        val text = Script.run(Plans.trial[0], emptyList(), listOf(locked[0]), Lab().also { it.app.begin("s", ViEn); it.app.finish("s", 0, "bốn năm"); it.idle() }.app.transcript!!, cut(9)).getJSONArray("lines").getJSONObject(0)
        assertEquals(listOf("vi-en.a1", "bốn năm", "four five", "en<bốn năm>"), listOf("clip", "reference", "reference translation", "translation").map { text.getString(it) })
        assertEquals("a sentence cut off by the engine looks whole otherwise", true to false, out.getBoolean("translation cut off at the length limit") to text.getBoolean("translation cut off at the length limit"))
        assertTrue("nothing changed, so no case", text.isNull("finish case") && text.isNull("second case"))
    }

    /** Stopped in the middle of a sentence: how long until its end arrives. Apart from the rest of the sound and the queue. */
    @Test fun stopToFinish() {
        val all = clips + clip("d", seconds = 8)
        val rounds = List(3) { cuts(all, "vi", it) }
        assertEquals(listOf("a", "c", "d"), rounds[0].map { it.turn.clip.key })
        for (round in rounds) for (cut in round) assertTrue("someone is speaking", cut.length > cut.turn.speechStart && cut.length < cut.turn.speechEnd)
        assertEquals("another part each time", 3, rounds.map { it[0].length }.toSet().size)
        fun one(open: Boolean, finish: Long?, unworked: Long): JSONObject {
            val lab = Lab(); val recorder = Recorder("s")
            lab.app.begin("s", ViEn); lab.speak(0, "một hai"); if (!open) lab.app.finish("s", 0, "một hai")
            recorder.stopped(5000 * ms, lab.app.transcript!!.lines.filter { !it.closed }.map { it.segment }.toSet(), 4000, unworked)
            recorder.stopped(9000 * ms, setOf(0), 1, 1)
            recorder.finished(7, 5100 * ms); if (finish != null) { recorder.finished(0, finish * ms); recorder.finished(0, 9999 * ms) }
            recorder.over(6000 * ms); recorder.over(9999 * ms)
            return Report.run(Run(Arm(ViEn, Mode.Stops), false, 0, 0), emptyList(), 0, recorder, lab.app.transcript!!)
        }
        val run = Run(Arm(ViEn, Mode.Stops), false, 0, 0)
        val report = Report.stops(run, listOf("a" to one(true, 5400, 300), "c" to one(true, 5900, 700), "d" to one(false, null, 0))).put("valid", true)
        assertEquals(listOf("a", "c", "d"), report.getJSONArray("stops").let { r -> List(r.length()) { r.getJSONObject(it).getString("clip") } })
        val sum = Report.summary(listOf(report)).getJSONObject(0)
        assertEquals(listOf("2 / 3", "400 / 900 ms, n = 2", "1000 / 1000 ms, n = 2", "300 / 700 ms, n = 2"), listOf("stopped inside a sentence", "Stop to finish p50 / p95",
            "Stop to the end of the live pass p50 / p95", "recorded and not yet recognized at Stop p50 / p95").map { sum.getString(it) })
        assertEquals("an end that never comes is not left out", "400 / vô hạn ms, n = 2",
            Report.summary(listOf(Report.stops(run, listOf("a" to one(true, 5400, 0), "c" to one(true, null, 0))).put("valid", true))).getJSONObject(0).getString("Stop to finish p50 / p95"))
    }

    @Test fun tapeIsTheSoundAtItsPlace() {
        val turns = listOf(Turn(clip("a", seconds = 1), 500), Turn(clip("c", seconds = 1), 3000))
        val tape = Tape(turns) { c -> ShortArray(c.samples.toInt()) { (if (c.key == "a") 16384 else -16384).toShort() } }
        assertEquals((4000 + 2500) * 16L, tape.samples)
        val whole = FloatArray(tape.samples.toInt())
        for (step in listOf(320, 3200, 777)) {
            val got = FloatArray(whole.size)
            val part = FloatArray(step)
            for (at in got.indices step step) { val n = minOf(step, got.size - at); tape.read(at.toLong(), part, n); part.copyInto(got, at, 0, n) }
            if (step == 320) got.copyInto(whole) else assertArrayEquals(whole, got, 0f)
        }
        assertEquals(listOf(0f, .5f, .5f, 0f, 0f, -.5f, 0f), listOf(7999, 8000, 23999, 24000, 47999, 48000, 64000).map { whole[it] })
    }

    @Test fun fakeEngineShowsEveryWayToFail() {
        val engine = FakeEngines { }.open(ViEn)
        var asked = 0
        assertTrue(engine.translate("x") { false }!!.text.startsWith("[giả en]"))
        assertNotNull(engine.translate("x") { false })
        assertThrows(IllegalStateException::class.java) { engine.translate("x") { false } }
        assertNull("told to stop halfway", engine.translate("x") { ++asked > 9 })
        assertEquals("", engine.translate("x") { false }!!.text)
        assertFalse(FakeEngines().real)
    }

    private val ms = 1_000_000L
    private val OUT_OF_SIGHT = "screen: ready in time but out of sight (bị khuất)"
    private class Shot(val report: JSONObject, val recorder: Recorder, val lab: Lab)

    /** Two recordings of four seconds. Frames come 10 ms after each state, except those of [hidden]. */
    private fun record(run: Run = Plans.trial[1], hidden: Set<Int> = emptySet(), late: Int? = null): Shot {
        val lab = Lab()
        val recorder = Recorder("s", timeoutNs = 5_000 * ms)
        val turns = listOf(Turn(clip("a"), 500), Turn(clip("c"), 7000))
        fun frame(vararg segments: Int, target: Boolean) = recorder.presented(segments.filter { it !in hidden }.map { s -> lab.line(s).let { Drawn(s, it.shown, it.shown.takeIf { target }) } }, lab.now * ms + 10 * ms)
        fun trace(step: Step, segment: Int, at: Long = lab.now) = recorder.trace(step, Key("s", segment, lab.line(segment).shown, ViEn), at * ms, Translation("bí mật", 5, 6, 7))
        lab.app.begin("s", ViEn)
        for ((i, turn) in turns.withIndex()) {
            lab.now = turn.speechEnd + 1600
            lab.app.finish("s", i, if (i == 0) "một hai bí-mật" else "một hai ba", Time(turn.speechStart, turn.speechEnd))
            recorder.closed(i, lab.line(i).roles[Role.Finish]!!, lab.now * ms)
            lab.now += 3; trace(Step.Commit, i); trace(Step.Enqueued, i); frame(i, target = false)
            trace(Step.Started, i); lab.now += if (late == i) 6000 else 400; trace(Step.Finished, i); trace(Step.Applied, i)
            lab.idle(); frame(i, target = true)
        }
        lab.app.stop()
        lab.app.second("s", 0, "một hai ba"); lab.idle()
        recorder.finish(lab.app.transcript!!.lines.associate { it.segment to it.shown }, emptySet())
        return Shot(JSONObject(Report.run(run, turns, 0, recorder, lab.app.transcript!!).put("valid", true).toString()), recorder, lab)
    }

    @Test fun theReportHasTimesAndNoWords() {
        val report = record().report
        val text = report.toString()
        for (word in listOf("một", "bí", "mật", "en<")) assertFalse(word, text.contains(word))
        val row = report.getJSONArray("segments").getJSONObject(0)
        assertEquals("a" to 4_000_000L, row.getString("clip") to row.getLong("speechEnd"))
        assertEquals(listOf(5_600_000L, 5_603_000L, 5_613_000L, 6_013_000L), listOf("asrCommit", "commit", "sourceFrame", "frame").map { row.getLong(it) })
        assertEquals(listOf(413_000L, 413_000L), Report.latencies(report))
        val change = report.getJSONArray("changes").getJSONObject(0)
        assertEquals("WrongToRight", change.getString("outcome"))
        assertEquals(1, change.getJSONObject("won").getInt("Number"))
        assertEquals("only the first segment of a cold run counts", 1, Report.latencies(record(Plans.screening[0]).report).size)
    }

    /** Out of sight: a miss of the screen, never one of the engine, and never gone from the report. */
    @Test fun aTranslationOutOfSightIsEndlessForTheScreenOnly() {
        val shot = record(hidden = setOf(1))
        assertEquals(listOf(413_000L, null) to listOf(403_000L, 403_000L), Report.latencies(shot.report) to Report.latencies(shot.report, screen = false))
        assertEquals(listOf(1, 1, 0), listOf(Fate.Shown, Fate.Hidden, Fate.Late).map { shot.recorder.fates()[it] })
        assertEquals("Hidden", shot.report.getJSONArray("segments").getJSONObject(1).getString("fate"))
        val sum = Report.summary(List(30) { shot.report }).getJSONObject(0)
        assertEquals(listOf("vô hạn", 30, "không đạt"), listOf("p95us", "missing", "target 1500 ms").map { sum.get("screen: $it") })
        assertEquals(listOf(403_000L, 0, "đạt"), listOf("p95us", "missing", "target 1500 ms").map { sum.get("engine: $it") })
        assertTrue(sum.getString(OUT_OF_SIGHT).startsWith("30 / 60: run 0 segment 1, "))
        assertEquals("0 / 2", Report.summary(listOf(record().report)).getJSONObject(0).getString(OUT_OF_SIGHT))
    }

    /** In sight only after the limit, for example because the reader scrolled back: the engine had been in time. */
    @Test fun inSightTooLateIsNotTheEngine() {
        fun one(applied: Long?, frame: Long?, shown: Int = 1, failed: Boolean = false, missed: Set<Pair<Int, Int>> = emptySet()) = Recorder("s", timeoutNs = 5_000 * ms).apply {
            closed(0, 1, 0)
            if (failed) trace(Step.Failed, Key("s", 0, 1, ViEn), 5 * ms, null)
            if (applied != null) trace(Step.Applied, Key("s", 0, 1, ViEn), applied * ms, null)
            if (frame != null) presented(listOf(Drawn(0, 1, 1)), frame * ms)
            finish(mapOf(0 to shown), missed)
        }.fates().filter { it.value > 0 }.keys.single()
        assertEquals(listOf(Fate.Shown, Fate.Hidden, Fate.Hidden, Fate.Late, Fate.Late, Fate.Late), listOf(one(400, 410), one(400, 6_000), one(400, null), one(5_500, 5_600), one(5_500, null), one(null, null)))
        assertEquals("a second try that came through", listOf(Fate.Failed, Fate.Hidden, Fate.Shown), listOf(one(null, null, failed = true), one(400, null, failed = true), one(400, 410, failed = true)))
        val out = setOf(0 to 1)
        assertEquals("other words came before any frame, or their own translation or another segment was out of sight", List(3) { Fate.Replaced },
            listOf(one(400, null, shown = 2), one(400, null, shown = 2, missed = setOf(0 to 2)), one(400, null, shown = 2, missed = setOf(1 to 1))))
        assertEquals("a frame was drawn without it, and other words came only then", Fate.Hidden, one(400, null, shown = 2, missed = out))
        assertEquals("seen, and other words came only then", listOf(Fate.Shown, Fate.Shown, Fate.Hidden), listOf(one(400, 410, shown = 2), one(400, 600, shown = 2, missed = out), one(400, 6_000, shown = 2, missed = out)))
        assertEquals("a limit, see PLAN.md 5.4: other words hide that it was not ready in time", listOf(Fate.Replaced, Fate.Late), listOf(one(5_500, null, shown = 2, missed = out), one(5_500, null, missed = out)))
    }

    /**
     * The whole way from the list to the table, connected as in Board and Trial. Every segment is translated and then gets other
     * words from the second pass. A frame is drawn after each step, but none between the translation and the other words of
     * [quick]. The translations of [below] lie under the lower edge of the list, as in run 003.
     */
    private fun watched(run: Run, below: Set<Int>, quick: Set<Int> = emptySet()): Shot {
        val lab = Lab()
        val sight = Sight(Follow())
        val recorder = Recorder("s")
        val turns = List(3) { Turn(clip("abc"[it].toString()), 500L + 7000 * it) }
        fun frame() {
            lab.now += 10
            val rows = lab.app.transcript!!.lines.map { line ->
                val top = if (line.segment in below) 900 else 0
                Spot(line.segment, line.shown, line.current.target != null, top, top + 200, Block(top, top + 80, 1), Block(top + 100, top + 150, 1))
            }
            sight.look(lab.now * ms, 1000, rows, lab.app.transcript!!.lines).fresh.let { if (it.isNotEmpty()) recorder.presented(it, lab.now * ms) }
        }
        lab.app.begin("s", ViEn)
        for ((i, turn) in turns.withIndex()) {
            lab.now = turn.speechEnd + 1600L
            lab.app.finish("s", i, "một hai bốn", Time(turn.speechStart, turn.speechEnd))
            val version = lab.line(i).shown
            recorder.closed(i, version, lab.now * ms)
            frame()
            lab.now += 390; lab.idle(); recorder.trace(Step.Applied, Key("s", i, version, ViEn), lab.now * ms, null)
            if (i !in quick) frame()
            lab.app.second("s", i, "một hai ba")
            assertNotEquals("the second pass changed the words", version, lab.line(i).shown)
            frame(); lab.idle(); frame()
        }
        recorder.finish(lab.app.transcript!!.lines.associate { it.segment to it.shown }, sight.missed)
        return Shot(Report.run(run, turns, 0, recorder, lab.app.transcript!!).put("valid", true), recorder, lab)
    }

    /** The three ways to lose its place: seen before, out of sight before, and before anybody could have seen it. */
    @Test fun outOfSightAndThenReplacedStaysInTheReport() {
        val shot = watched(Plans.trial[1], below = setOf(1), quick = setOf(2))
        assertEquals(listOf("Shown", "Hidden", "Replaced"), shot.report.getJSONArray("segments").let { all -> List(all.length()) { all.getJSONObject(it).getString("fate") } })
        val sum = Report.summary(List(30) { shot.report }).getJSONObject(0)
        assertEquals(listOf(60, 0, 400_000L, "đạt"), listOf("n", "missing", "p95us", "target 1500 ms").map { sum.get("engine: $it") })
        assertEquals(listOf(60, 30, "vô hạn", "không đạt"), listOf("n", "missing", "p95us", "target 1500 ms").map { sum.get("screen: $it") })
        assertTrue(sum.getString(OUT_OF_SIGHT).startsWith("30 / 60: run 0 segment 1, "))
    }

    /** Only one segment counts there, so the run had nothing left to say. */
    @Test fun aColdRunKeepsItsOnlySegmentWhenThatWasOutOfSight() {
        val run = Plans.screening[1]
        assertTrue(run.cold && run.second)
        val sum = Report.summary(listOf(watched(run, below = setOf(0)).report)).getJSONObject(0)
        assertEquals(listOf<Any>(1, 0, 400_000L), listOf("n", "missing", "p95us").map { sum.get("engine: $it") })
        assertEquals(listOf(1, 1, "vô hạn"), listOf("n", "missing", "p95us").map { sum.get("screen: $it") })
        assertEquals("1 / 1: run 1 segment 0", sum.getString(OUT_OF_SIGHT))
    }

    @Test fun aSlowOrFailedEngineMissesBoth() {
        val late = record(late = 0)
        assertEquals(listOf(null, 413_000L) to listOf(null, 403_000L), Report.latencies(late.report) to Report.latencies(late.report, screen = false))
        assertEquals(1, late.recorder.fates()[Fate.Late])
        val sum = Report.summary(List(30) { late.report }).getJSONObject(0)
        assertEquals(listOf("không đạt", "không đạt", "0 / 60"), listOf("engine: target 1500 ms", "screen: target 1500 ms", OUT_OF_SIGHT).map { sum.getString(it) })
    }

    @Test fun theSummarySaysHowOftenSomeoneScrolled() {
        fun moved(times: Int) = record().report.put("geometry", JSONObject().put("touches", times))
        assertEquals("1 / 3", Report.summary(listOf(moved(0), moved(2), moved(0))).getJSONObject(0).getString("screen: runs in which a finger moved the list"))
    }

    @Test fun wordsReplacedBeforeTheirTranslationAreCountedApart() {
        fun after(shown: Int) = Recorder("s").apply {
            closed(0, 1, 0)
            trace(Step.Commit, Key("other", 0, 1, ViEn), 5, null)
            assertNull("another recording", rows[0 to 1]!!.commit)
            trace(Step.Failed, Key("s", 0, 1, ViEn), 5, null)
            finish(mapOf(0 to shown), emptySet())
        }
        assertEquals(1, after(2).fates()[Fate.Replaced])
        assertEquals(0, after(2).commitToFrame().n)
        assertEquals("still wanted, so it stays in the sample", 1 to 1, after(1).commitToFrame().let { it.n to it.missing })
        val away = Recorder("s").apply { closed(0, 1, 0); closed(1, 0, 0); finish(mapOf(0 to 1, 1 to 0), emptySet()) }
        assertEquals("nothing of the second segment is on screen, so nobody waits for its translation", 1 to 1, away.commitToFrame().let { it.n to it.missing })
    }

    @Test fun theSummarySaysWhyRunsWereLeftOut() {
        fun bad(vararg why: String) = JSONObject().put("run", Plans.trial[1].json()).put("valid", false).put("problems", org.json.JSONArray(why.toList()))
        val sum = Report.summary(listOf(record().report, bad("asr load not gzip"), bad("asr load not gzip", "storage"))).getJSONObject(0)
        assertEquals(listOf(3, 2, "asr load not gzip (2); storage (1)"), listOf("runs", "left out", "left out because").map { sum.get(it) })
        assertFalse(Report.summary(listOf(record().report)).getJSONObject(0).has("left out because"))
    }

    @Test fun armsAreNeverMixedAndBadRunsAreCounted() {
        val arms = listOf(Run(Arm(ViEn, Mode.Finals), false, 0, 300), Run(Arm(ViEn, Mode.Finals), false, 1, 300), Run(Arm(ViEn, Mode.Finals, true), false, 0, 300),
            Run(Arm(ViEn, Mode.Partials), false, 0, 300), Run(Arm(ViEn, Mode.Finals), true, 0, 20), Run(Arm(ViEn, Mode.Finals), false, 0, 60), Run(Arm(ViEn, Mode.Base), false, 0, 300))
        val reports = arms.map { record(it).report } + record(arms[0]).report.put("valid", false)
        val sum = Report.summary(reports).let { all -> List(all.length()) { all.getJSONObject(it) } }
        assertEquals(6, sum.size)
        assertEquals(listOf(3, 1, 4, 4), listOf("runs", "left out", "engine: n", "screen: n").map { sum[0].getInt(it) })
        assertEquals("Chưa đủ mẫu", sum[0].getString("screen: target 1500 ms"))
        assertTrue(sum.last().keys().asSequence().none { "p95us" in (it as String) })
        val many = List(30) { record(arms[0]).report }
        assertEquals("đạt", Report.summary(many).getJSONObject(0).getString("screen: target 1500 ms"))
        assertEquals("one missing frame is enough", "không đạt", Report.summary(many + record(arms[0], hidden = setOf(1)).report).getJSONObject(0).getString("screen: target 1500 ms"))
    }
}
