package vn.voicepebble.notebook

import vn.voicepebble.bench.core.Cancel
import vn.voicepebble.bench.core.Clip
import vn.voicepebble.bench.core.Db
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Engines
import vn.voicepebble.bench.core.ModelUnavailable
import vn.voicepebble.bench.core.Pack
import vn.voicepebble.bench.core.Row
import vn.voicepebble.bench.core.Timer
import vn.voicepebble.bench.core.Translation
import vn.voicepebble.bench.core.Translator
import java.io.File
import java.io.IOException
import java.sql.DriverManager
import java.util.concurrent.Executor

/** SQLite on this computer, set up like the database of the app. [before] sees every write first and may throw. */
internal class Sql(file: File) : Db, AutoCloseable {
    private val connection = DriverManager.getConnection("jdbc:sqlite:$file")
    private var open = false
    var before: (String) -> Unit = {}

    init { one("PRAGMA synchronous=FULL"); one("PRAGMA secure_delete=ON") }

    fun one(sql: String): Any? = connection.createStatement().use { s -> if (s.execute(sql)) s.resultSet.use { if (it.next()) it.getObject(1) else null } else null }
    private fun prepare(sql: String, args: Array<out Any?>) = connection.prepareStatement(sql).apply { args.forEachIndexed { i, value -> setObject(i + 1, value) } }
    override fun run(sql: String, vararg args: Any?) { before(sql); prepare(sql, args).use { it.execute() } }
    override fun <T> rows(sql: String, vararg args: Any?, read: (Row) -> T): List<T> = prepare(sql, args).use { s ->
        s.executeQuery().use { r ->
            val row = object : Row { override fun text(column: Int): String? = r.getString(column + 1); override fun long(column: Int) = r.getLong(column + 1) }
            buildList { while (r.next()) add(read(row)) }
        }
    }
    override fun <T> transaction(action: () -> T): T {
        if (open) return action()
        one("BEGIN IMMEDIATE")
        open = true
        try { return action().also { before("COMMIT"); one("COMMIT") } } catch (e: Throwable) { runCatching { one("ROLLBACK") }; throw e } finally { open = false }
    }
    fun count(table: String) = rows("SELECT COUNT(*) FROM $table") { it.long(0) }.single()
    override fun close() = connection.close()
}

/** [Store] with the SQLite of this computer. The part for the pairs is the real one, the part of v0.1 has the same statements. */
internal class Disk(val folder: File) : NotebookStore(), PairStore {
    val db = Sql(File(folder, "pebble.db"))
    init { for (sql in creates) db.run(sql) }
    val pairs by lazy { Pairs(db).apply { migrate() } }

    override fun audio(id: String) = File(folder, "$id.pcm")
    override fun load(): Library {
        val pairs = pairs
        val notes = db.rows("SELECT id,title,body,stamp FROM notes ORDER BY stamp DESC") { Note(it.text(0)!!, it.text(1)!!, it.text(2)!!, it.long(3)) }
        val draft = db.rows("SELECT id,original,title,body,editing,revision FROM drafts") {
            Draft(it.text(0)!!, it.text(1), androidx.compose.ui.text.input.TextFieldValue(it.text(2)!!), androidx.compose.ui.text.input.TextFieldValue(it.text(3)!!), it.long(4) != 0L, it.long(5))
        }.singleOrNull()
        return Library(notes, draft, draft?.let { audio(it.id).length() / 2 } ?: 0, draft != null && pairs.owns(draft.id), pairs.notes())
    }
    override fun insertDraft(d: Draft): Long {
        if (!pairs.vacant(d.id)) return -1
        db.run("INSERT OR REPLACE INTO drafts VALUES (1,?,?,?,?,?,?,0,0,0,0)", d.id, d.original, d.title.text, d.body.text, if (d.editing) 1 else 0, d.revision)
        return 1
    }
    override fun retire(id: String, saved: Note?) = db.transaction {
        if (saved != null) db.run("INSERT OR REPLACE INTO notes VALUES (?,?,?,?)", saved.id, saved.title, saved.text, saved.date)
        db.run("DELETE FROM drafts WHERE id=?", id)
        db.run("INSERT INTO cleanup VALUES (?)", id)
    }
    override fun clean(id: String?) {
        for (key in db.rows("SELECT id FROM cleanup") { it.text(0)!! }) if (id == null || id == key) { audio(key).delete(); db.run("DELETE FROM cleanup WHERE id=?", key) }
    }
    override fun delete(note: Note, editing: String?) { clean(null); db.transaction { db.run("DELETE FROM drafts WHERE id=?", editing); db.run("DELETE FROM notes WHERE id=?", note.id) } }
    override val vault get() = pairs.vault
    override fun begin(draft: String, original: Note?) = pairs.begin(draft, original)
    override fun title(draft: String, title: String, heard: Boolean) = pairs.title(draft, title, heard)
    override fun retirePairs(draft: String, saved: Note?) = pairs.retire(draft, saved)
    override fun deletePairs(note: Note, draft: String) { clean(null); pairs.delete(note, draft) }

    companion object {
        /** The statements of the app itself, read from its source, so that a change there reaches these tests. */
        val creates: List<String> by lazy {
            val source = File(System.getProperty("repo"), "app/src/main/kotlin/vn/voicepebble/notebook/Store.kt").readText()
            Regex("execSQL\\(\"{1,3}(CREATE TABLE.*?)\"{1,3}\\)", RegexOption.DOT_MATCHES_ALL).findAll(source).map { it.groupValues[1] }.toList().also { check(it.size == 3) }
        }
    }
}

/**
 * A sentence in the sound: one word every [step] ms from [from] on, closed [close] ms after its last word. With [cut] the recognizer finds
 * at the end that these were two sentences, and the first has that many words.
 */
internal class Say(val text: String, val from: Long, val step: Long = 300, val close: Long = 600, val cut: Int = 0) {
    val words = text.split(' ')
    fun end(word: Int) = from + (word + 1) * step
    val until = end(words.size - 1)
}

/** The process dies here. An Error, because the app must not be able to catch it. */
internal class Killed : Error()

/**
 * The whole app with a clock of its own: both controllers, SQLite, files, Capture, Player and Hearing are the real ones.
 * Microphone, recognizer and engine of the translation follow [speech]. Nothing runs at the same time as something else, but
 * every lane is one of the threads of the app, and time goes on only while the recorder reads. A sample of the sound says
 * where it is in the recording, so the recognizer always knows which words are in what it gets.
 */
internal class World(val folder: File, var speech: List<Say>, val clips: List<Clip> = emptyList()) {
    class Lane : Executor {
        val tasks = ArrayDeque<Runnable>()
        var busy = false
        /** What this thread works on does not get done. */
        var stuck = false
        override fun execute(task: Runnable) { tasks.addLast(task) }
        fun step(): Boolean {
            if (busy || stuck) return false
            val task = tasks.removeFirstOrNull() ?: return false
            busy = true
            try { task.run() } finally { busy = false }
            return true
        }
    }
    private class Alarm(val at: Long, val task: () -> Unit)

    var now = 0L; private set
    private var frame = 0
    private var inside = false
    private val alarms = ArrayList<Alarm>()
    lateinit var main: Lane; private set
    lateinit var disk: Lane; private set
    lateinit var recorder: Lane; private set
    lateinit var recognition: Lane; private set
    lateinit var translation: Lane; private set
    private val lanes get() = listOf(main, disk, recognition, translation, recorder)

    var storage = Disk(folder); private set
    var microphones = 0; private set
    var recognizers = 0; private set
    /** How often a microphone was asked for, and the most of each that were open at the same time. */
    var asked = 0; private set
    var mostMicrophones = 0; private set
    var mostRecognizers = 0; private set
    /** After every 20 ms of sound, before the screen gets to see it. */
    var each: (Long) -> Unit = {}
    /** The model for translations is not there. */
    var noModel = false
    /** The recognizer breaks at this sample, once. */
    var breakAt: Long? = null
    lateinit var controller: Controller; private set
    val live get() = controller.live!!
    val state get() = live.state

    /** A new process with what is stored. */
    fun boot() {
        main = Lane(); disk = Lane(); recorder = Lane(); recognition = Lane(); translation = Lane()
        alarms.clear()
        inside = false
        microphones = 0; recognizers = 0
        controller = Controller(storage, main, disk, recorder, recognition, { Mic() }, { now }) { OldEars() }
        controller.live = Live(storage, main, disk, recorder, recognition, translation, Timer { ms, task ->
            val alarm = Alarm(now + ms, task)
            alarms += alarm
            Cancel { alarms -= alarm }
        }, engines, { FakeEars() }, object : Samples { override fun open() = Pack(folder, "", clips) }, { Mic() }, clock = { now }, nanos = ::nanos, now = { now })
        controller.live!!.desk = controller
        controller.foreground(true)
        live.foreground(true)
        run()
    }

    /** The same, with the database read from its file again. */
    fun restart() { storage.db.close(); storage = Disk(folder); boot() }

    /** Everything that can be done without more time. */
    fun run() {
        do { while (lanes.any { it.step() }) Unit } while (ring())
    }
    private fun ring(): Boolean {
        val due = alarms.filter { it.at <= now }.minByOrNull { it.at } ?: return false
        alarms -= due
        main.execute(due.task)
        return true
    }
    /** Time without sound. */
    fun pass(ms: Long) { repeat((ms / 20).toInt()) { now += 20; run() } }

    // The recorder asks for the time before each frame, and that is where the others get their turn.
    private fun nanos(): Long {
        if (recorder.busy && !inside) {
            inside = true
            try { now += 20; run(); each(now); run() } finally { inside = false }
        }
        return now * 1_000_000
    }

    /** A new recording by microphone starts at the first word again. */
    fun rewind() { frame = 0 }

    private inner class Mic : Microphone {
        private var open = true
        init { asked++; mostMicrophones = maxOf(mostMicrophones, ++microphones) }
        override fun start() = Unit
        override fun interrupted() = false
        override fun read(buffer: ShortArray, offset: Int): Int {
            nanos()
            buffer.fill(frame++.toShort())
            return buffer.size
        }
        override fun close() { if (open) { open = false; microphones-- } }
    }

    private inner class OldEars : Speech {
        private var open = true
        init { mostRecognizers = maxOf(mostRecognizers, ++recognizers) }
        override fun start() = Unit
        override fun push(samples: ShortArray, count: Int) = "ghi chú"
        override fun finish() = "ghi chú"
        override fun secondPass(file: File) = ""
        override fun cancel() = Unit
        override fun close() { if (open) { open = false; recognizers-- } }
    }

    private inner class FakeEars : Ears {
        private var open = true
        private var first: Long? = null
        private var last = 0L
        private var given = emptyList<String>()
        private var done = 0
        init { mostRecognizers = maxOf(mostRecognizers, ++recognizers) }

        override fun push(samples: FloatArray, count: Int): String? {
            val from = (samples[0] * 32768).toLong() * 20
            val start = first ?: from.also { first = it }
            last = (samples[count - 1] * 32768).toLong() * 20 + 20
            breakAt?.let { if (last * 16 >= it) { breakAt = null; throw IOException("the engine broke") } }
            val events = ArrayList<String>()
            val mine = speech.filter { it.until > start }
            while (done < mine.size && mine[done].let { it.until + it.close <= last }) events += "{\"type\":\"commit\",\"words\":${json(mine[done++], start, last)}}"
            val now = mine.getOrNull(done)?.takeIf { it.end(0) <= last }
            if (now != null) {
                val words = now.words.filterIndexed { i, _ -> now.end(i) <= last }
                if (words != given) { given = words; events += "{\"type\":\"partial\",\"open\":[],\"tail\":${json(now, start, last)}}" }
            }
            return if (events.isEmpty()) null else events.joinToString(",", "[", "]")
        }
        override fun end(): String? {
            val start = first ?: return null
            val now = speech.filter { it.until > start }.getOrNull(done)?.takeIf { it.end(0) <= last } ?: return null
            val parts = if (now.cut == 0) listOf(now.words.indices) else listOf(0 until now.cut, now.cut until now.words.size)
            return parts.joinToString(",", "[", "]") { "{\"type\":\"commit\",\"words\":${json(now, start, last, it)}}" }
        }
        private fun json(say: Say, start: Long, end: Long, part: IntRange = say.words.indices) = say.words.withIndex().filter { it.index in part && say.end(it.index) <= end }.joinToString(",", "[", "]") { (i, word) ->
            "{\"text\":\"$word\",\"start\":${(say.end(i) - say.step - start) / 1000.0},\"end\":${(say.end(i) - start) / 1000.0}}"
        }
        override fun close() { if (open) { open = false; recognizers-- } }
    }

    private val engines = object : Engines {
        override val name = "script"
        override val real = false
        override fun open(direction: Direction): Translator {
            if (noModel) throw ModelUnavailable(true)
            return object : Translator {
                override fun translate(text: String, stop: () -> Boolean) = if (stop()) null else Translation("${direction.target}: $text")
                override fun close() = Unit
            }
        }
    }

    init { boot() } // Behind everything it needs.

    companion object {
        /** Sound of [ms] in the format of the samples. */
        fun clip(folder: File, key: String, language: String, ms: Long): Clip {
            val file = File(folder, "$key.pcm")
            file.writeBytes(ByteArray((ms * 32).toInt()).also { bytes ->
                for (i in 0 until bytes.size / 2) { val frame = i / FRAME; bytes[i * 2] = frame.toByte(); bytes[i * 2 + 1] = (frame shr 8).toByte() }
            })
            return Clip(key, language, file.name, file.length(), "", 0, ms * 16, "test", "CC0", "")
        }
    }
}
