package vn.voicepebble.bench

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import vn.voicepebble.bench.core.Clip
import vn.voicepebble.bench.core.Db
import vn.voicepebble.bench.core.Pack
import vn.voicepebble.bench.core.Packs
import vn.voicepebble.bench.core.Row
import vn.voicepebble.bench.core.Sentence
import vn.voicepebble.bench.core.sentences
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Android's own SQLite, opened with the settings of v0.1. */
internal class AndroidDb(file: File) : Db, AutoCloseable {
    private val db = SQLiteDatabase.openOrCreateDatabase(file, null).apply {
        execSQL("PRAGMA synchronous=FULL")
        rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0) == 1) }
    }

    override fun run(sql: String, vararg args: Any?) = db.execSQL(sql, args)

    override fun <T> rows(sql: String, vararg args: Any?, read: (Row) -> T): List<T> =
        db.rawQuery(sql, args.map { it as String }.toTypedArray()).use { cursor -> buildList { val row = At(cursor); while (cursor.moveToNext()) add(read(row)) } }

    override fun <T> transaction(action: () -> T): T {
        db.beginTransaction()
        try { return action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    override fun close() = db.close()

    private class At(private val cursor: Cursor) : Row {
        override fun text(column: Int): String? = cursor.getString(column)
        override fun long(column: Int) = cursor.getLong(column)
    }
}

/** Private files of this app. Nothing here comes from Voice Pebble itself. */
internal class Files(private val context: Context) {
    val results = File(context.filesDir, "results")
    val models = File(context.filesDir, "models")
    val database = File(context.noBackupFilesDir, "bench.db")
    private val packed = File(context.filesDir, "clips")
    val imported = File(context.filesDir, "pack")
    val build: JSONObject by lazy { JSONObject(context.assets.open("build.json").use { it.readBytes().decodeToString() }) }

    /** The recordings in the APK, checked against their hashes, or the pack a tester imported. */
    fun pack(own: Boolean): Pack = if (own) Packs.open(imported) ?: throw java.io.IOException("no pack") else {
        val table = File(packed, Packs.TABLE)
        val current = context.assets.open("clips/${Packs.TABLE}").use { it.readBytes() }
        if (!table.isFile || !table.readBytes().contentEquals(current)) {
            packed.deleteRecursively()
            File(packed, "audio").mkdirs()
            for (name in context.assets.list("clips/audio")!!) context.assets.open("clips/audio/$name").use { source ->
                File(packed, "audio/$name").outputStream().use(source::copyTo)
            }
            table.writeBytes(current) // Last, so that a copy cut short starts again.
        }
        Packs.check(packed)
    }

    /** The locked sentences of mt. stage.py has checked them, and the packaged file is compared with that list. */
    fun sentences(): List<Sentence> = sentences(context.assets.open("eval/sentences.tsv").use { it.readBytes().decodeToString() })

    /** What the app takes up: the APK, what Android unpacked from it and what the app copied for itself. */
    fun sizes(): JSONObject {
        fun size(folder: File) = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val info = context.applicationInfo
        return JSONObject().put("apkBytes", File(info.sourceDir).length()).put("librariesUnpackedBytes", size(File(info.nativeLibraryDir)))
            .put("modelsCopiedBytes", size(models)).put("clipsCopiedBytes", size(packed)).put("cacheBytes", size(context.cacheDir))
    }

    fun sound(pack: Pack, clip: Clip): ShortArray {
        val bytes = File(pack.folder, clip.file).readBytes()
        return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }
}
