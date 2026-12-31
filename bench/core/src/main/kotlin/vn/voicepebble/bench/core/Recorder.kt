package vn.voicepebble.bench.core

/** Times of one text of one segment, in nanoseconds of the monotonic clock. Null: never happened. No text in here. */
class Times(val segment: Int, val version: Int) {
    var asrCommit: Long? = null
    var commit: Long? = null
    var sourceFrame: Long? = null
    var enqueued: Long? = null
    var started: Long? = null
    var finished: Long? = null
    var applied: Long? = null
    var frame: Long? = null
    var tokenizeNs: Long? = null
    var inferNs: Long? = null
    var decodeNs: Long? = null
    var truncated = false
    var fate: Fate = Fate.Waiting
}

/**
 * Shown: the translation of this text reached the screen in time. Hidden: it was ready in time, but it lay outside the screen,
 * also if other words took its place later. Replaced: other words came before any frame could show it or leave it out, so nobody
 * waited for it. Late: it was not even ready in time.
 */
enum class Fate { Waiting, Shown, Hidden, Replaced, Late, Failed, NoModel }

/** What the screen showed of a segment in one frame. [words]: also the recognized text, not only the translation under it. */
data class Drawn(val segment: Int, val source: Int, val target: Int?, val words: Boolean = true)

/** Stop was pressed [at] this moment. [open]: segments that had words on screen and no end yet. [unworked]: recorded, not yet recognized. */
class Halt(val at: Long, val open: Set<Int>, val recordedMs: Long, val unworkedMs: Long) {
    /** The end of the open segment reached the model. */
    var finish: Long? = null
    /** All the sound was worked through. Later than [finish] if silence or another sentence followed. */
    var over: Long? = null
}

/**
 * Collects the marks of one run on the main thread. A frame that never came counts as endless, see PLAN.md 5.2.
 * [timeoutNs] after the commit a translation is late, even if it still arrives.
 */
class Recorder(private val session: String, private val timeoutNs: Long = 10_000_000_000) {
    val rows = LinkedHashMap<Pair<Int, Int>, Times>()
    /** Segments the live pass closed with words, in order, and the text they closed with. */
    val closed = LinkedHashMap<Int, Int>()
    val counts = LinkedHashMap<Step, Int>()
    private val firstTarget = HashMap<Int, Long>()
    private val targets = HashMap<Int, MutableList<Int>>()
    var frames = 0; private set
    var halt: Halt? = null; private set

    private fun row(segment: Int, version: Int) = rows.getOrPut(segment to version) { Times(segment, version) }

    /** The recognizer thread had the final words at [at]. [version] is the text the model gave them. 0: none of it is on screen, so nobody waits. */
    fun closed(segment: Int, version: Int, at: Long) {
        if (segment in closed || version == 0) return
        closed[segment] = version
        row(segment, version).asrCommit = at
    }

    fun stopped(at: Long, open: Set<Int>, recordedMs: Long, unworkedMs: Long) { if (halt == null) halt = Halt(at, open, recordedMs, unworkedMs) }
    fun finished(segment: Int, at: Long) { halt?.let { if (segment in it.open && it.finish == null) it.finish = at } }
    fun over(at: Long) { halt?.let { if (it.over == null) it.over = at } }

    fun trace(step: Step, key: Key, at: Long, result: Translation?) {
        if (key.session != session) return
        counts.merge(step, 1, Int::plus)
        val row = row(key.segment, key.version)
        when (step) {
            Step.Commit -> row.commit = row.commit ?: at
            Step.Enqueued -> row.enqueued = row.enqueued ?: at
            Step.Started -> row.started = at
            Step.Finished -> { row.finished = at; row.tokenizeNs = result?.tokenizeNs; row.inferNs = result?.inferNs; row.decodeNs = result?.decodeNs; row.truncated = result?.truncated == true }
            Step.Applied -> row.applied = row.applied ?: at
            Step.Failed -> if (row.frame == null) row.fate = Fate.Failed
            Step.Unavailable -> row.fate = Fate.NoModel
            else -> Unit
        }
    }

    /** One presented frame with what was newly visible in it. */
    fun presented(drawn: List<Drawn>, at: Long) {
        frames++
        for (item in drawn) {
            if (item.words) row(item.segment, item.source).let { it.sourceFrame = it.sourceFrame ?: at }
            val target = item.target ?: continue
            firstTarget.putIfAbsent(item.segment, at)
            targets.getOrPut(item.segment) { ArrayList() }.let { if (it.lastOrNull() != target) it += target }
            if (target == item.source) row(item.segment, target).let { if (it.frame == null) { it.frame = at; it.fate = Fate.Shown } }
        }
    }

    /** Settle every closed segment. [shown] is the text on screen at the end of the run, [missed] is what [Sight.missed] says then. */
    fun finish(shown: Map<Int, Int>, missed: Set<Pair<Int, Int>>) {
        for ((segment, version) in closed) {
            val row = row(segment, version)
            fun inTime(at: Long?) = at != null && at - row.asrCommit!! <= timeoutNs
            row.fate = when {
                inTime(row.frame) -> Fate.Shown
                inTime(row.applied) && (segment to version) in missed -> Fate.Hidden
                row.frame == null && shown[segment] != version -> Fate.Replaced
                inTime(row.applied) -> Fate.Hidden
                row.frame != null || row.fate == Fate.Waiting -> Fate.Late
                else -> row.fate
            }
        }
    }

    private fun final() = closed.map { (segment, version) -> row(segment, version) }

    /** Commit to the right translation on screen. Replaced ones are counted apart, all others stay in the sample. */
    fun commitToFrame(only: Set<Int>? = null) = Stats(final().filter { it.fate != Fate.Replaced && (only == null || it.segment in only) }
        .map { row -> row.frame?.takeIf { row.fate == Fate.Shown }?.let { it - row.asrCommit!! } })

    fun span(from: (Times) -> Long?, to: (Times) -> Long?) = Stats(final().mapNotNull { row -> val a = from(row); val b = to(row); if (a == null || b == null) null else b - a })
    fun fates() = Fate.entries.associateWith { fate -> final().count { it.fate == fate } }
    fun firstTarget(segment: Int) = firstTarget[segment]
    /** How often the translation of a segment changed in front of the reader. */
    fun flicker(segment: Int) = maxOf(0, (targets[segment]?.size ?: 0) - 1)
}
