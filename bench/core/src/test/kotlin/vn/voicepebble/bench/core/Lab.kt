package vn.voicepebble.bench.core

import org.junit.Assert.*
import java.util.concurrent.Executor

/**
 * Hand-cranked executors and a virtual clock. Nothing here sleeps and nothing runs unless a test says so. The check for
 * a change of meaning is off by default, so that tests about order may use any words. RiskTest and half of the seeded
 * stories have it on.
 */
class Lab(
    val limits: Limits = Limits(), val vault: MemoryVault = MemoryVault(), val engines: Scripted = Scripted(), caution: Caution = Caution(Ask.Never, Ask.Never),
) : Listener {
    class Lane : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.addLast(task) }
        fun step() = tasks.removeFirstOrNull()?.run() != null
    }

    private class Alarm(val at: Long, val order: Int, val task: () -> Unit)

    val main = Lane()
    val worker = Lane()
    val disk = Lane()
    var now = 0L
    private val alarms = ArrayList<Alarm>()
    private var order = 0

    val events = ArrayList<Changed>()
    val summaries = ArrayList<Summary>()
    val steps = ArrayList<Pair<Step, Key>>()
    var storageFailed = false

    val app = Interpreter(main, worker, disk, { ms, task ->
        val alarm = Alarm(now + ms, order++, task)
        alarms += alarm
        Cancel { alarms -= alarm }
    }, engines, vault, this, { now * 1_000_000 }, limits.copy(caution = caution))

    override fun changed(event: Changed) { events += event }
    override fun summary(event: Summary) { summaries += event }
    override fun trace(step: Step, key: Key, at: Long, result: Translation?) { steps += step to key }
    override fun storage(failed: Boolean) { storageFailed = failed }

    val hasAlarm get() = alarms.isNotEmpty()

    /** Jump to the next timer and run it. */
    fun alarm() {
        val next = alarms.minWith(compareBy({ it.at }, { it.order }))
        now = maxOf(now, next.at)
        alarms -= next
        next.task()
    }

    fun pass(ms: Long) {
        val end = now + ms
        while (alarms.any { it.at <= end }) alarm()
        now = end
    }

    fun drain() { while (main.step() || worker.step() || disk.step()) Unit }

    /** Everything that can still happen has happened. */
    fun idle() { do drain() while (if (hasAlarm) { alarm(); true } else false) }

    fun line(segment: Int = 0) = app.transcript!!.line(segment)!!
    fun count(step: Step) = steps.count { it.first == step }

    fun speak(segment: Int, text: String) = app.partial(app.transcript!!.take, segment, text)
}

/** The same calls for the recording that is open now. */
fun Interpreter.finish(segment: Int, text: String, time: Time? = null) = finish(transcript!!.session, segment, text, time)
fun Interpreter.second(segment: Int, text: String) = second(transcript!!.session, segment, text)

/** Deterministic translations. Checks that one worker owns one open engine at a time. */
class Scripted(val missing: MutableSet<Direction> = mutableSetOf()) : Engines {
    override val name = "scripted"
    override val real = false
    val calls = ArrayList<Pair<Direction, String>>()
    var opened = 0
    var live = 0
    var fail: (String) -> Throwable? = { null }
    /** Runs inside the call, as if other threads moved on meanwhile. */
    var during: (String) -> Unit = {}
    var obeysStop = true

    override fun open(direction: Direction): Translator {
        if (direction in missing) throw ModelUnavailable(true)
        check(live == 0) { "two engines in memory" }
        opened++
        live++
        return object : Translator {
            private var closed = false
            override fun translate(text: String, stop: () -> Boolean): Translation? {
                check(!closed) { "used after close" }
                calls += direction to text
                during(text)
                fail(text)?.let { throw it }
                return if (obeysStop && stop()) null else Translation(expected(direction, text))
            }
            override fun close() { check(!closed); closed = true; live-- }
        }
    }

    companion object { fun expected(direction: Direction, text: String) = "${direction.target}<$text>" }
}

open class MemoryVault : Vault {
    val rows = HashMap<String, MutableMap<Int, Line>>()
    var broken = false
    var saves = 0
    override fun save(owner: String, lines: List<Line>) {
        if (broken) throw java.io.IOException("ENOSPC")
        saves++
        rows.getOrPut(owner) { sortedMapOf() }.putAll(lines.associateBy { it.segment })
    }
    override fun load(owner: String) = rows[owner]?.values?.toList().orEmpty()
    override fun drop(owner: String) { if (broken) throw java.io.IOException("EIO"); rows -= owner }
}

/** What must hold after every single step, whatever the order of events. */
fun Lab.check() {
    assertTrue("queue over its limit", app.queue.waitingFinals <= limits.finals && app.queue.size <= limits.finals + 2)
    val now = app.transcript ?: return
    for (line in now.lines) {
        assertEquals("one reading on screen", 1, line.readings.count { it.version == line.shown })
        assertEquals("versions are unique", line.readings.size, line.readings.map { it.version }.toSet().size)
        for (reading in line.readings) {
            val target = reading.target ?: continue
            if (target.author == Author.Machine) assertEquals("a translation belongs to its text",
                Scripted.expected(line.direction!!, reading.text), target.text)
        }
        val visible = line.translation
        if (visible != null && !visible.stale && visible.author == Author.Machine)
            assertEquals("fresh translation of the text on screen", Scripted.expected(line.direction!!, line.text), visible.text)
        if (line.closed && line.wants) assertNotEquals("segment ${line.segment} forgotten", Wait.None, line.wait)
        if (!line.wants) assertEquals("nothing to wait for", Wait.None, line.wait)
    }
    for (line in now.lines) {
        if (!line.closed || line.author == Author.Person) assertNull("only settled machine text is marked", line.marks)
        line.marks?.let { assertTrue("an empty mark", it.places > 0) }
    }
    assertTrue(summaries.size <= 1)
}
