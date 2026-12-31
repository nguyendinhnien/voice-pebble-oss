package vn.voicepebble.bench.core

/**
 * The upgrade and the return from v0.1 on the SQLite of the phone, with made-up notes in a file of its own. The host tests
 * go much further, they only cannot run on this SQLite. Gives names and results, never a text. [files]: the bytes of the
 * database and of everything SQLite put next to it.
 */
class Selfcheck(private val files: () -> List<ByteArray>, private val open: () -> Pair<Db, () -> Unit>) {
    private val results = LinkedHashMap<String, Boolean>()
    private fun step(name: String, test: () -> Boolean) { results[name] = try { test() } catch (_: Exception) { false } }
    private fun <T> file(action: (Db) -> T): T { val (db, close) = open(); try { return action(db) } finally { close() } }

    /** [open] must give a new, empty file the first time and the same file afterwards. */
    fun run(): Map<String, Boolean> {
        val bodies = listOf("Dòng một\nDòng hai", "e\u0302\u0301 🪨 'nháy' \"kép\"", "dài ".repeat(40_000), "")
        fun old(db: Db) = db.rows("SELECT id,title,body,stamp FROM notes ORDER BY id") { listOf(it.text(0), it.text(1), it.text(2), it.long(3)) }
        fun put(db: Db, id: String, body: String, stamp: Long) = db.run("INSERT OR REPLACE INTO notes VALUES (?,?,?,?)", id, "", body, stamp)
        fun version(db: Db) = db.rows("PRAGMA user_version") { it.long(0) }.single()
        fun line(at: Int, text: String, by: Author) = Line(at, Direction.ViEn, listOf(Reading(1, text, Target("dịch $text", by))), 1, closed = true)

        val before = file { db -> Schema.V1.forEach { db.run(it) }; bodies.forEachIndexed { i, body -> put(db, "n$i", body, i.toLong()) }; old(db) }
        step("broken upgrade leaves v0.1") {
            var left = 9
            val broken = file { db ->
                runCatching { Schema.open(object : Db by db { override fun run(sql: String, vararg args: Any?) { if (sql.startsWith("CREATE") && --left == 0) error("injected"); db.run(sql, *args) } }) }.isFailure
            }
            broken && file { version(it) == 0L && old(it) == before }
        }
        step("upgrade keeps every row") { file { Schema.open(it); version(it) == 2L && old(it) == before } }
        step("upgrade again changes nothing") { file { Schema.open(it); version(it) == 2L && old(it) == before } }
        step("pairs survive a restart") {
            file { db -> Schema.open(db); put(db, "p", "một\nhai\nba", 1); SqlVault(db).run { save("p", listOf(line(0, "một", Author.Machine), line(1, "hai", Author.Person), line(2, "ba", Author.Machine))); keep("p", "p", 1) } }
            file { SqlVault(it).load("p").map { l -> l.translation?.text } == listOf("dịch một", "dịch hai", "dịch ba") }
        }
        step("words of v0.1 win after a return") {
            file { put(it, "p", "một\nhai khác\nba", 2) }
            file { db ->
                val vault = SqlVault(db)
                Schema.open(db)
                vault.sweep() == 1 && vault.sweep() == 0 && vault.load("p").map { it.translation?.text } == listOf("dịch một", null, "dịch ba") &&
                    vault.former("p").values.single().target == Target("dịch hai", Author.Person) && vault.load("p").body() == "một\nhai khác\nba"
            }
        }
        fun left(text: String) = files().any { text in it.toString(Charsets.UTF_8) }
        step("the sentence v0.1 removed is gone from the file") { left("dịch hai") && left("hai khác") && !left("một\nhai\nba") && file { db -> !left("một\nhai\nba") && db.rows("SELECT text FROM readings") { it.text(0) }.none { it == "hai" } } }
        step("a deleted note takes everything along") {
            file { it.run("DELETE FROM notes WHERE id=?", "p") }
            file { db -> listOf("sessions", "segments", "readings", "former").all { t -> db.rows("SELECT COUNT(*) FROM $t") { it.long(0) }.single() == 0L } && old(db) == before } && !left("dịch hai")
        }
        step("file is sound") { file { db -> db.rows("PRAGMA integrity_check") { it.text(0) }.single() == "ok" } }
        return results
    }
}
