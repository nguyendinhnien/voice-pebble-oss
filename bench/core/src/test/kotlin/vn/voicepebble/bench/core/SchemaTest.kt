package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Host only. Text-only notes of v0.1 against the new schema, on whichever SQLite the classpath holds. */
class SchemaTest {
    @get:Rule val folder = TemporaryFolder()
    private val old = arrayOf("notes", "drafts", "cleanup")

    private fun id(n: Int) = UUID(1, n.toLong()).toString()

    /** Synthetic. Many lines, combining marks, emoji, equal texts under two ids, a long text, an empty one, a draft and a ticket. */
    private fun v1(name: String = "old.db"): File {
        val file = File(folder.root, name)
        Jdbc(file).use { db ->
            val app = OldApp(db).start()
            val texts = listOf("Dòng một\nDòng hai\n\n  Thụt đầu dòng", "Tiếng Việt tổ hợp: e\u0302\u0301 và ế", "🪨 ghi chú 'nháy' \"kép\" ; -- %",
                "trùng chữ", "trùng chữ", "dài ".repeat(40_000), "")
            texts.forEachIndexed { i, text ->
                app.checkpoint(id(100 + i), null, text)
                app.retire(id(100 + i), OldApp.Note(id(100 + i), if (i % 2 == 0) "" else "Tiêu đề $i", text, 1_700_000_000_000 + i))
            }
            app.clean()
            db.run(OldApp.putTicket, id(900))
            app.checkpoint(id(200), id(103), "đang sửa dở")
        }
        return file
    }

    private fun Jdbc.healthy() {
        assertEquals("ok", one("PRAGMA integrity_check"))
        assertEquals(2, one("PRAGMA user_version"))
        assertEquals(listOf("cleanup", "drafts", "former", "notes", "readings", "segments", "sessions"), tables)
    }

    @Test fun ourCopyOfTheOldSchemaIsTheOldSchema() {
        assertEquals(OldApp.creates.map { OldApp.flat(it).replace(", ", ",").replace(" ,", ",") }, Schema.V1.map { it.replace(", ", ",") })
    }

    @Test fun upgradeKeepsEveryOldRow() {
        val file = v1()
        val before = Jdbc(file).use { it.dump(*old) }
        assertEquals(9, before.size)
        repeat(3) {
            Jdbc(file).use { db ->
                Schema.open(db)
                assertEquals(before, db.dump(*old))
                assertEquals("no invented pairs", emptyList<String>(), db.dump("sessions", "segments", "readings", "former"))
                db.healthy()
            }
        }
    }

    @Test fun reopeningWritesNothing() {
        val file = v1()
        Jdbc(file).use { Schema.open(it) }
        val bytes = file.readBytes()
        Jdbc(file).use { Schema.open(it) }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun freshInstall() = Jdbc(File(folder.root, "new.db")).use { Schema.open(it); it.healthy() }

    /** Every statement in turn fails. The file must still be v0.1 to the last row, and the next start must succeed. */
    @Test fun failureAtEveryStatementRollsBack() {
        val total = Jdbc(v1("count.db")).use { Schema.open(it); it.writes }
        assertTrue(total >= 11)
        for (step in 1..total) {
            val file = v1("fail$step.db")
            val before = Jdbc(file).use { it.dump(*old) }
            Jdbc(file) { n, _ -> if (n == step) throw java.sql.SQLException("injected") }.use { db ->
                assertThrows(java.sql.SQLException::class.java) { Schema.open(db) }
            }
            Jdbc(file).use { db ->
                assertEquals(0, db.one("PRAGMA user_version"))
                assertEquals(listOf("cleanup", "drafts", "notes"), db.tables)
                assertEquals(before, db.dump(*old))
                assertEquals("v0.1 still opens it", 7, OldApp(db).start().notes().size)
                Schema.open(db)
                assertEquals(before, db.dump(*old))
                db.healthy()
            }
        }
    }

    @Test fun fullDiskRollsBack() {
        val file = v1()
        val before = Jdbc(file).use { it.dump(*old) }
        // Without free pages from replaced drafts, or there would still be room inside the file.
        val pages = Jdbc(file).use { it.one("VACUUM"); it.one("PRAGMA page_count") as Int }
        val done = file.copyTo(File(folder.root, "done.db"))
        val needed = Jdbc(done).use { Schema.open(it); it.one("PRAGMA page_count") as Int } - pages
        assertTrue("$needed", needed >= 3)
        for (extra in 0 until needed) Jdbc(file).use { db ->
            db.one("PRAGMA max_page_count=${pages + extra}")
            val error = assertThrows(java.sql.SQLException::class.java) { Schema.open(db) }
            assertTrue(error.message!!, error.message!!.contains("full"))
            assertEquals(before, db.dump(*old))
            assertEquals(0, db.one("PRAGMA user_version"))
        }
        Jdbc(file).use { Schema.open(it); it.healthy() }
    }

    /** A separate process is killed without any cleanup before each statement. Not a power cut: the kernel lives on. */
    @Test fun processKilledAtEveryStatement() {
        var hot = 0
        for (journal in listOf("DELETE", "WAL")) {
            val total = Jdbc(v1("total$journal.db")).use { Schema.open(it); it.writes }
            for (step in 1..total + 1) {
                val file = v1("kill$journal$step.db")
                val before = Jdbc(file).use { it.dump(*old) }
                val code = kill(file, journal, step, "open")
                assertEquals(if (step > total) 0 else 137, code)
                if (File("$file-journal").length() > 0 || File("$file-wal").length() > 0) hot++
                Jdbc(file).use { db ->
                    assertEquals("all or nothing at $step", if (step > total) 2 else 0, db.one("PRAGMA user_version"))
                    assertEquals(before, db.dump(*old))
                    Schema.open(db)
                    assertEquals(before, db.dump(*old))
                    db.healthy()
                }
            }
        }
        assertTrue("some kills left a journal to recover: $hot", hot > 5)
    }

    @Test fun newerOrForeignFilesAreLeftAlone() {
        val newer = v1("newer.db")
        Jdbc(newer).use { it.one("PRAGMA user_version=3") }
        val foreign = File(folder.root, "foreign.db")
        Jdbc(foreign).use { it.one("CREATE TABLE notes(id TEXT PRIMARY KEY,body TEXT)") }
        for (file in listOf(newer, foreign)) {
            val bytes = file.readBytes()
            Jdbc(file).use { db -> assertThrows(UnknownSchema::class.java) { Schema.open(db) } }
            assertArrayEquals(bytes, file.readBytes())
        }
    }
}

internal fun kill(file: File, journal: String, step: Int, what: String): Int {
    val library = Files.createTempDirectory("victim").toFile() // Nobody cleans up after a kill.
    try { return kill(file, journal, step, what, library) } finally { library.deleteRecursively() }
}

private fun kill(file: File, journal: String, step: Int, what: String, library: File): Int = ProcessBuilder(
    File(System.getProperty("java.home"), "bin/java").path, "-Xmx64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
    "-Drepo=${System.getProperty("repo")}", "-Dorg.sqlite.tmpdir=$library",
    "-cp", System.getProperty("java.class.path"), "vn.voicepebble.bench.core.Victim", file.path, journal, "$step", what,
).redirectErrorStream(true).start().run {
    val said = inputStream.readBytes().decodeToString()
    // Anything but a kill or a clean end is a fault of the test itself, for example a library that did not load.
    waitFor().also { if (it != 0 && it != 137) throw IllegalStateException("exit $it: ${said.take(2000)}") }
}

/** Dies in the middle of a transaction, with pages already spilled to the file. */
object Victim {
    @JvmStatic fun main(args: Array<String>) {
        val (path, journal, step, what) = args
        val db = Jdbc(File(path)) { n, _ -> if (n == step.toInt()) Runtime.getRuntime().halt(137) }
        db.one("PRAGMA journal_mode=$journal")
        db.one("PRAGMA cache_size=1")
        when (what) {
            "open" -> Schema.open(db)
            "sweep" -> { Schema.open(db); SqlVault(db).sweep() }
            "retire" -> retire(db, SqlVault(db), "draft", OldApp.Note("note", "", "mới", 2))
        }
        db.close()
        Runtime.getRuntime().halt(0)
    }
}

/** How the new app saves: the old statements of v0.1, with the pairs moved in the same transaction. */
internal fun retire(db: Jdbc, vault: SqlVault, draft: String, saved: OldApp.Note?) = db.transaction {
    if (saved != null) {
        db.run(OldApp.putNote, saved.id, saved.title, saved.body, saved.stamp)
        vault.keep(draft, saved.id, saved.stamp)
    }
    db.run("DELETE FROM drafts WHERE id=?", draft)
    db.run(OldApp.putTicket, draft)
}
