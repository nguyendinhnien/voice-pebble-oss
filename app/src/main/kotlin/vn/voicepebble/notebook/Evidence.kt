package vn.voicepebble.notebook

import java.util.Locale

/** What a frame was drawn with, for one segment. [target]: which translation, a number that only says whether it is another one. */
internal data class Seen(val segment: Int, val words: Boolean, val target: Int?)

/** Times are nanoseconds of one clock. Everything that has not happened is null. No text and no sound, only times and counts. */
internal data class Marks(
    val began: Long,
    /** Frames on the display: the first with a word of the person, the first with a translation. */
    val words: Long? = null, val translation: Long? = null,
    val stop: Long? = null, val byPerson: Boolean = false,
    /** The live pass is over and no sentence waits for its translation. */
    val settled: Long? = null,
    /** Before Stop: segments with a translation on the display, all segments, and how often a new translation came up. */
    val translated: Int = 0, val segments: Int = 0, val renewals: Int = 0,
    val samples: Long = 0, val untimed: Int = 0,
    /** Sound the recognizer had not worked through yet, in milliseconds: at Stop, and the most while recording. */
    val behind: Long = 0, val most: Long = 0,
) {
    val wordsBeforeStop get() = words != null && (stop == null || words < stop)
    val translationBeforeStop get() = translation != null && (stop == null || translation < stop)
}

/**
 * Collects the marks of one recording on the main thread. A result of an engine is no mark here: only what a frame was drawn
 * with counts, at the time that frame reached the display. A frame that comes back late is still sorted by its own time.
 */
internal class Evidence {
    private class Shown(val segment: Int, val target: Int?, val at: Long)

    private val known = HashSet<Seen>()
    private val shown = ArrayList<Shown>()
    private var began: Long? = null
    private var stop: Long? = null
    private var byPerson = false
    private var settled: Long? = null
    private var segments = 0
    private var samples = 0L
    private var untimed = 0
    private var behind = 0L
    private var most = 0L

    fun clear() { known.clear(); shown.clear(); began = null; stop = null; byPerson = false; settled = null; segments = 0; samples = 0; untimed = 0; behind = 0; most = 0 }

    /** The first sample of the first take was there. */
    fun began(at: Long) { if (began == null) began = at }

    /** Called while a frame is drawn. Returns what is there for the first time and needs the time of a frame. */
    fun look(rows: List<Seen>): List<Seen> = rows.flatMap { row ->
        listOfNotNull(Seen(row.segment, true, null).takeIf { row.words }, row.target?.let { Seen(row.segment, false, it) })
    }.filter { known.add(it) }

    /** [at]: null if the system could not tell. */
    fun presented(rows: List<Seen>, at: Long?) {
        if (at == null) { untimed += rows.size; return }
        for (row in rows) shown += Shown(row.segment, row.target, at)
    }

    /** [recorded] samples are in the file and [heard] of them have been worked through. */
    fun behind(recorded: Long, heard: Long) {
        if (stop != null) return
        behind = maxOf(0, recorded - heard) * 1000 / SAMPLE_RATE
        most = maxOf(most, behind)
    }

    /** [segments]: how many there were on screen. */
    fun stopped(at: Long, byPerson: Boolean, segments: Int, samples: Long) {
        if (stop != null) return
        stop = at; this.byPerson = byPerson; this.segments = segments; this.samples = samples
    }

    fun settled(at: Long) { if (stop != null && settled == null) settled = at }

    val marks: Marks? get() {
        val before = shown.filter { it.target != null && (stop == null || it.at < stop!!) }
        return Marks(began ?: return null, shown.filter { it.target == null }.minOfOrNull { it.at }, shown.filter { it.target != null }.minOfOrNull { it.at },
            stop, byPerson, settled, before.map { it.segment }.toSet().size, segments, before.size, samples, untimed, behind, most)
    }
}

/** To read on the phone and to paste into a report. [frames]: how the time of a frame was found. [judged]: only a sample passes or fails. */
internal fun Marks.report(title: String, source: String, frames: String, judged: Boolean): String {
    fun at(time: Long?) = time?.let { String.format(Locale.ROOT, "%.2f giây", (it - began) / 1e9) } ?: "chưa có"
    fun verdict(ok: Boolean) = if (ok) "ĐẠT" else "CHƯA ĐẠT"
    return listOf(
        title, source, "Mốc khung hình: $frames",
        "Bắt đầu: ${at(began)}",
        "Khung hình đầu tiên có chữ gốc: ${at(words)}",
        "Khung hình đầu tiên có bản dịch: ${at(translation)}",
        "Bấm Dừng: ${at(stop)}" + if (stop == null) "" else if (byPerson) " (người bấm)" else " (app tự dừng khi hết mẫu)",
        "Chốt xong: ${at(settled)}",
        "Âm đã thu lúc Dừng: " + String.format(Locale.ROOT, "%.2f giây", samples / SAMPLE_RATE.toDouble()),
        "Cụm có bản dịch trên màn hình trước Dừng: $translated/$segments",
        "Số lần bản dịch mới lên màn hình trước Dừng: $renewals",
        "Âm chưa nhận dạng lúc Dừng: $behind ms, nhiều nhất khi ghi: $most ms",
    ).plus(if (judged) listOf("Chữ gốc trước Dừng: ${verdict(wordsBeforeStop)}", "Bản dịch trước Dừng: ${verdict(translationBeforeStop)}") else emptyList()).plus(if (untimed > 0) listOf("Số mốc không đo được: $untimed") else emptyList()).joinToString("\n")
}
