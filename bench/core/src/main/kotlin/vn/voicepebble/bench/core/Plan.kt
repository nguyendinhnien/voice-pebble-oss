package vn.voicepebble.bench.core

import org.json.JSONObject

/**
 * Base: recognition only, no translation model loaded. Texts: translation only, of the right words and without any sound.
 * Finals: both, closed segments. Partials: both, resting partials too. Stops: like Finals, but each recording is a session of its
 * own and Stop is pressed in the middle of a sentence.
 */
enum class Mode(val code: String) { Base("nen"), Texts("loi-chuan"), Finals("cho-chot"), Partials("dich-tam"), Stops("dung-giua-cau") }

/** [clock]: the recognizer may measure how long it takes. v0.1 gives it no clock, so false is what people have today. */
data class Arm(val direction: Direction, val mode: Mode, val clock: Boolean = false) {
    val code get() = "${direction.code}/${mode.code}${if (clock) "/dong-ho" else ""}"
}

/**
 * One recording in a process of its own. Cold: only its first segment counts, and nothing ran before it in that process.
 * [index] is the round. All arms of a round play the same recordings in the same order. A Texts run takes as long as its
 * texts take, and a Stops run as long as its recordings, so their [seconds] are 0.
 */
data class Run(val arm: Arm, val cold: Boolean, val index: Int, val seconds: Int) {
    /** The second pass takes time and heat, so long sessions do it once for each arm. */
    val second get() = cold || index == 0
    /** Seconds of rest before the next run. Long sessions heat the phone. */
    val rest get() = if (cold) 5 else if (seconds == 0) 60 else 300

    fun json(): JSONObject = JSONObject().put("direction", arm.direction.code).put("mode", arm.mode.code).put("clock", arm.clock)
        .put("cold", cold).put("index", index).put("seconds", seconds)

    companion object {
        fun of(json: JSONObject) = Run(Arm(Direction.of(json.getString("direction"))!!, Mode.entries.first { it.code == json.getString("mode") },
            json.getBoolean("clock")), json.getBoolean("cold"), json.getInt("index"), json.getInt("seconds"))
    }
}

/** Docs: PLAN.md, sections 3 and 7. */
object Plans {
    const val SESSION = 300
    const val COLD = 20
    const val WARMUP = 60

    private fun rounds(arms: List<Arm>, count: Int) = (0 until count).flatMap { round ->
        (if (round % 2 == 0) arms else arms.reversed()).map { Run(it, false, round, if (it.mode == Mode.Texts || it.mode == Mode.Stops) 0 else SESSION) }
    }

    /** Shows that everything works. Its numbers are no result. */
    val trial = Direction.entries.flatMap { listOf(Run(Arm(it, Mode.Texts), false, 0, 0), Run(Arm(it, Mode.Finals), false, 0, 60), Run(Arm(it, Mode.Stops), false, 0, 0)) }

    /** Everything once. Finds what fails, runs out of memory or is far too slow. Never proves that something is fast enough. */
    val screening = Direction.entries.flatMap { d -> List(5) { Run(Arm(d, Mode.Finals), true, it, COLD) } + rounds(Mode.entries.map { Arm(d, it) }, 1) }

    /** Three sessions for each arm. The arms alternate and the second round runs backwards, so that heat spreads evenly. */
    val full = Direction.entries.flatMap { d ->
        List(20) { Run(Arm(d, Mode.Finals), true, it, COLD) } + rounds(Mode.entries.map { Arm(d, it) }, 3)
    }

    /** The recognizer with and without a clock, otherwise the same. It shows a difference and not where that comes from. */
    val clock = Direction.entries.flatMap { d -> rounds(listOf(Arm(d, Mode.Finals), Arm(d, Mode.Finals, clock = true)), 2) }

    val all = linkedMapOf("Thử app" to trial, "Đo nhanh" to screening, "Đo đủ" to full, "So đồng hồ ASR" to clock)

    /** Whether the times of a plan can be a result at all. Null: no such plan. */
    fun measures(name: String?) = all[name]?.let { it !== trial }
}

/** [clip] starts [at] milliseconds after the start of the recording. */
data class Turn(val clip: Clip, val at: Long) {
    val end get() = at + clip.samples / 16
    val speechEnd get() = at + clip.to / 16
    val speechStart get() = at + clip.from / 16
}

/**
 * Clips of one language, one after another with silence between them until [seconds] are over. The silence is longer than
 * the 1.6 s after which the recognizer closes a sentence. [shift] picks the first clip, so that rounds do not all start alike.
 */
fun playlist(clips: List<Clip>, lang: String, seconds: Int, shift: Int, gapMs: Long = 2500): List<Turn> {
    val mine = clips.filter { it.lang == lang }
    require(mine.any { !it.silent }) { "no speech in $lang" }
    val result = ArrayList<Turn>()
    var at = 500L
    var i = shift
    while (at < seconds * 1000L) {
        val turn = Turn(mine[i++ % mine.size], at)
        if (turn.end > seconds * 1000L && result.any { !it.clip.silent }) break
        result += turn
        at = turn.end + gapMs
    }
    return result
}

/** For a cold run the first clip must speak. */
fun coldPlaylist(clips: List<Clip>, lang: String, shift: Int) =
    clips.filter { it.lang == lang && !it.silent }.let { listOf(Turn(it[shift % it.size], 500L)) }

/** A recording that ends while someone speaks. [length]: milliseconds until Stop is pressed. */
data class Cut(val turn: Turn, val length: Long)

/** Every clip once, stopped after 60, 35 or 85 % of its speech, another part in each round. */
fun cuts(clips: List<Clip>, lang: String, round: Int): List<Cut> = clips.filter { it.lang == lang && !it.silent }.map { clip ->
    val turn = Turn(clip, 500)
    Cut(turn, turn.speechStart + (turn.speechEnd - turn.speechStart) * listOf(60, 35, 85)[round % 3] / 100)
}

/** One text to translate without any sound. [key] is all that may stand next to a number. */
data class Sentence(val key: String, val direction: Direction, val text: String, val reference: String)

/** mt/eval/sentences.tsv: key, category, source, reference, facts, origin. Checked against its SHA256 before packaging. */
fun sentences(table: String): List<Sentence> = table.trimEnd('\n').split("\n").drop(1).map { line ->
    val cells = line.split("\t")
    Sentence(cells[0], Direction.of(cells[0].substringBefore('.')) ?: throw BadPack("direction of a sentence"), cells[2], cells[3])
}

/**
 * What a Texts run translates: the references of the recordings and the locked sentences, each once. References of recordings
 * have no translation to compare with. [shift] picks the first one.
 */
fun reading(clips: List<Clip>, locked: List<Sentence>, direction: Direction, shift: Int): List<Sentence> {
    val all = clips.filter { it.lang == direction.source && !it.silent }.map { Sentence(CLIP + it.key, direction, it.reference, "") } + locked.filter { it.direction == direction }
    val mine = all.filter { it.text.isNotBlank() }
    return List(mine.size) { mine[(it + shift * 7) % mine.size] }
}
const val CLIP = "clip/"

/** The sound of [turns] by position, silence in between and for [tailMs] after the last one. */
class Tape(private val turns: List<Turn>, tailMs: Long = 2500, private val sound: (Clip) -> ShortArray) {
    val samples = (turns.last().end + tailMs) * 16
    private var clip: Clip? = null
    private var pcm = ShortArray(0)

    fun read(at: Long, into: FloatArray, count: Int) {
        for (k in 0 until count) into[k] = 0f
        for (turn in turns) {
            val start = turn.at * 16
            val from = maxOf(at, start)
            val to = minOf(at + count, start + turn.clip.samples)
            if (from >= to) continue
            if (clip != turn.clip) { pcm = sound(turn.clip); clip = turn.clip }
            for (k in from until to) into[(k - at).toInt()] = pcm[(k - start).toInt()] / 32768f
        }
    }
}
