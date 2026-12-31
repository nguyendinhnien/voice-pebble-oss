package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** Second pass against live segments. Times are invented, 300 ms a word unless a test says otherwise. */
class AlignTest {
    /** Words one after another from [at]. */
    private fun say(text: String, at: Long, each: Long = 300) = text.split(" ").mapIndexed { i, w -> Spoken(w, at + i * each, at + (i + 1) * each) }
    private fun live(segment: Int, text: String, at: Long): Span = say(text, at).let { Span(segment, text, it.first().from, it.last().to) }

    private val first = live(0, "Mai gửi bản thử.", 0)        // 0 to 1200
    private val next = live(1, "Chiều họp với khách.", 3000)  // 3000 to 4200

    @Test fun samePiecesAreCertain() {
        val result = align(listOf(first, next), say("Mai gửi bản thử.", 40) + say("Chiều họp với khách hàng.", 2950))
        assertEquals(mapOf(0 to "Mai gửi bản thử.", 1 to "Chiều họp với khách hàng."), result.certain)
        assertTrue(result.doubtful.isEmpty())
    }

    /** The second pass wrote one sentence over a pause that ended a segment live. */
    @Test fun twoSegmentsMergedInOneSentence() {
        val result = align(listOf(first, next), say("Mai gửi bản thử,", 0) + say("chiều họp với khách.", 3000))
        assertEquals("every word went back to its own segment", mapOf(0 to "Mai gửi bản thử,", 1 to "chiều họp với khách."), result.certain)
        assertTrue(result.doubtful.isEmpty())
    }

    @Test fun oneSegmentSplitInTwoSentences() {
        val one = live(4, "Mai gửi bản thử chiều họp", 0)
        val result = align(listOf(one), say("Mai gửi bản thử.", 0) + say("Chiều họp.", 1200))
        assertEquals(mapOf(4 to "Mai gửi bản thử. Chiều họp."), result.certain)
    }

    /** Two segments without a pause, cut 300 ms apart by the two passes. */
    @Test fun shiftedCutIsOnlyASuggestion() {
        val a = live(0, "Mai gửi bản", 0)
        val b = live(1, "thử cho khách", 900)
        val late = align(listOf(a, b), say("Mai gửi bản thử cho khách", 300))
        assertTrue(late.certain.isEmpty())
        assertEquals(listOf(Suggestion(listOf(0, 1), "Mai gửi bản thử cho khách", setOf(Doubt.Crosses))), late.doubtful)
        val small = align(listOf(a, b), say("Mai gửi bản thử cho khách", 80))
        assertEquals("a shift below the limit does not matter", mapOf(0 to "Mai gửi bản", 1 to "thử cho khách"), small.certain)
    }

    /**
     * More than 20 s without a full stop: the live pass cuts in the middle of a sentence, the second pass does not. Nothing
     * separates the two segments, so everything depends on how far apart the passes time the same word. Invented times,
     * because no recording at hand was cut this way.
     */
    @Test fun aSentenceCutAfterTwentySeconds() {
        for (words in listOf("và chúng ta sẽ còn phải làm rất nhiều việc nữa thì mới có thể", "and then we will still have to do a lot more before we can")) {
            val text = List(6) { words }.joinToString(" ")
            val all = say(text, 0)
            val cut = all.indexOfFirst { it.from >= 20_100 }
            assertTrue(all.last().to > 22_000)
            val parts = listOf(all.subList(0, cut), all.subList(cut, all.size))
            val spans = parts.mapIndexed { i, p -> Span(i, p.sentence(), p.first().from, p.last().to) }
            for (skew in listOf(-100L, -40, 0, 40, 100)) assertEquals("$skew ms apart", mapOf(0 to parts[0].sentence(), 1 to parts[1].sentence()),
                align(spans, all.map { it.copy(from = it.from + skew, to = it.to + skew) }).certain)
            for (skew in listOf(-260L, 260)) align(spans, all.map { it.copy(from = it.from + skew, to = it.to + skew) }).let {
                assertTrue("$skew ms apart", it.certain.isEmpty())
                assertEquals("one suggestion for both, with every word", listOf(0, 1) to text, it.doubtful.single().run { segments to this.text })
            }
        }
    }

    @Test fun wordAcrossTheCutIsOnlyASuggestion() {
        val a = live(0, "Mai gửi", 0)
        val b = live(1, "cho khách", 700)
        val result = align(listOf(a, b), listOf(Spoken("Mai", 0, 300), Spoken("gửicho", 300, 1000), Spoken("khách", 1000, 1300)))
        assertTrue(result.certain.isEmpty())
        assertTrue(Doubt.Straddles in result.doubtful.single().why)
        assertEquals(listOf(0, 1), result.doubtful.single().segments)
    }

    /** The second pass lost the first segment. Its words stay, and the next segment is not shifted into its place. */
    @Test fun lostFirstSegmentKeepsItsWords() {
        val result = align(listOf(first, next), say("Chiều họp với khách.", 3000))
        assertEquals(mapOf(1 to "Chiều họp với khách."), result.certain)
        assertEquals(listOf(Suggestion(listOf(0), "", setOf(Doubt.Empty))), result.doubtful)
    }

    @Test fun lostHeadOfASegment() {
        val result = align(listOf(first), say("gửi bản thử.", 300))
        assertEquals("most words agree, so it applies and is then marked", mapOf(0 to "gửi bản thử."), result.certain)
        assertEquals(Doubt.Unlike, align(listOf(first), say("thử.", 900)).doubtful.single().why.single())
    }

    @Test fun speechTheLivePassMissedIsNotGluedToANeighbour() {
        val result = align(listOf(first, next), say("Mai gửi bản thử.", 0) + say("Chiều họp với khách.", 3000) + say("Còn nữa.", 6000))
        assertEquals(setOf(0), result.certain.keys)
        assertEquals(setOf(Doubt.Outside), result.doubtful.single().why)
        assertEquals("Chiều họp với khách. Còn nữa.", result.doubtful.single().text)
    }

    @Test fun differentWordsAreOnlyASuggestion() {
        val result = align(listOf(first, next), say("trời hôm nay đẹp", 0) + say("Chiều họp với khách.", 3000))
        assertEquals(setOf(1), result.certain.keys)
        assertEquals(setOf(Doubt.Unlike), result.doubtful.single().why)
    }

    @Test fun nothingLiveOrNothingSecond() {
        assertEquals(Alignment(emptyMap(), emptyList()), align(emptyList(), emptyList()))
        assertEquals("có tiếng", align(emptyList(), say("có tiếng", 0)).doubtful.single().text)
        assertEquals(setOf(Doubt.Empty), align(listOf(first), emptyList()).doubtful.single().why)
    }

    @Test fun joinedPiecesHaveNoSpace() = assertEquals("ab c", listOf(Spoken("a", 0, 1), Spoken("b", 1, 2, join = true), Spoken("c", 2, 3)).sentence())

    /** Whatever the second pass writes: no word is lost, none appears twice, none changes its place in the order. */
    @Test fun everyWordStaysExactlyOnce() {
        val random = Random(5)
        var certain = 0
        repeat(5000) {
            var at = 0L
            val spoken = ArrayList<Spoken>()
            val live = List(random.nextInt(5)) { segment ->
                at += random.nextInt(2000)
                val words = List(1 + random.nextInt(5)) { Spoken("${"abcdefg"[random.nextInt(7)]}", at, at + 100 + random.nextInt(400)).also { w -> at = w.to } }
                spoken += words
                Span(segment, words.sentence(), words.first().from, words.last().to)
            }
            var last = 0L
            val second = spoken.filter { random.nextInt(8) > 0 }.map {
                val from = maxOf(last, it.from + random.nextInt(300) - 150)
                last = maxOf(from + 40, it.to + random.nextInt(300) - 150)
                Spoken(if (random.nextInt(6) == 0) "x" else it.text, from, last)
            }
            val result = align(live, second)
            val pieces = result.certain.map { (segment, text) -> segment to text } + result.doubtful.map { (it.segments.firstOrNull() ?: 0) to it.text }
            assertEquals(second.sentence(), pieces.sortedBy { it.first }.map { it.second }.filter { it.isNotEmpty() }.joinToString(" "))
            assertEquals("every segment is decided once", live.map { it.segment }, (result.certain.keys + result.doubtful.flatMap { it.segments }).sorted())
            certain += result.certain.size
        }
        assertTrue("$certain", certain > 2000)
    }
}
