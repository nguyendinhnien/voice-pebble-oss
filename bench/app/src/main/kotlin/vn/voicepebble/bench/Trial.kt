package vn.voicepebble.bench

import android.app.Activity
import android.os.Handler
import org.json.JSONObject
import vn.voicepebble.bench.core.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * One run: recordings played at their real speed into the recognizer, translated and drawn as an app would do it. Three
 * threads besides the main one: recognizer, translation, storage. Everything the person would see is on the main thread.
 * A Texts run has no sound: the right words are handed over one after another, each when the one before is on screen. In a
 * Stops run every recording is a session of its own, stopped while someone speaks.
 */
internal class Trial(
    private val activity: Activity, private val run: Run, private val pack: Pack, private val files: Files,
    private val locked: List<Sentence>, engines: Engines, private val done: (JSONObject, JSONObject?) -> Unit,
) {
    private val handler = Handler(activity.mainLooper)
    private val main = Executor { handler.post(it) }
    private val ears = lane("asr")
    private val worker = lane("mt")
    private val disk = lane("disk")
    private val base = run.arm.mode == Mode.Base
    private val silent = run.arm.mode == Mode.Texts
    private val timed = Timed(engines)
    private val direction = run.arm.direction
    private val db = files.database.let { file -> file.delete(); AndroidDb(file) }
    private val vault = SqlVault(db)
    private var recorder = Recorder("")
    val board = Board(activity) { drawn, at -> recorder.presented(drawn, at) }
    private val health = Health(activity)

    private val listener = object : Listener {
        override fun state(transcript: Transcript) = board.show(transcript)
        override fun trace(step: Step, key: Key, at: Long, result: Translation?) {
            if (activity.mainLooper.isCurrentThread) recorder.trace(step, key, at, result) else handler.post { recorder.trace(step, key, at, result) }
        }
        override fun storage(failed: Boolean) { if (failed) problem("storage") }
    }
    private val app = Interpreter(main, worker, disk, { ms, task ->
        val job = Runnable(task)
        handler.postDelayed(job, ms)
        Cancel { handler.removeCallbacks(job) }
    }, timed, vault, listener, System::nanoTime, Limits(partials = run.arm.mode == Mode.Partials))

    private val problems = sortedSetOf<String>()
    private var recognizer: Recognizer? = null // ears only
    private var failed = false
    /** The words of the measured part, for a file of its own. */
    private var words: JSONObject? = null

    private fun lane(name: String): ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, "bench-$name") }

    /** Not a measurement any more. The run is reported with the reason and has to be repeated. */
    fun problem(what: String) { problems += what }

    fun start() {
        disk.execute { Schema.open(db) }
        val began = System.nanoTime()
        var asrReady = 0L
        var mtReady = 0L
        fun load() = ears.guard("asr load") { recognizer = Recognizer({ activity.assets.open(it) }, direction.source); val at = System.nanoTime(); main.execute { asrReady = at } }
        fun prepare(then: () -> Unit) = if (base) then() else app.prepare(direction) { ok -> mtReady = System.nanoTime(); if (!ok) problem("model"); then() }
        fun finish(report: JSONObject) {
            report.put("asrLoadUs", if (silent) JSONObject.NULL else (asrReady - began) / 1000).put("mtLoadUs", if (base || mtReady == 0L) JSONObject.NULL else (mtReady - began) / 1000)
            end(report)
        }
        if (silent) return prepare {
            val texts = reading(pack.clips, locked, direction, run.index)
            read("warm", texts.take(5)) { read("main", texts, ::finish) }
        }
        load()
        if (run.arm.mode == Mode.Stops) return prepare { ears.execute { main.execute { halts(::finish) } } }
        if (run.cold) {
            // As when someone opens the app and speaks at once. The sound waits for the recognizer, not the other way round.
            prepare {}
            session("cold", coldPlaylist(pack.clips, direction.source, run.index), run.second, then = ::finish)
        } else prepare {
            ears.execute {
                main.execute {
                    session("warm", playlist(pack.clips, direction.source, Plans.WARMUP, run.index), false) {
                        session("main", playlist(pack.clips, direction.source, run.seconds, run.index), run.second, then = ::finish)
                    }
                }
            }
        }
    }

    /** Everything is new for each part: marks, list, counters and the draft. */
    private fun begin(id: String): Recorder {
        recorder = Recorder(id)
        disk.execute { db.run("INSERT OR REPLACE INTO drafts(slot,id,body) VALUES(1,?,'')", id) }
        board.clear()
        health.start()
        app.begin(id, if (base) null else direction)
        return recorder
    }

    /** The first recording is there twice, once to warm up. */
    private fun halts(then: (JSONObject) -> Unit) {
        val all = cuts(pack.clips, direction.source, run.index).let { it.take(1) + it }
        val reports = ArrayList<Pair<String, JSONObject>>()
        val texts = org.json.JSONArray()
        fun next(at: Int) {
            if (at > 1) texts.put(words)
            if (at == all.size) {
                words = JSONObject().put("run", run.json()).put("recordings", texts)
                return then(Report.stops(run, reports))
            }
            session("stop-$at", listOf(all[at].turn), false, all[at].length) { report ->
                if (at > 0) reports += all[at].turn.clip.key to report
                next(at + 1)
            }
        }
        next(0)
    }

    /** [length]: milliseconds until Stop, by default all of the sound. */
    private fun session(id: String, turns: List<Turn>, second: Boolean, length: Long? = null, then: (JSONObject) -> Unit) {
        if (failed) return
        val recorder = begin(id)
        val busy = timed.busyNs
        val tape = Tape(turns) { files.sound(pack, it) }
        val start = System.nanoTime() + 200_000_000
        ears.guard("asr") {
            val sound = play(tape, length?.let { it * 16 } ?: tape.samples, start, recorder)
            val stopped = System.nanoTime()
            val pass = if (second) secondPass(tape) else null
            main.execute {
                app.passesOver()
                settle(recorder, turns, emptyList(), start, busy, stopped) { report -> then(report.put("asr", sound).put("secondPassUs", pass ?: JSONObject.NULL)) }
            }
        }
    }

    /** One text after another. The clock of a text starts when it is handed over, like that of a recognized sentence. */
    private fun read(id: String, texts: List<Sentence>, then: (JSONObject) -> Unit) {
        val recorder = begin(id)
        val busy = timed.busyNs
        val start = System.nanoTime()
        fun next(at: Int) {
            if (failed) return
            if (at == texts.size) {
                app.stop(); app.ended(); app.microphoneClosed(); app.passesOver()
                return settle(recorder, emptyList(), texts, start, busy, System.nanoTime(), then)
            }
            val given = System.nanoTime()
            app.finish(id, at, texts[at].text)
            val version = app.transcript!!.line(at)!!.shown
            recorder.closed(at, version, given)
            fun wait() {
                val over = recorder.rows[at to version]?.frame != null || app.transcript!!.line(at)!!.wait in setOf(Wait.Failed, Wait.NoModel) || System.nanoTime() - given > 10_000_000_000
                handler.postDelayed({ if (over) next(at + 1) else wait() }, if (over) 100 else 20)
            }
            wait()
        }
        next(0)
    }

    private fun settle(recorder: Recorder, turns: List<Turn>, texts: List<Sentence>, start: Long, busy: Long, stopped: Long, then: (JSONObject) -> Unit) = whenIdle(stopped) { drained ->
        val transcript = app.transcript!!
        recorder.finish(transcript.lines.associate { it.segment to it.shown }, board.missed)
        val report = Report.run(run, turns, start, recorder, transcript, texts)
            .put("mtBusyUs", (timed.busyNs - busy) / 1000).put("drainUs", drained ?: JSONObject.NULL)
            .put("queue", JSONObject().put("dropped", app.dropped).put("deferred", app.deferred).put("coalesced", app.coalesced))
            .put("requests", Report.requests(app))
            .put("frame", JSONObject().put("method", board.method).put("total", board.total).put("slow", board.slow).put("untimed", board.untimed))
            .put("geometry", board.geometry(start))
            .put("health", health.stop())
        words = Script.run(run, turns, texts, transcript, recorder)
        if (board.untimed > 0) problem("frames without a time")
        if (drained == null) problem("not idle after a minute")
        app.discard()
        then(report)
    }

    /** Real time: a sample is handed over when a microphone would have it, in steps of 20 to 200 ms as in v0.1. */
    private fun play(tape: Tape, samples: Long, start: Long, recorder: Recorder): JSONObject {
        val buffer = FloatArray(3200)
        val segments = Segments()
        var fed = 0L
        var busy = 0L
        var late = 0
        var worst = 0L
        var partials = 0
        var lastPartial = 0L
        val rhythm = ArrayList<Long>()
        val worked = AtomicLong()
        val pressed = CountDownLatch(1)
        // Stop is pressed when the last sample was recorded, however far the recognizer has got.
        handler.postDelayed({
            val now = System.nanoTime()
            // Without a transcript the run has failed already. The recognizer thread must not wait for ever then.
            app.transcript?.let { recorder.stopped(now, it.lines.filter { line -> !line.closed }.map { line -> line.segment }.toSet(), samples / 16, (samples - worked.get()) / 16) }
            app.stop()
            pressed.countDown()
        }, maxOf(0, start + samples * 62_500 - System.nanoTime()) / 1_000_000 + 1)
        fun hear(json: String?, request: Request?) = json?.let(::asrEvents).orEmpty().let { events ->
            segments.on(events, { segment, text ->
                val now = System.nanoTime()
                if (lastPartial > 0) rhythm += (now - lastPartial) / 1000
                lastPartial = now
                partials++
                main.execute { app.partial(request, segment, text) }
            }, { segment, text, time ->
                val at = System.nanoTime()
                lastPartial = 0
                main.execute {
                    app.finish(request, segment, text, time)
                    app.transcript?.line(segment)?.takeIf { Role.Finish in it.roles }?.let { recorder.closed(segment, it.shown, at) }
                    recorder.finished(segment, System.nanoTime())
                }
            })
        }
        recognizer!!.open(true, run.arm.clock).use { stream ->
            while (fed < samples) {
                val due = minOf(samples, (System.nanoTime() - start) * 16 / 1_000_000)
                if (due - fed < 320 && due < samples) {
                    val wait = start + (fed + 320) * 62_500 - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                    continue
                }
                val count = minOf(due - fed, buffer.size.toLong()).toInt()
                tape.read(fed, buffer, count)
                val request = app.send(Role.Finish)
                val from = System.nanoTime()
                val lag = from - (start + (fed + count) * 62_500)
                worst = maxOf(worst, lag)
                if (lag > 100_000_000) late++
                val json = stream.feed(buffer, count)
                busy += System.nanoTime() - from
                fed += count
                worked.set(fed)
                hear(json, request)
            }
            pressed.await()
            val request = app.send(Role.Finish)
            val from = System.nanoTime()
            val json = stream.end()
            busy += System.nanoTime() - from
            hear(json, request)
        }
        main.execute { app.ended(); recorder.over(System.nanoTime()); app.microphoneClosed() }
        val pace = Stats(rhythm)
        return JSONObject().put("audioUs", samples * 125 / 2).put("busyUs", busy / 1000).put("lateBlocks", late).put("worstLagUs", worst / 1000)
            .put("partials", partials).put("partialGapP50us", if (pace.n == 0) JSONObject.NULL else pace.at(.5)).put("partialGapP95us", if (pace.n == 0) JSONObject.NULL else pace.at(.95))
    }

    private fun secondPass(tape: Tape): Long {
        // Asked for on the main thread, behind the last words of the live pass, so that it is sent for the text that is there then.
        val sent = CompletableFuture<Request?>()
        main.execute { sent.complete(app.send(Role.Second)) }
        val request = sent.get()
        val from = System.nanoTime()
        val buffer = FloatArray(3200)
        val pieces = ArrayList<List<Spoken>>()
        recognizer!!.open(false).use { stream ->
            var at = 0L
            while (at < tape.samples) {
                val count = minOf(tape.samples - at, buffer.size.toLong()).toInt()
                tape.read(at, buffer, count)
                stream.feed(buffer, count)
                at += count
            }
            stream.end()
            while (true) pieces += asrPiece(stream.next() ?: break)
        }
        main.execute { app.passed(request, pieces) }
        return (System.nanoTime() - from) / 1000
    }

    /** Null when something still waits after a minute. Half a second more, so that the last frame is timed too. */
    private fun whenIdle(since: Long, done: (Long?) -> Unit) {
        val now = System.nanoTime()
        val waiting = app.busy || app.transcript!!.lines.any { it.wait in setOf(Wait.Settling, Wait.Queued, Wait.Running, Wait.Deferred) }
        when {
            !waiting -> handler.postDelayed({ done((now - since) / 1000) }, 500)
            now - since > 60_000_000_000 -> done(null)
            else -> handler.postDelayed({ whenIdle(since, done) }, 50)
        }
    }

    private fun ExecutorService.guard(what: String, action: () -> Unit) = execute {
        if (failed) return@execute
        try { action() } catch (e: Exception) { failNow("$what ${reason(e)}") } catch (e: LinkageError) { failNow("$what ${reason(e)}") }
    }

    private fun failNow(what: String) = main.execute {
        if (!failed) { failed = true; problem(what); end(JSONObject().put("run", run.json())) }
    }

    private fun end(report: JSONObject) {
        app.close()
        board.close()
        ears.execute { recognizer?.close(); recognizer = null }
        for (lane in listOf(ears, worker, disk)) lane.shutdown()
        done(report.put("problems", org.json.JSONArray(problems)).put("valid", problems.isEmpty()), words)
    }
}
