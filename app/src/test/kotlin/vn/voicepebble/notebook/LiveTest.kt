package vn.voicepebble.notebook

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.voicepebble.bench.core.Content
import vn.voicepebble.bench.core.Direction
import java.io.File
import java.io.IOException

/** Live translation from the first sound to the stored note, see [World] for what is real here. */
class LiveTest {
    @get:Rule val folder = TemporaryFolder()

    private val breath = Say("một hai ba bốn năm sáu bảy tám chín mười mười_một mười_hai mười_ba mười_bốn mười_lăm mười_sáu mười_bảy mười_tám mười_chín hai_mươi " +
        "a b c d e f g h i k", 200)
    private val three = listOf(Say("xin chào các bạn", 200), Say("hôm nay trời đẹp", 2_600), Say("hẹn gặp lại", 5_000))

    private fun world(speech: List<Say>, ms: Long = 0): World = World(folder.root, speech, if (ms == 0L) emptyList() else listOf(World.clip(folder.root, "sample", "vi", ms)))
    private fun World.play() { live.showSamples(); run(); live.play(state.clips.single()); run() }
    private fun World.speak(until: Long, direction: Direction = Direction.ViEn) {
        rewind()
        live.choose(direction)
        val start = now
        each = { if (it - start >= until && state.page == LivePage.Recording) { each = {}; live.stop() } }
        live.record()
        run()
    }
    private val World.pairs get() = state.lines.map { it.text to it.current.target?.text }

    @Test fun someoneWhoSpeaksWithoutAPauseSeesTranslationsLongBeforeStop() {
        val w = world(listOf(breath), 9_500)
        var first: Long? = null
        val seen = HashSet<String>()
        w.each = { at -> w.state.lines.singleOrNull()?.translation?.let { first = first ?: at; seen += it.text; assertFalse(w.state.lines.single().closed) } }
        w.play()
        assertTrue("first after $first ms", first!! in 1..2_500)
        assertTrue("only ${seen.size} translations", seen.size >= 5)
        assertEquals(listOf(breath.text to "en: ${breath.text}"), w.pairs)
        assertEquals(LivePage.Review, w.state.page)
    }

    @Test fun aSampleTakesTheWayOfARealRecordingWithoutTheMicrophone() {
        val w = world(three, 7_000)
        var pages = emptyList<LivePage>()
        w.each = { if (pages.lastOrNull() != w.state.page) pages = pages + w.state.page }
        w.play()
        assertEquals(0, w.asked)
        assertEquals(listOf(LivePage.Opening, LivePage.Recording, LivePage.Review), pages) // By itself, one frame after the end of the sample.
        assertFalse(w.state.listening)
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.pairs)
        // The draft holds every sample of the recording, in its order, up to where the app stopped.
        val sound = w.storage.audio(w.state.transcript!!.session).readBytes()
        assertArrayEquals(File(folder.root, "sample.pcm").readBytes(), sound.copyOf(7_000 * 32))
        assertTrue(w.state.marks!!.let { it.stop!! >= it.began + 6_900_000_000 && !it.byPerson && it.settled != null })
        w.live.title(TextFieldValue("Chào"))
        w.live.save(); w.run()
        assertEquals(LivePage.Idle, w.state.page)
        assertEquals(Page.Library, w.controller.state.page)
        assertEquals("Đã lưu trên máy", w.controller.state.message)
        val note = w.controller.state.notes.single()
        assertEquals("Chào" to three.joinToString("\n") { it.text }, note.title to note.text)
        assertFalse(File(folder.root, "${note.id}.pcm").exists())
        assertEquals(0L, w.storage.db.count("drafts") + w.storage.db.count("cleanup"))
        w.boot()
        w.controller.library()
        w.controller.open(w.controller.state.notes.single()); w.run()
        assertEquals(LivePage.Review, w.state.page)
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.pairs)
        assertTrue(w.state.unchanged)
        assertEquals("en: xin chào các bạn\nen: hôm nay trời đẹp\nen: hẹn gặp lại", w.live.text(Content.Target))
        assertTrue(w.live.text(Content.Both)!!.startsWith("xin chào các bạn\nen: xin chào các bạn\n\n"))
        w.live.leave(); w.run()
        assertEquals(LivePage.Idle to Page.Library, w.state.page to w.controller.state.page)
        assertEquals(note, w.controller.state.notes.single())
    }

    @Test fun theOtherDirectionGoesTheSameWay() {
        val w = world(listOf(Say("good morning everyone", 200), Say("see you soon", 2_600)))
        w.speak(4_500, Direction.EnVi)
        assertEquals(listOf("good morning everyone" to "vi: good morning everyone", "see you soon" to "vi: see you soon"), w.pairs)
        assertEquals(1, w.asked)
    }

    @Test fun stopReadsTheRestOfTheSoundAndTranslatesTheSentenceThatWasCutShort() {
        val w = world(three)
        w.speak(3_300) // In the middle of the second sentence.
        assertEquals(listOf("xin chào các bạn", "hôm nay"), w.state.lines.map { it.text })
        assertEquals("en: hôm nay", w.state.lines.last().current.target?.text)
        assertTrue(w.state.transcript!!.over)
        assertEquals(0, w.recognizers)
    }

    @Test fun whatAPersonWritesWinsOverEverythingThatComesLater() {
        val w = world(three)
        w.speak(4_400)
        w.translation.stuck = true
        w.live.edit(0, TextFieldValue("xin chào cả nhà", TextRange(15))); w.pass(1_000)
        w.live.edit(0, TextFieldValue("xin chào mọi người", TextRange(18))); w.pass(1_000)
        w.live.editTranslation(1, "By hand")
        w.translation.stuck = false; w.run(); w.pass(1_000)
        assertEquals(listOf("xin chào mọi người" to "en: xin chào mọi người", "hôm nay trời đẹp" to "By hand"), w.pairs)
        w.live.save(); w.run(); w.boot()
        assertEquals(listOf<String?>("en: xin chào mọi người", "By hand"), w.storage.vault.load(w.controller.state.notes.single().id).map { it.current.target?.text })
    }

    @Test fun nothingThatComesAfterSavingChangesTheStoredNote() {
        val w = world(three)
        w.recognition.stuck = false
        w.each = { if (w.state.lines.size == 2) { w.each = {}; w.recognition.stuck = true; w.translation.stuck = true; w.live.stop() } }
        w.live.choose(Direction.ViEn); w.live.record(); w.run()
        assertTrue(w.state.listening)
        w.live.save()
        assertEquals(LivePrompt.Save, w.state.prompt)
        assertTrue(w.live.question.startsWith("Kết quả nhận dạng đến sau sẽ không đổi bản lưu."))
        w.live.confirm(); w.run()
        val note = w.controller.state.notes.single()
        val stored = w.storage.vault.load(note.id)
        w.recognition.stuck = false; w.translation.stuck = false; w.run(); w.pass(2_000)
        assertEquals(note, w.storage.load().notes.single())
        assertEquals(stored, w.storage.vault.load(note.id))
        assertEquals(LivePage.Idle, w.state.page)
        assertFalse(File(folder.root, "${note.id}.pcm").exists())
    }

    @Test fun withoutTheModelTheWordsAreStillThereAndTheScreenSaysWhy() {
        val w = world(three)
        w.noModel = true
        w.speak(6_500)
        assertEquals(Model.Missing, w.state.model)
        assertEquals(three.map { it.text to null }, w.pairs)
        assertNull(w.live.text(Content.Target))
        w.live.save(); w.run()
        assertEquals(three.joinToString("\n") { it.text }, w.controller.state.notes.single().text)
        // The model is there again: opening the note changes nothing by itself, a tap does.
        w.noModel = false
        w.boot(); w.controller.library(); w.controller.open(w.controller.state.notes.single()); w.run(); w.pass(1_000)
        assertTrue(w.state.unchanged)
        w.live.translate(); w.run()
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.pairs)
        w.live.save(); w.run()
        assertEquals("en: hẹn gặp lại", w.storage.vault.load(w.controller.state.notes.single().id).last().current.target?.text)
    }

    @Test fun theRecognizerBreaksOnceAndNoWordIsMissingOrDouble() {
        val w = world(three)
        w.breakAt = 3_300L * 16
        w.speak(6_500)
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.pairs)
        assertFalse(w.state.cut)
    }

    @Test fun afterTheProcessDiedTheRestOfTheSoundIsHeard() {
        for (at in listOf(1_000L, 2_300L, 3_400L, 4_700L)) {
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world(three)
            w.live.choose(Direction.ViEn)
            w.each = { if (it >= at) throw Killed() }
            w.live.record()
            assertThrows(Killed::class.java) { w.run() }
            w.each = {}
            w.boot(); w.pass(1_000)
            assertEquals(LivePage.Review, w.state.page)
            assertFalse(w.state.listening || w.state.cut)
            val heard = three.map { say -> say.words.filterIndexed { i, _ -> say.end(i) <= at }.joinToString(" ") }.filter { it.isNotEmpty() }
            // The last frame before the end may have been written or not.
            val said = w.state.lines.map { it.text }
            assertTrue("$at: $said", said == heard || said.dropLast(1) == heard.dropLast(1) && heard.last().startsWith(said.last()))
            assertEquals(said.map { "en: $it" }, w.state.lines.map { it.current.target?.text })
            w.live.save(); w.run()
            assertEquals("$at", said.joinToString("\n"), w.controller.state.notes.single().text)
            w.storage.db.close()
        }
    }

    @Test fun aFullDiskKeepsTheDraftOpenAndTheNextTrySaves() {
        val w = world(three)
        w.speak(6_500)
        w.storage.db.before = { if (it.startsWith("INSERT OR REPLACE INTO notes")) throw IOException("ENOSPC") }
        w.live.save(); w.run()
        assertEquals(LivePage.Review, w.state.page)
        assertTrue(w.state.storageError!!.contains("Hết chỗ"))
        assertTrue(w.state.canSave)
        assertTrue(w.storage.load().let { it.notes.isEmpty() && it.live })
        w.storage.db.before = {}
        w.live.save(); w.run()
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.storage.vault.load(w.controller.state.notes.single().id).map { it.text to it.current.target?.text })
    }

    @Test fun deletingANoteDeletesItsTranslations() {
        val w = world(three)
        w.speak(6_500); w.live.save(); w.run()
        w.controller.open(w.controller.state.notes.single()); w.run()
        w.live.askDelete(); w.live.confirm(); w.run()
        assertEquals("Đã xóa ghi chú.", w.controller.state.message)
        for (table in listOf("notes", "drafts", "sessions", "segments", "readings", "cleanup")) assertEquals(table, 0L, w.storage.db.count(table))
    }

    @Test fun throwingAwayLeavesNothing() {
        val w = world(three)
        w.speak(6_500)
        w.live.discard(); w.live.confirm(); w.run()
        assertEquals(LivePage.Idle to Page.Ready, w.state.page to w.controller.state.page)
        for (table in listOf("notes", "drafts", "sessions", "segments", "readings", "cleanup")) assertEquals(table, 0L, w.storage.db.count(table))
        assertTrue(folder.root.listFiles()!!.none { it.name.endsWith(".pcm") })
    }

    @Test fun pauseClosesTheMicrophoneAndSpeechGoesOnWhereItStopped() {
        val w = world(three)
        w.live.choose(Direction.ViEn)
        w.each = { if (it >= 3_300) { w.each = {}; w.live.pause() } }
        w.live.record(); w.run()
        assertEquals(LivePage.Paused, w.state.page)
        assertEquals(0, w.microphones)
        w.pass(3_000)
        val start = w.now
        w.each = { if (it - start >= 3_500) { w.each = {}; w.live.stop() } }
        w.live.record(); w.run()
        assertEquals(three.map { it.text to "en: ${it.text}" }, w.pairs)
        assertEquals(1, w.mostMicrophones)
    }

    // The recognizer is behind the microphone, as on a slow phone: some of the sound is only heard after Stop.

    /** Speaks until [until] and stops there. The recognizer has not worked on anything since [stuck]. */
    private fun World.behind(stuck: Long, until: Long) {
        rewind()
        live.choose(Direction.ViEn)
        val start = now
        each = {
            if (it - start >= stuck) recognition.stuck = true
            if (it - start >= until && state.page == LivePage.Recording) { each = {}; live.stop() }
        }
        live.record(); run()
        assertTrue(state.listening)
        assertEquals(LivePage.Review, state.page)
    }
    private fun World.catchUp() { recognition.stuck = false; run(); pass(1_000) }

    @Test fun theEndThatWasStillToBeHeardAtStopComesInOnceAndIsTranslated() {
        val w = world(listOf(Say("sáng nay tôi đi chợ mua rau và cá rồi về nấu cơm", 200)))
        w.behind(stuck = 1_600, until = 4_200)
        assertEquals("sáng nay tôi đi", w.state.lines.single().text)
        assertTrue("${w.state.marks}", w.state.marks!!.behind in 2_400..2_700 && w.state.marks!!.most >= w.state.marks!!.behind)
        w.catchUp()
        assertEquals(listOf("sáng nay tôi đi chợ mua rau và cá rồi về nấu cơm" to "en: sáng nay tôi đi chợ mua rau và cá rồi về nấu cơm"), w.pairs)
        assertNull(w.state.lines.single().missing)
        assertFalse(w.state.listening)
        w.live.save(); w.run()
        assertEquals("sáng nay tôi đi chợ mua rau và cá rồi về nấu cơm", w.controller.state.notes.single().text)
    }

    private val question = "sáng nay tôi đi chợ mua rau bạn có đi cùng không"

    /** Stop came at "đi", the rest of [question] is heard after it, and it has a negation. */
    private fun negated(): World = world(listOf(Say(question, 200))).apply {
        behind(stuck = 1_600, until = 4_200)
        assertEquals("On the screen right before Stop", "sáng nay tôi đi", state.lines.single().text)
        catchUp()
        val line = state.lines.single()
        assertEquals("The draft is what the person saw. The rest stands beside it", "sáng nay tôi đi" to "chợ mua rau bạn có đi cùng không", line.text to line.missing)
        assertEquals("en: sáng nay tôi đi", line.current.target?.text)
        // Saving says that something is missing, and waits.
        live.save(); run()
        assertEquals(LivePrompt.Save, state.prompt)
        assertTrue(live.question, live.question.startsWith("Bản nháp chưa có phần cuối. Lưu ngay sẽ bỏ phần đó."))
        assertTrue(controller.state.notes.isEmpty())
    }
    /** The app starts again and opens the only note. Nothing works on it behind the person's back. */
    private fun World.reopened(): List<Pair<String, String?>> {
        restart(); controller.library(); controller.open(controller.state.notes.single()); run(); pass(2_000)
        assertTrue(state.unchanged)
        return pairs
    }

    @Test fun anEndWithANegationIsLeftOutOfTheNoteWhenThePersonSavesWithoutIt() {
        val w = negated()
        w.live.confirm(); w.run()
        assertEquals("sáng nay tôi đi", w.controller.state.notes.single().text)
        assertEquals(listOf("sáng nay tôi đi" to "en: sáng nay tôi đi"), w.reopened())
        assertEquals("sáng nay tôi đi", w.live.text(Content.Source))
    }

    @Test fun oneTapPutsTheEndWithTheNegationIntoTheNoteOnceAndTranslatesTheWholeSentence() {
        val w = negated()
        w.live.dismiss()
        assertTrue(w.live.completes(0))
        w.live.complete(0); w.run(); w.pass(1_000)
        assertNull(w.state.lines.single().missing)
        assertEquals(listOf(question to "en: $question"), w.pairs)
        w.live.save(); w.run()
        assertEquals(question, w.controller.state.notes.single().text)
        assertEquals(listOf(question to "en: $question"), w.reopened())
    }

    /** As the real recognizer did with the sample mix-tts2: words that were on screen in one sentence begin the next one at the end. */
    @Test fun anEndThatIsCutInTwoIsInTheNoteOnceOrNotAtAll() {
        val first = "gửi em báo cáo này nhé"
        for ((seen, rest) in listOf("nếu ổn thì gọi" to "cho sếp còn không thì họp", "nếu không thì gọi" to "cho sếp rồi mình họp")) for (take in listOf(false, true)) {
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world(listOf(Say("$first $seen $rest", 200, close = 5_000, cut = 6)))
            w.behind(stuck = 3_300, until = 5_600)
            assertEquals("$first $seen", w.state.lines.single().text)
            w.catchUp()
            assertEquals("Whatever was on screen at Stop is in the draft", listOf("$first $seen", ""), w.state.lines.map { it.text })
            assertEquals(mapOf(1 to "$seen $rest"), w.state.transcript!!.missing)
            w.live.save(); w.run()
            assertEquals(LivePrompt.Save, w.state.prompt)
            val note = if (take) listOf(first, "$seen $rest") else listOf("$first $seen")
            if (take) { w.live.dismiss(); assertTrue(w.live.completes(1)); w.live.complete(1); w.run(); w.pass(1_000); w.live.save() } else w.live.confirm()
            w.run()
            assertEquals(note.joinToString("\n"), w.controller.state.notes.single().text)
            assertEquals(note.map { it to "en: $it" }, w.reopened())
            w.storage.db.close()
        }
    }

    @Test fun aTranslationByHandStaysWhenItsWordsWereTakenAway() {
        val mine = "  Only MY words… \u00a0"
        val pairs = listOf(three[0].text to "en: ${three[0].text}", "" to mine, three[2].text to "en: ${three[2].text}")
        for (translationFirst in listOf(false, true)) {
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world(three, 7_000)
            w.play()
            if (translationFirst) { w.live.editTranslation(1, mine); w.run(); w.pass(1_000) }
            w.live.edit(1, TextFieldValue("")); w.run()
            if (!translationFirst) { w.live.editTranslation(1, mine); w.run() }
            w.pass(1_000)
            assertEquals("$translationFirst", pairs, w.pairs)
            w.live.save(); w.run()
            assertEquals("${three[0].text}\n${three[2].text}", w.controller.state.notes.single().text)
            assertEquals("$translationFirst", pairs, w.reopened())
            w.storage.db.close()
        }
    }

    @Test fun aTranslationByTheEngineGoesWithItsWords() {
        val w = world(three, 7_000)
        w.play()
        w.live.edit(1, TextFieldValue("")); w.run(); w.pass(1_000)
        w.live.save(); w.run()
        assertEquals(listOf(three[0], three[2]).map { it.text to "en: ${it.text}" }, w.reopened())
    }

    @Test fun whatAPersonWroteBeforeTheEndWasHeardStaysLetterForLetter() {
        val mine = "Sáng nay  tôi ĐI… (chợ Bến Thành)\u00a0"
        for (words in listOf(question, "sáng nay tôi đi chợ mua rau và cá rồi về nấu cơm")) {
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world(listOf(Say(words, 200)))
            w.behind(stuck = 1_600, until = 4_200)
            w.live.edit(0, TextFieldValue(mine, TextRange(mine.length))); w.run()
            w.catchUp()
            assertEquals(listOf(mine to "en: ${mine.trim()}"), w.pairs)
            w.live.save(); w.run()
            if (w.state.prompt == LivePrompt.Save) { w.live.confirm(); w.run() }
            assertEquals(mine, w.controller.state.notes.single().text)
            assertEquals(listOf(mine to "en: ${mine.trim()}"), w.reopened())
            w.storage.db.close()
        }
    }

    @Test fun aWholeSentenceHeardOnlyAfterStopComesInUnlessItHasANegation() {
        for (last in listOf("mai gặp lại nhé", "mai có đi không")) {
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world(listOf(Say("xin chào các bạn", 200), Say(last, 2_600)))
            w.behind(stuck = 2_400, until = 4_600)
            assertEquals(listOf("xin chào các bạn"), w.state.lines.map { it.text })
            w.catchUp()
            val line = w.state.lines.last { it.text.isNotEmpty() || it.missing != null }
            if ("không" !in last) assertEquals(listOf("xin chào các bạn" to "en: xin chào các bạn", last to "en: $last"), w.pairs)
            else {
                assertEquals("" to last, line.text to line.missing)
                w.live.save()
                assertEquals(LivePrompt.Save, w.state.prompt)
                w.live.dismiss()
                assertTrue(w.live.completes(line.segment))
                w.live.complete(line.segment); w.run(); w.pass(1_000)
                assertEquals(last to "en: $last", w.pairs.last())
            }
            w.live.save(); w.run()
            assertEquals(listOf("xin chào các bạn" to "en: xin chào các bạn", last to "en: $last"), w.reopened())
            w.storage.db.close()
        }
    }
}
