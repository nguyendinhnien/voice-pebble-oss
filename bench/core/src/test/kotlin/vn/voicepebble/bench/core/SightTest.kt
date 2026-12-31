package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** When the list follows, what counts as seen, and what the log says about a translation nobody could see. */
class SightTest {
    private val follow = Follow()
    private val sight = Sight(follow)
    private val height = 1000

    @Test fun itFollowsUntilAFingerMovesTheList() {
        assertTrue("from the start", follow.on)
        follow.moved(moving = true, atEnd = true)
        assertFalse("the end is still in sight, but the reader is on the way", follow.on)
        follow.moved(moving = true, atEnd = true) // The swing after the finger.
        follow.moved(moving = false, atEnd = false)
        assertEquals("left where the reader put it", listOf(false, false, 1), listOf(follow.on, follow.touching, follow.touches))
        follow.moved(moving = true, atEnd = false); follow.moved(moving = false, atEnd = true)
        assertEquals("brought back to the end", listOf(true, false, 2), listOf(follow.on, follow.touching, follow.touches))
    }

    @Test fun aNewRecordingFollowsAgain() {
        follow.moved(true, false); follow.moved(false, false); follow.clear()
        assertEquals(true to 0, follow.on to follow.touches)
        follow.moved(true, false); follow.clear()
        assertEquals("but not under a finger", listOf(false, true, 1), listOf(follow.on, follow.touching, follow.touches))
        follow.moved(false, true)
        assertTrue(follow.on)
    }

    /** 200 px each: 80 px words, then the translation with [lines] lines of 50 px in a place that is always 110 px high. */
    private fun row(segment: Int, top: Int, ready: Boolean, version: Int = 1, lines: Int = 1) =
        Spot(segment, version, ready, top, top + 200, Block(top + 5, top + 85, 2), Block(top + 85, top + 85 + 50 * lines, lines))
    private fun line(segment: Int, ready: Boolean, version: Int = 1) =
        Line(segment, Direction.ViEn, listOf(Reading(version, "chữ $segment", if (ready) Target("words $segment") else null)), shown = version, issued = version)
    private var now = 0L
    private fun look(ready: Set<Int>, vararg rows: Spot, all: Int = 9) = sight.look(++now * 1_000_000, height, rows.toList(), (0..all).map { line(it, it in ready) })
    private fun log() = JSONObject(sight.json(0).toString())
    private fun looks() = log().getJSONArray("looks").let { a -> List(a.length()) { a.getJSONObject(it) } }

    @Test fun onlyWhatIsInsideTheListIsSeen() {
        fun drawn(top: Int, ready: Boolean = true) = Sight(Follow()).look(0, height, listOf(row(0, top, ready)), listOf(line(0, ready))).fresh.singleOrNull()
        assertEquals("all of it", Drawn(0, 1, 1), drawn(0))
        assertEquals("no translation yet", Drawn(0, 1, null), drawn(0, ready = false))
        assertEquals("one line of pixels of the translation", Drawn(0, 1, 1), drawn(height - 86))
        assertEquals("the words alone", Drawn(0, 1, null), drawn(height - 85))
        assertEquals("the upper edge of the words", null, drawn(height - 5))
        assertEquals("the words are above the list, the translation is not", Drawn(0, 1, 1, words = false), drawn(-85))
        assertEquals("only the free room under the translation is inside", null, drawn(-135))
    }

    @Test fun wordsThatCannotBeSeenGetNoFrame() {
        val recorder = Recorder("s")
        recorder.presented(listOf(Drawn(0, 1, 1, words = false)), 5)
        assertEquals(null to 5L, recorder.rows[0 to 1]!!.let { it.sourceFrame to it.frame })
        recorder.presented(listOf(Drawn(0, 1, 1)), 9)
        assertEquals(9L to 5L, recorder.rows[0 to 1]!!.let { it.sourceFrame to it.frame })
    }

    /** The case of run 003: the words are the last thing on the screen and the translation comes in below the edge. */
    @Test fun aTranslationBelowTheEdgeIsNamedUntilItIsSeen() {
        assertEquals(listOf(Drawn(2, 1, 1), Drawn(3, 1, null)), look(setOf(2), row(2, 720, true), row(3, 920, false)).fresh)
        val out = look(setOf(2, 3), row(2, 720, true), row(3, 920, true))
        assertEquals("nothing new to see, and the log says so", emptyList<Drawn>() to listOf(3), out.fresh to out.hidden)
        look(setOf(2, 3), row(2, 720, true), row(3, 920, true)) // Nothing changed, so not logged again.
        val seen = look(setOf(2, 3), row(2, 600, true), row(3, 800, true))
        assertEquals(listOf(Drawn(3, 1, 1)) to emptyList<Int>(), seen.fresh to seen.hidden)
        seen.presented = 5_000_000
        val away = look(setOf(2, 3), row(4, 0, false))
        assertEquals("seen once, so it may leave", emptyList<Int>(), away.hidden)
        assertEquals(listOf("[]", "[3]", "[]"), looks().map { it.getJSONArray("hidden").toString() })
        assertEquals(listOf(1000L, 2000L, 4000L), looks().map { it.getLong("drawUs") })
        assertEquals(listOf(JSONObject.NULL, JSONObject.NULL, 5000), looks().map { it.get("presentUs") })
        assertEquals("one frame was drawn without it, and that stays true", setOf(3 to 1), sight.missed)
        val columns = log().getJSONArray("columns").let { a -> List(a.length()) { a.getString(it) } }
        val row = looks()[1].getJSONArray("rows").getJSONArray(1)
        assertEquals(mapOf("segment" to 3, "version" to 1, "ready" to 1, "top" to 920, "bottom" to 1120, "sourceTop" to 925, "sourceBottom" to 1005, "sourceLines" to 2, "targetTop" to 1005, "targetBottom" to 1055, "targetLines" to 1),
            columns.withIndex().associate { (i, name) -> name to row.getInt(i) })
    }

    /** One that has no view at all, because it lies far below. And another text of the same segment has to be seen again. */
    @Test fun aTranslationWithoutARowIsHiddenToo() {
        assertEquals(listOf(7, 8), look(setOf(0, 7, 8), row(0, 0, true)).hidden)
        assertEquals(listOf(0), sight.look(++now, height, emptyList(), listOf(line(0, true, version = 2))).hidden)
        assertEquals("which text of which segment, also those that are gone", setOf(7 to 1, 8 to 1, 0 to 2), sight.missed)
        sight.clear()
        assertEquals("nothing is left of the last recording", emptySet<Pair<Int, Int>>(), sight.missed)
        assertEquals("a new recording counts its segments again", listOf(0), sight.look(++now, height, emptyList(), listOf(line(0, true))).hidden)
        assertEquals(1, looks().size)
    }

    @Test fun theLogTellsWhereTheListWas() {
        look(emptySet(), row(0, 0, false))
        follow.moved(true, false); look(emptySet(), row(0, 0, false)); look(emptySet(), row(0, -20, false))
        follow.moved(false, false); look(emptySet(), row(0, -40, false))
        sight.look(++now, 700, listOf(row(0, -40, false)), emptyList())
        assertEquals(listOf(listOf(true, false, 0, 1000), listOf(false, true, 1, 1000), listOf(false, false, 1, 1000), listOf(false, false, 1, 700)),
            looks().map { l -> listOf("following", "touching", "touches", "height").map { l.get(it) } })
        assertEquals(1, log().getInt("touches"))
    }

    /** Whatever is on screen: names of the log, numbers, true, false and null. */
    @Test fun theLogHasNoWordsAndAnEnd() {
        val small = Sight(follow, limit = 3)
        for (i in 0..4) small.look(i * 1000L, height, listOf(row(i, 0, true)), listOf(line(i, true)))
        val out = JSONObject(small.json(0).toString())
        assertEquals(3 to 2, out.getJSONArray("looks").length() to out.getInt("dropped"))
        fun words(value: Any?): List<String> = when (value) {
            is JSONObject -> value.keys().asSequence().toList().flatMap { words(value.get(it as String)) }
            is JSONArray -> List(value.length()) { value.get(it) }.flatMap(::words)
            is String -> listOf(value)
            else -> emptyList()
        }
        assertEquals("only the names of the columns", 11, words(out).size)
        assertFalse(listOf("chữ", "words").any { it in out.toString() })
    }
}
