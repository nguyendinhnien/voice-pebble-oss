package vn.voicepebble.bench.core

/** How a later result compares with the text on screen at Stop. Needs a reference, so only fixtures can use it. */
enum class Outcome { Same, Empty, LostHead, RightToWrong, WrongToRight, Other }

/** Counts only. Never carries the texts, so it can be exported next to a case key. */
data class Verdict(val outcome: Outcome, val errorsBefore: Int, val errorsAfter: Int, val formatOnly: Boolean)

/**
 * Checked in the order of [Outcome]. LostHead means the later text is the text at Stop minus its first words and is
 * further from the reference. Everything that fits no class is Other, described by the two error counts.
 */
fun judge(reference: String, atStop: String, later: String): Verdict {
    val gold = words(reference).map { it.bare }
    val old = words(atStop).map { it.bare }
    val new = words(later).map { it.bare }
    val before = edits(gold, old)
    val after = edits(gold, new)
    val lost = old.size - new.size
    val outcome = when {
        old == new -> Outcome.Same
        new.isEmpty() -> Outcome.Empty
        lost > 0 && old.drop(lost) == new && after > before -> Outcome.LostHead
        before == 0 -> Outcome.RightToWrong
        after == 0 -> Outcome.WrongToRight
        else -> Outcome.Other
    }
    return Verdict(outcome, before, after, outcome == Outcome.Same && atStop.trim().nfc() != later.trim().nfc())
}

/**
 * Words of the reference that only the later or only the earlier text has, by what they are: a negation, a number, a word
 * with a capital, or null for any other. A number written in another way counts as a different word.
 */
data class Shift(val won: Map<Doubt?, Int>, val lost: Map<Doubt?, Int>)

fun shift(reference: String, before: String, after: String): Shift {
    val gold = words(reference).filter { word -> word.bare.any { it.isLetterOrDigit() } }
    fun found(text: String) = common(gold.map { it.bare }, words(text).map { it.bare }).map { it.first }.toSet()
    fun count(at: Set<Int>) = at.groupingBy { risks("", gold[it].raw).firstOrNull() }.eachCount()
    val (old, new) = found(before) to found(after)
    return Shift(count(new - old), count(old - new))
}

/**
 * What the reference says about a text that the rule for the end of the live pass kept away. [needless]: it was right in the
 * words the rule is about, so it was kept away for nothing. Those are the negations that came or went and, if the beginning was
 * lost, every word that went. [exact]: besides that it has no wrong word at all.
 */
data class Kept(val needless: Boolean, val exact: Boolean)

fun kept(reference: String, before: String, after: String): Kept {
    val gold = words(reference).map { it.bare }
    val (old, new) = words(before) to words(after)
    val parts = difference(before, after).filter { it.kind != Kind.Format }
    val lost = beginning(before, after) != null
    val went = old.indices.filter { i -> (lost || old[i].negates) && parts.any { old[i].start >= it.beforeStart && old[i].end <= it.beforeEnd } }
    val came = new.indices.filter { i -> new[i].negates && parts.any { new[i].start >= it.afterStart && new[i].end <= it.afterEnd } }
    val (now, then) = fit(gold, new.map { it.bare }) to fit(gold, old.map { it.bare })
    val needless = came.all { it in now.found } && went.none { it in then.found }
    return Kept(needless, needless && now.errors == 0)
}

/** [errors] of a text against the part of the reference that fits best, and which of its words are [found] there. */
internal class Fit(val errors: Int, val found: Set<Int>)

/** A recording that was stopped holds only a part of its reference, so both ends of the reference are free. */
internal fun fit(gold: List<String>, text: List<String>): Fit {
    val cost = Array(gold.size + 1) { i -> IntArray(text.size + 1) { j -> if (i == 0) j else 0 } }
    for (i in 1..gold.size) for (j in 1..text.size) {
        cost[i][j] = minOf(cost[i - 1][j] + 1, cost[i][j - 1] + 1, cost[i - 1][j - 1] + if (gold[i - 1] == text[j - 1]) 0 else 1)
    }
    var i = gold.indices.map { it + 1 }.plus(0).minBy { cost[it][text.size] }
    var j = text.size
    val errors = cost[i][j]
    val found = HashSet<Int>()
    while (i > 0 && j > 0) {
        val same = gold[i - 1] == text[j - 1]
        when (cost[i][j]) {
            cost[i - 1][j - 1] + (if (same) 0 else 1) -> { i--; j--; if (same) found += j }
            cost[i][j - 1] + 1 -> j--
            else -> i--
        }
    }
    return Fit(errors, found)
}

/** Levenshtein distance in words. */
fun edits(a: List<String>, b: List<String>): Int {
    var row = IntArray(b.size + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.size + 1)
        next[0] = i + 1
        for (j in b.indices) {
            next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        }
        row = next
    }
    return row[b.size]
}
