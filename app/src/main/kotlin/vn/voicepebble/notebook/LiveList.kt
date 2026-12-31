package vn.voicepebble.notebook

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Follow
import vn.voicepebble.bench.core.Line
import vn.voicepebble.bench.core.Wait
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/** The engine of the translation. The words of the person never wait for it. */
internal enum class Model { Loading, Ready, Missing, Broken }

internal val SOURCE_SIZE = 21.sp
internal val SOURCE_LINE = 30.sp
internal val TARGET_SIZE = 18.sp
internal val TARGET_LINE = 26.sp

/** Where the texts of the segments lie since the last layout. Only what is inside [frame] can be seen. */
internal class Rows {
    private class Spot(val text: Int?, val line: Float, val place: LayoutCoordinates)
    private val sources = HashMap<Int, Spot>()
    private val targets = HashMap<Int, Spot>()
    private var frame: LayoutCoordinates? = null
    var changed: () -> Unit = {}

    fun frame(place: LayoutCoordinates) { frame = place; changed() }
    /** [line]: the height of one line of the text in pixels. */
    fun source(segment: Int, line: Float, place: LayoutCoordinates) { sources[segment] = Spot(null, line, place); changed() }
    /** [text]: only whether it is another one than before. */
    fun target(segment: Int, text: Int?, line: Float, place: LayoutCoordinates) { targets[segment] = Spot(text, line, place); changed() }
    fun clear() { sources.clear(); targets.clear() }

    fun seen(): List<Seen> {
        val frame = frame?.takeIf { it.isAttached } ?: return emptyList()
        fun visible(spot: Spot?) = spot != null && spot.place.isAttached && frame.localBoundingBoxOf(spot.place, clipBounds = false).let {
            aLineIn(it.top, it.bottom, spot.line, frame.size.height)
        }
        return (sources.keys + targets.keys).mapNotNull { segment ->
            val words = visible(sources[segment])
            val target = targets[segment]?.takeIf { it.text != null && visible(it) }?.text
            if (words || target != null) Seen(segment, words, target) else null
        }
    }
}

/** Is at least one line of a text from [top] to [bottom] wholly between 0 and [height]? A strip of letters at the edge is nothing anybody has read. */
internal fun aLineIn(top: Float, bottom: Float, line: Float, height: Int): Boolean {
    if (bottom - top < line - 1) return false
    val first = top + ceil((maxOf(0f, -top) - 0.5f) / line).coerceAtLeast(0f) * line
    return first + line <= minOf(bottom, height.toFloat()) + 1
}

/** Keeps the end of the list in sight until a finger moves it, with the rule of [Follow], and says whether it does. */
internal class Reel(val list: LazyListState) {
    private val follow = Follow()
    private var ours = false
    var following by mutableStateOf(true); private set

    private fun moved(moving: Boolean) { follow.moved(moving, !list.canScrollForward); following = follow.on }

    /** [jump]: no movement, for people who switched animations off. */
    suspend fun run(jump: () -> Boolean) = coroutineScope {
        launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) moved(true) } }
        // Also what is no finger: a mouse wheel or a screen reader.
        launch { snapshotFlow { list.isScrollInProgress }.collect { moving -> if (moving && !ours) moved(true) else if (!moving && follow.touching) moved(false) } }
        while (true) {
            snapshotFlow { following && distance() > 0 }.first { it }
            // A finger takes the list away from this at any time. Then it waits until the list is back at its end.
            try { glide(jump) } catch (e: CancellationException) { ensureActive() }
        }
    }

    suspend fun toEnd() { follow.moved(false, true); following = true; glide { true } }

    /**
     * One movement for as long as new words come in, faster the more there is to go. A new movement for each word would start
     * slowly every time and never arrive.
     */
    private suspend fun glide(jump: () -> Boolean) {
        ours = true
        try {
            if (jump() && distance() > list.layoutInfo.viewportSize.height) list.scrollToItem(maxOf(0, list.layoutInfo.totalItemsCount - 1))
            list.scroll {
                var last = withFrameNanos { it }
                while (true) {
                    val rest = distance()
                    if (rest == 0) break
                    val all = jump() || rest > list.layoutInfo.viewportSize.height / 2
                    val now = if (all) last else withFrameNanos { it }
                    val part = rest * (1 - exp(-(now - last) / 45e6))
                    if (scrollBy(if (all) rest.toFloat() else ceil(maxOf(part, 1.0)).toFloat()) == 0f) break
                    last = now
                }
            }
        } finally { ours = false }
    }

    /** How far the lower edge of the last item is below the end of the list. Items that were not laid out yet count as long as the others. */
    private fun distance(): Int = list.layoutInfo.let { now ->
        val last = now.visibleItemsInfo.lastOrNull() ?: return 0
        val more = (now.totalItemsCount - 1 - last.index) * (now.visibleItemsInfo.sumOf { it.size } / now.visibleItemsInfo.size)
        maxOf(0, last.offset + last.size + more - now.viewportEndOffset + now.afterContentPadding)
    }
}

/** The segments while someone speaks: each with its words and right below them the translation. */
@Composable
internal fun LiveList(lines: List<Line>, direction: Direction, model: Model, reduced: Boolean, rows: Rows, modifier: Modifier = Modifier) {
    val reel = Reel(rememberLazyListState()).let { remember { it } }
    val jump by rememberUpdatedState(reduced)
    val scope = rememberCoroutineScope()
    var left by remember { mutableIntStateOf(0) }
    LaunchedEffect(reel) { reel.run { jump } }
    LaunchedEffect(reel.following) { left = lines.size }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned(rows::frame), reel.list, contentPadding = PaddingValues(bottom = 8.dp)) {
            items(lines, key = { it.segment }) { line ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Caption(line.label(direction), if (line.closed) Muted else Jade, bold = !line.closed)
                    Duo(line, model, rows)
                }
            }
        }
        // Outside the list, so that it covers no words and moves none when it comes.
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            if (!reel.following && reel.list.canScrollForward) {
                val more = lines.size - left
                Action("Về đoạn đang nói" + if (more > 0) " · $more đoạn mới" else "") { scope.launch { reel.toEnd() } }
            }
        }
    }
}

private fun name(language: String) = if (language == "vi") "Việt" else "Anh"
internal fun Line.label(direction: Direction) = (if (closed) "Đã chốt · " else "Bản tạm · ") + name((this.direction ?: direction).source)

/** Room for a translation with as many lines as its source from the start. It never gets smaller, so that nothing moves up again. */
@Composable
internal fun Duo(line: Line, model: Model, rows: Rows) {
    val room = remember { intArrayOf(1) }
    val one = with(LocalDensity.current) { SOURCE_LINE.toPx() }
    val source = @Composable {
        Text(line.text, Modifier.onGloballyPositioned { rows.source(line.segment, one, it) }, Ink, SOURCE_SIZE, lineHeight = SOURCE_LINE)
    }
    val target = @Composable { Under(line, model, rows) }
    Stack(room, source, target)
}

@Composable
internal fun Stack(room: IntArray, source: @Composable () -> Unit, target: @Composable () -> Unit) {
    Layout(listOf(source, target), Modifier.fillMaxWidth()) { (above, below), bounds ->
        val width = bounds.copy(minWidth = 0, minHeight = 0)
        val upper = above.map { it.measure(width) }
        val height = upper.sumOf { it.height }
        room[0] = maxOf(room[0], (height / SOURCE_LINE.toPx()).roundToInt())
        val lower = below.map { it.measure(width) }
        val free = maxOf(lower.sumOf { it.height }, (room[0] * TARGET_LINE.toPx()).roundToInt())
        val gap = 4.dp.roundToPx()
        layout(bounds.maxWidth, height + gap + free) {
            var y = 0
            for (item in upper) { item.placeRelative(0, y); y += item.height }
            y = height + gap
            for (item in lower) { item.placeRelative(0, y); y += item.height }
        }
    }
}

@Composable
private fun Under(line: Line, model: Model, rows: Rows) {
    val shown = line.translation
    val one = with(LocalDensity.current) { TARGET_LINE.toPx() }
    if (shown != null) Text(shown.text, Modifier.onGloballyPositioned { rows.target(line.segment, shown.text.hashCode(), one, it) }, Jade, TARGET_SIZE, lineHeight = TARGET_LINE,
        fontStyle = if (shown.stale) FontStyle.Italic else FontStyle.Normal)
    else Status(line, model)
}

/** Why there is no translation, once that needs a word. */
@Composable
internal fun Status(line: Line, model: Model, size: TextUnit = 16.sp) {
    val waits = line.wants && line.wait != Wait.Failed && line.wait != Wait.NoModel && model != Model.Missing && model != Model.Broken
    val late by produceState(0, line.segment, waits) {
        value = 0
        if (waits) { delay(300); value = 1; delay(2_700); value = 2 }
    }
    val text = when {
        line.text.isBlank() || line.direction == null -> null
        waits -> when (late) { 0 -> null; 1 -> "Đang dịch…"; else -> "Dịch lâu hơn dự kiến." }
        line.wait == Wait.Failed -> "Chưa dịch được"
        line.wants -> "Chỉ ghi bản gốc"
        else -> null
    }
    if (text != null) Text(text, color = Muted, fontSize = size, lineHeight = TARGET_LINE)
}
