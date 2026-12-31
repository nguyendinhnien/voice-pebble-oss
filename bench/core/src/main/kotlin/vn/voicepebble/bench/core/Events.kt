package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/** What TinyASR reports, with every word and its time. v0.1 joins all of it into one string. */
sealed interface AsrEvent {
    /** Final words after all earlier ones. The recognizer never changes them. */
    data class Commit(val words: List<Spoken>) : AsrEvent
    /** All words that are not final yet. Replaces the previous partial. */
    data class Partial(val words: List<Spoken>) : AsrEvent
    /** The end-of-turn head at a pause. Only models that have one report it, the Vietnamese model does not. */
    data class Turn(val at: Long, val p: Double) : AsrEvent
}

/** [offset]: where this stream starts in the recording, in milliseconds. */
fun asrEvents(json: String, offset: Long = 0): List<AsrEvent> = JSONArray(json).objects().map { event ->
    when (val type = event.getString("type")) {
        "commit" -> AsrEvent.Commit(spoken(event.getJSONArray("words"), offset))
        "partial" -> AsrEvent.Partial(spoken(event.getJSONArray("open"), offset) + spoken(event.getJSONArray("tail"), offset))
        "eou" -> AsrEvent.Turn(offset + millis(event.getDouble("at")), event.getDouble("p"))
        // "replace" needs the paragraph model, which is not loaded. It would break the segments, so it must not pass unseen.
        else -> throw IllegalStateException("ASR event $type")
    }
}

/** One piece of the second pass. */
fun asrPiece(json: String, offset: Long = 0) = spoken(JSONArray(json), offset)

private fun spoken(words: JSONArray, offset: Long) = words.objects().map {
    Spoken(it.getString("text"), offset + millis(it.getDouble("start")), offset + millis(it.getDouble("end")), it.optBoolean("join", false))
}
private fun millis(seconds: Double) = (seconds * 1000).roundToLong()
private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

/** Every commit is one segment. Numbers go up and are never used again in a recording, so late results cannot mix. */
class Segments(first: Int = 0) {
    var open = first; private set

    fun on(events: List<AsrEvent>, partial: (Int, String) -> Unit, commit: (Int, String, Time) -> Unit) {
        for (event in events) when (event) {
            is AsrEvent.Commit -> if (event.words.isNotEmpty()) commit(open++, event.words.sentence(), Time(event.words.first().from, event.words.last().to))
            is AsrEvent.Partial -> if (event.words.isNotEmpty()) partial(open, event.words.sentence())
            is AsrEvent.Turn -> Unit
        }
    }
}
