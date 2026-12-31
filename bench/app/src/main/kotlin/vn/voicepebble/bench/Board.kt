package vn.voicepebble.bench

import android.app.Activity
import android.graphics.Typeface
import android.hardware.SyncFence
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.text.SpannableString
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.FrameMetrics
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONObject
import vn.voicepebble.bench.core.Block
import vn.voicepebble.bench.core.Drawn
import vn.voicepebble.bench.core.Follow
import vn.voicepebble.bench.core.Line
import vn.voicepebble.bench.core.Sight
import vn.voicepebble.bench.core.Spot
import vn.voicepebble.bench.core.Transcript

/**
 * The transcript as a list with one item for each segment, and the time when a text really stood on the display. Only
 * what is inside the visible part of the list counts, see [Sight]. Any change keeps the end of the list in sight, or else
 * the place where the reader left it, see [Follow].
 */
internal class Board(private val activity: Activity, private val presented: (List<Drawn>, Long) -> Unit) {
    private val thread = HandlerThread("frames").apply { start() }
    private val side = Handler(thread.looper)
    private val main = Handler(activity.mainLooper)
    private var lines = emptyList<Line>()
    private val follow = Follow()
    private val sight = Sight(follow)
    var total = 0; private set
    var slow = 0; private set
    /** Frames the system could not time. A run with any of them is not valid. */
    var untimed = 0; private set
    val method = if (Build.VERSION.SDK_INT >= 35) "present-fence" else "frame-commit"

    private val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = lines[position].segment.toLong()
        override fun hasStableIds() = true
        override fun getView(position: Int, old: View?, parent: ViewGroup) = ((old ?: Item(activity)) as Item).apply { bind(lines[position]) }
    }

    val view = ListView(activity).apply {
        adapter = this@Board.adapter
        divider = null
        isStackFromBottom = true
        viewTreeObserver.addOnPreDrawListener { visible(); true }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(list: AbsListView, state: Int) {
                val last = list.getChildAt(list.childCount - 1)
                follow.moved(state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE, last == null || list.lastVisiblePosition == lines.size - 1 && last.bottom <= list.height)
                aim()
            }
            override fun onScroll(list: AbsListView, first: Int, visible: Int, total: Int) = Unit
        })
    }

    private val metrics = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
        val limit = if (Build.VERSION.SDK_INT >= 31) frame.getMetric(FrameMetrics.DEADLINE) else 16_666_667L
        val late = frame.getMetric(FrameMetrics.TOTAL_DURATION) > limit
        main.post { total++; if (late) slow++ }
    }

    init { activity.window.addOnFrameMetricsAvailableListener(metrics, side) }

    /** Translations a frame was drawn without. The end of the run needs them. */
    val missed get() = sight.missed

    /** A new recording. Its segment numbers start again. */
    fun clear() { sight.clear(); follow.clear(); show(null); total = 0; slow = 0; untimed = 0 }

    fun show(transcript: Transcript?) {
        lines = transcript?.lines.orEmpty()
        aim()
        adapter.notifyDataSetChanged()
    }

    /** What the next layout of changed data does: put the lower edge of the last item at the end of the list, or leave the first visible item where it is. */
    private fun aim() { view.transcriptMode = if (follow.on) AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL else AbsListView.TRANSCRIPT_MODE_DISABLED }

    private fun visible() {
        val look = sight.look(System.nanoTime(), view.height, (0 until view.childCount).mapNotNull { (view.getChildAt(it) as Item).spot() }, lines)
        if (look.fresh.isEmpty()) return
        time { at -> if (at == null) untimed++ else { look.presented = at; presented(look.fresh, at) } }
    }

    /** Where everything lay, with the sizes that decide how many lines fit. No text. */
    fun geometry(start: Long): JSONObject = sight.json(start).put("width", view.width).put("density", activity.resources.displayMetrics.density.toDouble())
        .put("fontScale", activity.resources.configuration.fontScale.toDouble()).put("sourceTextPx", px(SOURCE)).put("targetTextPx", px(TARGET))

    private fun px(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, activity.resources.displayMetrics).toDouble()

    /** Must be called while the frame is being prepared, so that the answer is about this frame. */
    private fun time(done: (Long?) -> Unit) {
        if (Build.VERSION.SDK_INT < 35) return view.viewTreeObserver.registerFrameCommitCallback { System.nanoTime().let { main.post { done(it) } } }
        val surface = view.rootSurfaceControl ?: return done(null)
        val transaction = SurfaceControl.Transaction().addTransactionCompletedListener({ side.post(it) }) { stats ->
            val at = stats.presentFence.use { fence -> fence.awaitForever(); fence.signalTime }
            main.post { done(at.takeIf { it != SyncFence.SIGNAL_TIME_INVALID && it != SyncFence.SIGNAL_TIME_PENDING }) }
        }
        surface.applyTransactionOnDraw(transaction)
    }

    fun close() { activity.window.removeOnFrameMetricsAvailableListener(metrics); thread.quitSafely() }

    /** The translation has room for as many lines as the source from the start, so that it rarely moves anything. */
    private class Item(activity: Activity) : LinearLayout(activity) {
        private val source = TextView(activity).apply { textSize = SOURCE; setTextColor(0xFF1B1B1B.toInt()) }
        private val target = TextView(activity).apply { textSize = TARGET; setTextColor(0xFF00695C.toInt()) }
        private val note = TextView(activity).apply { textSize = 13f; text = "Đã bỏ phần đầu"; setTextColor(0xFF8A4B00.toInt()) }
        private var line: Line? = null

        init {
            orientation = VERTICAL
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(source); addView(note); addView(target)
        }

        fun bind(next: Line) {
            line = next
            source.text = SpannableString(next.text).apply {
                for (part in next.marks?.parts.orEmpty()) if (part.afterStart < part.afterEnd) setSpan(UnderlineSpan(), part.afterStart, part.afterEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            note.visibility = if (next.headless) VISIBLE else GONE
            target.visibility = if (next.direction == null) GONE else VISIBLE
            target.text = next.translation?.text.orEmpty()
            target.setTypeface(null, if (next.translation?.stale == true) Typeface.ITALIC else Typeface.NORMAL)
        }

        /** A view that was just made knows how many lines the source has only after it was measured, so the room is set here. */
        override fun onMeasure(width: Int, height: Int) {
            super.onMeasure(width, height)
            val lines = maxOf(1, source.lineCount)
            if (target.minLines == lines) return
            target.minLines = lines
            target.forceLayout()
            super.onMeasure(width, height)
        }

        fun spot(): Spot? {
            val line = line ?: return null
            fun block(text: TextView) = if (text.visibility == GONE) Block(0, 0, 0) else (top + text.top).let { Block(it, it + (text.layout?.height ?: 0), text.lineCount) }
            return Spot(line.segment, line.shown, line.current.target != null, top, bottom, block(source), block(target))
        }
    }

    private companion object { const val SOURCE = 21f; const val TARGET = 18f }
}
