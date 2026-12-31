package vn.voicepebble.bench.core

import java.text.Normalizer
import java.util.Locale

fun String.nfc(): String = Normalizer.normalize(this, Normalizer.Form.NFC)

/**
 * Word: words already seen were replaced, removed or got new ones in front of or between them. Counts as a change.
 * Tone: the same word with its tone mark on another vowel, as in hòa and hoà. A change too, but with a counter of its own.
 * Append: words after the last one seen. Format: other case or sentence punctuation. Neither counts as a change.
 */
enum class Kind { Word, Tone, Append, Format }

/**
 * One place where two texts differ. Ranges are UTF-16 offsets, end exclusive. An empty side marks a gap. The range in
 * the older text is -1 when the change was collected word by word and that text never stood on screen as a whole.
 */
data class Part(
    val kind: Kind,
    val before: String,
    val after: String,
    val beforeStart: Int,
    val beforeEnd: Int,
    val afterStart: Int,
    val afterEnd: Int,
)

/** Neighbouring words changed together count once. A kept word separates two changes. */
val List<Part>.changes get() = count { it.kind == Kind.Word }
val List<Part>.tones get() = count { it.kind == Kind.Tone }
/** The one number a label may show: places where something a person had seen is different now, of either kind. */
val List<Part>.places get() = changes + tones
val List<Part>.replaced get() = places > 0

internal class Word(text: String, val start: Int, val end: Int) {
    val raw: String = text.substring(start, end).nfc()
    val bare: String = bare(raw)
    val key: String = key(raw)
}

private const val MARKS = ".,!?;:…\"'“”‘’()[]«»"

/** Fold case and drop sentence punctuation at the edges. Keeps 3,5 and 10:30 and -5 and 5% distinct. */
internal fun bare(word: String): String {
    val folded = word.nfc().lowercase(Locale.ROOT)
    return folded.trim { it in MARKS }.ifEmpty { folded }
}

private const val TONES = "\u0300\u0301\u0303\u0309\u0323" // huyền, sắc, ngã, hỏi, nặng

/** The same for hòa and hoà, different for hoa and hóa: the letters without tone, then the tone. */
internal fun key(word: String): String {
    val parts = Normalizer.normalize(bare(word), Normalizer.Form.NFD)
    return parts.filter { it !in TONES } + "/" + parts.filter { it in TONES }
}

/** The words of [first] are the first words here. Case and punctuation at the edge of a word do not count. */
internal fun String.startsWithWords(first: String): Boolean {
    val mine = words(this)
    val theirs = words(first)
    return theirs.size <= mine.size && theirs.indices.all { theirs[it].bare == mine[it].bare }
}

internal fun words(text: String): List<Word> {
    val result = ArrayList<Word>()
    var start = -1
    for (i in 0..text.length) {
        val space = i == text.length || text[i].isWhitespace()
        if (space && start >= 0) {
            result += Word(text, start, i)
            start = -1
        } else if (!space && start < 0) {
            start = i
        }
    }
    return result
}

/** Longest common subsequence over words, matching as early as possible. */
fun difference(before: String, after: String): List<Part> {
    val a = words(before)
    val b = words(after)
    val parts = ArrayList<Part>()
    fun part(kind: Kind, i: Int, iEnd: Int, j: Int, jEnd: Int) {
        val aStart = if (i < a.size) a[i].start else before.length
        val aEnd = if (i < iEnd) a[iEnd - 1].end else aStart
        val bStart = if (j < b.size) b[j].start else after.length
        val bEnd = if (j < jEnd) b[jEnd - 1].end else bStart
        parts += Part(kind, before.substring(aStart, aEnd), after.substring(bStart, bEnd), aStart, aEnd, bStart, bEnd)
    }
    fun same(i: Int, j: Int) {
        if (a[i].raw != b[j].raw) part(if (a[i].bare == b[j].bare) Kind.Format else Kind.Tone, i, i + 1, j, j + 1)
    }
    fun changed(i: Int, iEnd: Int, j: Int, jEnd: Int) {
        if (i == iEnd && j == jEnd) return
        // Past the last word seen, new words replace old ones one to one. The rest is speech that went on.
        val seen = if (iEnd == a.size && jEnd == b.size) minOf(jEnd, j + iEnd - i) else jEnd
        if (i < iEnd || j < seen) part(Kind.Word, i, iEnd, j, seen)
        if (seen < jEnd) part(Kind.Append, iEnd, iEnd, seen, jEnd)
    }

    var head = 0
    while (head < a.size && head < b.size && a[head].key == b[head].key) { same(head, head); head++ }
    var n = a.size - head
    var m = b.size - head
    var tail = 0
    if (n.toLong() * m > LIMIT) while (tail < minOf(a.size, b.size) - head && a[a.size - 1 - tail].key == b[b.size - 1 - tail].key) tail++
    n -= tail
    m -= tail
    if (n.toLong() * m > LIMIT) {
        changed(head, head + n, head, head + m) // A huge rewrite is one change instead of a slow table.
    } else {
        val common = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            common[i][j] = if (a[head + i].key == b[head + j].key) common[i + 1][j + 1] + 1
            else maxOf(common[i + 1][j], common[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < n || j < m) {
            val fromI = i
            val fromJ = j
            while ((i < n || j < m) && !(i < n && j < m && a[head + i].key == b[head + j].key)) {
                if (j == m || (i < n && common[i + 1][j] >= common[i][j + 1])) i++ else j++
            }
            changed(head + fromI, head + i, head + fromJ, head + j)
            if (i < n && j < m) same(head + i++, head + j++)
        }
    }
    for (k in tail downTo 1) same(a.size - k, b.size - k)
    return parts
}

private const val LIMIT = 1_000_000L
