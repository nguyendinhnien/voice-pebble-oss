package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * The live pass ends after Stop and cuts the segment that was open in two. The words behind the cut were on screen, and they begin the next
 * segment. The recognizer did this with a real sample, mix-tts2, when it was behind the microphone. The sentences here are invented.
 */
class SplitTest {
    private lateinit var lab: Lab
    private val app get() = lab.app
    private val now get() = app.transcript!!
    private val texts get() = now.lines.map { it.text }

    private fun ended(seen: String, vararg end: String, whole: Boolean = true) {
        lab = Lab(caution = Caution(whole = whole))
        app.begin("a", ViEn); lab.speak(0, seen); lab.idle(); app.stop()
        end.forEachIndexed { segment, text -> app.finish(segment, text) }
        app.ended(); lab.idle()
    }
    private fun taken(segment: Int) { app.use(segment, Role.Finish); lab.idle() }

    @Test fun wordsThatWereSeenStayWhenWhatFollowsIsKeptOut() {
        val seen = "gửi em báo cáo nhé nếu ổn thì gọi sếp"
        val end = arrayOf("Gửi em báo cáo nhé.", "Nếu ổn thì gọi sếp, còn không thì thôi.")
        ended(seen, *end)
        assertEquals(listOf(seen, ""), texts)
        assertEquals(mapOf(1 to end[1]), now.missing)
        assertEquals(Rest.Unapplied to seen, now.rest to now.preview().text)
        assertEquals("the translation of what is on screen", "en<$seen>", now.lines[0].translation?.text)
        taken(1)
        assertEquals(end.toList(), texts)
        assertTrue(now.missing.isEmpty())
        assertTrue(now.lines.all { it.current.target != null })
        assertEquals(Rest.Nothing, now.rest)
    }

    @Test fun theSameWhenTheNegationWasSeen() {
        val seen = "gửi em báo cáo nhé nếu ổn thì gọi sếp còn không"
        val end = arrayOf("Gửi em báo cáo nhé.", "Nếu ổn thì gọi sếp, còn không thì thôi.")
        ended(seen, *end)
        assertEquals(listOf(seen, ""), texts)
        assertEquals(mapOf(1 to end[1]), now.missing)
        taken(1)
        assertEquals(end.toList(), texts)
        assertTrue(now.missing.isEmpty())
    }

    @Test fun otherWordsThanTheOnesSeenAreNoWayAroundIt() {
        val seen = "gửi em báo cáo nhé nếu ổn thì em không yêu nhau"
        val end = arrayOf("Gửi em báo cáo nhé.", "Nếu ổn thì em email cho sếp.")
        ended(seen, *end)
        assertEquals("the cut takes a negation away, so both parts wait", listOf(seen, ""), texts)
        taken(1)
        assertEquals(end.toList(), texts)
    }

    @Test fun threePiecesComeInTogether() {
        val seen = "tôi về rồi anh nấu cơm nhé em"
        val end = arrayOf("Tôi về rồi.", "Anh nấu cơm nhé.", "Em không ăn đâu.")
        ended(seen, *end)
        assertEquals(listOf(seen, "", ""), texts)
        assertEquals(mapOf(1 to end[1], 2 to end[2]), now.missing)
        for (segment in 1..2) { ended(seen, *end); taken(segment); assertEquals(end.toList(), texts); assertTrue(now.missing.isEmpty()) }
    }

    @Test fun withoutANegationBothPartsComeInByThemselves() {
        val end = arrayOf("Gửi em báo cáo nhé.", "Nếu ổn thì gọi sếp ngay.")
        ended("gửi em báo cáo nhé nếu ổn thì gọi", *end)
        assertEquals(end.toList(), texts)
        assertEquals(Rest.Nothing, now.rest)
    }

    @Test fun aSentenceThatWasNotSeenIsKeptOutAlone() {
        val end = arrayOf("Gửi em báo cáo nhé.", "Mai gặp lại.", "Đừng quên.")
        ended("gửi em báo cáo", *end)
        assertEquals(listOf(end[0], end[1], ""), texts)
        assertEquals(mapOf(2 to end[2]), now.missing)
        taken(2)
        assertEquals(end.toList(), texts)
    }

    @Test fun whatAPersonWroteStaysAndNothingIsOffered() {
        lab = Lab(caution = Caution(whole = true))
        app.begin("a", ViEn); lab.speak(0, "gửi em báo cáo nhé nếu ổn thì gọi"); lab.idle(); app.stop()
        app.edit(0, "của tôi")
        app.finish(0, "Gửi em báo cáo nhé."); app.finish(1, "Nếu ổn thì gọi sếp, còn không thì thôi."); app.ended(); lab.idle()
        assertEquals(listOf("của tôi", ""), texts)
        assertFalse(now.offers(1, now.lines[1].roles[Role.Finish]!!))
        taken(1)
        assertEquals(listOf("của tôi", ""), texts)
    }

    @Test fun afterTheAppWasClosedTheEndCanStillBeTaken() {
        val seen = "gửi em báo cáo nhé nếu ổn thì gọi sếp"
        val end = arrayOf("Gửi em báo cáo nhé.", "Nếu ổn thì gọi sếp, còn không thì thôi.")
        ended(seen, *end)
        lab = Lab(lab.limits, lab.vault, caution = Caution(whole = true)).also { it.app.restore("a", ViEn, lab.vault.load("a")); it.idle() }
        assertEquals(listOf(seen, ""), texts)
        assertEquals(mapOf(1 to end[1]), now.missing)
        taken(1)
        assertEquals(end.toList(), texts)
    }

    /** Whatever is said, wherever Stop comes and wherever the end is cut. */
    @Test fun theDraftHasTheWholeEndOrWhatWasSeen() {
        var waited = 0; var came = 0
        for (seed in 0 until 600) {
            val random = java.util.Random(seed.toLong())
            // Every word is another one, so that one that is there twice or gone can be told.
            val words = (0 until 6 + random.nextInt(10)).map { if (random.nextInt(12) == 0) "không" else "từ" + "abcdefghijklmnop"[it] }
            val seen = words.take(2 + random.nextInt(words.size - 2)).joinToString(" ")
            val cuts = (listOf(0, words.size) + (0..random.nextInt(3)).map { 1 + random.nextInt(words.size - 1) }).distinct().sorted()
            val end = cuts.zipWithNext { a, b -> words.subList(a, b).joinToString(" ") }
            ended(seen, *end.toTypedArray())
            val split = cuts[1] < seen.split(" ").size
            val draft = texts.filter { it.isNotEmpty() }.joinToString(" ")
            val note = "$seed: $seen | $end -> $texts"
            assertTrue(note, draft.startsWith(seen))
            if (split) { assertTrue(note, texts == end || texts == listOf(seen) + end.drop(1).map { "" }); if (texts == end) came++ else waited++ }
            assertEquals(note, texts == end, now.missing.isEmpty() && now.rest == Rest.Nothing)
            now.missing.keys.lastOrNull()?.let { last -> now.missing.keys.toList().forEach { if (it in now.missing) taken(it) }; assertEquals(note, end, texts); assertTrue(note, last < texts.size) }
        }
        assertTrue("$waited waited, $came came in", waited > 50 && came > 50)
    }

    @Test fun theMeasuringAppKeepsItsRule() {
        ended("gửi em báo cáo nhé nếu ổn thì gọi sếp", "Gửi em báo cáo nhé.", "Nếu ổn thì gọi sếp, còn không thì thôi.", whole = false)
        assertEquals(listOf("Gửi em báo cáo nhé.", ""), texts)
    }
}
