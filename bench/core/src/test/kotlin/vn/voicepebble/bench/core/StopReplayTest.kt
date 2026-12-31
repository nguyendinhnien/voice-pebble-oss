package vn.voicepebble.bench.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * What the end of the live pass does to words that were on screen when the audio ended. The engine's output is real, from
 * the host. Pressing Stop is simulated: a recording ran out, or a script cut it at a third, at 60 and at 85 percent.
 */
class StopReplayTest {
    private class Clip(val name: String, val cut: Boolean, val seen: String, val finish: String, val gold: String?) { val lang get() = name.substringBefore('-') }

    private val all = javaClass.getResource("/replay-stop.jsonl")!!.readText().lines().filter { it.isNotBlank() }.map(::JSONObject)
    private val clips = all.filter { !it.isNull("seen") }.map { row ->
        fun words(event: AsrEvent) = when (event) { is AsrEvent.Commit -> event.words; is AsrEvent.Partial -> event.words; is AsrEvent.Turn -> emptyList() }
        assertTrue("no reference is null and never an empty text", row.isNull("gold") || row.getString("gold").isNotBlank())
        Clip(row.getString("clip"), row.getString("kind").startsWith("cắt"), words(asrEvents("[${row.getJSONObject("seen")}]").single()).sentence(),
            asrEvents(row.getJSONArray("finish").toString()).flatMap(::words).sentence(), if (row.isNull("gold")) null else row.getString("gold"))
    }

    private fun after(clip: Clip, caution: Caution): Line {
        val lab = Lab(caution = caution)
        lab.app.begin("a", if (clip.lang == "vi") Direction.ViEn else Direction.EnVi)
        lab.speak(0, clip.seen); lab.app.stop()
        lab.app.finish(0, clip.finish); lab.app.ended(); lab.idle()
        return lab.line()
    }

    /** Errors against the part of the reference that fits best, because a cut recording has only some of it. */
    private fun errors(gold: String, text: String): Int {
        val (a, b) = words(gold).map { it.bare } to words(text).map { it.bare }
        return (0..a.size).minOf { from -> // Free start, free end: the last row of the table.
            var row = IntArray(b.size + 1) { it }
            var best = row[b.size]
            for (i in from until a.size) {
                val next = IntArray(b.size + 1); next[0] = i - from + 1
                for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
                row = next; best = minOf(best, row[b.size])
            }
            best
        }
    }

    private class Count {
        var recordings = 0; var same = 0; var added = 0; var changed = 0
        var better = 0; var equal = 0; var worse = 0; var unknown = 0
        val held = sortedMapOf<String, Int>()
        var heldBetter = 0; var heldEqual = 0; var heldWorse = 0; var heldUnknown = 0; var heldTail = 0; var tailWords = 0
        fun row() = listOf(recordings, same, added, changed)
        fun all() = listOf(better, equal, worse, unknown)
        fun kept() = listOf(heldBetter, heldEqual, heldWorse, heldUnknown)
        override fun toString() = "$recordings: same $same, only added $added, changed $changed (finish better $better, equal $equal, worse $worse, no reference $unknown)" +
            "\n  held back ${held.values.sum()} $held (finish better $heldBetter, equal $heldEqual, worse $heldWorse, no reference $heldUnknown), with new words behind $heldTail ($tailWords words)"
    }
    private val notes = ArrayList<String>()
    /** Better, equal, worse, no reference, of the texts the strict rule kept: with a real name in the changed place, without one. */
    private val names = javaClass.getResource("/replay-stop-names.tsv")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { it.substringBefore('\t') to it.substringAfter('\t').isNotBlank() }
    private val named = linkedMapOf(true to IntArray(4), false to IntArray(4))
    private val cells = sortedMapOf<String, Cells>()
    /** Kept away by the decided rule, and what the reference says. */
    private val decided = LinkedHashMap<String, Kept?>()

    private fun count(clips: List<Clip>) = Count().apply {
        for (clip in clips) {
            recordings++
            val parts = difference(clip.seen, clip.finish)
            assertEquals("without a rule", clip.finish, after(clip, Caution(finish = Ask.Never)).text)
            after(clip, Caution()).let { line ->
                if (line.text != clip.finish) {
                    assertEquals("whole or not at all", clip.seen to clip.finish, line.text to line.suggestion!!.text)
                    decided[clip.name] = clip.gold?.let { kept(it, clip.seen, clip.finish) }
                }
            }
            val line = after(clip, Caution(finish = Ask.Risk))
            if (!parts.replaced) {
                if (parts.any { it.kind == Kind.Append }) added++ else same++
                assertEquals("nothing seen is touched", clip.finish, line.text)
                continue
            }
            changed++
            val tail = parts.filter { it.kind == Kind.Append }
            // New words behind are no change, so both texts are judged on the words that were on screen.
            val now = clip.finish.substring(0, tail.firstOrNull()?.afterStart ?: clip.finish.length)
            val delta = clip.gold?.let { errors(it, now) - errors(it, clip.seen) }
            when { delta == null -> unknown++; delta < 0 -> better++; delta == 0 -> equal++; else -> worse++ }
            val kept = line.text == clip.seen
            cells.getOrPut(clip.lang) { Cells() }.add(clip.seen, clip.finish, added = false, name = names[clip.name] == true, reference = clip.gold != null, why = doubts(clip.seen, clip.finish, Role.Finish))
            assertEquals("kept exactly when there is a reason", kept, risks(clip.seen, clip.finish, added = false).isNotEmpty())
            if (kept) {
                held.merge(line.doubts.joinToString("+"), 1, Int::plus)
                when { delta == null -> heldUnknown++; delta < 0 -> heldBetter++; delta == 0 -> heldEqual++; else -> heldWorse++ }
                named[names.getValue(clip.name)]!![when { delta == null -> 3; delta < 0 -> 0; delta == 0 -> 1; else -> 2 }]++
                if (tail.isNotEmpty()) { heldTail++; tailWords += tail.sumOf { words(it.after).size } }
                assertEquals(clip.finish, line.suggestion!!.text)
            } else assertEquals(clip.finish, line.text)
            Pairs.add(clip.lang, "finish", clip.name, if (kept) line.doubts.joinToString("+") else "", clip.seen, clip.finish, clip.gold)
            notes += "${clip.name} ${if (kept) "KEPT ${line.doubts}" else "REPLACED"} ${delta ?: "?"} | ${clip.seen} > ${clip.finish} | ${clip.gold}"
        }
    }

    @Test fun whatFinishDoesToWordsAlreadySeen() {
        val counts = clips.groupBy { "${it.lang} ${if (it.cut) "cut" else "whole"}" }.mapValues { count(it.value) }
        if (System.getProperty("notes") != null) { cells.forEach { (lang, cell) -> println("CELLS finish $lang\n$cell") }; counts.forEach { (key, count) -> println("$key $count") }; notes.forEach(::println) }
        assertEquals("ended inside a segment", 223 to 177, all.size to clips.size)
        fun rows(value: Count.() -> List<Int>) = listOf("vi cut", "vi whole", "en cut", "en whole").map { counts[it]!!.value() }
        assertEquals("recordings, same, only added, changed", listOf(listOf(39, 10, 7, 22), listOf(29, 15, 1, 13), listOf(92, 11, 27, 54), listOf(17, 13, 1, 3)), rows { row() })
        assertEquals("changed words: finish better, equal, worse, no reference", listOf(listOf(18, 4, 0, 0), listOf(6, 0, 1, 6), listOf(41, 9, 4, 0), listOf(2, 0, 0, 1)), rows { all() })
        assertEquals("of those the strict rule would keep", listOf(listOf(7, 2, 0, 0), listOf(2, 0, 0, 0), listOf(7, 3, 1, 0), listOf(2, 0, 0, 0)), rows { kept() })
        assertEquals("the decided rule keeps one of 177: \"là\" became \"là không biết\", read was \"là không thể\". So the negation was right.", mapOf("vi-1764-85" to Kept(needless = true, exact = false)), decided)
        assertEquals("why the strict rule keeps them", mapOf("Name" to 20, "Number" to 1, "Number+Name" to 2, "Negation+Name" to 1), counts.values.flatMap { it.held.entries }.groupingBy { it.key }.fold(0) { sum, entry -> sum + entry.value })
        assertEquals("a real name, labelled by hand", listOf(9, 3, 0, 0), named[true]!!.toList())
        assertEquals("only a capital or a number", listOf(9, 2, 1, 0), named[false]!!.toList())
        assertEquals("each changed text in one cell, with those that have no reference", mapOf(
            "en" to mapOf("không nhóm nào" to (44 to 1), "số" to (1 to 0), "tên thật" to (5 to 0), "viết hoa khác" to (4 to 0), "viết hoa đầu câu" to (3 to 0)),
            "vi" to mapOf("không nhóm nào" to (24 to 6), "số + tên thật" to (1 to 0), "phủ định + tên thật" to (1 to 0), "số + viết hoa đầu câu" to (1 to 0), "tên thật" to (5 to 0), "viết hoa đầu câu" to (3 to 0)),
        ), cells.mapValues { it.value.rows() })
        assertEquals("every label is used", names.size, named.values.sumOf { it.sum() })
        assertEquals("kept texts whose new words behind are not on screen either", 15 to 25, counts.values.sumOf { it.heldTail } to counts.values.sumOf { it.tailWords })
    }
}
