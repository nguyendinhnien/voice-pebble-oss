package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Loads and uses everything once before the first run of a plan: both recognizers and both translation models, whatever the
 * plan measures. After one part failed the others are tried all the same, so that one look shows all that is wrong.
 *
 * This is no measurement. It fills the file cache of the phone and copies the translation models out of the APK, so every run
 * after it, a cold one too, loads faster than after a start of the phone. Its report says so and has times of its own.
 */
object Preflight {
    enum class Part(val code: String, val label: String) {
        HearVi("asr vi", "Nghe tiếng Việt"), HearEn("asr en", "Nghe tiếng Anh"), ToEn("mt vi-en", "Dịch Việt → Anh"), ToVi("mt en-vi", "Dịch Anh → Việt"),
    }

    /** A part calls `loaded` between loading and the first use. [step] gets the report after each part, in case the process dies in the next one. */
    fun run(tries: Map<Part, (loaded: () -> Unit) -> Unit>, clock: () -> Long = System::nanoTime, step: (JSONObject) -> Unit = {}): JSONObject {
        val began = clock()
        val parts = JSONArray()
        fun report(complete: Boolean) = JSONObject().put("check", "load").put("complete", complete).put("measurement", false)
            .put("warms", JSONArray(listOf("file cache", "translation models copied out of the APK"))).put("parts", JSONArray(parts.toString())).put("totalUs", (clock() - began) / 1000)
        for (part in Part.entries) {
            val from = clock()
            var ready: Long? = null
            val wrong = try {
                (tries[part] ?: throw Fault(Flaw.Open, "no way to try it"))({ ready = clock() })
                null
            } catch (e: Throwable) { reason(e) } // Also when a library is missing or memory runs out. The next part gets its turn.
            val end = clock()
            parts.put(JSONObject().put("part", part.code).put("ok", wrong == null).put("reason", wrong ?: JSONObject.NULL)
                .put("loadUs", ready?.let { (it - from) / 1000 } ?: JSONObject.NULL).put("useUs", ready?.let { (end - it) / 1000 } ?: JSONObject.NULL))
            step(report(false))
        }
        return report(true)
    }

    private fun parts(report: JSONObject?) = report?.optJSONArray("parts")?.let { all -> List(all.length()) { all.getJSONObject(it) } }.orEmpty().associateBy { it.optString("part") }

    /** Only if every part was tried and went well. Null: the process left nothing behind. */
    fun ready(report: JSONObject?) = report?.optBoolean("complete") == true && parts(report).let { found -> Part.entries.all { found[it.code]?.optBoolean("ok") == true } }

    /** One line for each part, for the screen. */
    fun lines(report: JSONObject?): List<String> = parts(report).let { found ->
        Part.entries.map { part ->
            val one = found[part.code]
            when {
                one == null -> "CHƯA THỬ · ${part.label}"
                one.optBoolean("ok") -> "ĐẠT · ${part.label} · nạp ${one.getLong("loadUs") / 1000} ms, dùng thử ${one.getLong("useUs") / 1000} ms"
                else -> "TRƯỢT · ${part.label} · ${one.getString("reason")}"
            }
        }
    }

    /** The first four seconds of speech are enough to see whether words come out. */
    fun excerpt(clip: Clip, sound: ShortArray) = sound.copyOf(minOf(sound.size, clip.from.toInt() + 4 * 16_000))

    /** The shortest recording with speech, so that the check stays short. */
    fun sample(clips: List<Clip>, lang: String) = clips.filter { it.lang == lang && !it.silent }.minBy { it.samples }

    /** Loads one translation model and translates one sentence. */
    fun saying(engines: Engines, direction: Direction, text: () -> String): (loaded: () -> Unit) -> Unit = { loaded ->
        engines.open(direction).use { engine ->
            loaded()
            if (engine.translate(text()) { false }?.text.isNullOrBlank()) throw Fault(Flaw.Silent, "translation")
        }
    }
}

/**
 * The order of one plan: the check, then its runs one after another. If any part of the check failed, there is no run at all.
 * [note] hears of every change of the state, so that it can be written down.
 */
class Course(val runs: List<Run>, val name: String = "", private val note: (Course) -> Unit = {}) {
    enum class State { Check, Runs, Refused, Stopped, Done }

    var state = State.Check; private set(value) { field = value; note(this) }
    /** How many runs are over. */
    var over = 0; private set
    val busy get() = state == State.Check || state == State.Runs
    /** What runs now or next. */
    val run get() = if (state == State.Runs) runs[over] else null
    init { note(this) }

    fun checked(report: JSONObject?) {
        if (state == State.Check) state = if (!Preflight.ready(report)) State.Refused else if (runs.isEmpty()) State.Done else State.Runs
    }
    fun ran() { if (state == State.Runs && ++over == runs.size) state = State.Done }
    fun stop() { if (busy) state = State.Stopped }
}
