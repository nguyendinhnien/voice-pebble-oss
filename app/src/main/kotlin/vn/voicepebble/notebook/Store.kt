package vn.voicepebble.notebook

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import java.util.UUID

/** [live]: the draft has segments with translations and belongs to [Live]. [pairs]: ids of the notes that have some. */
internal data class Library(val notes: List<Note>, val draft: Draft?, val samples: Long,
    val live: Boolean = false, val pairs: Set<String> = emptySet())

internal abstract class NotebookStore {
    abstract fun load(): Library
    abstract fun audio(id: String): File
    abstract fun retire(id: String, saved: Note?)
    abstract fun clean(id: String? = null)
    abstract fun delete(note: Note, editing: String? = null)

    protected abstract fun insertDraft(d: Draft): Long

    fun checkpoint(d: Draft) {
        // slot is the INTEGER PRIMARY KEY. A skipped insert can return -1 without throwing.
        check(insertDraft(d) == 1L) { "Draft checkpoint was not written" }
    }
}

// Confined to the storage executor. Only the capture worker appends PCM.
// No user text is used as a path, SQL identifier or log message.
internal class Store(private val context: Context) : NotebookStore(), PairStore {
    private val home by lazy { context.noBackupFilesDir }
    private val db by lazy {
        val file = File(home, "pebble.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).apply {
            execSQL("PRAGMA synchronous=FULL")
            rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0) == 1) }
            execSQL("CREATE TABLE IF NOT EXISTS notes(id TEXT PRIMARY KEY,title TEXT,body TEXT,stamp INTEGER)")
            execSQL("""CREATE TABLE IF NOT EXISTS drafts(slot INTEGER PRIMARY KEY CHECK(slot=1),
                id TEXT,original TEXT,title TEXT,body TEXT,editing INTEGER,revision INTEGER,
                titleStart INTEGER,titleEnd INTEGER,bodyStart INTEGER,bodyEnd INTEGER)""")
            execSQL("CREATE TABLE IF NOT EXISTS cleanup(id TEXT PRIMARY KEY)")
        }
    }
    // The same connection and the same thread. Opening it brings a v0.1 file to the schema with pairs, or fails and leaves it as it was.
    private val pairs by lazy { Pairs(AndroidDb(db)).apply { migrate() } }

    override fun audio(id: String) = File(home, "${UUID.fromString(id)}.pcm")

    override fun load(): Library {
        val pairs = pairs
        val notes = db.rawQuery("SELECT id,title,body,stamp FROM notes ORDER BY stamp DESC", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Note(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)))
            }
        }
        val draft = db.rawQuery("SELECT * FROM drafts", null).use { c ->
            if (!c.moveToFirst()) null else Draft(
                c.getString(1), c.getString(2), c.field(3, 7), c.field(4, 9),
                c.getInt(5) != 0, c.getLong(6),
            )
        }
        return Library(notes, draft, draft?.let { audio(it.id).length() / 2 } ?: 0,
            live = draft != null && pairs.owns(draft.id), pairs = pairs.notes())
    }

    // A restarted IME cannot reuse the old composing session. Restore just text and selection.
    private fun Cursor.field(text: Int, offset: Int) =
        TextFieldValue(getString(text), TextRange(getInt(offset), getInt(offset + 1)))

    override fun insertDraft(d: Draft): Long {
        if (!pairs.vacant(d.id)) return -1 // The one row belongs to a draft of live translation. It is never replaced.
        return db.insertWithOnConflict("drafts", null, ContentValues().apply {
            put("slot", 1)
            put("id", d.id)
            put("original", d.original)
            put("editing", d.editing)
            put("revision", d.revision)
            for ((name, field) in listOf("title" to d.title, "body" to d.body)) {
                put(name, field.text)
                put(name + "Start", field.selection.start)
                put(name + "End", field.selection.end)
            }
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // Atomic text commit and durable cleanup ticket. Never unlink here: ASR may still be reading.
    override fun retire(id: String, saved: Note?) {
        db.beginTransaction()
        try {
            if (saved != null) {
                db.execSQL("INSERT OR REPLACE INTO notes VALUES (?,?,?,?)",
                    arrayOf<Any>(saved.id, saved.title, saved.text, saved.date))
            }
            check(db.delete("drafts", "id=?", arrayOf(id)) == 1)
            db.execSQL("INSERT INTO cleanup VALUES (?)", arrayOf(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // Retry on the next launch if the process died after COMMIT or storage was unavailable.
    override fun clean(id: String?) {
        val pending = db.rawQuery("SELECT id FROM cleanup", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        for (key in pending) {
            if (id != null && key != id) continue
            val path = audio(key).toPath()
            java.nio.file.Files.deleteIfExists(path)
            db.delete("cleanup", "id=?", arrayOf(key))
        }
    }

    override val vault get() = pairs.vault
    override fun begin(draft: String, original: Note?) = pairs.begin(draft, original)
    override fun title(draft: String, title: String, heard: Boolean) = pairs.title(draft, title, heard)
    override fun retirePairs(draft: String, saved: Note?) = pairs.retire(draft, saved)
    override fun deletePairs(note: Note, draft: String) { clean(null); pairs.delete(note, draft) }

    override fun delete(note: Note, editing: String?) {
        clean()
        db.beginTransaction()
        try {
            if (editing != null) check(db.delete("drafts", "id=? AND original=?", arrayOf(editing, note.id)) == 1)
            check(db.delete("notes", "id=?", arrayOf(note.id)) == 1)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
