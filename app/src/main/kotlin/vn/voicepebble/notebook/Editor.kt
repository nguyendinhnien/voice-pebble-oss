package vn.voicepebble.notebook

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Date

@Composable
internal fun stamp(millis: Long): String {
    val context = LocalContext.current
    return remember(millis, context) {
        val date = Date(millis)
        "${DateFormat.getDateFormat(context).format(date)} · ${DateFormat.getTimeFormat(context).format(date)}"
    }
}

@Composable
private fun Field(name: String, value: TextFieldValue, title: Boolean, hint: String,
    enabled: Boolean, protect: () -> Unit, changed: (TextFieldValue) -> Unit) {
    Caption(name, bold = true)
    BasicTextField(value, changed, Modifier.fillMaxWidth().heightIn(min = if (title) 48.dp else 108.dp)
        .onFocusChanged { if (it.isFocused) protect() }.semantics { contentDescription = name },
        enabled = enabled, textStyle = TextStyle(color = Ink, fontSize = if (title) 23.sp else 21.sp,
            lineHeight = 32.sp, fontWeight = if (title) FontWeight.Bold else FontWeight.Normal),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        cursorBrush = SolidColor(Jade), singleLine = title, maxLines = if (title) 1 else 9,
        decorationBox = { field ->
            Box(Modifier.padding(vertical = 8.dp)) {
                if (value.text.isEmpty()) Text(hint, color = Muted, fontSize = 18.sp, lineHeight = 27.sp, maxLines = if (title) 1 else 3)
                field()
            }
        })
    HorizontalDivider(color = Line)
}

private enum class Panel { Exit, Compare, Previous }

@Composable
internal fun ColumnScope.Editor(s: Notebook, c: Controller, copy: (String) -> Unit, share: (String) -> Unit,
    ime: Boolean, large: Boolean) {
    val d = checkNotNull(s.draft)
    val unchanged = c.unchanged
    val allowed = !s.busy && d.body.text.isNotBlank()
    var panel by remember(d.id) { mutableStateOf<Panel?>(null) }
    val back = {
        c.protect()
        if (unchanged) c.returnToLibrary() else panel = Panel.Exit
    }
    BackHandler(enabled = !ime && !s.busy && panel == null && s.prompt == null, onBack = back)
    val save = {
        c.protect()
        c.requestSave(fromIme = ime)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlyphButton("Quay lại", Mark.Back, !s.busy, back)
        Text("Sửa", Modifier.weight(1f).semantics { heading() }, Ink, 23.sp, fontWeight = FontWeight.Bold, lineHeight = 31.sp)
        if (ime) Action(if (s.storageError == null) "Lưu" else "Thử lưu lại",
            Modifier.widthIn(min = 88.dp, max = 190.dp), enabled = s.canSave, onClick = save)
        else if (unchanged) Action("Xóa", enabled = !s.busy, tint = Red) { c.original?.let(c::askDelete) }
    }
    val bad = s.storageError != null || s.message?.contains("chưa nhận dạng", true) == true ||
        s.message?.contains("Chưa có âm") == true
    val feedback: @Composable () -> Unit = {
        when {
            s.storageError != null -> {
                Feedback(s.storageError, Red)
                if (ime) Action("Sao chép", mark = Mark.Copy, enabled = allowed) { copy(d.body.text) }
            }
            s.pass != null -> Caption("•••  Đang nhận dạng lại", Jade, bold = true)
            s.comparison != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Caption("Đã giữ phần bạn sửa", Jade, Modifier.weight(1f), true)
                Action("Đối chiếu", Modifier.widthIn(min = 112.dp)) { c.protect(); panel = Panel.Compare }
            }
            s.message != null -> Feedback(s.message, if (bad) Red else Jade)
            s.provisional != null -> {
                Caption("Đã nhận dạng xong", Jade)
                Action("Xem bản tạm") { c.protect(); panel = Panel.Previous }
            }
        }
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
        if (!ime) Spacer(Modifier.height(24.dp))
        c.original?.let { Caption(stamp(it.date)) }
        Field("Tiêu đề", d.title, true, d.body.text.lineSequence().firstOrNull { it.isNotBlank() }?.take(80) ?: "Thêm tiêu đề",
            !s.busy, c::protect) { if (panel == null) c.interact(title = it) }
        Spacer(Modifier.height(16.dp))
        Field("Nội dung", d.body, false, "Chưa có nội dung. Bạn có thể gõ ở đây.",
            !s.busy, c::protect) { if (panel == null) c.interact(body = it) }
        if (!ime) feedback()
        if (bad && d.original == null && s.samples > 0 && s.pass == null && s.storageError == null)
            Action("Thử nhận dạng lại", enabled = !s.busy, onClick = c::retry)
        if (large && !ime) {
            Action("Sao chép", mark = Mark.Copy, enabled = allowed) { copy(d.body.text) }
            Action("Chia sẻ", mark = Mark.Share, enabled = allowed) { share(d.body.text) }
        }
    }
    if (ime) {
        Column(Modifier.heightIn(max = 88.dp).verticalScroll(rememberScrollState())) { feedback() }
    } else {
        if (!large) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            Action("Sao chép", mark = Mark.Copy, enabled = allowed) { copy(d.body.text) }
            Action("Chia sẻ", mark = Mark.Share, enabled = allowed) { share(d.body.text) }
        }
        Caption(PRIVACY, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp))
        if (unchanged) Action("Về thư viện", Modifier.fillMaxWidth(), primary = true,
            enabled = !s.busy, onClick = c::returnToLibrary)
        else Action(when {
            s.busy -> "Đang lưu…"
            s.storageError != null -> "Thử lưu lại"
            d.original != null -> "Lưu thay đổi"
            else -> "Lưu ghi chú"
        }, Modifier.fillMaxWidth(), primary = true, enabled = s.canSave, onClick = save)
    }
    val dismiss = { panel = null }
    when (panel) {
        Panel.Exit -> Choice("Bản nháp chưa lưu", PRIVACY, "Tiếp tục sửa", dismiss, "Bỏ thay đổi…",
            if (s.canSave) "Lưu" else null, { dismiss(); c.requestSave() }) { dismiss(); c.discard() }
        Panel.Compare -> Choice("Bản nhận dạng lần hai", s.comparison.orEmpty(), "Về bản đang sửa",
            dismiss, "Sao chép") { copy(s.comparison.orEmpty()); dismiss() }
        Panel.Previous -> Choice("Bản tạm", s.provisional.orEmpty(), "Về bản đang sửa", dismiss, "Dùng lại bản tạm") {
            c.interact(body = TextFieldValue(s.provisional.orEmpty()))
            dismiss()
        }
        null -> Unit
    }
}
