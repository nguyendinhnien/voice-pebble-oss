package vn.voicepebble.bench.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * What the real engine wrote on the host, both passes, from the pinned TinyASR. The recordings are public clips, some
 * joined or cut by a script. Sources: src/test/resources/README.md. This checks the placing of words, not the speed.
 */
class ReplayTest {
    private class Clip(val name: String, val kind: String, val live: List<Span>, val second: List<Spoken>, val pieces: Int, val gold: String?, val parts: List<LongRange>) {
        val lang get() = name.substringBefore('-')
    }

    private fun read(text: String) = text.lines().filter { it.isNotBlank() }.map { line ->
        val row = JSONObject(line)
        val live = asrEvents(row.getJSONArray("live").toString()).filterIsInstance<AsrEvent.Commit>().map { it.words }.filter { it.isNotEmpty() }
        val second = row.getJSONArray("second").let { all -> List(all.length()) { asrPiece(all.getJSONArray(it).toString()) } }
        val parts = row.optJSONArray("parts")?.let { all -> List(all.length()) { i -> all.getJSONArray(i).let { it.getLong(0)..it.getLong(1) } } }.orEmpty()
        Clip(row.getString("clip"), row.optString("kind", "nối câu"), live.mapIndexed { i, words -> Span(i, words.sentence(), words.first().from, words.last().to) },
            second.flatten(), second.size, if (row.isNull("gold")) null else row.getString("gold"), parts)
    }
    private fun resource(name: String) = read(javaClass.getResource("/$name")!!.readText())
    private val clips = resource("replay-en.jsonl")
    private fun clip(name: String) = clips.single { it.name == name }
    private fun Clip.aligned() = align(live, second)

    @Test fun theSecondPassCutsElsewhere() =
        assertEquals(listOf(5 to 2, 5 to 2, 4 to 2, 6 to 6, 5 to 3), clips.map { it.live.size to it.pieces })

    /** One sentence of the second pass covers four live segments. Each word goes back to where it was spoken. */
    @Test fun oneSentenceGoesBackToFourSegments() = clip("en-g1000").aligned().let {
        assertEquals(listOf("Death penalty.", "Lunch Lady", "Fountain Pen.", "Happy New Year!", "Mary Widow! If it bleeds, it leads..."), it.certain.values.toList())
        assertTrue(it.doubtful.isEmpty())
    }

    @Test fun aWordTheTwoPassesHeardDifferentlyIsOnlyASuggestion() {
        val far = clip("en-g3500").aligned()
        assertEquals(setOf(0, 1, 2, 3, 5), far.certain.keys)
        assertEquals(listOf(Suggestion(listOf(4), "Marywoodow.", setOf(Doubt.Unlike))), far.doubtful)
    }

    /** Words of the reference that one text has and the other lacks. Two spellings of a number are different words here. */
    private class Content {
        var segments = 0; var better = 0; var equal = 0; var worse = 0; var unknown = 0
        val won = sortedMapOf<String, Int>()
        val lost = sortedMapOf<String, Int>()
        override fun toString() = "$segments (fewer errors $better, as many $equal, MORE $worse, no reference $unknown; words wrong to right $won, right to wrong $lost)"
    }

    /** Counts for the report. Placing and content are different questions, so they are counted apart. */
    private class Tally {
        var clips = 0; var segments = 0; var certain = 0; var same = 0; var misplaced = 0
        val applied = Content()
        val risky = sortedMapOf<String, Content>()
        val doubtful = sortedMapOf<String, Int>()
        val notes = ArrayList<String>()
        val cells = Cells()
        var unlabelled = 0
        override fun toString() = "clips $clips, segments $segments, placed for certain $certain, words in the wrong part $misplaced\n" +
            "  same words $same\n  changed on screen $applied\n" + risky.entries.joinToString("") { "  only compared, ${it.key}: ${it.value}\n" } +
            "  not placed: $doubtful"
    }

    private fun tally(clips: List<Clip>, into: Tally = Tally()): Tally {
        for (clip in clips) {
            val result = clip.aligned()
            val pieces = result.certain.toList() + result.doubtful.map { (it.segments.firstOrNull() ?: 0) to it.text }
            assertEquals("${clip.name}: no word lost or doubled", clip.second.sentence(), pieces.sortedBy { it.first }.map { it.second }.filter { it.isNotEmpty() }.joinToString(" "))
            into.clips++; into.segments += clip.live.size; into.certain += result.certain.size
            for (doubt in result.doubtful) {
                into.doubtful.merge(doubt.why.joinToString("+"), maxOf(1, doubt.segments.size), Int::plus)
                into.notes += "${clip.name} NOT PLACED ${doubt.why} | ${doubt.segments.joinToString(" / ") { clip.live[it].text }} > ${doubt.text}"
            }
            val live = clip.live.map { it.text }
            for ((segment, text) in result.certain) {
                val before = live[segment]
                if (spokenWords(before).map { it.bare } == spokenWords(text).map { it.bare }) { into.same++; continue }
                val risky = risks(before, text)
                val content = if (risky.isEmpty()) into.applied else into.risky.getOrPut(risky.joinToString("+")) { Content() }
                content.segments++
                val label = if (risky.isEmpty()) "ON SCREEN" else "COMPARE $risky"
                into.cells.add(before, text, added = true, name = risky.isNotEmpty() && names[before to text].also { if (it == null) into.unlabelled++ } == true, reference = clip.gold != null)
                Pairs.add(clip.lang, "second", clip.name, risky.joinToString("+"), before, text, clip.gold)
                if (clip.gold == null) { content.unknown++; into.notes += "${clip.name} $label ? | $before > $text"; continue }
                val after = live.toMutableList().also { it[segment] = text }
                val (was, now) = live.joinToString(" ") to after.joinToString(" ")
                val delta = judge(clip.gold, was, now).let { it.errorsAfter - it.errorsBefore }
                if (delta < 0) content.better++ else if (delta == 0) content.equal++ else content.worse++
                val shift = shift(clip.gold, was, now)
                for ((kind, count) in shift.won) content.won.merge(kind?.name ?: "Other", count, Int::plus)
                for ((kind, count) in shift.lost) content.lost.merge(kind?.name ?: "Other", count, Int::plus)
                into.notes += "${clip.name} $label $delta | $before > $text"
            }
            into.misplaced += misplaced(clip)
        }
        return into
    }
    /** Set by a person: is there a real name of the sentence in the place that changed? Only for texts the old rule kept. */
    private val names by lazy { javaClass.getResource("/replay-second-names.tsv")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { line -> line.split("\t").let { (it[0] to it[1]) to it[2].isNotBlank() } } }
    private fun spokenWords(text: String) = words(text).filter { it.bare.any(Char::isLetterOrDigit) }

    /** The script that joined the clips knows which part a sound belongs to. Only certain segments inside one part count. */
    private fun misplaced(clip: Clip): Int {
        fun part(at: Long) = clip.parts.indexOfFirst { at in it }
        val spans = clip.live
        val cuts = spans.zipWithNext { a, b -> (a.to + b.from) / 2 }
        val certain = clip.aligned().certain.keys
        return clip.second.count { word ->
            val middle = (word.from + word.to) / 2
            val segment = cuts.count { it <= middle }
            val home = part((spans[segment].from + spans[segment].to) / 2)
            segment in certain && part(spans[segment].from) == part(spans[segment].to) && part(middle) >= 0 && home >= 0 && part(middle) != home
        }
    }

    /**
     * The numbers in FEEL-ANSWERS.md, question 2. With -Dnotes every changed segment is printed, to be read by a person.
     * The same sentence comes back in several recordings, so the last number counts different sentences.
     */
    @Test fun realRecordingsInNumbers() {
        val more = resource("replay-ab.jsonl") + resource("replay-fleurs.jsonl")
        assertEquals(103, more.size)
        val vi = tally(more.filter { it.lang == "vi" })
        val en = tally(more.filter { it.lang == "en" })
        if (System.getProperty("notes") != null) {
            for ((key, group) in more.groupBy { "${it.lang} ${it.kind}" }) println("$key: ${tally(group)}")
            println("CELLS second vi\n${vi.cells}\nCELLS second en\n${en.cells}"); println("ALL vi: $vi\nALL en: $en"); (vi.notes + en.notes).forEach(::println)
        }
        assertEquals(listOf(56, 56, 0), listOf(vi.segments, vi.certain, vi.misplaced))
        assertEquals(listOf(103, 96, 0), listOf(en.segments, en.certain, en.misplaced))
        assertEquals("same words", 39 to 66, vi.same to en.same)
        assertEquals("every text the old rule kept has a label by hand", 0, vi.unlabelled + en.unlabelled)
        assertEquals("each changed text in one cell, with those that have no reference", mapOf("không nhóm nào" to (9 to 5), "số + tên thật" to (1 to 0), "tên thật" to (2 to 1),
            "viết hoa khác" to (5 to 0)), vi.cells.rows())
        assertEquals(mapOf("không nhóm nào" to (8 to 1), "số + viết hoa đầu câu" to (1 to 0), "tên thật" to (8 to 2), "viết hoa khác" to (2 to 0), "viết hoa đầu câu" to (11 to 1)), en.cells.rows())
        assertEquals("real names that only begin a sentence", 2, en.cells.first("tên thật"))
        fun Content.row() = listOf(segments, better, equal, worse, unknown)
        assertEquals("changed on screen", listOf(9, 4, 0, 0, 5) to listOf(8, 1, 2, 4, 1), vi.applied.row() to en.applied.row())
        fun Tally.compared() = risky.values.map { it.row() }.reduce { a, b -> a.zip(b, Int::plus) }
        assertEquals("compared only", listOf(8, 0, 6, 1, 1) to listOf(22, 3, 6, 10, 3), vi.compared() to en.compared())
        assertTrue("no negation, number or name was changed on screen", (vi.applied.lost.keys + en.applied.lost.keys).all { it == "Other" })
        fun sentences(sign: Char) = (vi.notes + en.notes).filter { " ON SCREEN " in it }.map { it.substringAfter(" ON SCREEN ") }
            .filter { note -> note.substringBefore(" |").let { if (it == "?") sign == '?' else if (it == "0") sign == '0' else if (it.startsWith("-")) sign == '-' else sign == '+' } }.map { note -> note.substringAfter("| ") }.distinct().size
        assertEquals("different sentences: better, equal, worse", listOf(2, 2, 3), listOf('-', '0', '+').map(::sentences))
    }

    /**
     * Seven short clips ran four times. Five runs are not among the 103, because their second pass was the same as in an
     * earlier run of the clip, word for word and time for time. They would have added this.
     */
    @Test fun whatTheRepeatedRunsWouldAdd() {
        val rest = resource("replay-repeats.jsonl")
        val known = resource("replay-fleurs.jsonl").map { it.name to it.second }
        assertTrue(rest.all { it.name to it.second in known })
        val extra = tally(rest)
        assertEquals("segments, certain, second pass without a word", listOf(5, 1, 4), listOf(extra.segments, extra.certain, extra.doubtful["Empty"]))
        assertEquals("one more changed segment, and worse", listOf(1, 0, 0, 1, 0), extra.risky.values.single().let { listOf(it.segments, it.better, it.equal, it.worse, it.unknown) })
    }

    @Test fun nothingIsLostInAnyClip() {
        val all = tally(clips)
        assertEquals(25 to 24, all.segments to all.certain)
    }
}
