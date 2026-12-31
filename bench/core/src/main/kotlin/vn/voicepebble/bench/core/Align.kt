package vn.voicepebble.bench.core

/** A word as the recognizer gives it, in milliseconds from the start of the recording. [join]: no space before it. */
data class Spoken(val text: String, val from: Long, val to: Long, val join: Boolean = false)

fun List<Spoken>.sentence(): String {
    val text = StringBuilder()
    for (word in this) {
        if (text.isNotEmpty() && !word.join) text.append(' ')
        text.append(word.text)
    }
    return text.toString()
}

/** A closed live segment: its number, its words as the live pass wrote them, and where they were spoken. */
data class Span(val segment: Int, val text: String, val from: Long, val to: Long)

/** Why a piece of the second pass is not put on screen by itself. */
enum class Doubt {
    /** A word of the second pass lies across the cut between two segments. */
    Straddles,
    /** A word both passes agree on belongs to one segment in one pass and to another in the other. */
    Crosses,
    /** The live pass had words here, the second pass has none. */
    Empty,
    /** Fewer than half of the words agree. */
    Unlike,
    /** The second pass heard speech too far from this segment. */
    Outside,
    /** The live pass did not say when a segment was spoken. */
    Unplaced,
    /** The end of the live pass is what was seen without its beginning. */
    Lost,
    /** The person has touched the draft. */
    Held,
    /** Placed for certain, but the change touches a negation. */
    Negation,
    /** A digit or a number in words. */
    Number,
    /** A word with a capital, perhaps a name. */
    Name,
}

data class Suggestion(val segments: List<Int>, val text: String, val why: Set<Doubt>)

/** [certain] belongs to its segment. Whether it may replace the text there is decided in [Line.machine]. [doubtful] is only for the comparison. Together they hold every word. */
data class Alignment(val certain: Map<Int, String>, val doubtful: List<Suggestion>)

/** All to be measured. [skew]: two passes time the same word this far apart. [reach]: speech the live pass may have missed. */
data class Tolerance(val skew: Long = 120, val reach: Long = 500, val agree: Double = 0.5)

/**
 * Put the words of the second pass back into the live segments. The passes cut sentences by different rules, so whole
 * sentences cannot be matched. Words can, because both passes count time from the start of the same audio.
 *
 * Certain means all of this holds, otherwise the text is a suggestion:
 * 1. no word lies across a cut next to the segment,
 * 2. no word both passes agree on changed its segment,
 * 3. the segment still has words, and at least half of them agree,
 * 4. no word is further than [Tolerance.reach] from what the live pass heard.
 */
fun align(live: List<Span>, second: List<Spoken>, limits: Tolerance = Tolerance()): Alignment {
    val spans = live.sortedBy { it.from }
    if (spans.isEmpty()) return Alignment(emptyMap(), if (second.isEmpty()) emptyList() else listOf(Suggestion(emptyList(), second.sentence(), setOf(Doubt.Outside))))
    val cuts = List(spans.size - 1) { (spans[it].to + spans[it + 1].from) / 2 }
    val home = second.map { word -> cuts.count { it <= (word.from + word.to) / 2 } }
    val why = List(spans.size) { mutableSetOf<Doubt>() }
    val joined = BooleanArray(cuts.size) // The two sides of this cut can only be judged together.

    for (word in second) for ((i, cut) in cuts.withIndex()) if (word.from < cut - limits.skew && word.to > cut + limits.skew) {
        joined[i] = true
        why[i] += Doubt.Straddles; why[i + 1] += Doubt.Straddles
    }
    val old = spans.map { span -> words(span.text).map { it.bare } }
    val new = List(spans.size) { i -> second.filterIndexed { at, _ -> home[at] == i } }
    // Of all ways to match the most words, the one that moves the fewest is taken. Words that repeat are no reason to doubt.
    for (i in cuts.indices) {
        val (a, b) = old[i] to new[i].map { bare(it.text) }
        val pairs = common(a + old[i + 1], b + new[i + 1].map { bare(it.text) }) { x, y -> (x < a.size) == (y < b.size) }
        if (pairs.any { (x, y) -> (x < a.size) != (y < b.size) }) {
            joined[i] = true
            why[i] += Doubt.Crosses; why[i + 1] += Doubt.Crosses
        }
    }
    for ((i, span) in spans.withIndex()) {
        val mine = new[i]
        if (mine.isEmpty()) { if (old[i].isNotEmpty()) why[i] += Doubt.Empty; continue }
        if (common(old[i], mine.map { bare(it.text) }).size < limits.agree * maxOf(old[i].size, mine.size)) why[i] += Doubt.Unlike
        if (mine.any { it.to < span.from - limits.reach || it.from > span.to + limits.reach }) why[i] += Doubt.Outside
    }

    val certain = LinkedHashMap<Int, String>()
    val doubtful = ArrayList<Suggestion>()
    var start = 0
    for (end in spans.indices) {
        if (end < cuts.size && joined[end]) continue
        val group = start..end
        start = end + 1
        val text = second.filterIndexed { at, _ -> home[at] in group }.sentence()
        val doubts = group.flatMap { why[it] }.toSet()
        if (doubts.isEmpty()) { if (text.isNotEmpty()) certain[spans[end].segment] = text }
        else doubtful += Suggestion(group.map { spans[it].segment }, text, doubts)
    }
    return Alignment(certain, doubtful)
}

/** Longest common subsequence as index pairs, matching as early as possible. [prefer] decides between equally long ones. */
internal fun common(a: List<String>, b: List<String>, prefer: (Int, Int) -> Boolean = { _, _ -> false }): List<Pair<Int, Int>> {
    val best = Array(a.size + 1) { IntArray(b.size + 1) }
    fun pair(i: Int, j: Int) = if (a[i] != b[j]) -1 else best[i + 1][j + 1] + 10_000 + if (prefer(i, j)) 1 else 0
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) best[i][j] = maxOf(pair(i, j), best[i + 1][j], best[i][j + 1])
    val pairs = ArrayList<Pair<Int, Int>>()
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        if (pair(i, j) == best[i][j]) pairs += i++ to j++ else if (best[i + 1][j] >= best[i][j + 1]) i++ else j++
    }
    return pairs
}
