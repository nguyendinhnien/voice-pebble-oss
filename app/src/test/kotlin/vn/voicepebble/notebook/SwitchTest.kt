package vn.voicepebble.notebook

import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.UnknownSchema
import java.io.File
import java.io.IOException
import kotlin.random.Random

/** Notes of v0.1 and live translation in one app: one row for a draft, one connection, one microphone and one recognizer. */
class SwitchTest {
    @get:Rule val folder = TemporaryFolder()

    private val speech = listOf(Say("xin chào các bạn", 200), Say("hôm nay trời đẹp", 2_600), Say("hẹn gặp lại", 5_000))
    private fun world() = World(folder.root, speech, listOf(World.clip(folder.root, "sample", "vi", 7_000)))
    private val World.row get() = storage.db.rows("SELECT id,original,title,body,editing,revision FROM drafts") { r -> List(4) { r.text(it) } + r.long(4) + r.long(5) }

    @Test fun anOpenNoteOfTheOldKindIsNeverReplacedByLiveTranslation() {
        val w = world()
        w.each = { if (it >= 1_000) { w.each = {}; w.controller.pause() } }
        w.controller.record(); w.run()
        assertEquals(Page.Paused, w.controller.state.page)
        val before = w.row
        val id = w.controller.state.draft!!.id
        fun attack() {
            w.live.choose(Direction.ViEn); w.live.record(); w.run()
            w.live.showSamples(); w.run()
            assertEquals(LivePage.Idle, w.state.page)
            assertThrows(IllegalStateException::class.java) { w.storage.begin("another", null) }
            assertEquals(before, w.row)
        }
        attack()
        w.controller.stop(); w.run()
        val edited = w.row
        assertEquals(id, edited.single()[0])
        w.live.record(); w.live.showSamples(); w.run()
        assertEquals(edited, w.row)
        w.boot() // The process dies with the note open.
        assertEquals(Page.Editor to LivePage.Idle, w.controller.state.page to w.state.page)
        assertEquals(id to "ghi chú", w.controller.state.draft!!.let { it.id to it.body.text })
        w.live.record(); w.live.showSamples(); w.run()
        assertEquals(id, w.row.single()[0])
        w.controller.requestSave(); w.run()
        assertEquals("ghi chú", w.storage.load().notes.single().text)
        w.controller.home()
        w.live.showSamples(); w.run()
        assertEquals(LivePage.Samples, w.state.page)
    }

    @Test fun anOpenTranslationIsNeverReplacedByANoteOfTheOldKind() {
        val w = world()
        w.live.choose(Direction.ViEn)
        w.each = { if (it >= 2_400) { w.each = {}; w.live.pause() } }
        w.live.record(); w.run()
        assertEquals(LivePage.Paused, w.state.page)
        val before = w.row
        w.controller.record(); w.run()
        assertEquals(Page.Ready, w.controller.state.page)
        assertThrows(IllegalStateException::class.java) { w.storage.checkpoint(Draft()) }
        assertEquals(before, w.row)
        w.boot() // It opens again where it belongs, with its words and translation.
        assertEquals(LivePage.Review to Page.Ready, w.state.page to w.controller.state.page)
        assertEquals("xin chào các bạn" to "en: xin chào các bạn", w.state.lines.single().let { it.text to it.current.target?.text })
        w.controller.record(); w.controller.library(); w.run()
        assertEquals(before.single()[0], w.row.single()[0])
        w.live.save(); w.run()
        assertEquals("xin chào các bạn", w.storage.load().notes.single().text)
        assertEquals(Page.Library, w.controller.state.page)
    }

    @Test fun editsOfATranslatedNoteSurviveARestartAndTheNoteStaysUntilSaved() {
        val w = world()
        w.live.showSamples(); w.run(); w.live.play(w.state.clips.single()); w.run()
        w.live.save(); w.run()
        val note = w.controller.state.notes.single()
        w.controller.open(note); w.run()
        w.live.edit(1, TextFieldValue("hôm nay mưa")); w.pass(1_000)
        w.boot()
        assertEquals(LivePage.Review, w.state.page)
        assertEquals(note, w.state.original)
        assertFalse(w.state.unchanged)
        assertEquals(listOf("xin chào các bạn", "hôm nay mưa", "hẹn gặp lại"), w.state.lines.map { it.text })
        assertEquals("en: hôm nay mưa", w.state.lines[1].current.target?.text)
        assertEquals(listOf(note), w.storage.load().notes)
        w.live.discard(); w.live.confirm(); w.run()
        assertEquals("hôm nay trời đẹp" to "en: hôm nay trời đẹp", w.storage.vault.load(note.id)[1].let { it.text to it.current.target?.text })
        assertEquals(listOf(note), w.storage.load().notes)
    }

    /** Whatever a person taps in whatever order, and whichever thread is slow. */
    @Test fun neverTwoMicrophonesTwoRecognizersOrALostDraft() {
        repeat(150) { seed ->
            folder.root.listFiles()!!.forEach { it.delete() }
            val w = world()
            val random = Random(seed)
            var owner: String? = null
            val done = HashSet<String>()
            fun tap() {
                val c = w.controller; val l = w.live
                when (random.nextInt(17)) {
                    0, 1 -> c.record()
                    2, 3 -> l.record()
                    4 -> l.choose(listOf(null, Direction.ViEn, Direction.EnVi).random(random))
                    5 -> c.pause()
                    6 -> l.pause()
                    7 -> c.stop()
                    8 -> l.stop()
                    9 -> { l.showSamples(); w.state.clips.firstOrNull()?.let(l::play) }
                    10 -> { c.requestSave(); if (random.nextBoolean()) c.confirm() else c.dismiss() }
                    11 -> { l.save(); if (random.nextBoolean()) l.confirm() else l.dismiss() }
                    12 -> { c.discard(); c.confirm() }
                    13 -> { l.discard(); l.confirm() }
                    14 -> { c.library(); c.state.notes.randomOrNull(random)?.let(c::open) }
                    15 -> { l.hideSamples(); l.leave(); c.returnToLibrary(); c.home() }
                    16 -> for (lane in listOf(w.disk, w.recognition, w.translation)) lane.stuck = random.nextInt(4) == 0
                }
            }
            fun checked() {
                assertTrue("$seed", w.microphones <= 1 && w.recognizers <= 1)
                // A draft leaves its row only when it was saved or thrown away. Then its id is in cleanup or its sound is gone.
                val now = w.row.singleOrNull()?.get(0) as String?
                if (owner != null && now != owner) {
                    done += owner!!
                    assertTrue("$seed: $owner was replaced by $now", w.storage.db.rows("SELECT 1 FROM cleanup WHERE id=?", owner) { true }.isNotEmpty() || !w.storage.audio(owner!!).exists())
                }
                assertFalse("$seed", now in done)
                owner = now
            }
            w.each = { checked(); if (random.nextInt(12) == 0) tap(); if (it > 60_000 || random.nextInt(400) == 0) { w.live.stop(); w.controller.stop() } }
            repeat(60) {
                tap()
                if (random.nextInt(3) > 0) w.run()
                checked()
                if (random.nextInt(25) == 0) { for (lane in listOf(w.disk, w.recognition, w.translation)) lane.stuck = false; w.run(); checked(); w.boot(); checked() }
            }
            for (lane in listOf(w.disk, w.recognition, w.translation)) lane.stuck = false
            w.each = { w.live.stop(); w.controller.stop() }
            w.pass(2_000); checked()
            assertEquals("$seed", 0, w.microphones)
            assertTrue("$seed", w.mostMicrophones <= 1 && w.mostRecognizers <= 1)
            assertEquals("$seed", "ok", w.storage.db.one("PRAGMA integrity_check"))
            w.storage.db.close()
        }
    }

    // A file of v0.1

    private fun old(file: File) = Sql(file).apply {
        for (sql in Disk.creates) run(sql)
        for (i in 1..5) run("INSERT INTO notes VALUES (?,?,?,?)", "note-$i", if (i % 2 == 0) "Tên $i" else "", "Dòng một\n\nDòng $i 🪨", i.toLong())
        run("INSERT INTO drafts VALUES (1,?,?,?,?,1,7,0,0,2,4)", "draft", "note-3", "Tên", "đang sửa dở")
        run("INSERT INTO cleanup VALUES (?)", "gone")
    }
    private fun Sql.old() = listOf("notes ORDER BY id" to 4, "drafts" to 11, "cleanup" to 1).map { (table, columns) -> rows("SELECT * FROM $table") { r -> List(columns) { r.text(it) } } }

    @Test fun aFileOfTheOldAppOpensWithEveryNoteAndTheOpenDraft() {
        val file = File(folder.root, "pebble.db")
        val before = old(file).use { it.old() }
        val storage = Disk(folder.root)
        val data = storage.load()
        assertEquals(before, storage.db.old())
        assertEquals(5, data.notes.size)
        assertEquals("draft" to "đang sửa dở", data.draft!!.let { it.id to it.body.text })
        assertFalse(data.live)
        assertTrue(data.pairs.isEmpty())
        storage.db.close()
        val w = world()
        assertEquals(Page.Editor to "note-3", w.controller.state.let { it.page to it.draft!!.original })
        w.controller.requestSave(); w.run()
        assertEquals("đang sửa dở", w.storage.load().notes.single { it.id == "note-3" }.text)
    }

    @Test fun anUpgradeThatStopsHalfwayLeavesTheOldFileAndTheNextStartFinishesIt() {
        val file = File(folder.root, "pebble.db")
        val before = old(file).use { it.old() }
        var steps = 0
        Sql(file).use { db -> db.before = { steps++ }; Pairs(db).migrate(); assertEquals(before, db.old()) }
        assertTrue(steps > 8)
        for (stop in 1..steps) {
            file.delete()
            old(file).close()
            Sql(file).use { db ->
                var left = stop
                db.before = { if (--left == 0) throw IOException("ENOSPC") }
                runCatching { Pairs(db).migrate() }
                db.before = {}
                assertEquals("$stop", before, db.old())
                assertTrue("$stop", (db.one("PRAGMA user_version") as Int) in listOf(0, 2))
                Pairs(db).migrate()
                assertEquals("$stop", before, db.old())
                assertEquals(2, db.one("PRAGMA user_version"))
            }
        }
    }

    @Test fun aFileOfANewerAppIsNotTouched() {
        val file = File(folder.root, "pebble.db")
        old(file).use { it.run("PRAGMA user_version=9") }
        Sql(file).use { db -> assertThrows(UnknownSchema::class.java) { Pairs(db).migrate() } }
    }
}
