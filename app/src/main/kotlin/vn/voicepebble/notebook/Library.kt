package vn.voicepebble.notebook

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun highlight(text: String, term: String): AnnotatedString = buildAnnotatedString {
    val value = text.normalized()
    val start = if (term.isEmpty()) -1 else value.indexOf(term, ignoreCase = true)
    val offset = (start - 24).coerceAtLeast(0)
    if (offset > 0) append("…")
    val end = (maxOf(0, start) + term.length + 160).coerceAtMost(value.length)
    if (start < 0) append(value.substring(0, end))
    else {
        append(value.substring(offset, start))
        withStyle(SpanStyle(Jade, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)) {
            append(value.substring(start, start + term.length))
        }
        append(value.substring(start + term.length, end))
    }
}

@Composable
internal fun ColumnScope.LibraryScreen(s: Notebook, c: Controller, query: String,
    change: (String) -> Unit, position: LazyListState, ime: Boolean) {
    val term = query.trim().normalized()
    val filtered by produceState(s.notes, term, s.notes) {
        value = withContext(Dispatchers.Default) { if (term.isEmpty()) s.notes else s.notes.filter { it.matches(term) } }
    }
    val emptyLibrary = s.notes.isEmpty()
    LaunchedEffect(emptyLibrary) {
        if (emptyLibrary && query.isNotEmpty()) change("")
    }
    val back = { if (!emptyLibrary && query.isNotEmpty()) change("") else c.home() }
    BackHandler(!ime, back)
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlyphButton("Quay lại", Mark.Back, !s.busy, back)
        Text("Thư viện", Modifier.semantics { heading() }, Ink, 23.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp)
    }
    if (!ime) Spacer(Modifier.height(24.dp))
    if (!emptyLibrary) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).border(1.5.dp, Jade, CircleShape).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Symbol(Mark.Search)
            BasicTextField(query, change, Modifier.weight(1f).heightIn(min = 48.dp).padding(horizontal = 8.dp)
                .semantics { contentDescription = "Tìm tên và nội dung" },
                singleLine = true, textStyle = TextStyle(Ink, 18.sp), cursorBrush = SolidColor(Jade),
                decorationBox = { input ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Caption("Tìm tên và nội dung")
                        input()
                    }
                })
            if (query.isNotEmpty()) GlyphButton("Xóa từ khóa", Mark.Clear) { change("") }
        }
        Spacer(Modifier.height(if (ime) 4.dp else 24.dp))
    }
    s.message?.let { Feedback(it) }
    if (filtered.isNotEmpty()) Caption(if (term.isEmpty()) "${filtered.size} ghi chú" else "${filtered.size} kết quả",
        Jade, bold = true)
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = position) {
        if (filtered.isEmpty()) item {
            Spacer(Modifier.height(24.dp))
            if (emptyLibrary) {
                Text("Chưa có ghi chú", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            } else {
                Caption("Không tìm thấy ghi chú")
                Action("Xóa từ khóa") { change("") }
            }
        }
        items(filtered, key = { it.id }) { note ->
            Row(Modifier.fillMaxWidth().heightIn(min = 148.dp).clickable(enabled = !s.busy, role = Role.Button) {
                c.open(note)
            }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(highlight(note.label, term), color = Ink, fontSize = 22.sp, lineHeight = 30.sp,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(highlight(note.text, term), color = Ink, fontSize = 18.sp, lineHeight = 27.sp,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Caption(stamp(note.date))
                }
                Symbol(Mark.Next)
            }
            HorizontalDivider(color = Line)
        }
    }
    if (!ime) Action("Thu nhanh", Modifier.fillMaxWidth(), Mark.Mic, primary = true, enabled = !s.busy) {
        change("")
        c.home()
    }
}
