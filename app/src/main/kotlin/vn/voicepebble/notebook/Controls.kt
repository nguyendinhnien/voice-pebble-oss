package vn.voicepebble.notebook

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class Mark { Books, Mic, Copy, Share, Stop, Pause, Play, Back, Next, Search, Clear, Check, Warning }

@Composable
internal fun Symbol(mark: Mark, color: Color = Jade) {
    Canvas(Modifier.size(22.dp)) {
        scale(size.width / 24, size.width / 24, Offset.Zero) {
            val stroke = Stroke(1.9f, cap = StrokeCap.Round)
            fun line(x: Int, y: Int, u: Int, v: Int, w: Float = 1.9f) =
                drawLine(color, Offset(x.toFloat(), y.toFloat()), Offset(u.toFloat(), v.toFloat()), w, StrokeCap.Round)
            when (mark) {
                Mark.Back -> { line(4,12,20,12); line(4,12,11,5); line(4,12,11,19) }
                Mark.Next -> { line(9,5,16,12); line(16,12,9,19) }
                Mark.Search -> {
                    drawCircle(color, 7f, Offset(10f,10f), style = stroke)
                    line(15,15,21,21)
                }
                Mark.Clear -> { line(5,5,19,19); line(5,19,19,5) }
                Mark.Check -> { line(3,12,9,18); line(9,18,21,6) }
                Mark.Warning -> {
                    drawCircle(color, 10f, Offset(12f,12f), style = stroke)
                    line(12,6,12,13)
                    drawCircle(color, 1.2f, Offset(12f,17f))
                }
                Mark.Pause -> { line(8,5,8,19,4f); line(16,5,16,19,4f) }
                Mark.Stop -> drawRect(color, Offset(5f,5f), Size(14f,14f))
                Mark.Play -> { line(6,4,6,20); line(6,4,19,12); line(6,20,19,12) }
                Mark.Mic -> {
                    line(12,5,12,12,6f)
                    drawArc(color,0f,180f,false, Offset(5f,5f), Size(14f,14f),style = stroke)
                    line(12,19,12,22); line(9,22,15,22)
                }
                Mark.Copy -> {
                    drawRect(color, Offset(8f,8f), Size(11f,13f), style = stroke)
                    line(3,16,3,3); line(3,3,14,3); line(3,16,5,16); line(14,3,14,5)
                }
                Mark.Share -> {
                    line(8,11,16,6); line(8,13,16,18)
                    for (point in listOf(Offset(5f,12f),Offset(19f,5f),Offset(19f,19f)))
                        drawCircle(color,3f,point,style = stroke)
                }
                Mark.Books -> {
                    drawRect(color, Offset(3f,4f), Size(4f,16f), style = stroke)
                    line(11,4,11,20); line(14,5,18,20); line(18,4,22,19)
                    line(14,5,18,4); line(18,20,22,19)
                }
            }
        }
    }
}

@Composable
internal fun Action(label: String, modifier: Modifier = Modifier, mark: Mark? = null, primary: Boolean = false,
    outline: Boolean = false, enabled: Boolean = true, tint: Color = Jade, onClick: () -> Unit) {
    val color = if (primary) Paper else if (enabled) tint else Muted
    val background = if (enabled) tint else Muted
    Row(modifier.heightIn(min = if (primary || outline) 60.dp else 48.dp)
        .then(when {
            primary -> Modifier.background(background, CircleShape)
            outline -> Modifier.border(1.5.dp, background, CircleShape)
            else -> Modifier
        }).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        mark?.let { Symbol(it, color) }
        Text(label, color = color, fontSize = 17.sp, lineHeight = 23.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun GlyphButton(name: String, mark: Mark, enabled: Boolean = true, action: () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = name }
        .clickable(enabled = enabled, role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        Symbol(mark, Ink)
    }
}

@Composable
internal fun Caption(text: String, color: Color = Muted, modifier: Modifier = Modifier, bold: Boolean = false) {
    Text(text, modifier, color, fontSize = 16.sp, lineHeight = 22.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
}
