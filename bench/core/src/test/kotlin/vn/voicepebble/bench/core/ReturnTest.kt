package vn.voicepebble.bench.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.voicepebble.bench.core.Direction.*
import java.io.File
import java.util.Random

/**
 * v0.2 saved a note with pairs, v0.1 was installed again and wrote to the file, now v0.2 starts. The Producer's rules of
 * 30/12/2026, see MIGRATION.md. All data is made up, "v0.1" is its own SQL. Host only.
 */
class ReturnTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "pebble.db") }
    private val db by lazy { Jdbc(file).also { Schema.open(it) } }
    private val vault by lazy { SqlVault(db) }
    private val app by lazy { OldApp(db) }
    @After fun close() = db.close()

    private val everything = arrayOf("notes", "drafts", "cleanup", "sessions", "segments", "readings", "former")
    private val machine = Author.Machine
    private val person = Author.Person

    private class Pair3(val text: String, val target: String?, val by: Author, val direction: Direction = ViEn)
    private fun m(text: String, target: String? = "máy dịch <$text>") = Pair3(text, target, Author.Machine)
    private fun p(text: String, target: String = "tay dịch <$text>") = Pair3(text, target, Author.Person)

    private fun SqlVault.store(owner: String, vararg pairs: Pair3) = save(owner, pairs.mapIndexed { i, it ->
        Line(i, it.direction, listOf(Reading(1, it.text, it.target?.let { t -> Target(t, it.by) })), 1, closed = true)
    })
    private fun note(id: String, vararg pairs: Pair3, title: String = "Tiêu đề") {
        app.checkpoint("d-$id", null, "")
        vault.store("d-$id", *pairs)
        retire(db, vault, "d-$id", OldApp.Note(id, title, vault.load("d-$id").body(), 1))
    }

    /** What v0.1 does when someone edits a note there: a draft of its own, then the note again under the same id. */
    private fun oldAppSaves(id: String, body: String, title: String = "Tiêu đề", stamp: Long = 99) {
        app.checkpoint("old-$stamp", id, body)
        app.retire("old-$stamp", OldApp.Note(id, title, body, stamp))
    }
    private fun body(id: String) = app.notes().single { it.id == id }.body
    private fun shown(id: String) = vault.load(id).map { it.text to it.translation?.text }
    private fun former(id: String) = vault.former(id).values.map { it.target.text }

    /** Starting again and again changes nothing more, down to the last row. */
    private fun settled(id: String, body: String) {
        assertEquals("the words of v0.1 stay to the last sign", body, body(id))
        assertEquals("and the pairs say the same", body, vault.load(id).body())
        assertEquals(body, vault.load(id).export(Content.Source))
        val once = db.dump(*everything)
        repeat(3) { Schema.open(db); assertEquals(0, vault.sweep()) }
        assertEquals(once, db.dump(*everything))
    }

    @Test fun newTitleWithTheSameWordsKeepsEveryPair() {
        note("n", m("một"), p("hai"), m("ba", null))
        val before = vault.load("n")
        oldAppSaves("n", "một\nhai\nba", title = "Tiêu đề mới")
        assertEquals("no words changed", 0, vault.sweep())
        assertEquals(before, vault.load("n"))
        assertTrue(vault.former("n").isEmpty())
        assertEquals("Tiêu đề mới", app.notes().single().title)
        settled("n", "một\nhai\nba")
    }

    @Test fun onlyTheEditedSentenceLosesItsTranslation() {
        note("n", m("một"), m("hai"), p("ba")); note("other", m("hai"))
        oldAppSaves("n", "một\nhai đã sửa\nba")
        assertEquals(1, vault.sweep())
        assertEquals(listOf("một" to "máy dịch <một>", "hai đã sửa" to null, "ba" to "tay dịch <ba>"), shown("n"))
        assertTrue("made by the machine, can be made again", vault.former("n").isEmpty())
        assertEquals("another note with the same sentence", listOf("hai" to "máy dịch <hai>"), shown("other"))
        settled("n", "một\nhai đã sửa\nba")
        // Only the new words are translated, in the direction of the note.
        val lab = Lab(vault = object : MemoryVault() { override fun save(owner: String, lines: List<Line>) = Unit })
        lab.app.restore("n", ViEn, vault.load("n")); lab.idle()
        assertEquals("en<hai đã sửa>", lab.app.transcript!!.lines[1].translation!!.text)
        assertEquals("máy dịch <một>", lab.app.transcript!!.lines[0].translation!!.text)
        assertEquals("the words of v0.1 are the person's", person, lab.app.transcript!!.lines[1].author)
    }

    /** Never replaced, never shown as the translation of the new words, until the person deletes it. */
    @Test fun aTranslationByHandIsKeptApartWithoutTheOldSentence() {
        note("n", m("một"), p("hai"))
        oldAppSaves("n", "một\nhai không")
        assertEquals(1, vault.sweep())
        assertEquals(listOf("một" to "máy dịch <một>", "hai không" to null), shown("n"))
        assertEquals(mapOf(0 to Former(ViEn, Target("tay dịch <hai>", person))), vault.former("n"))
        settled("n", "một\nhai không")
        // It survives an edit in the new app too.
        app.checkpoint("d", "n", ""); vault.copy("n", "d")
        assertEquals(vault.former("n"), vault.former("d"))
        retire(db, vault, "d", OldApp.Note("n", "", "một\nhai không", 100))
        assertEquals(listOf("tay dịch <hai>"), former("n"))
        assertEquals(0, vault.sweep())
        vault.forget("n", 0)
        assertTrue(vault.former("n").isEmpty())
        assertEquals(2, vault.load("n").size)
    }

    @Test fun aTranslationOfUnknownOriginIsTreatedLikeOneByHand() {
        note("n", m("một"), m("hai"))
        db.run("UPDATE readings SET flags=0 WHERE segment=1")
        assertEquals(Author.Unknown, vault.load("n")[1].translation!!.author)
        oldAppSaves("n", "một mốt\nhai mốt")
        assertEquals(1, vault.sweep())
        assertEquals(listOf(Former(ViEn, Target("máy dịch <hai>", Author.Unknown))), vault.former("n").values.toList())
        settled("n", "một mốt\nhai mốt")
    }

    @Test fun repeatedSentencesKeepTheirPairsWhenNobodyCanConfuseThem() {
        // The same translation everywhere: it does not matter which one is gone.
        note("n", m("vâng"), m("một"), m("vâng"), m("vâng"))
        oldAppSaves("n", "một\nvâng\nvâng"); vault.sweep()
        assertEquals(listOf("một" to "máy dịch <một>", "vâng" to "máy dịch <vâng>", "vâng" to "máy dịch <vâng>"), shown("n"))
        assertTrue(vault.former("n").isEmpty())
        // Different ones, all still there and in the same places.
        note("k", p("vâng", "yes"), m("một"), p("vâng", "right"), m("hai"))
        oldAppSaves("k", "vâng\nmột\nvâng\nhai đã sửa", stamp = 98); vault.sweep()
        assertEquals(listOf("vâng" to "yes", "một" to "máy dịch <một>", "vâng" to "right", "hai đã sửa" to null), shown("k"))
        settled("k", "vâng\nmột\nvâng\nhai đã sửa")
    }

    /** One of two is gone, or both moved. Guessing could put a wrong translation next to a sentence. */
    @Test fun repeatedSentencesThatCannotBeToldApartAreOnlyCompared() {
        for ((i, edit) in listOf("một\nvâng", "vâng\nvâng\nvâng\nmột", "một\nvâng\nvâng").withIndex()) {
            val id = "n$i"
            note(id, p("vâng", "yes"), m("một"), m("vâng", "right"))
            oldAppSaves(id, edit, stamp = 50L + i)
            assertEquals(1, vault.sweep())
            assertTrue(edit, shown(id).all { (text, target) -> target == if (text == "một") "máy dịch <một>" else null })
            assertEquals(listOf(Former(ViEn, Target("yes", person), true), Former(ViEn, Target("right", machine), true)),
                vault.former(id).values.toList())
            settled(id, edit)
        }
    }

    @Test fun aSentenceThatOnlyMovedKeepsItsPair() {
        note("n", m("một"), p("hai"), m("ba"))
        oldAppSaves("n", "ba\nmột\nhai"); vault.sweep()
        assertEquals(listOf("ba" to "máy dịch <ba>", "một" to "máy dịch <một>", "hai" to "tay dịch <hai>"), shown("n"))
        settled("n", "ba\nmột\nhai")
    }

    @Test fun splitSentencesGetNoOldTranslation() {
        note("n", m("một hai"), p("ba bốn"), m("năm"))
        oldAppSaves("n", "một\nhai\nba\nbốn\nnăm"); vault.sweep()
        assertEquals(listOf("một" to null, "hai" to null, "ba" to null, "bốn" to null, "năm" to "máy dịch <năm>"), shown("n"))
        assertEquals(listOf("tay dịch <ba bốn>"), former("n"))
        settled("n", "một\nhai\nba\nbốn\nnăm")
    }

    /** Joined with a space only: the same words, but no longer the two sentences that were translated. */
    @Test fun joinedSentencesGetNoOldTranslation() {
        note("n", m("một"), p("hai"), m("ba"))
        oldAppSaves("n", "một hai\nba"); assertEquals(1, vault.sweep())
        assertEquals(listOf("một hai" to null, "ba" to "máy dịch <ba>"), shown("n"))
        assertEquals(listOf("tay dịch <hai>"), former("n"))
        settled("n", "một hai\nba")
    }

    /** Spaces and empty lines are not words. They still belong to the text of the person. */
    @Test fun spacesAndEmptyLinesStayAndCostNoPair() {
        note("n", m("một"), p("hai ba"), m("bốn\nnăm"))
        for ((i, edit) in listOf("một\n\nhai ba\nbốn\nnăm", "\n\n một\nhai  ba\n \nbốn\nnăm\n\n", "một\nhai ba\nbốn\n\nnăm\n").withIndex()) {
            oldAppSaves("n", edit, stamp = 60L + i)
            assertEquals(1, vault.sweep())
            assertEquals(listOf("máy dịch <một>", "tay dịch <hai ba>", "máy dịch <bốn\nnăm>"), vault.load("n").map { it.translation?.text })
            settled("n", edit)
        }
        assertEquals("một\nmáy dịch <một>", vault.load("n").export(Content.Both)!!.substringBefore("\n\n"))
    }

    @Test fun theOldAppWritesTheSameIdAgain() {
        note("n", m("một"), p("hai"))
        val before = vault.load("n")
        repeat(3) { oldAppSaves("n", "một\nhai", stamp = 10L + it); assertEquals(0, vault.sweep()) }
        assertEquals("same words, any number of times", before, vault.load("n"))
        // Deleted there and written again under the same id: the pairs went with the note and do not return.
        app.delete("n", null)
        app.checkpoint("n", null, "một\nhai"); app.retire("n", OldApp.Note("n", "", "một\nhai", 20))
        assertEquals(0, vault.sweep())
        assertTrue(vault.load("n").isEmpty() && vault.former("n").isEmpty())
        assertEquals("một\nhai", body("n"))
    }

    @Test fun aNoteDeletedInTheOldAppStaysDeleted() {
        note("n", m("một"), p("hai")); note("k", p("hai"))
        oldAppSaves("n", "một\nkhác"); vault.sweep()
        assertEquals("with a translation kept apart", 1, vault.former("n").size)
        app.delete("n", null)
        repeat(3) { Schema.open(db); assertEquals(0, vault.sweep()) }
        assertEquals(listOf("k"), app.notes().map { it.id })
        assertEquals(emptyList<String>(), db.dump(*everything).filter { "String:n|" in it })
        assertThrows("a result that comes late", IllegalStateException::class.java) { vault.store("n", m("một")) }
        assertEquals(1, app.notes().size)
        assertEquals(listOf("hai" to "tay dịch <hai>"), shown("k"))
    }

    /**
     * The sentence the person changed or removed in v0.1 is in no table and in no byte of any file. The translation by hand
     * is, until the note goes. Every journal mode, with the file still open and after closing it.
     */
    @Test fun theOldSentenceIsGoneFromTheBytes() {
        for (mode in listOf("DELETE", "TRUNCATE", "PERSIST", "WAL")) {
            val home = folder.newFolder(mode)
            fun raw() = home.listFiles()!!.joinToString("|") { it.readText(Charsets.UTF_8) }
            fun check(what: String, there: List<String>, gone: List<String>) = raw().let { raw ->
                for (text in there) assertTrue("$mode $what: $text", text in raw)
                for (text in gone) assertFalse("$mode $what: $text", text in raw)
            }
            Jdbc(File(home, "p.db")).use { db ->
                db.one("PRAGMA journal_mode=$mode")
                Schema.open(db)
                val app = OldApp(db); val vault = SqlVault(db)
                app.checkpoint("d", null, "")
                vault.store("d", p("câu-đổi-81", "tay-91"), p("câu-xoá-82", "tay-92"), m("câu-máy-83", "máy-93"), m("câu-giữ-84", "máy-94"))
                retire(db, vault, "d", OldApp.Note("n", "", vault.load("d").body(), 1))
                app.checkpoint("o", "n", "câu-mới-85\ncâu-khác-86\ncâu-giữ-84")
                app.retire("o", OldApp.Note("n", "", "câu-mới-85\ncâu-khác-86\ncâu-giữ-84", 2))
                assertEquals(1, vault.sweep())
                val gone = listOf("câu-đổi-81", "câu-xoá-82", "câu-máy-83", "máy-93")
                check("open", listOf("câu-mới-85", "câu-giữ-84", "máy-94", "tay-91", "tay-92"), gone)
                assertEquals("nowhere in a table", emptyList<String>(), db.dump(*everything).filter { row -> gone.any { it in row } })
                assertEquals(2, vault.former("n").size)
                val out = Content.entries.mapNotNull { vault.load("n").export(it) }.joinToString("|")
                assertTrue("not in a copy either", (gone + "tay-91" + "tay-92").none { it in out })
                vault.forget("n", vault.former("n").entries.single { it.value.target.text == "tay-91" }.key)
                check("one deleted", listOf("tay-92"), gone + "tay-91")
                app.delete("n", null)
                Schema.scrub(db)
                check("note deleted", emptyList(), gone + listOf("tay-91", "tay-92", "câu-mới-85", "câu-khác-86", "câu-giữ-84", "máy-94"))
            }
            check("closed", emptyList(), listOf("câu-", "tay-", "máy-"))
        }
    }

    @Test fun everythingErasedInTheOldAppLeavesOnlyWorkByHand() {
        note("n", m("một"), p("hai")); note("k", m("ba"))
        oldAppSaves("n", ""); oldAppSaves("k", " \n", stamp = 98)
        assertEquals(2, vault.sweep())
        assertTrue(vault.load("n").isEmpty() && vault.load("k").isEmpty())
        assertEquals(listOf("tay dịch <hai>"), former("n"))
        assertEquals("nothing left to know about it", emptyList<String>(), db.dump("sessions").filter { "String:k|" in it })
        assertEquals("" to " \n", body("n") to body("k"))
        assertEquals(0, vault.sweep())
    }

    /** With both directions in one note nobody can say which way new words go. Then the machine does not translate them. */
    @Test fun newWordsInAMixedNoteWaitForADirection() {
        note("n", m("một"), Pair3("two", "hai", machine, EnVi))
        oldAppSaves("n", "một\ntwo three"); vault.sweep()
        val new = vault.load("n")[1]
        assertNull(new.direction)
        assertFalse(new.wants)
        assertEquals("máy dịch <một>", vault.load("n")[0].translation!!.text)
    }

    /** What leaves the app is the words on screen and translations of exactly these words. */
    @Test fun copyingAndSharingNeverMixOldAndNew() {
        note("n", m("một"), p("hai"), p("vâng", "yes"), p("vâng", "right"))
        val whole = vault.load("n")
        assertEquals("một\nhai\nvâng\nvâng", whole.export(Content.Source))
        assertEquals("máy dịch <một>\ntay dịch <hai>\nyes\nright", whole.export(Content.Target))
        assertEquals("một\nmáy dịch <một>\n\nhai\ntay dịch <hai>\n\nvâng\nyes\n\nvâng\nright", whole.export(Content.Both))
        oldAppSaves("n", "một\nhai đã sửa\nvâng"); vault.sweep()
        val lines = vault.load("n")
        assertEquals(3, vault.former("n").size)
        assertEquals("một\nhai đã sửa\nvâng", lines.export(Content.Source))
        assertEquals("the new sentence stands alone", "một\nmáy dịch <một>\n\nhai đã sửa\n\nvâng", lines.export(Content.Both))
        assertNull("not complete", lines.export(Content.Target))
    }

    /** The same rule inside the app: while a new translation is awaited, the stale one is on screen but not in the copy. */
    @Test fun aStaleTranslationIsNotCopied() {
        val lab = Lab()
        lab.app.begin("a", ViEn); lab.app.finish(0, "một"); lab.idle()
        lab.app.edit(0, "một hai")
        val lines = lab.app.transcript!!.lines
        assertEquals(Visible("en<một>", machine, true), lines[0].translation)
        assertEquals("một hai", lines.export(Content.Both))
        assertNull(lines.export(Content.Target))
        lab.idle()
        assertEquals("một hai\nen<một hai>", lab.app.transcript!!.lines.export(Content.Both))
    }

    /** A draft of v0.2 was open when v0.1 came back. */
    @Test fun aDraftEditedByTheOldAppFollowsTheSameRule() {
        app.checkpoint("a", null, "")
        vault.store("a", m("một"), p("hai"))
        assertEquals("v0.1 finds the current words", Triple("a", null, "một\nhai"), app.draft())
        assertEquals("nothing happened", 0, vault.sweep())
        app.checkpoint("a", null, "một\nhai mốt", 2)
        assertEquals(1, vault.sweep())
        assertEquals(listOf("một" to "máy dịch <một>", "hai mốt" to null), shown("a"))
        assertTrue("the machine may not change it any more", vault.load("a").all { it.held })
        assertEquals(listOf("tay dịch <hai>"), former("a"))
        assertEquals(0, vault.sweep())
        // Or v0.1 saved it. Then what else was heard goes, as with every saved note.
        app.checkpoint("b", null, "")
        vault.save("b", listOf(Line(0, ViEn, listOf(Reading(1, "nghe đầu"), Reading(2, "chốt", Target("final"))), 2,
            roles = mapOf(Role.Heard to 1, Role.Finish to 2), closed = true, time = Time(0, 9))))
        app.retire("b", OldApp.Note("b", "", "chốt", 5))
        assertEquals(0, vault.sweep())
        assertEquals(listOf(Line(0, ViEn, listOf(Reading(2, "chốt", Target("final"))), 2, closed = true)), vault.load("b"))
    }

    private fun returning(name: String) = File(folder.root, name).also { file ->
        Jdbc(file).use { db ->
            Schema.open(db)
            val app = OldApp(db); val vault = SqlVault(db)
            app.checkpoint("d", null, ""); vault.store("d", m("một"), p("hai"), p("vâng", "yes"), m("vâng", "right"), m("ba"))
            retire(db, vault, "d", OldApp.Note("n", "", vault.load("d").body(), 1))
            app.checkpoint("d2", "n", "x"); app.retire("d2", OldApp.Note("n", "", "một\nhai đã sửa\nvâng\nbốn", 9))
            app.checkpoint("d3", null, ""); vault.store("d3", m("nháp"), p("tay"))
            app.checkpoint("d3", null, "nháp\ntay khác", 2)
        }
    }

    /** Broken off before every statement, by an error and by a killed process: all of it or nothing, then it succeeds. */
    @Test fun brokenOffAtEveryStatement() {
        val (total, after) = Jdbc(returning("done.db")).use { db ->
            Schema.open(db); assertEquals(2, SqlVault(db).sweep()); db.writes to db.dump(*everything)
        }
        assertTrue("$total", total > 20)
        for (step in 1..total) for (killed in listOf(false, true)) {
            if (killed && step % 3 != 0 && step < total - 2) continue // Each one starts a process.
            val file = returning("broken$step$killed.db")
            val before = Jdbc(file).use { it.dump(*everything) }
            if (killed) assertEquals(137, kill(file, if (step % 2 == 0) "WAL" else "DELETE", step, "sweep"))
            else Jdbc(file) { n, _ -> if (n == step) throw java.sql.SQLException("injected") }.use { db ->
                assertThrows(java.sql.SQLException::class.java) { Schema.open(db); SqlVault(db).sweep() }
            }
            Jdbc(file).use { db ->
                assertEquals("no translation is gone before its successor is stored, step $step", before, db.dump(*everything))
                Schema.open(db); SqlVault(db).sweep()
                assertEquals(after, db.dump(*everything))
                assertEquals("ok", db.one("PRAGMA integrity_check"))
            }
        }
    }

    /** Many edits in turn by both apps. Texts repeat on purpose. Each translation names the text it was made for. */
    @Test fun randomEditsNeverMisplaceOrLoseWorkByHand() {
        val pool = listOf("một", "hai", "ba bốn", "vâng", "vâng", "năm\nsáu", "Vâng.", "không")
        var apart = 0
        var kept = 0
        for (seed in 0 until 300) Jdbc(File(":memory:")).use { db ->
            Schema.open(db)
            val app = OldApp(db); val vault = SqlVault(db)
            val random = Random(seed.toLong())
            var serial = 0
            var plain = false // Emptied once with no work by hand in it: from then on a text-only note.
            fun pick() = pool[random.nextInt(pool.size)]
            fun pair() = pick().let { if (random.nextInt(3) == 0) p(it, "tay ${serial++} <$it>") else m(it) }
            app.checkpoint("d", null, ""); vault.store("d", *Array(1 + random.nextInt(6)) { pair() })
            retire(db, vault, "d", OldApp.Note("n", "", vault.load("d").body(), 1))
            fun byHand() = (vault.load("n").mapNotNull { it.current.target } + vault.former("n").values.map { it.target }).filter { it.author == Author.Person }.map { it.text }.toSet()
            repeat(4) { round ->
                val before = byHand()
                val rows = app.notes().single().body.split("\n").toMutableList()
                repeat(1 + random.nextInt(3)) {
                    val at = random.nextInt(rows.size + 1)
                    when (random.nextInt(6)) {
                        0 -> rows.add(at, pick())
                        1 -> if (at < rows.size) rows.removeAt(at)
                        2 -> if (at < rows.size) rows[at] = pick()
                        3 -> if (at + 1 < rows.size) rows[at] = rows[at] + " " + rows.removeAt(at + 1)
                        4 -> rows.add(at, "")
                        else -> rows.shuffle(random)
                    }
                    if (rows.isEmpty()) rows += pick()
                }
                val body = rows.joinToString("\n")
                app.checkpoint("o$round", "n", body); app.retire("o$round", OldApp.Note("n", "", body, 10L + round))
                vault.sweep()
                val lines = vault.load("n")
                if (body.isBlank() && vault.former("n").isEmpty()) plain = true
                assertEquals("seed $seed", if (plain || body.isBlank()) "" else body, lines.body())
                assertEquals("nothing by hand is lost, seed $seed", before, byHand())
                for (line in lines) line.current.target?.let { target ->
                    kept++
                    assertEquals("seed $seed", words(line.text).map { it.raw }, words(target.text.substringAfter('<').substringBefore('>')).map { it.raw })
                }
                for (former in vault.former("n").values) { apart++; assertTrue(former.unsure || former.target.author == Author.Person) }
                val once = db.dump(*everything)
                assertEquals(0, vault.sweep())
                assertEquals("again, seed $seed", once, db.dump(*everything))
                if (random.nextBoolean()) { // The new app opens it, changes a sentence and saves.
                    app.checkpoint("e$round", "n", ""); vault.copy("n", "e$round")
                    vault.load("e$round").firstOrNull()?.let { vault.save("e$round", listOf(it.translated(it.shown, Target("tay ${serial++} <${it.text}>", Author.Person)))) }
                    retire(db, vault, "e$round", OldApp.Note("n", "", vault.load("e$round").body(), 20L + round))
                }
            }
        }
        assertTrue("$kept kept, $apart apart", kept > 1000 && apart > 300)
        println("random returns: $kept pairs kept, $apart times a translation stood apart")
    }
}
