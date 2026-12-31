package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject

/** Numbers, clip keys and classes. No function here may put a text of the recording into its result, see ReportTest. */
object Report {
    /** [start]: nanoTime of the first sample. Times are microseconds after it, null when it never happened. */
    fun run(run: Run, turns: List<Turn>, start: Long, recorder: Recorder, transcript: Transcript, texts: List<Sentence> = emptyList()): JSONObject {
        fun us(at: Long?): Any = at?.let { (it - start) / 1000 } ?: JSONObject.NULL
        fun known(value: Long?): Any = value ?: JSONObject.NULL
        val lines = transcript.lines.associateBy { it.segment }
        // A segment belongs to the recording that was playing in the middle of it.
        fun turn(line: Line?) = line?.time?.let { t -> turns.lastOrNull { it.at <= (t.from + t.to) / 2 } }
        val last = recorder.closed.keys.groupBy { turn(lines[it]) }.mapValues { it.value.max() }
        val rows = recorder.closed.map { (segment, version) ->
            val row = recorder.rows[segment to version]!!
            val turn = turn(lines[segment])
            JSONObject().put("segment", segment).put("clip", turn?.clip?.key ?: texts.getOrNull(segment)?.key ?: JSONObject.NULL)
                .put("speechStart", turn?.let { it.speechStart * 1000 } ?: JSONObject.NULL)
                // Only the last segment of a recording ends where its speech ends.
                .put("speechEnd", turn?.takeIf { last[it] == segment }?.let { it.speechEnd * 1000 } ?: JSONObject.NULL)
                .put("asrCommit", us(row.asrCommit)).put("commit", us(row.commit)).put("sourceFrame", us(row.sourceFrame))
                .put("enqueued", us(row.enqueued)).put("started", us(row.started)).put("finished", us(row.finished))
                .put("applied", us(row.applied)).put("frame", us(row.frame)).put("firstTarget", us(recorder.firstTarget(segment)))
                .put("tokenizeNs", known(row.tokenizeNs)).put("inferNs", known(row.inferNs)).put("decodeNs", known(row.decodeNs))
                .put("fate", row.fate.name).put("truncated", row.truncated).put("flicker", recorder.flicker(segment))
        }
        // Every end of the live pass that met words on screen. While recording it was applied, after Stop such a one was kept away.
        fun ends(early: Boolean) = transcript.lines.filter { it.early == early && Role.Finish in it.roles }.let { all -> JSONObject().put("segments", all.size)
            .put("lostBeginning", all.count { Doubt.Lost in it.ending }).put("lostNegation", all.count { it.ending.containsAll(setOf(Doubt.Lost, Doubt.Negation)) })
            .put("changedNegation", all.count { Doubt.Negation in it.ending }).put("endNotOnScreen", all.count { it.missing != null }) }
        // Kept away by the rule alone, and what the reference says about it. Only added: the negation follows the last word at Stop.
        fun kept(): JSONObject {
            val all = transcript.lines.mapNotNull { line -> away(line, transcript.caution)?.let { line to it } }
            // A segment nobody had seen at Stop. H11a: kept away, H11b: the first words of an empty draft.
            val new = transcript.lines.filter { !it.early && it.roles[Role.Stop] == 0 && Role.Finish in it.roles }
            val filled = new.takeIf { it.size == transcript.lines.size }?.firstOrNull()?.takeIf { it.shown == it.roles[Role.Finish] }
            val known = all.mapNotNull { (line, texts) -> turn(line)?.clip?.reference?.takeIf { it.isNotBlank() }?.let { kept(it, texts.first, texts.second) } }
            return JSONObject().put("segments", all.size).put("negationOnlyAdded", all.count { (_, texts) -> added(texts) })
                .put("newSegments", new.size).put("h11a", all.count { (line, _) -> line in new })
                .put("h11b", if (filled == null) 0 else 1).put("h11bNegation", if (filled != null && Doubt.Negation in risks("", filled.text)) 1 else 0)
                .put("withReference", known.size).put("needless", known.count { it.needless }).put("exact", known.count { it.exact })
        }
        return JSONObject().put("run", run.json()).put("segments", JSONArray(rows)).put("frames", recorder.frames)
            .put("stop", recorder.halt?.let { h -> JSONObject().put("insideSentence", h.open.isNotEmpty()).put("recordedMs", h.recordedMs).put("unworkedMs", h.unworkedMs)
                .put("finishUs", known(h.finish?.let { (it - h.at) / 1000 })).put("overUs", known(h.over?.let { (it - h.at) / 1000 })) } ?: JSONObject.NULL)
            .put("onlyHeardBySecondPass", transcript.lines.count { it.onlySecond && Role.Finish !in it.roles })
            .put("closedWhileRecording", ends(true)).put("closedAfterStop", ends(false).put("kept", kept()))
            .put("steps", JSONObject(recorder.counts.map { it.key.name to it.value }.toMap())).put("changes", JSONArray(changes(turns, transcript, ::turn)))
    }

    /** On screen at Stop and at the end of the live pass, if the segment was still open then. */
    internal fun end(line: Line) = line.reading(Role.Finish)?.takeIf { !line.early }?.let { after -> line.reading(Role.Stop)?.let { it.text to after.text } }
    /** Those two texts if the rule of [caution] kept the end away. */
    internal fun away(line: Line, caution: Caution) = end(line)?.takeIf { (before, after) -> line.shown != line.roles[Role.Finish] && caution.finish.holds(doubts(before, after, Role.Finish)) }
    private fun added(texts: Pair<String, String>) = Doubt.Negation in doubts(texts.first, texts.second, Role.Finish) && Doubt.Negation !in risks(texts.first, texts.second, added = false)

    /** Numbers of requests and versions, so that one can see for which version a result was made. No text. */
    fun requests(app: Interpreter): JSONObject = JSONObject().put("refused", app.refused).put("answers", JSONArray(app.answers.map {
        JSONObject().put("request", it.request).put("role", it.role.name).put("segment", it.segment)
            .put("sent", it.sent ?: JSONObject.NULL).put("met", it.met ?: JSONObject.NULL).put("used", it.used)
    }))

    /** What happened after Stop, for each recording: classes and counts against the reference. */
    private fun changes(turns: List<Turn>, transcript: Transcript, turn: (Line?) -> Turn?): List<JSONObject> = turns.map { it to transcript.lines.filter { line -> turn(line) == it } }
        .filter { (turn, lines) -> lines.isNotEmpty() && turn.clip.reference.isNotBlank() }.map { (turn, lines) ->
            val before = lines.joinToString(" ") { it.reading(Role.Stop)?.text ?: it.text }
            val after = lines.joinToString(" ") { it.text }
            val verdict = judge(turn.clip.reference, before, after)
            val shift = shift(turn.clip.reference, before, after)
            fun names(map: Map<Doubt?, Int>) = JSONObject(map.entries.associate { (it.key?.name ?: "Other") to it.value })
            JSONObject().put("clip", turn.clip.key).put("outcome", verdict.outcome.name).put("errorsAtStop", verdict.errorsBefore)
                .put("errorsAfter", verdict.errorsAfter).put("won", names(shift.won)).put("lost", names(shift.lost))
                .put("replaced", lines.sumOf { it.marks?.count ?: 0 }).put("tones", lines.sumOf { it.marks?.tones ?: 0 })
                .put("suggested", JSONArray(lines.filter { it.suggestion != null }.map { line -> line.doubts.joinToString("+") { it.name } }))
        }

    /** A Stops run: one row for each recording, from its own [run] report. */
    fun stops(run: Run, reports: List<Pair<String, JSONObject>>): JSONObject = JSONObject().put("run", run.json()).put("segments", JSONArray())
        .put("stops", JSONArray(reports.map { (clip, report) -> (report.optJSONObject("stop") ?: JSONObject()).put("clip", clip) }))

    /** Stop to the end of the open sentence, apart from the rest of the sound, from draining the queue and from the second pass. */
    private fun halts(reports: List<JSONObject>, out: JSONObject) {
        val all = reports.flatMap { r -> r.optJSONArray("stops")?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: listOfNotNull(r.part("stop")) }
        val open = all.filter { it.optBoolean("insideSentence") }
        out.put("stopped inside a sentence", "${open.size} / ${all.size}")
        if (open.isEmpty()) return
        out.put("Stop to finish p50 / p95", both(Stats(open.map { it.time("finishUs") })))
            .put("Stop to the end of the live pass p50 / p95", both(Stats(open.map { it.time("overUs") })))
            .put("recorded and not yet recognized at Stop p50 / p95", both(Stats(open.map { it.getLong("unworkedMs") * 1000 })))
    }

    private val JSONObject.rows get() = getJSONArray("segments").let { all -> List(all.length()) { all.getJSONObject(it) } }
    private fun JSONObject.time(name: String) = if (isNull(name)) null else getLong(name)

    /** The segments that count. Replaced ones are not waited for, and only the first one of a cold run is cold. */
    private fun sample(report: JSONObject) = (if (Run.of(report.getJSONObject("run")).cold) report.rows.take(1) else report.rows).filter { it.getString("fate") != Fate.Replaced.name }

    /**
     * Commit to the right translation, in microseconds. Null never came in time. [screen]: until it stood on the screen.
     * Otherwise until it was in the transcript: waiting in the queue and the engine, but not where the list lay.
     */
    fun latencies(report: JSONObject, screen: Boolean = true): List<Long?> = sample(report).map { row ->
        val came = if (screen) setOf(Fate.Shown) else setOf(Fate.Shown, Fate.Hidden)
        row.time(if (screen) "frame" else "applied")?.takeIf { Fate.valueOf(row.getString("fate")) in came }?.let { it - row.time("asrCommit")!! }
    }

    /** From one mark of a segment to a later one, for the segments that have both. */
    private fun span(reports: List<JSONObject>, from: String, to: String, only: (JSONObject) -> Boolean = { true }) = Stats(reports.flatMap { it.rows }.filter(only)
        .mapNotNull { row -> row.time(from)?.let { a -> row.time(to)?.minus(a) } })

    private val PARTS = listOf("engine" to false, "screen" to true)

    private fun ms(us: Long?) = if (us == null) "vô hạn" else "${(us + 500) / 1000}"
    /** Never a percentile without the number of samples next to it. */
    private fun both(s: Stats) = if (s.n == 0) "Chưa rõ, n = 0" else "${ms(s.at(.5))} / ${ms(s.at(.95))} ms, n = ${s.n}"
    private fun JSONObject.part(name: String) = optJSONObject(name)
    private fun ratio(all: List<JSONObject>, busy: (JSONObject) -> Long?): Any {
        val known = all.mapNotNull { r -> busy(r)?.let { it to (r.part("asr")?.optLong("audioUs") ?: 0) } }.filter { it.second > 0 }
        return if (known.isEmpty()) "Chưa rõ" else Math.round(1000.0 * known.sumOf { it.first } / known.sumOf { it.second }) / 1000.0
    }

    /**
     * One entry for each arm and for cold and warm. Never mixes them. Failed and invalid runs are counted, not hidden.
     * A trial has another length than a real session, so its runs form a group of their own.
     *
     * [measures]: whether the times of a run may count, null if nobody knows, see [Tally.measures]. The target is only judged if they
     * may for every valid run of the group. The numbers are there all the same.
     */
    fun summary(reports: List<JSONObject>, measures: (JSONObject) -> Boolean?): JSONArray = JSONArray(reports.groupBy { r -> Run.of(r.getJSONObject("run")).let { Triple(it.arm, it.cold, it.seconds) } }.map { (group, all) ->
        val good = all.filter { it.optBoolean("valid", false) }
        val mode = group.first.mode
        val out = JSONObject().put("arm", group.first.code).put("cold", group.second).put("seconds", group.third)
            .put("runs", all.size).put("left out", all.size - good.size)
        // The reasons come from the bench itself, never from a text. Without them every number below only says "Chưa rõ".
        all.filter { it !in good }.flatMap { r -> r.optJSONArray("problems")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty() }.groupingBy { it }.eachCount()
            .let { why -> if (why.isNotEmpty()) out.put("left out because", why.entries.joinToString("; ") { "${it.key} (${it.value})" }) }
        if (mode != Mode.Texts) halts(good, out)
        if (mode == Mode.Stops) return@map out
        if (mode != Mode.Base) {
            val counts = good.map(measures)
            val open = counts.count { it == null }
            val unjudged = if (counts.all { it == true }) null else "không xét, ${counts.count { it == false }}/${good.size} lượt không đủ điều kiện đo" + if (open > 0) ", chưa rõ $open lượt" else ""
            fun at(s: Stats, p: Double): Any = if (s.n == 0) JSONObject.NULL else s.at(p) ?: "vô hạn"
            // Two results that are never mixed: a translation out of sight is a miss of the screen and says nothing about the engine.
            for ((name, screen) in PARTS) {
                val times = good.map { latencies(it, screen) }
                val stats = Stats(times.flatten())
                val rank = if (stats.n == 0) null else stats.upper(0.95)
                out.put("$name: p50 / p95", both(stats))
                    .put("$name: n", stats.n).put("$name: missing", stats.missing).put("$name: p50us", at(stats, .5)).put("$name: p95us", at(stats, .95))
                    .put("$name: p95 at most, 95 % sure", when { rank == null -> "Chưa rõ, thiếu mẫu"; else -> stats.at(rank.toDouble() / stats.n) ?: "vô hạn" })
                    .put("$name: p95us of each run", JSONArray(times.map { at(Stats(it), .95) }))
                    .put("$name: target 1500 ms", unjudged ?: if (group.second || rank == null) "Chưa đủ mẫu" else if (stats.meets(1_500_000)) "đạt" else "không đạt")
            }
            val hidden = good.flatMap { r -> sample(r).filter { it.getString("fate") == Fate.Hidden.name }.map { "run ${Run.of(r.getJSONObject("run")).index} segment ${it.getInt("segment")}" } }
            out.put("screen: ready in time but out of sight (bị khuất)", "${hidden.size} / ${good.sumOf { sample(it).size }}" + if (hidden.isEmpty()) "" else ": " + hidden.joinToString())
                .put("screen: runs in which a finger moved the list", good.mapNotNull { it.part("geometry") }.let { all -> if (all.isEmpty()) "Chưa rõ" else "${all.count { it.getInt("touches") > 0 }} / ${all.size}" })
                .put("engine alone p50 / p95", both(span(good, "started", "finished")))
        }
        if (mode != Mode.Base) good.flatMap { it.rows }.filter { !it.isNull("finished") }.let { all ->
            out.put("translations cut off at the length limit", "${all.count { it.optBoolean("truncated") }} / ${all.size}")
        }
        if (mode == Mode.Texts) {
            // Two sources, so that nobody has to guess which one the number comes from.
            for ((name, screen) in PARTS) {
                val (clips, locked) = good.flatMap { r -> sample(r).zip(latencies(r, screen)) }.partition { it.first.getString("clip").startsWith(CLIP) }
                out.put("$name: references of recordings p50 / p95", both(Stats(clips.map { it.second }))).put("$name: locked sentences p50 / p95", both(Stats(locked.map { it.second })))
            }
            out.put("different texts", good.flatMap { it.rows }.map { it.getString("clip") }.distinct().size)
        } else {
            out.put("speech end to final words p50 / p95", both(span(good, "speechEnd", "asrCommit")))
                .put("rtf of recognition", ratio(good) { it.part("asr")?.optLong("busyUs") })
            if (mode != Mode.Base) out.put("rtf of translation", ratio(good) { r -> r.takeIf { it.has("mtBusyUs") }?.getLong("mtBusyUs") })
                .put("speech start to first translation p50 / p95", both(span(good, "speechStart", "firstTarget") { !it.isNull("speechStart") }))
        }
        if (mode != Mode.Texts) for ((part, name) in listOf("closedWhileRecording" to "closed while recording, applied", "closedAfterStop" to "closed after Stop, not applied")) {
            val all = good.mapNotNull { it.part(part) }
            fun sum(name: String) = "${all.sumOf { it.getInt(name) }} / ${all.sumOf { it.getInt("segments") }}"
            out.put("$name: beginning lost", sum("lostBeginning")).put("$name: lỗi đảo nghĩa, negation lost with it", sum("lostNegation")).put("$name: lỗi đảo nghĩa, any negation changed", sum("changedNegation"))
        }
        if (mode != Mode.Texts) good.mapNotNull { it.part("closedAfterStop")?.part("kept") }.let { all ->
            fun sum(name: String) = all.sumOf { it.getInt(name) }
            out.put("kept away after Stop: segments, only because of an added negation", "${sum("segments")}, ${sum("negationOnlyAdded")}")
                .put("recordings with H11a, with H11b, H11b with a negation", "${all.count { it.getInt("h11a") > 0 }}, ${sum("h11b")}, ${sum("h11bNegation")} of ${all.size}")
                .put("kept away for nothing (chặn dư), of those with a reference", "${sum("needless")} / ${sum("withReference")}")
                .put("kept away without any wrong word, of those with a reference", "${sum("exact")} / ${sum("withReference")}")
        }
        good.mapNotNull { it.part("health") }.let { health ->
            val phone = health.map { h -> h.getJSONArray("phone").let { all -> List(all.length()) { all.getJSONObject(it) } } }.filter { it.isNotEmpty() }
            out.put("peak memory MB", health.maxOfOrNull { it.optLong("peakPssKb") }?.let { (it + 512) / 1024 } ?: "Chưa rõ")
                .put("battery C, first to highest", if (phone.isEmpty()) "Chưa rõ" else "${phone.first().first().getInt("batteryTenthC") / 10.0} > ${phone.flatten().maxOf { it.getInt("batteryTenthC") } / 10.0}")
                .put("highest thermal status", phone.flatten().maxOfOrNull { it.getInt("thermalStatus") } ?: "Chưa rõ")
        }
        good.mapNotNull { it.part("frame") }.let { frames ->
            val total = frames.sumOf { it.optLong("total") }
            out.put("slow frames", if (total == 0L) "Chưa rõ" else "${frames.sumOf { it.optLong("slow") }} / $total")
        }
        out
    })
}
