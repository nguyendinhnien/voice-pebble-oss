package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The words of one run, to be judged later. A file of its own, because [Report] never has a text. Only for the recordings
 * and sentences inside the APK. Never for an imported pack, and nothing of this goes to a log.
 */
object Script {
    fun run(run: Run, turns: List<Turn>, texts: List<Sentence>, transcript: Transcript, recorder: Recorder): JSONObject {
        fun turn(line: Line) = line.time?.let { t -> turns.lastOrNull { it.at <= (t.from + t.to) / 2 } }
        val rows = transcript.lines.map { line ->
            val text = texts.getOrNull(line.segment)
            JSONObject().put("segment", line.segment).put("clip", turn(line)?.clip?.key ?: text?.key ?: JSONObject.NULL)
                .put("reference", known(turn(line)?.clip?.reference ?: text?.text))
                .put("reference translation", known(text?.reference))
                .put("shown", line.text).put("translation", line.current.target?.text ?: JSONObject.NULL)
                .put("translation cut off at the length limit", recorder.rows[line.segment to line.shown]?.truncated == true)
                .put("heard first", said(line, Role.Heard)).put("at stop", said(line, Role.Stop)).put("finish", said(line, Role.Finish)).put("second", said(line, Role.Second))
                .put("lost beginning", line.cut?.let { JSONObject().put("words", it).put("before", line.reading(Role.Cut)?.text ?: JSONObject.NULL).put("lỗi đảo nghĩa", Doubt.Negation in line.ending).put("on screen now", if (line.headless) "without" else "other") } ?: JSONObject.NULL)
                .put("end not on screen", line.missing ?: JSONObject.NULL)
                .put("finish case", open(line)?.let { choice(line, it, Role.Finish) }?.put("right in the words of the rule", needless(line, transcript.caution, turn(line)?.clip?.reference)) ?: JSONObject.NULL)
                .put("second case", choice(line, line.reading(Role.Finish) ?: line.current, Role.Second) ?: JSONObject.NULL)
        }
        val loose = transcript.loose.map { JSONObject().put("segments", JSONArray(it.segments)).put("text", it.text).put("why", JSONArray(it.why.map(Doubt::name))) }
        return JSONObject().put("run", run.json()).put("lines", JSONArray(rows)).put("not placed", JSONArray(loose))
    }

    private fun known(text: String?): Any = text?.takeIf { it.isNotBlank() } ?: "Chưa rõ"
    private fun said(line: Line, role: Role): Any = line.reading(role)?.text ?: JSONObject.NULL
    /** What stood there at Stop, if the segment was still open then. */
    private fun open(line: Line) = line.reading(Role.Stop)?.takeIf { !line.early }

    /** Would the end of the live pass have been right about the negation or the beginning? Only asked where the decided rule keeps it away. */
    private fun needless(line: Line, caution: Caution, reference: String?): Any = Report.away(line, caution)
        ?.let { (before, after) -> reference?.takeIf { it.isNotBlank() }?.let { kept(it, before, after).needless } ?: "Chưa rõ" } ?: JSONObject.NULL

    /** What each rule does with the same two texts. The label is for a person: is there a real name in the place that changed? */
    private fun choice(line: Line, before: Reading, role: Role): JSONObject? {
        val after = line.reading(role)?.takeIf { it.version != before.version } ?: return null
        val why = doubts(before.text, after.text, role)
        return JSONObject().put("before", before.text).put("after", after.text).put("words seen changed", difference(before.text, after.text).replaced)
            .put("why", JSONArray(why.map(Doubt::name))).put("new segment", before.text.isBlank()).put("lỗi đảo nghĩa", Doubt.Negation in why && before.text.isNotBlank()).put("on screen now", if (line.shown == after.version) "after" else if (line.shown == before.version) "before" else "other")
            .put("keeps before", JSONObject(Ask.entries.associate { it.name to it.holds(why) })).put("real name", "Chưa ghi")
    }
}
