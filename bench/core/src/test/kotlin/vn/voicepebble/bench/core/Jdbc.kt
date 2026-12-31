package vn.voicepebble.bench.core

import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * sqlite-jdbc unpacks its library before each start and deletes those it finds beside it, also one that another process has
 * just unpacked and not loaded yet. So no two processes share a folder.
 */
private object Library {
    init {
        if (System.getProperty(FOLDER) == null) System.setProperty(FOLDER, Files.createTempDirectory("sqlite").toString())
    }
    const val FOLDER = "org.sqlite.tmpdir"
}

/** The SQLite named by the classpath, set up like SQLiteDatabase in v0.1. [before] sees every write before it runs. */
class Jdbc(val file: File, private val before: (Int, String) -> Unit = { _, _ -> }) : Db, AutoCloseable {
    val connection: Connection = Library.run { DriverManager.getConnection("jdbc:sqlite:$file") }
    var writes = 0; private set
    private var open = false

    init {
        // sqlite-jdbc 3.18 parses its own pragmas, so set them by hand.
        one("PRAGMA synchronous=FULL")
        one("PRAGMA secure_delete=ON")
    }

    fun one(sql: String): Any? = connection.createStatement().use { s ->
        if (s.execute(sql)) s.resultSet.use { if (it.next()) it.getObject(1) else null } else null
    }

    private fun step(sql: String) = before(++writes, sql)

    override fun run(sql: String, vararg args: Any?) {
        step(sql)
        prepare(sql, args).use { it.execute() }
    }

    override fun <T> rows(sql: String, vararg args: Any?, read: (Row) -> T): List<T> = prepare(sql, args).use { statement ->
        statement.executeQuery().use { result ->
            val row = object : Row {
                override fun text(column: Int): String? = result.getString(column + 1)
                override fun long(column: Int) = result.getLong(column + 1)
            }
            buildList { while (result.next()) add(read(row)) }
        }
    }

    private fun prepare(sql: String, args: Array<out Any?>): PreparedStatement =
        connection.prepareStatement(sql).apply { args.forEachIndexed { i, value -> setObject(i + 1, value) } }

    // Nested calls join the outer transaction, as in SQLiteDatabase.
    override fun <T> transaction(action: () -> T): T {
        if (open) return action()
        one("BEGIN IMMEDIATE")
        open = true
        try {
            val result = action()
            step("COMMIT")
            one("COMMIT")
            return result
        } catch (e: Throwable) {
            runCatching { one("ROLLBACK") }
            throw e
        } finally {
            open = false
        }
    }

    /** Every table and every row, to compare byte for byte. */
    fun dump(vararg tables: String): List<String> = tables.flatMap { table ->
        connection.createStatement().use { s -> s.executeQuery("SELECT * FROM $table").use { r -> buildList { while (r.next()) add(table + r.line()) } } }
    }.sorted()

    private fun ResultSet.line() = (1..metaData.columnCount).joinToString("|", "(", ")") {
        val value = getObject(it)
        "${value?.javaClass?.simpleName}:$value"
    }

    val tables get() = rows("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name") { it.text(0)!! }
    override fun close() = connection.close()
}

/** v0.1 as it is: the statements are read from its Store.kt, so a change there breaks these tests first. */
class OldApp(private val db: Jdbc) {
    companion object {
        private val source by lazy {
            File(System.getProperty("repo"), "app/src/main/kotlin/vn/voicepebble/notebook/Store.kt").readText()
        }
        fun flat(sql: String) = sql.replace(Regex("\\s+"), " ").trim()
        val creates by lazy {
            Regex("execSQL\\((\"\"\"|\")(CREATE TABLE.*?)\\1\\)", RegexOption.DOT_MATCHES_ALL).findAll(source).map { it.groupValues[2] }.toList()
        }
        private fun literal(start: String): String {
            val at = source.indexOf("\"$start").also { check(it >= 0) { "v0.1 no longer has: $start" } }
            return source.substring(at + 1, source.indexOf('"', at + 1))
        }
        val putNote by lazy { literal("INSERT OR REPLACE INTO notes") }
        val putTicket by lazy { literal("INSERT INTO cleanup") }
        val readNotes by lazy { literal("SELECT id,title,body,stamp FROM notes") }
        val readDraft by lazy { literal("SELECT * FROM drafts") }
        val draftColumns = listOf("slot", "id", "original", "editing", "revision", "title", "titleStart", "titleEnd", "body", "bodyStart", "bodyEnd")
    }

    data class Note(val id: String, val title: String, val body: String, val stamp: Long)

    fun start() = apply { creates.forEach { db.one(it) } }

    /** insertWithOnConflict(CONFLICT_REPLACE) builds exactly this statement. */
    fun checkpoint(id: String, original: String?, body: String, revision: Long = 1) =
        db.run("INSERT OR REPLACE INTO drafts(${draftColumns.joinToString(",")}) VALUES (${draftColumns.joinToString(",") { "?" }})",
            1, id, original, if (original == null) 0 else 1, revision, "", 0, 0, body, body.length, body.length)

    fun retire(draft: String, saved: Note?) = db.transaction {
        if (saved != null) db.run(putNote, saved.id, saved.title, saved.body, saved.stamp)
        db.run("DELETE FROM drafts WHERE id=?", draft)
        db.run(putTicket, draft)
    }

    fun delete(note: String, editing: String?) = db.transaction {
        if (editing != null) db.run("DELETE FROM drafts WHERE id=? AND original=?", editing, note)
        db.run("DELETE FROM notes WHERE id=?", note)
    }

    fun clean() = db.run("DELETE FROM cleanup")

    fun notes() = db.rows(readNotes) { Note(it.text(0)!!, it.text(1)!!, it.text(2)!!, it.long(3)) }

    /** By position, as v0.1 does it. */
    fun draft() = db.rows(readDraft) { Triple(it.text(1), it.text(2), it.text(4)) }.firstOrNull()
}
