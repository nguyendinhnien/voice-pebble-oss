package vn.voicepebble.notebook

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.union
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class ChoiceTest {
    private val density = object : Density {
        override val density = 1f
        override val fontScale = 1f
    }

    private data class Target(val left: Int, val top: Int, val right: Int, val bottom: Int)

    // Coordinates use complete measured button heights, never the clipped accessibility rectangles.
    private fun checkFrame(w: Int, h: Int, scale: Float, font: Float, topBar: Int, bottomBar: Int,
        cutout: Int, ime: Int, heights: List<Int>, side: Int = 0): List<Target> {
        fun px(dp: Int) = (dp * scale).roundToInt()
        val insets = WindowInsets(0, topBar, 0, bottomBar)
            .union(WindowInsets(side, cutout, 0, 0)).union(WindowInsets(0, 0, 0, ime))
        val top = insets.getTop(density)
        val end = h - insets.getBottom(density)
        val start = insets.getLeft(density, LayoutDirection.Ltr)
        assertEquals(maxOf(topBar, cutout), top)
        assertEquals(h - maxOf(bottomBar, ime), end)
        assertEquals(side, start)
        val height = end - top
        val full = fullChoice((w - start) / scale, height / scale, font)
        val edge = px(if (full) 12 else 24)
        val inset = choiceSide(w - start, edge, px(48))
        val line = (px(31) * font).roundToInt()
        val plan = choicePlan(height, heights, edge, px(10), line)
        assertTrue(plan.bodyLimit >= (px(22) * font).roundToInt())
        val targets = heights.mapIndexed { i, size ->
            val y = top + plan.tops[i]
            Target(start + inset, y, w - inset, y + size)
        }
        for (t in targets) {
            assertTrue(t.right - t.left >= px(48))
            assertTrue(t.bottom - t.top >= px(48))
            assertTrue(t.left >= start && t.right <= w && t.top >= top && t.bottom <= end)
            for (x in listOf(t.left, (t.left + t.right) / 2, t.right - 1)) {
                for (y in listOf(t.top, (t.top + t.bottom) / 2, t.bottom - 1)) {
                    assertTrue(x in start until w && y in top until end)
                }
            }
        }
        targets.zipWithNext().forEach { (first, second) -> assertTrue(first.bottom < second.top) }
        assertTrue(top + plan.edge + plan.bodyLimit <= targets.first().top)
        assertEquals(end - plan.edge, targets.last().bottom)
        return targets
    }

    @Test fun motoFullTargetsAboveThreeButtonNavigation() {
        val scale = 446f / 160f
        val button = (60 * scale).roundToInt()
        val targets = checkFrame(1080, 2400, scale, 1.15f, 117, 134, 0, 0, listOf(button, button))
        assertEquals(listOf(Target(67, 1837, 1013, 2004), Target(67, 2032, 1013, 2199)), targets)
        assertTrue(targets.all { it.top >= 117 && it.bottom <= 2266 && it.bottom - it.top >= 134 })
        // Wider line metrics must grow up from the same safe bottom.
        checkFrame(1079, 2400, scale, 1.15f, 117, 134, 117, 0, listOf(223, 231))
        checkFrame(1080, 2400, scale, 2f, 117, 134, 117, 836, listOf(260, 228, 260))
    }

    @Test fun shortTallCutoutImeAndWrappedLabels() {
        for (height in listOf(640, 800)) for (font in listOf(1.15f, 1.3f, 2f)) {
            for (ime in listOf(0, 220, 300)) {
                val wrapped = maxOf(60, (2 * 23 * font + 8).roundToInt())
                checkFrame(360, height, 1f, font, 24, 48, 40, ime, listOf(wrapped, wrapped))
                checkFrame(360, height, 1f, font, 24, 48, 40, ime,
                    listOf(wrapped, maxOf(48, (23 * font + 8).roundToInt()), wrapped))
            }
        }
        assertTrue(fullChoice(360f, 300f, 1.15f))
        assertTrue(fullChoice(308f, 580f, 1.3f))
        checkFrame(320, 510, 1f, 2f, 24, 48, 40, 0, listOf(100, 100), side = 12)
    }

    @Test fun alreadyConsumedBarsAndImeAreNotAddedTwice() {
        val bars = WindowInsets(0, 117, 0, 134)
        val keyboard = WindowInsets(0, 0, 0, 836)
        val remaining = bars.union(keyboard).exclude(bars)
        assertEquals(0, remaining.getTop(density))
        assertEquals(702, remaining.getBottom(density))
        assertEquals(0, remaining.exclude(keyboard).getBottom(density))
        assertEquals(0, bars.exclude(bars).getBottom(density))
    }

    @Test fun bodyScrollReachesLastLineAndReturnsWithoutMovingActions() {
        val buttons = listOf(100, 54, 100)
        val plan = choicePlan(300, buttons, 12, 10, 62)
        val pinned = plan.tops.toList()
        val textHeight = 2000
        val distance = textHeight - plan.bodyLimit
        val scroll = ScrollState(0)
        scroll.dispatchRawDelta(distance.toFloat())
        assertEquals(textHeight, scroll.value + plan.bodyLimit)
        assertTrue(textHeight - 44 >= scroll.value)
        assertEquals(pinned, plan.tops)
        scroll.dispatchRawDelta(-distance.toFloat())
        assertEquals(0, scroll.value)
        assertEquals(pinned, plan.tops)
    }

    @Test fun onlyRationaleIsConfirmFirstAndEveryDismissalIsFinal() {
        assertEquals(listOf(ChoiceAction.Confirm, ChoiceAction.Safe), choiceOrder(true, false))
        assertEquals(listOf(ChoiceAction.Safe, ChoiceAction.Confirm), choiceOrder(false, false))
        assertEquals(listOf(ChoiceAction.Safe, ChoiceAction.Alternative, ChoiceAction.Confirm),
            choiceOrder(false, true))
        var launches = 0
        val permission = ChoiceGate()
        repeat(3) { permission.accept { launches++ } }
        assertEquals(1, launches)
        for (reason in listOf("Back", "Để sau")) {
            val gate = ChoiceGate()
            gate.accept { }
            gate.accept { launches++ }
            assertEquals(reason, 1, launches)
        }
    }

    @Test fun imeSnapshotAndLateResultPreserveBothFieldsUntilOneConfirmedSave() {
        val title = TextFieldValue("Chợ", TextRange(2))
        val field = TextFieldValue("quýt".repeat(500), TextRange(4, 1), TextRange(0, 4))
        val d = Draft(title = title, body = field, editing = true)
        val editor = Notebook(page = Page.Editor, draft = d)
        for (key in listOf(null, Pass(d.id, 4, 0))) {
            val asked = editor.copy(pass = key).requestSave(fromIme = true)
            assertEquals(if (key == null) Prompt.SaveVisible else Prompt.SaveEarly, asked.prompt)
            assertSame(asked, asked.interact(body = TextFieldValue("IME")))
            val late = if (key == null) asked else asked.result(key, "Khác", true)
            val cancelled = late.copy(prompt = null)
            assertSame(field, cancelled.draft!!.body)
            assertSame(title, cancelled.draft!!.title)
            assertFalse(cancelled.busy)
            val saving = late.confirmSave()
            assertTrue(saving.busy)
            assertSame(saving, saving.confirmSave())
            assertEquals(field.text, saving.draft!!.note(1).text)
            val failed = saving.failed("Hết chỗ")
            assertTrue(failed.canSave)
            assertSame(field, failed.draft!!.body)
        }
    }
}
