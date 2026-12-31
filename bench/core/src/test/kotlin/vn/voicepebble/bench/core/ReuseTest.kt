package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

/**
 * Putting a text of the machine back on screen, before and after a change by hand. All passes are simulated. A real input
 * method and a real rotation can only be tried on the phone.
 */
class ReuseTest {
    private val machine = listOf(Role.Heard, Role.Stop, Role.Finish, Role.Second)
    private val caution = Caution(finish = Ask.Always)
    private fun lab() = Lab(caution = caution)

    /** Segment 0 has every text a machine can write, all different. Segment 1 is a plain one with a suggestion. */
    private fun Lab.record() = apply {
        app.begin("a", ViEn)
        speak(0, "ta hop nhé"); pass(1300); app.pause(); app.finish(0, "ta hợp nhé"); app.resume()
        speak(1, "không gửi"); app.stop(); app.finish(1, "sẽ gửi"); app.ended()
        app.second(0, "ta hát nhé"); app.second(1, "đã gửi"); idle()
    }
    private fun Lab.offered(segment: Int = 0) = machine.filter { role -> line(segment).roles[role]?.let { app.transcript!!.offers(segment, it) } == true }

    @Test fun everyTextCanBePutBackBeforeAnythingWasTyped() {
        for (act in listOf(null) + Act.entries.filter { it != Act.Edit && it != Act.Compose }) {
            val lab = lab().record()
            if (act != null) lab.app.act(act)
            assertEquals("$act", listOf(Role.Heard, Role.Stop, Role.Finish, Role.Second), lab.offered())
            for (role in listOf(Role.Second, Role.Heard, Role.Stop)) {
                lab.app.use(0, role); lab.idle()
                assertEquals("$act $role", lab.line().reading(role)!!.text, lab.line().text)
            }
            assertEquals("the finish of the other segment", "sẽ gửi", lab.run { app.use(1, Role.Finish); idle(); line(1).text })
        }
    }

    /** Buttons that were already there and calls that come late end here too, because the model itself refuses. */
    @Test fun nothingOfTheMachineComesBackAfterTyping() {
        for (comparing in listOf(false, true)) {
            val lab = lab().record()
            val buttons = machine.associateWith { lab.line().roles[it]!! }
            if (comparing) { lab.app.look(0, Role.Second); lab.idle() }
            lab.app.edit(0, "ta họp chiều nhé"); lab.idle()
            assertEquals(emptyList<Role>(), lab.offered())
            for ((role, version) in buttons) {
                lab.app.use(0, version); lab.app.use(0, role); lab.idle()
                assertEquals("$role", "ta họp chiều nhé", lab.line().text)
                assertEquals("it can still be read", role, role.takeIf { lab.line().reading(it) != null })
            }
            lab.app.look(0, Role.Stop); lab.idle()
            assertEquals("with a translation", "en<ta hợp nhé>", lab.line().reading(Role.Stop)!!.target!!.text)
            lab.app.edit(0, lab.line().reading(Role.Second)!!.text); lab.idle()
            assertEquals("pasting it is typing", "ta hát nhé" to Author.Person, lab.line().text to lab.line().author)
        }
    }

    /** The second pass may cut the draft differently, so a change in one segment closes this for all of them. */
    @Test fun typingInOneSegmentReachesTheOther() {
        for (typed in 0..1) {
            val lab = lab().record()
            val other = 1 - typed
            val shown = lab.line(other).text
            val buttons = lab.line(other).roles.values.toSet()
            lab.app.edit(typed, "tự viết"); lab.idle()
            for (version in buttons) { lab.app.use(other, version); lab.idle() }
            assertEquals(shown, lab.line(other).text)
            assertEquals("only what is on screen already", emptyList<Role>(), lab.offered(other))
            lab.app.second(other, "lượt hai về muộn"); lab.idle()
            assertEquals("the machine changes nothing by itself either", shown, lab.line(other).text)
        }
    }

    @Test fun aTranslationByHandCountsAsAChange() {
        val lab = lab().record()
        lab.app.editTranslation(0, "let us meet"); lab.app.use(0, Role.Second); lab.idle()
        assertEquals("ta hợp nhé" to "let us meet", lab.line().run { text to translation!!.text })
    }

    @Test fun resultsThatComeAfterTypingChangeNothing() {
        val lab = lab()
        lab.app.begin("a", ViEn)
        lab.speak(0, "ta hop nhé"); lab.app.stop()
        lab.app.edit(0, "ta họp chiều nhé")
        lab.app.finish(0, "ta hợp nhé"); lab.app.ended(); lab.app.second(0, "ta hát nhé"); lab.idle()
        for (role in listOf(Role.Finish, Role.Second)) lab.app.use(0, role)
        assertEquals("ta họp chiều nhé", lab.line().text)
        assertEquals("ta hợp nhé" to "ta hát nhé", lab.line().run { reading(Role.Finish)!!.text to reading(Role.Second)!!.text })
    }

    /** Rotation keeps the model. What a new process gets from storage has to say the same. */
    @Test fun aNewProcessStillKnowsWhatWasTyped() {
        for (typed in listOf(true, false)) {
            val lab = lab().record()
            if (typed) lab.app.edit(0, "ta họp chiều nhé") else lab.app.act(Act.Select)
            lab.idle()
            val next = Lab(lab.limits, lab.vault, caution = caution)
            next.app.restore("a", ViEn, next.vault.load("a")); next.idle()
            assertEquals(lab.offered() to lab.offered(1), next.offered() to next.offered(1))
            next.app.use(0, Role.Second); next.idle()
            assertEquals(if (typed) "ta họp chiều nhé" else "ta hát nhé", next.line().text)
        }
    }

    /** Words, cursor and selection stay as they are while the input method holds a part of the text. */
    @Test fun nothingMovesWhileTheInputMethodIsComposing() {
        val lab = lab().record()
        val caret = Caret(6, 6, 3..5)
        lab.app.touch(0, caret)
        for (segment in 0..1) for (role in machine) lab.app.use(segment, role)
        assertEquals(Triple("ta hợp nhé", "không gửi", caret), Triple(lab.line().text, lab.line(1).text, lab.line().caret))
        lab.app.touch(0, Caret(6, 6)); lab.app.use(0, Role.Second); lab.idle()
        assertEquals("it let go without a change", "ta hát nhé", lab.line().text)
    }

    @Test fun newSpeechAndSavingGoOnAfterTyping() {
        val lab = lab()
        lab.app.begin("a", ViEn)
        lab.speak(0, "câu một"); lab.app.finish(0, "câu một"); lab.idle()
        lab.app.edit(0, "câu một sửa")
        lab.speak(1, "câu hai"); lab.app.finish(1, "câu hai nữa"); lab.speak(2, "câu ba"); lab.app.stop()
        lab.app.finish(2, "câu ba"); lab.app.ended(); lab.app.act(Act.Save); lab.idle()
        val lines = lab.app.transcript!!.lines
        assertEquals(listOf("câu một sửa", "câu hai nữa", "câu ba"), lines.map { it.text })
        // Spoken after the change, so part of a changed draft: what the machine wrote for them can only be read.
        for (role in listOf(Role.Heard, Role.Stop, Role.Second)) { lab.app.second(2, "câu ba khác"); lab.app.use(1, role); lab.app.use(2, role); lab.idle() }
        assertEquals(listOf("câu hai nữa", "câu ba"), (1..2).map { lab.line(it).text })
        assertEquals(emptyList<Role>(), lab.offered(1) + lab.offered(2))
        assertEquals("all stored with their translations", lines.map { "en<${it.text}>" }, lab.vault.load("a").map { it.current.target!!.text })
        assertEquals("câu một sửa\ncâu hai nữa\ncâu ba", lab.vault.load("a").export(Content.Source))
    }
}
