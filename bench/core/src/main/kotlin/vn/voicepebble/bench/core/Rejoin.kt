package vn.voicepebble.bench.core

/**
 * A translation whose sentence is gone. Shown only in a list of its own, never copied or shared, deleted one by one or with
 * the note. The old sentence is not kept: the person removed it in v0.1, so it must not come back from here. [unsure]: the
 * sentence is still there more or less often, so nobody can say which one this belonged to.
 */
data class Former(val direction: Direction?, val target: Target, val unsure: Boolean = false)

/** [lines] say exactly what the edited note says. */
data class Rejoined(val lines: List<Line>, val former: List<Former>)

/** What notes.body holds, so that v0.1 still shows and shares the original. */
fun List<Line>.body() = map { it.text }.filter { it.isNotBlank() }.joinToString("\n")

/** A line break is a border. Anything else that is only space is not a change of words. */
private fun keys(text: String) = text.split("\n").map { row -> words(row).joinToString(" ") { it.raw } }.filter { it.isNotEmpty() }

/** Cuts [body] at line breaks. Joined with line breaks again it is the same text, so empty lines go with a neighbour. */
private fun rows(body: String): List<String> {
    val result = ArrayList<String>()
    var blank = ""
    for (row in body.split("\n")) if (row.isBlank()) blank += row + "\n" else { result += blank + row; blank = "" }
    if (blank.isNotEmpty() && result.isNotEmpty()) result[result.lastIndex] += "\n" + blank.dropLast(1)
    return result
}

/**
 * v0.1 edited the words and knew nothing of the pairs. Its text always wins. A sentence that stands there unchanged
 * keeps its pair, even at another place. For every other sentence:
 * a translation by the machine goes, because it can be made again;
 * one by a person or of unknown origin becomes [Former];
 * if equal sentences had different translations and it is not clear which are left, all of them become [Former].
 * New words get no translation here. Their direction is known only if the whole note had one.
 */
fun rejoin(old: List<Line>, body: String): Rejoined {
    val lines = old.sortedBy { it.segment }.filter { it.text.isNotBlank() }
    val rows = rows(body)
    val keys = rows.map { keys(it).single() }
    val taken = BooleanArray(rows.size)
    val home = HashMap<Line, Int>()
    val unsure = HashSet<Line>()

    val groups = lines.groupBy { keys(it.text) }
    fun places(key: List<String>): List<Int> {
        val found = ArrayList<Int>()
        var at = 0
        while (at + key.size <= rows.size) {
            if (key.indices.all { !taken[at + it] && keys[at + it] == key[it] }) { found += at; at += key.size } else at++
        }
        return found
    }
    // Sentences that are there once before and after show where the repeated ones belong.
    val marks = groups.filter { it.value.size == 1 }.mapNotNull { (key, one) -> places(key).singleOrNull()?.let { one.single() to it } }
    fun Line.behind() = marks.filter { it.first.segment < segment }.map { it.first }.toSet()
    fun Int.behind() = marks.filter { it.second < this }.map { it.first }.toSet()

    for ((key, same) in groups.entries.sortedByDescending { it.key.size }) {
        val places = places(key)
        val alike = same.map { it.direction to it.current.target }.distinct().size == 1
        val certain = alike || same.size == places.size && same.indices.all { same[it].behind() == places[it].behind() }
        if (certain) for ((line, at) in same.zip(places)) {
            home[line] = at
            for (i in key.indices) taken[at + i] = true
        } else if (places.isNotEmpty()) unsure += same
    }

    val direction = lines.map { it.direction }.distinct().singleOrNull()
    val byPlace = home.entries.associate { it.value to it.key }
    val result = ArrayList<Line>()
    var at = 0
    while (at < rows.size) {
        val line = byPlace[at]
        val size = line?.let { keys(it.text).size } ?: 1
        val text = rows.subList(at, at + size).joinToString("\n")
        result += line?.copy(segment = result.size, readings = line.readings.map { if (it.version == line.shown) it.copy(text = text) else it })
            ?: Line(result.size, direction, listOf(Reading(1, text)), 1, closed = true, author = Author.Person)
        at += size
    }
    val former = old.filter { it !in home }.flatMap { line ->
        line.readings.mapNotNull { reading ->
            reading.target?.takeIf { it.author != Author.Machine || line in unsure }?.let { Former(line.direction, it, line in unsure) }
        }
    }
    return Rejoined(result, former.distinct())
}

enum class Content { Source, Target, Both }

/**
 * What copying and sharing give away: the words on screen and translations of exactly these words. A stale translation,
 * a [Former] or another reading never gets in. Null: some sentence has no translation yet, so there is no complete one.
 * Layout: INTERACTION.md at 7461fce, copy and share.
 */
fun List<Line>.export(what: Content): String? {
    val lines = filter { it.text.isNotBlank() }
    return when (what) {
        Content.Source -> lines.body()
        Content.Target -> lines.map { it.current.target?.text ?: return null }.joinToString("\n")
        Content.Both -> lines.joinToString("\n\n") { line -> listOfNotNull(line.text.trim('\n'), line.current.target?.text).joinToString("\n") }
    }
}
