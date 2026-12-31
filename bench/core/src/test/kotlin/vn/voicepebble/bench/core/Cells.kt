package vn.voicepebble.bench.core

/**
 * Tables for the report: every changed segment lies in exactly one cell. [name] is a label by hand: a real name of the
 * sentence that was read lies in the changed place. Everything else is worked out from the texts.
 */
internal class Cells {
    private class Cell { var segments = 0; var unknown = 0; var first = 0 }
    private val cells = sortedMapOf<String, Cell>()

    /** [why]: the reasons the rules see, by default the same as in the changed place. */
    fun add(before: String, after: String, added: Boolean, name: Boolean, reference: Boolean, why: Set<Doubt> = risks(before, after, added)) {
        val starts = difference(before, after).filter { it.kind != Kind.Format && (added || it.kind != Kind.Append) }
            .flatMap { capitals(before, it.beforeStart, it.beforeEnd) + capitals(after, it.afterStart, it.afterEnd) }
        val key = listOfNotNull("phủ định".takeIf { Doubt.Negation in why }, "số".takeIf { Doubt.Number in why }, when {
            name -> "tên thật"
            starts.isEmpty() -> null
            starts.all { it } -> "viết hoa đầu câu"
            else -> "viết hoa khác"
        }).joinToString(" + ").ifEmpty { "không nhóm nào" }
        cells.getOrPut(key) { Cell() }.let { it.segments++; if (!reference) it.unknown++; if (starts.isNotEmpty() && starts.all { s -> s }) it.first++ }
    }

    /** For each word with a capital in this part of [text]: does it begin a sentence? */
    private fun capitals(text: String, from: Int, to: Int): List<Boolean> = words(text).let { all ->
        all.indices.filter { all[it].start >= from && all[it].end <= to && all[it].raw.any(Char::isUpperCase) }
            .map { it == 0 || all[it - 1].raw.trimEnd('"', '”', '»', ')').lastOrNull() in setOf('.', '?', '!', '…') }
    }

    /** Segments and how many of them have no reference. */
    fun rows() = cells.mapValues { it.value.segments to it.value.unknown }
    /** Segments of a cell where only words that begin a sentence have a capital. */
    fun first(key: String) = cells[key]?.first ?: 0
    override fun toString() = cells.entries.joinToString("\n") { "    ${it.key}: ${it.value.segments}, no reference ${it.value.unknown}, only at a sentence start ${it.value.first}" }
}
