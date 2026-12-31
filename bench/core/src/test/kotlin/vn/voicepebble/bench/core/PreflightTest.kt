package vn.voicepebble.bench.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*
import vn.voicepebble.bench.core.Preflight.Part

/** The check before the first run of a plan, without any engine. */
class PreflightTest {
    private var now = 0L
    private val tried = ArrayList<Part>()
    private fun tries(vararg wrong: Pair<Part, Throwable>, late: Set<Part> = emptySet()): Map<Part, (() -> Unit) -> Unit> = Part.entries.associateWith { part ->
        { loaded: () -> Unit ->
            tried += part; now += 5_000_000
            val fault = wrong.toMap()[part]
            if (fault != null && part !in late) throw fault
            loaded(); now += 2_000_000
            if (fault != null) throw fault
        }
    }
    private fun run(tries: Map<Part, (() -> Unit) -> Unit>, step: (JSONObject) -> Unit = {}) = Preflight.run(tries, { now }, step).let { JSONObject(it.toString()) }
    private val runs = Plans.trial

    @Test fun allFourPartsAndThenTheRuns() {
        val report = run(tries())
        assertEquals(Part.entries.toList(), tried)
        assertTrue(Preflight.ready(report))
        assertEquals("a time of its own, and no measurement", 28_000L to false, report.getLong("totalUs") to report.getBoolean("measurement"))
        assertTrue("it says that it warms the cache", "file cache" in report.getJSONArray("warms").toString())
        val course = Course(runs)
        assertNull("nothing runs before the check", course.run)
        course.checked(report)
        val seen = ArrayList<Run>()
        while (true) { seen += course.run ?: break; course.ran() }
        assertEquals(runs to Course.State.Done, seen to course.state)
        assertEquals("ĐẠT · Nghe tiếng Việt · nạp 5 ms, dùng thử 2 ms", Preflight.lines(report)[0])
    }

    /** One part is enough, whichever it is and whether it fails while loading or when it is used. The other three are tried all the same. */
    @Test fun oneBadPartStopsEveryRun() {
        for (part in Part.entries) for (late in listOf(false, true)) {
            tried.clear()
            val report = run(tries(part to Fault(Flaw.Checksum, "asr/x.z"), late = if (late) setOf(part) else emptySet()))
            assertEquals("all are tried", Part.entries.toList(), tried)
            assertFalse(Preflight.ready(report))
            val course = Course(runs).apply { checked(report) }
            assertEquals(Course.State.Refused, course.state)
            assertNull("$part: no run", course.run)
            course.ran(); course.checked(run(tries()))
            assertNull("nor later", course.run)
            val lines = Preflight.lines(report)
            assertEquals(listOf(4, 3), listOf(lines.size, lines.count { it.startsWith("ĐẠT") }))
            assertEquals("TRƯỢT · ${part.label} · wrong checksum: asr/x.z", lines[part.ordinal])
        }
    }

    @Test fun errorsThatAreNoExceptionsAreCaughtToo() {
        val report = run(tries(Part.HearVi to UnsatisfiedLinkError("no vpbench in /data/app/x"), Part.ToEn to OutOfMemoryError(), Part.ToVi to ModelUnavailable(false)))
        val lines = Preflight.lines(report)
        assertEquals(listOf("UnsatisfiedLinkError", "OutOfMemoryError", "model broken"), listOf(0, 2, 3).map { lines[it].substringAfterLast(" · ") })
        assertTrue(lines[1].startsWith("ĐẠT"))
        assertFalse("no path of the phone", "/data" in report.toString())
    }

    /** The system may kill the process in the middle, for example for its memory. What was tried so far is known, and nothing runs. */
    @Test fun aProcessThatDiesIsNoSuccess() {
        val left = ArrayList<JSONObject>()
        run(tries()) { left += JSONObject(it.toString()) }
        assertEquals(4, left.size)
        for (report in left) assertFalse("not complete, even with four good parts", Preflight.ready(report))
        assertEquals(listOf("ĐẠT", "CHƯA THỬ", "CHƯA THỬ", "CHƯA THỬ"), Preflight.lines(left[0]).map { it.substringBefore(" ·") })
        assertFalse(Preflight.ready(null) || Preflight.ready(JSONObject()))
        assertEquals(Course.State.Refused, Course(runs).apply { checked(null) }.state)
        val three = tries().filterKeys { it != Part.ToVi }
        assertFalse("a part nobody can try has not worked", Preflight.ready(run(three)))
        val complete = run(tries())
        complete.getJSONArray("parts").remove(2)
        assertFalse("nor has one that is not in the file", Preflight.ready(complete))
    }

    @Test fun theCheckAloneAndStop() {
        val good = run(tries())
        assertEquals("the button that only checks", Course.State.Done, Course(emptyList()).apply { checked(good) }.state)
        val stopped = Course(runs).apply { stop(); checked(good) }
        assertEquals("stopped during the check", null to false, stopped.run to stopped.busy)
        val later = Course(runs).apply { checked(good); ran(); stop() }
        assertEquals(null to 1, later.run to later.over)
        assertTrue(Course(runs).busy)
    }

    @Test fun aTranslationModelMustGiveWords() {
        fun engines(answer: String?) = object : Engines {
            override val name = "x"; override val real = false
            override fun open(direction: Direction) = object : Translator {
                override fun translate(text: String, stop: () -> Boolean) = answer?.let { Translation("$it$text") }
                override fun close() { closed++ }
            }
        }
        fun ask(answer: String?, text: String = "") { Preflight.saying(engines(answer), ViEn) { text }.invoke { loaded++ } }
        ask("a")
        for (nothing in listOf("", " ", null)) assertEquals(Flaw.Silent, assertThrows(Fault::class.java) { ask(nothing) }.flaw)
        assertEquals("closed each time", 4 to 4, closed to loaded)
        fun clip(key: String, seconds: Int, silent: Boolean = false, lang: String = "vi") = Clip(key, lang, "audio/$key.pcm", seconds * 32_000L, "", if (silent) 0 else 1, if (silent) 0 else 2, "s", "l", "")
        assertEquals("b", Preflight.sample(listOf(clip("a", 9), clip("b", 3), clip("c", 1, silent = true), clip("d", 1, lang = "en")), "vi").key)
        val long = clip("a", 9).copy(from = 16_000)
        assertEquals("not the whole sentence", listOf(80_000, 70_000), listOf(144_000, 70_000).map { Preflight.excerpt(long, ShortArray(it)).size })
    }
    private var closed = 0
    private var loaded = 0
}
