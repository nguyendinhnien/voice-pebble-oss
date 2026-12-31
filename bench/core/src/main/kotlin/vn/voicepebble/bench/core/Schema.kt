package vn.voicepebble.bench.core

/** Just enough SQL for the vault, so that the same code runs on Android and on a host with another SQLite. */
interface Db {
    fun run(sql: String, vararg args: Any?)
    fun <T> rows(sql: String, vararg args: Any?, read: (Row) -> T): List<T>
    /** Takes the write lock at once. Commits when [action] returns, rolls back when it throws. */
    fun <T> transaction(action: () -> T): T
}

interface Row {
    fun text(column: Int): String?
    fun long(column: Int): Long
}

/** The file belongs to a newer app or to another one. Nothing was written. */
class UnknownSchema(message: String) : Exception(message)

/**
 * v0.1 left user_version at 0. Its three tables stay exactly as they are, because it reads and writes them by position.
 * Pairs live in tables of their own. The old app does not know them, but its deletes run the triggers below.
 *
 * SQLite 3.18 (API 26) is the oldest target: no UPSERT, RETURNING, STRICT, window functions or DROP COLUMN.
 */
object Schema {
    const val VERSION = 2

    /** Copied from Store.kt of v0.1. SchemaTest compares them with that file. */
    internal val V1 = listOf(
        "CREATE TABLE IF NOT EXISTS notes(id TEXT PRIMARY KEY,title TEXT,body TEXT,stamp INTEGER)",
        "CREATE TABLE IF NOT EXISTS drafts(slot INTEGER PRIMARY KEY CHECK(slot=1), id TEXT,original TEXT,title TEXT," +
            "body TEXT,editing INTEGER,revision INTEGER, titleStart INTEGER,titleEnd INTEGER,bodyStart INTEGER,bodyEnd INTEGER)",
        "CREATE TABLE IF NOT EXISTS cleanup(id TEXT PRIMARY KEY)",
    )
    private val COLUMNS = mapOf(
        "notes" to "id,title,body,stamp",
        "drafts" to "slot,id,original,title,body,editing,revision,titleStart,titleEnd,bodyStart,bodyEnd",
        "cleanup" to "id",
    )

    internal val V2 = listOf(
        // One row for each note or draft that has segments. A text-only note has none. stamp repeats notes.stamp.
        "CREATE TABLE sessions(owner TEXT NOT NULL PRIMARY KEY,stamp INTEGER) WITHOUT ROWID",
        // previous, heard, starts, ends, roles and all readings but the one shown exist only while there is a draft.
        "CREATE TABLE segments(owner TEXT NOT NULL,segment INTEGER NOT NULL,direction TEXT,shown INTEGER NOT NULL," +
            "issued INTEGER NOT NULL,flags INTEGER NOT NULL,tries INTEGER NOT NULL,previous TEXT,heard TEXT," +
            "starts INTEGER,ends INTEGER,PRIMARY KEY(owner,segment)) WITHOUT ROWID",
        // Every text a segment had and still offers. roles is a bit set, see Role.
        "CREATE TABLE readings(owner TEXT NOT NULL,segment INTEGER NOT NULL,version INTEGER NOT NULL,text TEXT NOT NULL," +
            "roles INTEGER NOT NULL,flags INTEGER NOT NULL,target TEXT,PRIMARY KEY(owner,segment,version)) WITHOUT ROWID",
        // Translations whose sentence v0.1 changed, see Former. The sentence itself is not in here.
        "CREATE TABLE former(owner TEXT NOT NULL,item INTEGER NOT NULL,direction TEXT,target TEXT NOT NULL," +
            "flags INTEGER NOT NULL,PRIMARY KEY(owner,item)) WITHOUT ROWID",
        "CREATE TRIGGER session_gone AFTER DELETE ON sessions BEGIN " +
            "DELETE FROM segments WHERE owner=old.owner; DELETE FROM readings WHERE owner=old.owner; DELETE FROM former WHERE owner=old.owner; END",
        "CREATE TRIGGER note_gone AFTER DELETE ON notes BEGIN DELETE FROM sessions WHERE owner=old.id; END",
        // A first recording is saved under the id of its draft. Then the note takes over and the pairs stay.
        "CREATE TRIGGER draft_gone AFTER DELETE ON drafts WHEN NOT EXISTS(SELECT 1 FROM notes WHERE id=old.id) " +
            "BEGIN DELETE FROM sessions WHERE owner=old.id; END",
    )

    /**
     * To be called after the transaction that deleted something. secure_delete clears the database file, but in WAL mode the
     * old pages stay readable in the log until it is written back and cut. In other modes this does nothing.
     */
    fun scrub(db: Db) { db.rows("PRAGMA wal_checkpoint(TRUNCATE)") { } }

    /** Creates, upgrades or accepts the file. All of it is one transaction, so a crash leaves v0.1 or v2 and nothing between. */
    fun open(db: Db) {
        // With recursive triggers, INSERT OR REPLACE would fire the delete triggers. Off is the default, this makes it sure.
        db.run("PRAGMA recursive_triggers=OFF")
        // In journal mode PERSIST the old pages would stay in the journal file. In other modes this changes nothing.
        db.rows("PRAGMA journal_size_limit=0") { }
        db.transaction {
            val version = db.rows("PRAGMA user_version") { it.long(0) }.single()
            if (version == VERSION.toLong()) return@transaction
            if (version != 0L) throw UnknownSchema("user_version $version")
            for ((table, expected) in COLUMNS) {
                val found = db.rows("PRAGMA table_info($table)") { it.text(1)!! }.joinToString(",")
                if (found.isNotEmpty() && found != expected) throw UnknownSchema("$table($found)")
            }
            (V1 + V2).forEach { db.run(it) }
            db.run("PRAGMA user_version=$VERSION")
        }
    }
}
