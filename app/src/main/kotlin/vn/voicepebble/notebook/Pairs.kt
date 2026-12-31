package vn.voicepebble.notebook

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import vn.voicepebble.bench.core.Db
import vn.voicepebble.bench.core.Line
import vn.voicepebble.bench.core.Row
import vn.voicepebble.bench.core.Schema
import vn.voicepebble.bench.core.SqlVault
import vn.voicepebble.bench.core.Vault
import java.io.File

/** The one connection of [Store], for the code that also runs on a host with another SQLite. */
internal class AndroidDb(private val db: SQLiteDatabase) : Db {
    override fun run(sql: String, vararg args: Any?) = db.execSQL(sql, args)

    override fun <T> rows(sql: String, vararg args: Any?, read: (Row) -> T): List<T> =
        db.rawQuery(sql, args.map { it as String }.toTypedArray()).use { cursor ->
            val row = object : Row {
                override fun text(column: Int): String? = cursor.getString(column)
                override fun long(column: Int) = cursor.getLong(column)
            }
            buildList { while (cursor.moveToNext()) add(read(row)) }
        }

    override fun <T> transaction(action: () -> T): T {
        db.beginTransaction()
        try { return action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
}

/** What live translation needs from the storage of the app. Everything runs on the storage executor. */
internal interface PairStore {
    val vault: Vault
    fun audio(id: String): File
    fun clean(id: String?)
    fun begin(draft: String, original: Note?)
    fun title(draft: String, title: String, heard: Boolean)
    fun retirePairs(draft: String, saved: Note?)
    fun deletePairs(note: Note, draft: String)
}

/**
 * Notes and drafts with translated segments, in the tables of [Schema], beside the ones of v0.1 and through the same
 * connection. The table drafts has one row. Whoever writes a draft there must own that row or find it empty, see [vacant].
 */
internal class Pairs(private val db: Db) {
    private val sql = SqlVault(db)
    val vault: Vault get() = sql

    /** Once for each start, before anything is read. All or nothing, see [Schema.open]. */
    fun migrate() {
        Schema.open(db)
        sql.sweep()
    }

    /** True if no other draft would be replaced. Part of the transaction that writes. */
    fun vacant(draft: String) = db.rows("SELECT 1 FROM drafts WHERE id<>?", draft) { true }.isEmpty()

    fun owns(id: String) = db.rows("SELECT 1 FROM sessions WHERE owner=?", id) { true }.isNotEmpty()
    fun notes(): Set<String> = db.rows("SELECT owner FROM sessions JOIN notes ON id=owner") { it.text(0)!! }.toSet()

    /** A draft of its own for a new recording, or for the note that is edited, with its segments. */
    fun begin(draft: String, original: Note?) = db.transaction {
        check(vacant(draft)) { "another draft is open" }
        val body = original?.text.orEmpty()
        db.run("INSERT OR REPLACE INTO drafts(slot,id,original,title,body,editing,revision,titleStart,titleEnd,bodyStart,bodyEnd) VALUES(1,?,?,?,?,?,0,0,0,0,0)",
            draft, original?.id, original?.title.orEmpty(), body, if (original == null) 0 else 1)
        if (original != null) sql.copy(original.id, draft) else sql.save(draft, emptyList<Line>())
    }

    /** [heard]: the live pass has worked through all the sound, so that a restart need not listen to it again. */
    fun title(draft: String, title: String, heard: Boolean) = db.transaction {
        check(db.rows("SELECT 1 FROM drafts WHERE id=?", draft) { true }.size == 1) { "no such draft" }
        db.run("UPDATE drafts SET title=?,editing=? WHERE id=?", title, if (heard) 1 else 0, draft)
    }

    /** As in v0.1: the note, the end of the draft and the ticket for its sound are one transaction. The pairs go along. */
    fun retire(draft: String, saved: Note?) {
        db.transaction {
            check(db.rows("SELECT 1 FROM drafts WHERE id=?", draft) { true }.size == 1) { "no such draft" }
            if (saved != null) {
                db.run("INSERT OR REPLACE INTO notes VALUES (?,?,?,?)", saved.id, saved.title, saved.text, saved.date)
                sql.keep(draft, saved.id, saved.date)
                // An end that the person left out was a segment without a text. In the note it would be an empty pair.
                // Words taken away under a translation that stays are not that: the translation is the person's.
                val empty = "FROM readings WHERE owner=? AND trim(text)='' AND coalesce(target,'')=''"
                db.run("DELETE FROM segments WHERE owner=? AND segment IN (SELECT segment $empty)", saved.id, saved.id)
                db.run("DELETE $empty", saved.id)
            }
            db.run("DELETE FROM drafts WHERE id=?", draft)
            db.run("INSERT INTO cleanup VALUES (?)", draft)
        }
        Schema.scrub(db)
    }

    /** The segments go with their note, by a trigger of the schema. */
    fun delete(note: Note, draft: String) {
        db.transaction {
            check(db.rows("SELECT 1 FROM drafts WHERE id=? AND original=?", draft, note.id) { true }.size == 1) { "no such draft" }
            db.run("DELETE FROM drafts WHERE id=?", draft)
            db.run("DELETE FROM notes WHERE id=?", note.id)
        }
        Schema.scrub(db)
    }
}
