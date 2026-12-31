package vn.voicepebble.notebook

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// Shared by Back, the scrim and every action, including a queued second tap.
internal class ChoiceGate {
    private var closed = false
    fun accept(action: () -> Unit) {
        if (closed) return
        closed = true
        action()
    }
}

internal data class ChoicePlan(val edge: Int, val bodyLimit: Int, val tops: List<Int>)

internal fun fullChoice(widthDp: Float, heightDp: Float, fontScale: Float) =
    widthDp < 320f || heightDp < 420f || (fontScale >= 1.3f && heightDp < 560f)

internal fun choiceSide(width: Int, desired: Int, minTarget: Int) =
    minOf(desired, ((width - minTarget) / 2).coerceAtLeast(0))

// Coordinates relative to the dialog's already inset bounds. Never infer heights from clipped nodes.
internal fun choicePlan(height: Int, buttons: List<Int>, padding: Int, spacing: Int, line: Int): ChoicePlan {
    val free = (height - buttons.sum()).coerceAtLeast(0)
    val spare = (free - line).coerceAtLeast(0)
    val before = minOf(spacing, spare / buttons.size)
    val between = maxOf(before, minOf(1, free / (buttons.size - 1)))
    val gaps = before + between * (buttons.size - 1)
    val edge = minOf(padding, (spare - gaps).coerceAtLeast(0) / 2)
    val body = free - gaps - 2 * edge
    var top = edge + body + before
    val positions = buttons.map { size ->
        top.also { top += size + between }
    }
    return ChoicePlan(edge, body, positions)
}

internal enum class ChoiceAction { Safe, Alternative, Confirm }

internal fun choiceOrder(confirmFirst: Boolean, hasAlternative: Boolean) = buildList {
    if (confirmFirst) add(ChoiceAction.Confirm)
    add(ChoiceAction.Safe)
    if (hasAlternative) add(ChoiceAction.Alternative)
    if (!confirmFirst) add(ChoiceAction.Confirm)
}

@Composable
internal fun Choice(title: String, detail: String, safe: String, dismiss: () -> Unit, action: String,
    alternative: String? = null, other: () -> Unit = {}, confirmFirst: Boolean = false, confirm: () -> Unit) {
    val gate = remember { ChoiceGate() }
    // Hide the editor's keyboard without clearing focus, selection or composing text.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(keyboard) { keyboard?.hide() }
    Dialog(onDismissRequest = { gate.accept(dismiss) }, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        // Read in the dialog, not the Activity. safeDrawing unions bars, cutout and IME.
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.BottomCenter) {
            val full = fullChoice(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
            val edge = if (full) 12.dp else 24.dp
            val shape = if (full) RectangleShape else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Box(Modifier.matchParentSize().pointerInput(dismiss) {
                detectTapGestures { gate.accept(dismiss) }
            })
            Layout(
                modifier = Modifier.then(if (full) Modifier else Modifier.widthIn(max = 520.dp))
                    .fillMaxWidth().background(Paper, shape)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .semantics { isTraversalGroup = true },
                content = {
                    Column(Modifier.verticalScroll(rememberScrollState()).semantics { traversalIndex = 0f },
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(title, Modifier.semantics { heading() }, Ink, 23.sp,
                            fontWeight = FontWeight.Bold, lineHeight = 31.sp)
                        Caption(detail, Ink)
                    }
                    choiceOrder(confirmFirst, alternative != null).forEachIndexed { index, kind ->
                        val target = Modifier.fillMaxWidth().semantics { traversalIndex = index + 1f }
                        when (kind) {
                            ChoiceAction.Safe -> Action(safe, target, outline = true) { gate.accept(dismiss) }
                            ChoiceAction.Alternative -> Action(checkNotNull(alternative), target) { gate.accept(other) }
                            ChoiceAction.Confirm -> Action(action, target, primary = true) { gate.accept(confirm) }
                        }
                    }
                },
            ) { children, bounds ->
                val horizontal = choiceSide(bounds.maxWidth, edge.roundToPx(), 48.dp.roundToPx())
                val width = bounds.maxWidth - 2 * horizontal
                // Measure wrapped labels at their natural height before bounding the scroll viewport.
                val buttons = children.drop(1).map { it.measure(Constraints.fixedWidth(width)) }
                val plan = choicePlan(bounds.maxHeight, buttons.map { it.height },
                    edge.roundToPx(), 10.dp.roundToPx(), 31.sp.roundToPx())
                val body = children.first().measure(Constraints(width, width, 0, plan.bodyLimit))
                val offset = if (full) 0 else plan.bodyLimit - body.height
                layout(bounds.maxWidth, bounds.maxHeight - offset) {
                    body.placeRelative(horizontal, plan.edge)
                    buttons.forEachIndexed { i, button ->
                        // During IME collapse the window can briefly be smaller than the controls.
                        // Do not expose a clipped target while awaiting the next inset measurement.
                        if (plan.tops[i] + button.height <= bounds.maxHeight) {
                            button.placeRelative(horizontal, plan.tops[i] - offset)
                        }
                    }
                }
            }
        }
    }
}
