package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether the list goes to its end when something in it changes. It does until a finger moves it. From then on it stays where
 * the reader put it, whatever comes in: new words, a new translation. When the reader has brought it back to its end and let
 * go, it follows again.
 */
class Follow {
    var on = true; private set
    /** A finger moves the list, or its swing still does. */
    var touching = false; private set
    /** How often a finger moved the list. */
    var touches = 0; private set

    /** A new recording. A finger that is on the list just now still counts. */
    fun clear() { on = !touching; touches = if (touching) 1 else 0 }

    /** The list began or ended to move by hand. [atEnd]: the last segment is on screen with its lower edge. */
    fun moved(moving: Boolean, atEnd: Boolean) {
        if (moving && !touching) touches++
        on = !moving && atEnd
        touching = moving
    }
}

/** A text in the list, in pixels from the upper edge of the list. [bottom] is the end of its words, not of the room kept free for more. */
class Block(val top: Int, val bottom: Int, val lines: Int) {
    fun inside(height: Int) = top < height && bottom > 0
}

/** A segment in the list. [ready]: the translation of [version] is in it. */
class Spot(val segment: Int, val version: Int, val ready: Boolean, val top: Int, val bottom: Int, val source: Block, val target: Block)

/** One frame. [hidden]: segments whose translation is there and has never been inside the list. [fresh]: what stands there for the first time. */
class Look internal constructor(
    internal val at: Long, internal val height: Int, internal val following: Boolean, internal val touching: Boolean, internal val touches: Int,
    val hidden: List<Int>, internal val rows: List<Spot>, val fresh: List<Drawn>,
) {
    /** When it stood on the display. Only known for frames with something fresh. */
    var presented: Long? = null
}

/**
 * What can be seen of the transcript, and a log of where it lay, so that a translation out of sight can be explained later.
 * Numbers only: neither [Spot] nor the log has a place for a text. Frames that change nothing of this are not logged.
 */
class Sight(private val follow: Follow, private val limit: Int = 1_000) {
    private val seen = HashSet<Drawn>()
    private val read = HashSet<Pair<Int, Int>>()
    private val unseen = HashSet<Pair<Int, Int>>()
    private val looks = ArrayList<Look>()
    private var dropped = 0
    private var last: Any? = null

    /**
     * Segment and version of every translation that some frame was drawn without: it belonged to the words of its segment then,
     * and nobody had seen it yet. It stays in here when it is seen later, and when other words take its place.
     */
    val missed: Set<Pair<Int, Int>> get() = unseen

    fun clear() { seen.clear(); read.clear(); unseen.clear(); looks.clear(); dropped = 0; last = null }

    /** Right before a frame is drawn. [rows]: what the list holds then, [lines]: the whole transcript. */
    fun look(at: Long, height: Int, rows: List<Spot>, lines: List<Line>): Look {
        val fresh = rows.mapNotNull { row ->
            val words = row.source.inside(height)
            val target = row.ready && row.target.inside(height)
            if (words || target) Drawn(row.segment, row.version, row.version.takeIf { target }, words) else null
        }.filter { it !in seen }
        seen += fresh
        for (item in fresh) if (item.target != null) read += item.segment to item.target
        val out = lines.filter { it.current.target != null && (it.segment to it.shown) !in read }.map { it.segment to it.shown }
        unseen += out
        val hidden = out.map { it.first }
        val look = Look(at, height, follow.on, follow.touching, follow.touches, hidden, rows, fresh)
        val state = listOf(height, follow.on, follow.touching, hidden)
        if (state != last || fresh.any { it.target != null }) if (looks.size < limit) looks += look else dropped++
        last = state
        return look
    }

    /** Times are microseconds after [start], as in [Report.run]. */
    fun json(start: Long): JSONObject = JSONObject().put("touches", follow.touches).put("dropped", dropped).put("columns", JSONArray(COLUMNS))
        .put("looks", JSONArray(looks.map { look ->
            JSONObject().put("drawUs", (look.at - start) / 1000).put("presentUs", look.presented?.let { (it - start) / 1000 } ?: JSONObject.NULL)
                .put("height", look.height).put("following", look.following).put("touching", look.touching).put("touches", look.touches)
                .put("hidden", JSONArray(look.hidden)).put("rows", JSONArray(look.rows.map { r ->
                    JSONArray(listOf(r.segment, r.version, if (r.ready) 1 else 0, r.top, r.bottom, r.source.top, r.source.bottom, r.source.lines, r.target.top, r.target.bottom, r.target.lines))
                }))
        }))

    private companion object {
        val COLUMNS = listOf("segment", "version", "ready", "top", "bottom", "sourceTop", "sourceBottom", "sourceLines", "targetTop", "targetBottom", "targetLines")
    }
}
