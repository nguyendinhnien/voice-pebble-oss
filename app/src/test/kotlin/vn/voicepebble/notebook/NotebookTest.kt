package vn.voicepebble.notebook

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class NotebookTest {
    private val a = Draft()
    private val take = Take(a.id, 1)
    private val reading = Reading(1, 10, Sound.Audible, .6)
    private val live = Notebook().open(a, 1).started(take).partial(take, "Bản tạm")
    private val editor = live.edit(3).copy(closingMic = false)
    private val pass = checkNotNull(editor.pass)

    @Test fun backgroundInvalidatesOldLevelAndPartialEvenAfterResume() {
        val pausing = live.level(take, 320, reading, 10).pause()
        assertNull(pausing.reading)
        assertTrue(pausing.closingMic)
        assertSame(pausing, pausing.level(take, 640, reading, 10))
        assertSame(pausing, pausing.partial(take, "Cũ"))
        val second = Take(a.id, 2)
        val resumed = pausing.copy(page = Page.Paused, closingMic = false)
            .open(pausing.draft!!, 2).started(second)
        assertSame(resumed, resumed.started(take))
        assertSame(resumed, resumed.partial(take, "Cũ"))
        assertSame(resumed, resumed.level(take, 960, reading, 10))
        assertEquals("Mới", resumed.partial(second, "Mới").draft!!.body.text)
    }

    @Test fun stopIsImmediatelyEditableAndDropsOldTakeUntilClosed() {
        val stopping = live.edit(3)
        assertEquals(Page.Editor, stopping.page)
        assertFalse(stopping.canSave)
        assertSame(stopping, stopping.partial(take, "Cũ"))
        assertEquals("Chữ", stopping.interact(body = TextFieldValue("Chữ")).draft!!.body.text)
    }

    @Test fun untouchedDraftAcceptsFullSnapshotsExactlyOnce() {
        val first = editor.result(pass, "Mai gửi bản thử lúc chín giờ", false)
        val sentence = "Mai gửi bản thử lúc chín giờ. Không gửi bản cũ."
        val last = first.result(pass, sentence, true)
        assertEquals(sentence, last.draft!!.body.text)
        assertEquals(TextRange(sentence.length), last.draft!!.body.selection)
        assertNull(last.pass)
        assertSame(last, last.result(pass, "Lặp", true))
    }

    @Test fun vietnameseComposingCursorAndReversedSelectionSurviveBothPasses() {
        val field = TextFieldValue("Không gửi bản cũ.", TextRange(9, 6), TextRange(6, 9))
        val edited = editor.interact(body = field)
        val done = edited.result(pass, "Gửi", false).result(pass, "Gửi bản cũ.", true)
        assertSame(field, done.draft!!.body)
        assertEquals(TextRange(6, 9), done.draft!!.body.composition)
        assertEquals("Gửi bản cũ.", done.comparison)
        assertEquals(field.text, done.draft!!.note(1).text)
    }

    @Test fun focusingOrSelectingWithoutTypingStillLocksDraft() {
        val focused = editor.interact()
        val final = focused.result(pass, "Sai", true)
        assertEquals("Bản tạm", final.draft!!.body.text)
        assertEquals("Sai", final.comparison)
    }

    @Test fun earlySaveFreezesTextAcrossConfirmationAndLateFinal() {
        val asking = editor.requestSave()
        assertEquals(Prompt.SaveEarly, asking.prompt)
        assertFalse(asking.busy)
        val arrived = asking.result(pass, "Kết quả trễ", true)
        val saving = arrived.confirmSave()
        assertTrue(saving.busy)
        assertEquals("Bản tạm", saving.draft!!.note(4).text)
        val savingFirst = asking.confirmSave().result(pass, "Khác", true)
        assertEquals("Bản tạm", savingFirst.draft!!.note(4).text)
        assertSame(savingFirst, savingFirst.interact(body = TextFieldValue("Khác")))
    }

    @Test fun waitingAllowsFinalAndDiskFailureKeepsDraftForRetry() {
        val waiting = editor.requestSave().copy(prompt = null)
        val finished = waiting.result(pass, "Không gửi bản cũ.", true)
        val failed = finished.requestSave().failed("Hết chỗ")
        assertEquals(finished.draft, failed.draft)
        assertEquals("Hết chỗ", failed.storageError)
        assertTrue(failed.requestSave().busy)
    }

    @Test fun retiredNoteCannotReceiveStaleFinalOrWriteIntoNextNote() {
        val saved = Notebook(page = Page.Library, notes = listOf(editor.draft!!.note(4)))
        assertSame(saved, saved.result(pass, "Cũ", true))
        val b = Draft()
        val second = saved.open(b, 4).started(Take(b.id, 4)).edit(5)
        assertSame(second, second.result(pass, "Cũ", true))
        assertSame(second, second.result(pass.copy(session = b.id), "Cũ", true))
        assertSame(second, second.result(second.pass!!.copy(revision = 8), "Cũ", true))
        assertEquals("Bản tạm", second.notes.single().text)
    }

    @Test fun exactWhitespaceAndAccentSearchSurviveSave() {
        val text = "  Mở GitHub, kiểm tra pull request, rồi ghi vào Obsidian.\n"
        val note = editor.interact(TextFieldValue("Công việc"), TextFieldValue(text)).draft!!.note(10)
        assertTrue(note.matches("cÔng"))
        assertTrue(note.matches("PULL REQUEST"))
        assertFalse(note.matches("khác"))
        assertEquals(text, note.text)
        assertEquals("Công việc", note.label)
        assertFalse(editor.interact(body = TextFieldValue("  ")).canSave)
    }

    @Test fun emptyFinalNeverClearsPartialSelectionEditsOrSavedNote() {
        for (empty in listOf("", "   ", "\n\t")) {
            val untouched = editor.result(pass, empty, true, "Chưa nhận ra lời nói")
            assertEquals(editor.draft, untouched.draft)
            assertNotNull(untouched.message)
            assertNull(untouched.pass)
            val composed = TextFieldValue("quýt", TextRange(3, 1), TextRange(0, 4))
            val title = TextFieldValue("Ghé chợ", TextRange(1, 4))
            val editing = editor.interact(title, composed)
            val returned = editing.result(pass, empty, true)
            assertSame(composed, returned.draft!!.body)
            assertSame(title, returned.draft!!.title)
            assertTrue(returned.message!!.contains("Lượt hai chưa nhận dạng được"))
            assertTrue(returned.canSave)
            val pending = editing.requestSave().confirmSave()
            assertTrue(pending.busy)
            assertSame(pending.draft, pending.result(pass, empty, true).draft)
            val saved = Notebook(page = Page.Library, notes = listOf(pending.draft!!.note(1)))
            assertSame(saved, saved.result(pass, empty, true))
        }
    }

    @Test fun emptyPartialAndFinalKeepManualInputAndBlockWhitespaceSave() {
        val blank = live.partial(take, "").edit(3).copy(closingMic = false).result(pass, " ", true, "Chưa nhận ra lời nói")
        assertFalse(blank.canSave)
        assertEquals("", blank.draft!!.body.text)
        assertTrue(blank.interact(body = TextFieldValue("Ý tưởng")).canSave)
    }

    @Test fun decomposedVietnameseMatchesButDifferentAccentsDoNot() {
        val n = Note("id", "", "Mua quýt", 1)
        assertTrue(n.matches(" QUÝT "))
        assertFalse(n.matches("quyt"))
    }
    @Test fun oldDuplicateAndExpiredReadingsCannotRestoreWave() {
        val n = Notebook().open(Draft(), 1)
        val t = n.take!!
        val input = Reading(3, 10L, Sound.Audible, .8)
        val live = n.started(t).level(t, 960, input, 130)
        assertEquals(Sound.Audible, live.reading!!.sound)
        assertSame(live, live.level(t, 960, input, 130))
        val expired = live.level(t, 1280, input.copy(index = 4), 131)
        assertEquals(Sound.Waiting, expired.reading!!.sound)
        assertSame(expired, expired.level(t, 960, input, 132))
    }


    @Test fun emptySecondPassAfterFlushPreservesFinalizedFirstPass() {
        val flushed = editor.result(pass, "Không gửi bản cũ.", complete = false)
        val final = flushed.result(pass, "   ", complete = true)
        assertSame(flushed.draft, final.draft)
        assertNull(final.pass)
        assertTrue(final.canSave)
        assertEquals("Không gửi bản cũ.", final.draft!!.note(4).text)
    }

    @Test fun gapAfter39QuietWindowsDoesNotCountAsSilence() {
        val meter = Meter()
        meter.window(-46.0, 0)
        meter.window(-46.0, 20)
        repeat(39) { meter.window(-50.0, 40 + it * 20L) }
        val last = Reading(41, 800, Sound.Audible, .0)
        for (age in listOf(119, 120)) {
            assertEquals(Sound.Audible, live.level(take, 13120, last, 800L + age).reading!!.sound)
        }
        val reset = live.level(take, 13120, meter.missing(921), 921)
        assertEquals(Sound.Waiting, reset.reading!!.sound)
        val first = meter.window(-50.0, 941)
        assertEquals(Sound.Waiting, reset.level(take, 13440, first, 941).reading!!.sound)
        assertEquals(Page.Recording, reset.page)
    }
}
