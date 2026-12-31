package vn.voicepebble.bench.core

/**
 * A word counts as heard once it stood on screen through [partials] different partials in a row and for [ms], or for
 * [alone] with no new partial at all, because the recognizer stays silent while its text is the same. To be measured.
 * This only recognizes changes. It starts no translation and marks no provisional text.
 */
data class Stability(val partials: Int = 2, val ms: Long = 600, val alone: Long = 1200)

/** The whole text of an open segment as it really was on screen, just before a heard word went. */
data class Shot(val text: String, val at: Long)

/**
 * One place in an open segment. [first] is its first stable spelling, [now] the spelling on screen, null when gone.
 * [inserted] marks a place that appeared in front of a heard word. [before] is the last screen that still had it right.
 */
data class Slot(
    val first: String?, val now: String?, val seen: Int, val since: Long, val inserted: Boolean = false, val before: Shot? = null,
)

/** A heard place that ended up different. [at] and [size] count words of the final text. Size 0 is a gap. */
data class Net(val kind: Kind, val before: String, val at: Int, val size: Int)

/** Carry every place over from the text on [screen] to the next one. Kept words keep their age. */
internal fun List<Slot>.advance(screen: String, text: String, at: Long, rule: Stability): List<Slot> {
    fun Slot.stands() = at - since >= rule.alone || (seen >= rule.partials && at - since >= rule.ms)
    val old = map { if (it.first == null && !it.inserted && it.now != null && it.stands()) it.copy(first = it.now) else it }
    val fresh = words(text)
    val live = old.indices.filter { old[it].now != null }
    val heard = live.lastOrNull { old[it].first != null } ?: -1
    val shot = Shot(screen, at)

    val result = ArrayList<Slot>()
    // Words changed together are paired in order.
    fun region(from: Int, to: Int, j: Int, jEnd: Int) {
        for (k in 0 until maxOf(to - from, jEnd - j)) {
            val word = if (j + k < jEnd) fresh[j + k].raw else null
            val slot = if (from + k < to) old[from + k] else if (to <= heard) Slot(null, null, 0, 0, inserted = true, before = shot) else Slot(null, null, 0, 0)
            val left = if (slot.first != null && slot.before == null) slot.copy(before = shot) else slot
            when {
                word != null -> result += left.copy(now = word, seen = 1, since = at)
                left.first != null -> result += left.copy(now = null)
            }
        }
    }
    var i = 0
    var j = 0
    for ((a, b) in common(live.map { key(old[it].now!!) }, fresh.map { it.key })) {
        val anchor = live[a]
        region(i, anchor, j, b)
        val same = old[anchor].now!!.let { bare(it) == fresh[b].bare }
        result += old[anchor].let {
            it.copy(now = fresh[b].raw, seen = it.seen + 1, before = if (!same && it.first != null) it.before ?: shot else it.before)
        }
        i = anchor + 1
        j = b + 1
    }
    region(i, old.size, j, fresh.size)
    return result
}

/** What a person who watched would call changed: heard words replaced or lost, and words put in front of heard ones. */
internal fun List<Slot>.net(): List<Net> {
    val result = ArrayList<Net>()
    var word = 0
    var open = false // A kept word, or new speech at the end, separates two changes.
    for (slot in this) {
        val size = if (slot.now == null) 0 else 1
        val kind = when {
            slot.first == null -> if (slot.inserted && slot.now != null) Kind.Word else null
            slot.now == null || key(slot.first) != key(slot.now) -> Kind.Word
            bare(slot.first) != bare(slot.now) -> Kind.Tone
            else -> null
        }
        val last = result.lastOrNull()
        if (kind != null && open && last!!.kind == kind && kind == Kind.Word) {
            result[result.lastIndex] = last.copy(before = "${last.before} ${slot.first.orEmpty()}".trim(), size = last.size + size)
        } else if (kind != null) {
            result += Net(kind, slot.first.orEmpty(), word, size)
        }
        if (kind != null || size > 0) open = kind != null
        word += size
    }
    // Neighbours may have traded places so that the same words are there again.
    val now = mapNotNull { it.now }
    return result.filter { net -> words(net.before).map { it.bare } != now.subList(net.at, net.at + net.size).map(::bare) }
}

/** The earliest whole screen that a changed place was still right on. Never put together from single words. */
internal fun List<Slot>.screenBefore(): Shot? =
    filter { it.before != null && if (it.first == null) it.inserted && it.now != null else it.now == null || bare(it.first) != bare(it.now) }
        .map { it.before!! }.minByOrNull { it.at }

/** Drawn on [text], which has the same words in the same places, perhaps with other punctuation or more at the end. */
internal fun List<Net>.on(text: String): List<Part> {
    val words = words(text)
    return map { net ->
        val start = words.getOrNull(net.at)?.start ?: text.length
        val end = if (net.size == 0) start else words.getOrNull(net.at + net.size - 1)?.end ?: text.length
        Part(net.kind, net.before, text.substring(start, end), -1, -1, start, end)
    }
}
