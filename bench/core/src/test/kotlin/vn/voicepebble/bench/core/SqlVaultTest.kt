package vn.voicepebble.bench.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.voicepebble.bench.core.Direction.*
import java.io.File
import java.util.Random

/** Host only. */
class SqlVaultTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "pebble.db") }
    private val db by lazy { Jdbc(file).also { Schema.open(it) } }
    private val vault by lazy { SqlVault(db) }
    private val app by lazy { OldApp(db) }
    @After fun close() = db.close()

    private val pairs = arrayOf("sessions", "segments", "readings", "former")
    private fun line(segment: Int, text: String, target: String? = "en<$text>") =
        Line(segment, ViEn, listOf(Reading(1, text, target?.let { Target(it) })), 1, roles = mapOf(Role.Finish to 1), closed = true)

    private fun kept(segment: Int, text: String, target: String? = "en<$text>") = line(segment, text, target).copy(roles = emptyMap())

    private fun note(id: String, vararg lines: Line, stamp: Long = 1) {
        app.checkpoint("d-$id", null, "")
        vault.save("d-$id", lines.toList())
        retire(db, vault, "d-$id", OldApp.Note(id, "", lines.toList().body(), stamp))
    }

    private fun Line.kept() = copy(slots = emptyList(), caret = null, wait = Wait.None, live = null, unfinished = false)

    /** Everything the model can produce comes back equal, and pending work runs again after a process death. */
    @Test fun randomStoriesSurviveProcessDeath() {
        var pending = 0
        repeat(150) { seed ->
            Jdbc(File(":memory:")).use { db ->
                Schema.open(db)
                val sql = SqlVault(db)
                OldApp(db).checkpoint("a", null, "")
                val both = object : MemoryVault() {
                    override fun save(owner: String, lines: List<Line>) { super.save(owner, lines); sql.save(owner, lines) }
                    override fun load(owner: String) = sql.load(owner).also { assertEquals(super.load(owner).map { it.kept() }, it.map { l -> l.kept() }) }
                }
                val random = Random(90_000L + seed)
                val lab = Lab(Limits(finals = 1 + random.nextInt(4)), both)
                val world = story(lab, random)
                repeat(random.nextInt(140)) { world.choices().let { if (it.isNotEmpty()) it[random.nextInt(it.size)].act() } }
                val stored = both.load("a")
                pending += stored.count { it.wants }
                val next = Lab(lab.limits, both)
                next.app.restore("a", ViEn, stored); next.idle(); next.check()
                assertEquals(stored.map { it.text }, next.app.transcript!!.lines.map { it.text })
                assertEquals(next.app.transcript!!.lines.map { it.kept() }, both.load("a").map { it.kept() })
                assertEquals(next.app.transcript!!.broken, both.load("a").any { it.unfinished })
            }
        }
        assertTrue("$pending", pending > 100)
    }

    @Test fun savingAFirstRecordingKeepsItsPairs() {
        app.checkpoint("a", null, "")
        vault.save("a", listOf(line(0, "một"), line(1, "hai", null)))
        retire(db, vault, "a", OldApp.Note("a", "", "một\nhai", 7))
        assertEquals(listOf(kept(0, "một"), kept(1, "hai", null)), vault.load("a"))
        assertEquals(listOf("sessions(String:a|Integer:7)"), db.dump("sessions"))
        assertEquals(0, vault.sweep())
        assertEquals("v0.1 reads the original", "một\nhai", app.notes().single().body)
    }

    @Test fun editingANoteReplacesItsPairsOnlyWhenSaved() {
        note("n", line(0, "cũ"))
        fun edit() {
            app.checkpoint("d", "n", "cũ")
            db.transaction { vault.save("d", listOf(line(9, "x"))); vault.copy("n", "d") }
            assertEquals("the draft starts from the note", listOf(kept(0, "cũ")), vault.load("d"))
            vault.save("d", listOf(line(0, "mới"), line(1, "thêm")))
        }
        edit()
        retire(db, vault, "d", null)
        assertEquals("cancelled", listOf(kept(0, "cũ")), vault.load("n"))
        assertTrue(vault.load("d").isEmpty())
        db.run("DELETE FROM cleanup")
        edit()
        retire(db, vault, "d", OldApp.Note("n", "", "mới\nthêm", 9))
        assertEquals(listOf(kept(0, "mới"), kept(1, "thêm")), vault.load("n"))
        assertTrue(vault.load("d").isEmpty())
    }

    /** Pairs go with the note in the same transaction, for the old app too, and a twin with equal text stays. */
    @Test fun deletingANoteDeletesItsPairsOnly() {
        note("n", line(0, "trùng"), line(1, "chữ")); note("m", line(0, "trùng"), line(1, "chữ"))
        val twin = db.dump(*pairs).filter { "String:m|" in it }
        app.delete("n", null)
        assertEquals(twin, db.dump(*pairs))
        assertEquals(5, twin.size)
        app.delete("m", null)
        assertEquals(emptyList<String>(), db.dump(*pairs))
    }

    @Test fun deletedWordsLeaveTheFile() {
        val secret = "bí-mật-tổng-hợp-73"
        note("n", line(0, secret, "secret-$secret"))
        assertTrue(file.readText(Charsets.ISO_8859_1).contains("73"))
        app.delete("n", null)
        db.close()
        val raw = folder.root.listFiles()!!.joinToString { it.readText(Charsets.UTF_8) }
        assertFalse(raw.contains(secret))
    }

    /**
     * What was heard first, what stood there at Stop, both passes, times and stale translations belong to the draft. After
     * a save they are gone from the tables and from the bytes of the file.
     */
    @Test fun aSavedNoteKeepsOnlyTheChosenPair() {
        app.checkpoint("a", null, "")
        val lab = Lab(vault = object : MemoryVault() {
            override fun save(owner: String, lines: List<Line>) = vault.save(owner, lines)
            override fun load(owner: String) = vault.load(owner)
        })
        lab.app.begin("a", ViEn)
        lab.speak(0, "nghe-đầu-71 rồi"); lab.now += 1300
        lab.app.finish(0, "chốt-72 rồi", Time(0, 900)); lab.speak(1, "lúc-dừng-73"); lab.app.stop()
        lab.app.finish(1, "kết-74", Time(3000, 3400)); lab.app.second(1, "lượt-hai-75"); lab.app.ended(); lab.idle()
        lab.app.edit(1, "người-chọn-76"); lab.idle()
        val draft = vault.load("a")
        assertEquals("the draft remembers all of it", 2 to 4, draft[0].readings.size to draft[1].readings.size)
        assertEquals(1, draft[0].heard.size)
        assertEquals(Time(0, 900), draft[0].time)
        retire(db, vault, "a", OldApp.Note("a", "", draft.body(), 4))
        val note = vault.load("a")
        assertEquals(listOf(listOf("chốt-72 rồi" to "en<chốt-72 rồi>"), listOf("người-chọn-76" to "en<người-chọn-76>")),
            note.map { it.readings.map { r -> r.text to r.target!!.text } })
        for (line in note) {
            assertTrue(line.roles.isEmpty() && line.heard.isEmpty() && !line.held && !line.early)
            assertNull(line.time); assertNull(line.previous); assertNull(line.marks)
        }
        db.close()
        val raw = folder.root.listFiles()!!.joinToString { it.readText(Charsets.UTF_8) }
        for (gone in listOf("nghe-đầu-71", "lúc-dừng-73", "kết-74", "lượt-hai-75")) assertFalse(gone, raw.contains(gone))
        assertTrue(raw.contains("người-chọn-76"))
    }

    /** Nobody has to answer a suggestion before saving. The note gets what is on screen and the suggestion goes. */
    @Test fun anOpenSuggestionDoesNotHoldUpSaving() {
        app.checkpoint("a", null, "")
        val lab = Lab(vault = object : MemoryVault() {
            override fun save(owner: String, lines: List<Line>) = vault.save(owner, lines)
            override fun load(owner: String) = vault.load(owner)
        }, caution = Caution())
        lab.app.begin("a", ViEn)
        lab.app.finish(0, "không gửi-61"); lab.speak(1, "không họp-62"); lab.app.stop()
        lab.app.finish(1, "sẽ họp-63"); lab.app.second(0, "đã gửi-64"); lab.app.ended(); lab.idle()
        lab.app.act(Act.Save); lab.idle()
        val draft = lab.app.transcript!!.lines
        assertEquals("both are still open", listOf("đã gửi-64", "sẽ họp-63"), draft.map { it.suggestion!!.text })
        assertEquals("all of it can be copied", "không gửi-61\nkhông họp-62", draft.export(Content.Source))
        assertEquals("en<không gửi-61>\nen<không họp-62>", draft.export(Content.Target))
        retire(db, vault, "a", OldApp.Note("a", "", vault.load("a").body(), 4))
        assertEquals("không gửi-61\nkhông họp-62", app.notes().single().body)
        assertEquals(listOf("en<không gửi-61>", "en<không họp-62>"), vault.load("a").map { it.current.target!!.text })
        assertTrue(vault.load("a").all { it.suggestion == null && it.readings.size == 1 })
        db.close()
        val raw = folder.root.listFiles()!!.joinToString { it.readText(Charsets.UTF_8) }
        for (gone in listOf("sẽ họp-63", "đã gửi-64")) assertFalse(gone, gone in raw)
    }

    /** A first recording becomes a note with the same id. Whatever ends after that leaves the note as it was saved. */
    @Test fun resultsAfterSavingLeaveTheNoteAlone() {
        val passes = listOf<(Lab) -> Unit>({ it.app.finish(0, "hẹn ở đấy") }, { it.app.second(0, "hẹn ở đâu") })
        for (order in listOf(passes, passes.reversed())) for (at in 0..2) for (id in listOf("a", "n")) {
            Jdbc(File(":memory:")).use { db ->
                Schema.open(db)
                val sql = SqlVault(db)
                OldApp(db).checkpoint("a", null, "")
                val lab = Lab(vault = object : MemoryVault() {
                    override fun save(owner: String, lines: List<Line>) = sql.save(owner, lines)
                    override fun load(owner: String) = sql.load(owner)
                }, caution = Caution())
                lab.app.begin("a", ViEn); lab.speak(0, "hẹn ở đây"); lab.app.stop(); lab.idle()
                lateinit var saved: List<String>
                for (i in 0..2) {
                    if (i == at) {
                        lab.app.act(Act.Save); lab.idle()
                        retire(db, sql, "a", OldApp.Note(id, "", sql.load("a").body(), 4))
                        saved = db.dump(*pairs, "notes", "drafts")
                    }
                    if (i < 2) { order[i](lab); lab.idle() }
                }
                lab.app.ended(); lab.idle()
                assertEquals("$at $id", saved, db.dump(*pairs, "notes", "drafts"))
                val text = if (at > 0 && order === passes) "hẹn ở đấy" else "hẹn ở đây"
                assertEquals(listOf(text, text), listOf(lab.line().text, OldApp(db).notes().single().body))
                assertTrue("no suggestion was translated", lab.engines.calls.all { it.second in setOf("hẹn ở đây", text) })
            }
        }
    }

    /** An old sentence is copied while the next one is spoken. The note has all of both. */
    @Test fun aSentenceSpokenWhileReadingIsInTheNote() {
        app.checkpoint("a", null, "")
        val lab = Lab(vault = object : MemoryVault() {
            override fun save(owner: String, lines: List<Line>) = vault.save(owner, lines)
            override fun load(owner: String) = vault.load(owner)
        }, caution = Caution())
        lab.app.begin("a", ViEn)
        lab.app.finish(0, "câu một"); lab.speak(1, "mai gửi"); lab.app.look(0, Role.Finish); lab.app.act(Act.Copy)
        lab.speak(1, "mai gửi bản vẽ"); lab.app.finish(1, "mai gửi bản vẽ cho khách"); lab.app.stop(); lab.app.ended()
        val go = lab.app.askToSave() as Saving.Go; lab.idle()
        assertEquals(go.preview.text, vault.load("a").body())
        retire(db, vault, "a", OldApp.Note("a", "", vault.load("a").body(), 4))
        assertEquals("câu một\nmai gửi bản vẽ cho khách", app.notes().single().body)
        assertEquals("en<mai gửi bản vẽ cho khách>", vault.load("a")[1].current.target!!.text)
    }

    @Test fun aTranslationOnItsWayStillJoinsTheSavedNote() {
        note("a", line(0, "một", null), line(1, "hai", null))
        vault.save("a", listOf(line(0, "một").copy(tries = 1), line(1, "khác"), line(2, "ba")))
        assertEquals(listOf(kept(0, "một").copy(tries = 1), kept(1, "hai", null)), vault.load("a"))
        vault.save("a", listOf(line(0, "một", "again")))
        assertEquals("the first one stays", "en<một>", vault.load("a")[0].current.target!!.text)
    }

    @Test fun discardingADraftDeletesItsPairs() {
        app.checkpoint("a", null, ""); vault.save("a", listOf(line(0, "một")))
        app.retire("a", null)
        assertEquals(emptyList<String>(), db.dump(*pairs))
        assertThrows("nothing comes back late", IllegalStateException::class.java) { vault.save("a", listOf(line(1, "muộn"))) }
        assertEquals(emptyList<String>(), db.dump(*pairs))
    }

    /** v0.1 checkpoints with INSERT OR REPLACE all the time. That must not fire the delete triggers. */
    @Test fun oldCheckpointsAndSavesDoNotTouchPairs() {
        app.start()
        app.checkpoint("a", null, "một"); vault.save("a", listOf(line(0, "một")))
        repeat(3) { app.checkpoint("a", null, "một $it", it + 2L) }
        assertEquals(1, vault.load("a").size)
        app.retire("a", OldApp.Note("a", "", "một", 5))
        assertEquals("saved by v0.1 after a crash of v0.2", 1, vault.load("a").size)
        assertEquals(0, vault.sweep())
        assertEquals("same words, so the pairs were adopted", listOf("sessions(String:a|Integer:5)"), db.dump("sessions"))
    }

    @Test fun sweepRemovesOrphans() {
        note("n", line(0, "một"))
        db.run("INSERT INTO sessions VALUES('gone',1)")
        db.run("INSERT INTO segments SELECT 'gone',segment,direction,shown,issued,flags,tries,previous,heard,starts,ends FROM segments")
        assertEquals(0, vault.sweep())
        assertEquals(3, db.dump(*pairs).size)
        assertEquals(emptyList<String>(), db.dump(*pairs).filter { "gone" in it })
    }

    @Test fun textOnlyNotesHaveNoPairs() {
        app.checkpoint("a", null, "chỉ chữ")
        retire(db, vault, "a", OldApp.Note("a", "", "chỉ chữ", 3))
        assertTrue(vault.load("a").isEmpty())
        app.checkpoint("b", "a", "chỉ chữ"); app.retire("b", OldApp.Note("a", "", "chỉ chữ khác", 4))
        assertEquals(0, vault.sweep())
        assertEquals("nothing is invented for it", emptyList<String>(), db.dump(*pairs))
        assertEquals("chỉ chữ khác", app.notes().single().body)
    }

    /** What the app runs on the phone, here on the SQLite of the host. */
    @Test fun theSelfcheckPassesAndCanFail() {
        val target = File(folder.root, "self.db")
        fun files() = folder.root.listFiles()!!.filter { it.name.startsWith("self.db") }.map { it.readBytes() }
        val good = Selfcheck(::files) { Jdbc(target).let { it to it::close } }.run()
        assertEquals(8, good.size)
        assertEquals(emptySet<String>(), good.filterValues { !it }.keys)
        target.delete()
        val bad = Selfcheck(::files) { Jdbc(target).let { db ->
            object : Db by db { override fun run(sql: String, vararg args: Any?) { if (!sql.startsWith("CREATE TRIGGER note_gone")) db.run(sql, *args) } } to db::close
        } }.run()
        assertEquals(setOf("a deleted note takes everything along"), bad.filterValues { !it }.keys)
    }

    @Test fun fullDiskLosesNothingAlreadyStored() {
        app.checkpoint("a", null, ""); vault.save("a", listOf(line(0, "một")))
        val before = db.dump(*pairs)
        db.one("PRAGMA max_page_count=${db.one("PRAGMA page_count")}")
        assertThrows(java.sql.SQLException::class.java) { vault.save("a", listOf(line(0, "dài ".repeat(9000)), line(1, "hai"))) }
        assertEquals(before, db.dump(*pairs))
        db.one("PRAGMA max_page_count=1000000")
        vault.save("a", listOf(line(1, "hai")))
        assertEquals(2, vault.load("a").size)
    }

    /** Saving a draft as a note, killed before every statement: the old state or the new one. */
    @Test fun processKilledWhileSaving() {
        val long = (0 until 60).map { line(it, "đoạn $it " + "chữ ".repeat(60)) }
        fun fresh(name: String) = File(folder.root, name).also { file ->
            Jdbc(file).use { db ->
                Schema.open(db)
                val app = OldApp(db); val vault = SqlVault(db)
                app.checkpoint("d0", null, ""); vault.save("d0", listOf(line(0, "cũ")))
                retire(db, vault, "d0", OldApp.Note("note", "", "cũ", 1))
                app.checkpoint("draft", "note", "mới"); vault.save("draft", long)
            }
        }
        val tables = arrayOf("notes", "drafts", "cleanup", *pairs)
        for (journal in listOf("DELETE", "WAL")) {
            val done = fresh("done$journal.db")
            val (before, total, after) = Jdbc(done).use { db ->
                val before = db.dump(*tables)
                retire(db, SqlVault(db), "draft", OldApp.Note("note", "", "mới", 2))
                Triple(before, db.writes, db.dump(*tables))
            }
            for (step in 1..total + 1) {
                val file = fresh("save$journal$step.db")
                assertEquals(if (step > total) 0 else 137, kill(file, journal, step, "retire"))
                Jdbc(file).use { db ->
                    assertEquals("$journal $step", if (step > total) after else before, db.dump(*tables))
                    assertEquals("ok", db.one("PRAGMA integrity_check"))
                }
            }
        }
    }
}
