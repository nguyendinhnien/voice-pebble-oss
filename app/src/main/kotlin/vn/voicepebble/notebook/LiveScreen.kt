package vn.voicepebble.notebook

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vn.voicepebble.bench.core.Clip
import vn.voicepebble.bench.core.Content
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Wait
import kotlinx.coroutines.delay
import vn.voicepebble.bench.core.Line as Segment

internal const val PLAYING = "Đang phát mẫu có sẵn, không dùng mic"
internal const val TRIAL = "Thử nghiệm"

/** Before a recording: write a note as in v0.1, or translate while speaking. */
@Composable
internal fun Modes(live: Live, large: Boolean) {
    val modes = listOf(null) + Direction.entries
    val option: @Composable (Direction?, Modifier) -> Unit = { mode, modifier ->
        val on = live.state.mode == mode
        Box(modifier.heightIn(min = 48.dp).background(if (on) Jade else Color.Transparent, CircleShape)
            .selectable(on, role = Role.RadioButton) { live.choose(mode) }.padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(mode?.title ?: "Ghi chú", color = if (on) Paper else Jade, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
    val group = Modifier.fillMaxWidth().selectableGroup().border(1.5.dp, Jade, if (large) RoundedCornerShape(24.dp) else CircleShape).padding(3.dp)
    if (large) Column(group) { for (mode in modes) option(mode, Modifier.fillMaxWidth()) }
    else Row(group) { for (mode in modes) option(mode, Modifier.weight(1f)) }
}

@Composable
internal fun ColumnScope.LiveScreen(live: Live, mic: () -> Unit, settings: () -> Unit, copy: (String) -> Unit, share: (String) -> Unit,
    height: Dp, large: Boolean, ime: Boolean, reduced: Boolean) {
    val s = live.state
    val rows = remember(s.transcript?.session) { Rows() }
    FrameProbe(rows, live::look, live::presented)
    when (s.page) {
        LivePage.Idle -> Unit
        LivePage.Samples -> SampleList(live)
        LivePage.Review -> Review(live, rows, copy, share, ime, large)
        else -> Recording(live, rows, mic, settings, height, large, reduced)
    }
}

// Samples

@Composable
private fun ColumnScope.SampleList(live: Live) {
    val s = live.state
    BackHandler(onBack = live::hideSamples)
    var credits by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlyphButton("Quay lại", Mark.Back, action = live::hideSamples)
        Text("Phát mẫu thử", Modifier.semantics { heading() }, Ink, 23.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp)
    }
    Caption("Mẫu có sẵn trong app, không dùng mic. Âm đi qua đúng đường ghi, nhận dạng và dịch. $TRIAL.")
    Action("Nguồn và giấy phép của mẫu") { live.credits { credits = it } }
    credits?.let { Choice("Nguồn và giấy phép", it, "Đóng", { credits = null }, "Xong") { credits = null } }
    s.message?.let { Feedback(it, Red) }
    if (s.clips.isEmpty() && s.message == null) Caption("Đang mở mẫu…")
    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        for (direction in Direction.entries) {
            val clips = s.clips.playable(direction.source)
            if (clips.isEmpty()) continue
            item(key = direction.code) {
                Text(direction.title, Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() }, Jade, 19.sp, fontWeight = FontWeight.Bold)
            }
            items(clips, key = { it.key }) { clip ->
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button) { live.play(clip) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${clip.label()} · ${duration(clip.samples)}", color = Ink, fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                        Caption("${clip.key} · ${clip.license}")
                    }
                    Symbol(Mark.Play)
                }
                HorizontalDivider(color = Line)
            }
        }
    }
}

// While someone speaks

@Composable
private fun ColumnScope.Recording(live: Live, rows: Rows, mic: () -> Unit, settings: () -> Unit, height: Dp, large: Boolean, reduced: Boolean) {
    val s = live.state
    val compact = height < 660.dp || large
    val paused = s.page == LivePage.Paused
    BackHandler(!paused) { live.pause() }
    BackHandler(paused, live::discard)
    var canResume by remember { mutableStateOf(paused) }
    LaunchedEffect(paused) {
        canResume = false
        if (paused) { delay(android.view.ViewConfiguration.getDoubleTapTimeout().toLong()); canResume = true }
    }
    val interrupted = paused && s.message != null
    val status = when (s.page) {
        LivePage.Opening -> "Đang chuẩn bị…"
        LivePage.Pausing -> "Đang tạm dừng"
        LivePage.Paused -> if (interrupted) "Đã gián đoạn" else "Đã tạm dừng"
        else -> if (s.clip != null) "Đang phát" else "Đang ghi"
    }
    val detail = when { s.clip != null -> PLAYING; paused -> "Mic đã tắt"; else -> s.reading?.sound?.label.orEmpty() }
    val clock = duration(s.samples)
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$status, ${s.direction.title}, $clock. $detail" }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (height > 420.dp) Pebble(if (compact) 64.dp else 88.dp, paused = paused, interrupted = interrupted, reading = s.reading, reduced = reduced)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.page == LivePage.Recording) { Box(Modifier.size(11.dp).background(Red, CircleShape)); Spacer(Modifier.width(8.dp)) }
                Text("$status  │  $clock", color = Ink, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
            }
            Caption("${s.direction.title} · $TRIAL", Jade, bold = true)
            Caption(detail, if (s.clip != null) Ink else Muted, Modifier.heightIn(min = 22.dp))
        }
    }
    Engine(live)
    s.storageError?.let { Feedback(it, Red) }
    s.message?.let { Feedback(it, if (interrupted) Red else Jade) }
    if (paused) {
        if (s.message?.contains("quyền") == true) Action("Mở cài đặt", onClick = settings)
        Action("Bỏ bản nháp…", onClick = live::discard)
    }
    Spacer(Modifier.height(if (compact) 4.dp else 12.dp))
    if (s.lines.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth()) {
        if (s.page == LivePage.Recording && s.samples > 6L * SAMPLE_RATE && s.clip == null) Caption("Chưa có chữ. Hãy thử nói gần mic hơn ở nơi yên tĩnh.")
        else if (s.page == LivePage.Recording) Caption("Lời gốc và bản dịch hiện ở đây khi bạn nói.")
    } else LiveList(s.lines, s.direction, s.model, reduced, rows, Modifier.weight(1f).fillMaxWidth())
    if (s.page == LivePage.Opening) {
        Action("Hủy", Modifier.fillMaxWidth(), outline = true) { live.pause() }
        return
    }
    val left: @Composable (Modifier) -> Unit = { mod ->
        if (paused) Action("Tiếp tục", mod, Mark.Play, outline = true, enabled = canResume) { if (s.clip != null) live.record() else mic() }
        else Action("Tạm dừng", mod, Mark.Pause, outline = true, enabled = s.page == LivePage.Recording) { live.pause() }
    }
    if (large) {
        left(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Action("Dừng", Modifier.fillMaxWidth(), Mark.Stop, primary = true, onClick = live::stop)
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        left(Modifier.weight(1f))
        Action("Dừng", Modifier.weight(1f), Mark.Stop, primary = true, onClick = live::stop)
    }
}

/** Says what is wrong with the translation. The words of the person are there all the same. */
@Composable
private fun Engine(live: Live) {
    val text = when (live.state.model) {
        Model.Loading, Model.Ready -> return
        Model.Missing -> "Thiếu tệp dịch trong app. Vẫn ghi và nhận dạng lời gốc."
        Model.Broken -> "Không mở được bộ dịch. Vẫn ghi và nhận dạng lời gốc."
    }
    Feedback(text, Red)
    Action("Thử mở lại bộ dịch", onClick = live::translate)
}

// Afterwards

private enum class Sheet { Exit, Marks }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.Review(live: Live, rows: Rows, copy: (String) -> Unit, share: (String) -> Unit, ime: Boolean, large: Boolean) {
    val s = live.state
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val back = { if (s.unchanged) live.leave() else sheet = Sheet.Exit }
    BackHandler(!ime && !s.busy && sheet == null && s.prompt == null, back)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlyphButton("Quay lại", Mark.Back, !s.busy && !s.closingMic, back)
        Column(Modifier.weight(1f)) {
            Text("Sửa", Modifier.semantics { heading() }, Ink, 23.sp, fontWeight = FontWeight.Bold, lineHeight = 31.sp)
            Caption("${s.direction.title} · $TRIAL", Jade)
        }
        if (ime) Action(if (s.storageError == null) "Lưu" else "Thử lưu lại", Modifier.widthIn(min = 88.dp, max = 190.dp), enabled = s.canSave, onClick = live::save)
        else if (s.unchanged) Action("Xóa", enabled = !s.busy, tint = Red, onClick = live::askDelete)
    }
    // Above the page, not in it: whoever reads the end of a long note has to see that the app is still listening, or that it could not go on.
    val status = @Composable {
        when {
            s.closingMic -> Caption("Đang tắt mic…", Jade, bold = true)
            s.listening -> Caption("•••  Đang nghe nốt phần cuối", Jade, bold = true)
            s.message != null -> Feedback(s.message, if (s.cut) Red else Jade)
        }
        if (s.cut && !s.listening) Action("Thử nhận dạng lại", enabled = !s.busy, onClick = live::again)
    }
    if (!ime) status()
    // Whoever has just stopped is reading the last sentence. It stays in sight until they move the page or touch a text.
    val scroll = rememberScrollState()
    val end = remember { BringIntoViewRequester() }
    var here by remember { mutableStateOf(s.original != null) }
    LaunchedEffect(scroll) { scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) here = true } }
    LaunchedEffect(s.lines.lastOrNull()?.let { it.text to it.translation?.text }, s.listening, s.marks?.settled) { if (!here) { withFrameNanos { }; end.bringIntoView() } }
    Column(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned(rows::frame).onFocusChanged { if (it.hasFocus) here = true }.verticalScroll(scroll)) {
        if (!ime) Spacer(Modifier.height(12.dp))
        s.original?.let { Caption(stamp(it.date)) }
        s.storageError?.let { Feedback(it, Red) }
        if (ime) status()
        Engine(live)
        Input("Tiêu đề", s.title, s.canEdit, Ink, 23, true, s.lines.firstOrNull { it.text.isNotBlank() }?.text?.take(80) ?: "Thêm tiêu đề", live::title)
        HorizontalDivider(color = Line)
        if (s.lines.none { it.text.isNotBlank() || it.missing != null } && !s.listening && !s.busy) Caption("Chưa nhận dạng được lời nào.", modifier = Modifier.padding(vertical = 16.dp))
        for (line in s.lines.dropLast(1)) key(line.segment) { Pair(live, line, rows) }
        Column(Modifier.bringIntoViewRequester(end)) {
            s.lines.lastOrNull()?.let { key(it.segment) { Pair(live, it, rows) } }
            s.marks?.let { marks -> if (s.clip != null) Proof(marks, s.clip) { sheet = Sheet.Marks } else Action("Mốc đo") { sheet = Sheet.Marks } }
        }
        if (s.lines.any { it.wait == Wait.Failed || it.wait == Wait.NoModel }) Action("Thử dịch lại", enabled = !s.busy, onClick = live::translate)
        if (!ime) Copies(live, copy, share, large)
    }
    if (!ime) {
        Caption(PRIVACY, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp))
        if (s.unchanged) Action("Về thư viện", Modifier.fillMaxWidth(), primary = true, enabled = !s.busy, onClick = live::leave)
        else Action(when {
            s.busy -> "Đang lưu…"
            s.storageError != null -> "Thử lưu lại"
            s.original != null -> "Lưu thay đổi"
            else -> "Lưu ghi chú"
        }, Modifier.fillMaxWidth(), primary = true, enabled = s.canSave, onClick = live::save)
    }
    when (sheet) {
        Sheet.Exit -> Choice("Bản nháp chưa lưu", PRIVACY, "Tiếp tục sửa", { sheet = null }, "Bỏ thay đổi…",
            if (s.canSave) "Lưu" else null, { sheet = null; live.save() }) { sheet = null; live.discard() }
        Sheet.Marks -> s.marks?.let { marks ->
            val text = marks.report("Mốc đo · ${s.direction.title}", s.clip?.let { "Mẫu ${it.key}, ${duration(it.samples)}. $PLAYING." } ?: "Ghi bằng mic", FRAMES, judged = s.clip != null)
            Choice("Mốc đo", text, "Đóng", { sheet = null }, "Sao chép mốc đo") { sheet = null; copy(text) }
        }
        null -> Unit
    }
}

/** One sentence and its translation. Both can be written in, and what a person writes stays. */
@Composable
private fun Pair(live: Live, line: Segment, rows: Rows) {
    val s = live.state
    var field by remember { mutableStateOf(TextFieldValue(line.text)) }
    if (field.text != line.text) field = TextFieldValue(line.text, TextRange(minOf(field.selection.end, line.text.length)))
    val shown = line.translation
    val density = LocalDensity.current
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Caption(line.label(s.direction))
        val room = remember { intArrayOf(1) }
        Stack(room, {
            Input("Lời gốc", field, s.canEdit, Ink, 21, false, "Chưa có lời", { field = it; live.edit(line.segment, it) },
                Modifier.onGloballyPositioned { rows.source(line.segment, with(density) { SOURCE_LINE.toPx() }, it) })
        }, {
            Column {
                if (shown == null) Status(line, s.model)
                if (shown != null || line.wait == Wait.Failed || line.wait == Wait.NoModel || !line.wants) {
                    var target by remember { mutableStateOf(TextFieldValue(shown?.text.orEmpty())) }
                    if (target.text != shown?.text.orEmpty()) target = TextFieldValue(shown?.text.orEmpty(), TextRange(minOf(target.selection.end, shown?.text.orEmpty().length)))
                    Input("Bản dịch", target, s.canEdit, Jade, 18, false, "Thêm bản dịch", { target = it; live.editTranslation(line.segment, it.text) },
                        Modifier.onGloballyPositioned { rows.target(line.segment, shown?.text?.hashCode(), with(density) { TARGET_LINE.toPx() }, it) }, stale = shown?.stale == true)
                }
            }
        })
        line.missing?.let { more ->
            Caption("Phần nghe được thêm: $more", Ink)
            if (live.completes(line.segment)) Action("Dùng bản nhận dạng của câu này", enabled = s.canEdit) { live.complete(line.segment) }
        }
    }
    HorizontalDivider(color = Line)
}

@Composable
private fun Input(name: String, value: TextFieldValue, enabled: Boolean, color: Color, size: Int, title: Boolean, hint: String, changed: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier, stale: Boolean = false) {
    BasicTextField(value, changed, modifier.fillMaxWidth().heightIn(min = 40.dp).semantics { contentDescription = name }, enabled = enabled,
        textStyle = TextStyle(color, size.sp, lineHeight = if (size == 18) TARGET_LINE else SOURCE_LINE, fontWeight = if (title) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (stale) FontStyle.Italic else FontStyle.Normal),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), cursorBrush = SolidColor(Jade), singleLine = title,
        decorationBox = { field ->
            Box(Modifier.padding(vertical = if (title) 8.dp else 0.dp)) {
                if (value.text.isEmpty()) Text(hint, color = Muted, fontSize = 18.sp, lineHeight = 27.sp, maxLines = 1)
                field()
            }
        })
}

@Composable
private fun Copies(live: Live, copy: (String) -> Unit, share: (String) -> Unit, large: Boolean) {
    val s = live.state
    fun give(what: Content, to: (String) -> Unit) = live.text(what)?.let { live.copied(); to(it) }
    val target = live.text(Content.Target)
    val some = s.lines.any { it.text.isNotBlank() } && !s.busy
    val buttons: @Composable (Modifier) -> Unit = { mod ->
        Action("Chép gốc", mod, enabled = some) { give(Content.Source, copy) }
        Action("Chép dịch", mod, enabled = some && target != null) { give(Content.Target, copy) }
        Action("Chép cả hai", mod, enabled = some) { give(Content.Both, copy) }
        Action("Chia sẻ", mod, enabled = some) { give(Content.Both, share) }
    }
    if (large) Column { buttons(Modifier.fillMaxWidth()) }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { buttons(Modifier) }
    if (some && target == null) Caption("Chép dịch dùng được khi mọi câu đã có bản dịch của đúng chữ đang hiện.")
}

/** What the frames say about this recording. The whole list is one tap away. */
@Composable
private fun Proof(marks: Marks, clip: Clip, open: () -> Unit) {
    fun at(time: Long?) = time?.let { String.format(java.util.Locale.ROOT, "%.2f giây", (it - marks.began) / 1e9) } ?: "chưa có"
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).border(1.5.dp, Line, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Caption("Mẫu ${clip.key}, không dùng mic", Ink)
        Caption("Bản dịch đầu tiên lên màn hình: ${at(marks.translation)}", Ink)
        Caption("Dừng: ${at(marks.stop)}" + (if (marks.byPerson) "" else " (hết mẫu)") + " · ${marks.translated}/${marks.segments} cụm đã có bản dịch", Ink)
        Caption(if (marks.translationBeforeStop) "Có bản dịch trước khi Dừng: ĐẠT" else "Có bản dịch trước khi Dừng: CHƯA ĐẠT", if (marks.translationBeforeStop) Jade else Red, bold = true)
        Action("Xem và sao chép mốc đo", onClick = open)
    }
}

@Composable
internal fun LivePrompts(live: Live) {
    val s = live.state
    when (s.prompt) {
        LivePrompt.Save -> Choice("Lưu bản đang thấy?", live.question, "Chờ", live::dismiss, "Lưu ngay", confirm = live::confirm)
        LivePrompt.Discard -> Choice("Bỏ thay đổi?", "Chữ chưa lưu và âm tạm sẽ bị xóa. Ghi chú đã lưu vẫn được giữ.", "Hủy", live::dismiss, "Bỏ bản nháp", confirm = live::confirm)
        LivePrompt.Delete -> Choice("Xóa ghi chú?", "“${s.original?.label}”, bản dịch và dữ liệu liên quan sẽ bị xóa. Không thể hoàn tác.", "Hủy", live::dismiss, "Xóa vĩnh viễn", confirm = live::confirm)
        null -> Unit
    }
}
