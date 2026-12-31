package vn.voicepebble.bench.core

import java.util.EnumMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * [partials] picks the mode under test: translate stable partials too, or closed segments only. [quietMs] is how long a
 * partial or typed text must rest first. It is longer than one 320 ms refresh of TinyASR. Closed segments never wait
 * for it. [stable] only decides which words later count as heard and delays nothing. [caution] holds back a risky change.
 *
 * [maxWaitMs]: someone who speaks without a pause may change the text more often than every [quietMs], and then nothing
 * would be translated until they stop. With a number here, the words that have stood for [quietMs] are translated at the
 * first change after that time, and a translation that is under way goes on while its words are still the first ones on
 * screen. Null, the default, is the rule of the measuring app and changes nothing there.
 */
data class Limits(
    val finals: Int = 8, val quietMs: Long = 400, val tries: Int = 2, val partials: Boolean = true,
    val stable: Stability = Stability(), val caution: Caution = Caution(), val maxWaitMs: Long? = null,
)

fun interface Cancel { fun cancel() }

/** Runs the task on the main executor. Tests replace it with a virtual clock. */
fun interface Timer { fun after(ms: Long, task: () -> Unit): Cancel }

enum class Step { Commit, Enqueued, Deferred, Started, Finished, Applied, Dropped, Coalesced, Stopped, Failed, Unavailable }

/**
 * Words on screen were replaced. Sent when a segment closes with other words than first heard, and after Stop once per
 * replacement. Never for a provisional text and never when words were only added at the end. [parts] compares with
 * [before], which was on screen until now. [marks] is what to draw, null when nothing is left to mark.
 */
data class Changed(
    val segment: SegmentId, val author: Author, val from: Int, val to: Int,
    val before: String, val after: String, val parts: List<Part>, val marks: Marks?,
)

/**
 * At most once per recording, after the microphone is closed and the second pass is over. The first two are the numbers to
 * tell, see [Marks.places], and are never added up. In [tones] of all these places only a tone mark moved.
 */
data class Summary(val session: String, val sinceStop: Int, val sinceHeard: Int, val tones: Int = 0)

data class SegmentId(val session: String, val segment: Int)

/**
 * One call to the recognizer and what was known when it was sent, see [Interpreter.send]. TinyASR gives back words and times
 * and nothing else: no number, no recording, no version. So the caller keeps this with the call and hands it in with what
 * came back. Whether a result was heard in the sound of that call is something neither of them can check.
 */
class Request internal constructor(
    val id: Int, val session: String, val role: Role, val take: Int,
    /** The version of each segment on screen. */
    val shown: Map<Int, Int>,
    /** The version of each segment at Stop. Empty before Stop. */
    val stops: Map<Int, Int>,
)

/**
 * What became of one result. [sent] is the version on screen when the work was sent and stays that, however late the result
 * is. [met] is the version it found on its return. Null: the segment was not there. Not [used]: it had a wrong key.
 */
data class Answer(val request: Int, val role: Role, val segment: Int, val sent: Int?, val met: Int?, val used: Boolean)

interface Listener {
    fun state(transcript: Transcript) {}
    fun changed(event: Changed) {}
    fun summary(event: Summary) {}
    /** Type, time and identity only. Never text. */
    fun trace(step: Step, key: Key, at: Long, result: Translation? = null) {}
    fun storage(failed: Boolean) {}
}

/**
 * Keeps translations in step with the text on screen. Every public function runs on [main]. The engine lives on
 * [worker], storage on [disk]. No function waits for either, so capture and drawing never depend on translation.
 */
class Interpreter(
    private val main: Executor,
    private val worker: Executor,
    private val disk: Executor,
    private val timer: Timer,
    private val engines: Engines,
    private val vault: Vault,
    private val listener: Listener = object : Listener {},
    private val clock: () -> Long = { 0L },
    val limits: Limits = Limits(),
) {
    private class Ticket(val job: Job) { @Volatile var stopped = false }
    private sealed interface End
    private class Done(val result: Translation) : End
    private class Broken(val missing: Boolean) : End
    private object GaveUp : End
    private object Threw : End

    /** Only [main] changes it. [send] reads it on any thread. */
    @Volatile var transcript: Transcript? = null; private set
    val queue = Queue(limits.finals)
    var dropped = 0; private set
    var deferred = 0; private set
    /** Partials that never ran because a newer text or the final came first. */
    var coalesced = 0; private set
    /** Results with a wrong key, see [Transcript.expects], and all that came after saving. */
    var refused = 0; private set
    /** Results of the recording that is open now, in the order they came. */
    val answers = ArrayList<Answer>()
    private val sent = AtomicInteger()
    /** The only second pass whose result still counts, 0 for none. A newer one takes the place of an older one. */
    private val awaited = AtomicInteger()
    private var first = 0
    val busy get() = running != null
    private var running: Ticket? = null
    private val quiet = HashMap<Int, Cancel>()
    /** When an open segment got its first words or its words last went to the engine, and what went there. Only with [Limits.maxWaitMs]. */
    private val paced = HashMap<Int, Pace>()
    private class Pace(val at: Long, val text: String)
    private val halted = EnumMap<Direction, Boolean>(Direction::class.java)
    private val unsaved = sortedSetOf<Int>()
    private var closed = false
    private var looking: Key? = null
    private var micClosed = false
    private var passesOver = false
    private var summed = false
    private var saved = false

    private var engine: Translator? = null // worker only
    private var engineFor: Direction? = null // worker only

    // Session

    fun begin(session: String, direction: Direction?) {
        leave()
        micClosed = false
        passesOver = false
        summed = false
        saved = false
        first = sent.get() + 1 // Between the old transcript and the new one, so a request has either a number too low or the new one.
        transcript = Transcript(session, direction, stability = limits.stable, caution = limits.caution)
        tell()
    }

    /** After process death: nothing is recorded, nothing is running, whatever has no translation is pending again. */
    fun restore(session: String, direction: Direction?, lines: List<Line>) {
        leave()
        first = sent.get() + 1
        val touched = lines.any { it.held }
        val ready = lines.sortedBy { it.segment }.map { line ->
            val waiting = if (!line.wants) Wait.None else if (line.tries >= limits.tries) Wait.Failed else Wait.Deferred
            line.stopped().copy(closed = true, unfinished = false, held = touched, slots = emptyList(), caret = null, wait = waiting)
        }
        transcript = Transcript(session, direction, Phase.Stopped, 1, ready, caution = limits.caution, touched = touched, over = true, broken = lines.any { it.unfinished })
        saved = false
        summed = true // Already said before the process died, or too late to say.
        save(ready.filter { it.copy(unfinished = transcript!!.broken) !in lines }.map { it.segment })
        tell()
        pump()
    }

    /** Forget the draft everywhere. Work in flight ends as Dropped because its session is gone. */
    fun discard() {
        val session = transcript?.session ?: return
        leave()
        disk.execute { attempt { vault.drop(session) } }
        tell()
    }

    /** The session stays in storage. Pending segments run again after [restore]. */
    private fun leave() {
        quiet.values.forEach { it.cancel() }
        quiet.clear()
        paced.clear()
        queue.clear()
        unsaved.clear()
        looking = null
        running?.stopped = true
        transcript = null
        answers.clear()
        awaited.set(0)
    }

    /**
     * The person wants to save. Protects the draft and answers whether it may be stored, see [Transcript.save]. Storing itself
     * is for the app, with the texts of the preview. Then it calls [saved].
     */
    fun askToSave(seen: Preview? = null): Saving? { act(Act.Save); return transcript?.save(seen) }

    /** The note is stored. What the recognizer still finds belongs to nothing any more. A translation on its way may finish. */
    fun saved() { saved = true }

    /** The draft is closed and stays as it is stored. Whatever is still on its way for it is dropped, also a translation. */
    fun release() = leave()

    /** Gives the memory of the engine back. The next sentence loads it again. */
    fun unload() { if (!closed) worker.execute { shut() } }

    /** The rest of the sound was heard again after the process had died, so nothing is missing any more. */
    fun recovered() {
        val now = transcript ?: return
        if (!now.broken) return
        transcript = now.copy(broken = false)
        save(now.lines.map { it.segment })
        tell()
    }

    fun close() {
        if (closed) return
        leave()
        closed = true
        worker.execute { shut() }
    }

    /** Load ahead of the first sentence, so that a missing model shows before anyone speaks. Capture never waits for it. */
    fun prepare(direction: Direction, done: (Boolean) -> Unit = {}) {
        worker.execute {
            val end = guarded { load(direction); null }
            main.execute {
                if (end != null) { halt(direction); tell() }
                done(end == null)
            }
        }
    }

    /**
     * Call this right before each call to the recognizer, on the thread that makes it. [role] is what its results are: the live
     * pass or the second pass. Null if nothing is open.
     */
    fun send(role: Role): Request? {
        require(role == Role.Finish || role == Role.Second)
        val id = sent.incrementAndGet() // First the number, then the transcript, see [begin].
        val now = transcript ?: return null
        if (role == Role.Second) awaited.set(id)
        return Request(id, now.session, role, now.take, now.lines.associate { it.segment to it.shown },
            now.lines.mapNotNull { line -> line.roles[Role.Stop]?.let { line.segment to it } }.toMap())
    }

    /** Results of a call to the recognizer, with the request that was noted when it was sent. */
    fun partial(from: Request?, segment: Int, text: String) { if (known(from, Role.Finish)) partial(from!!.take, segment, text) else refused++ }
    fun finish(from: Request?, segment: Int, text: String, time: Time? = null) = answered(from, Role.Finish, listOf(segment)) {
        finish(it.session, segment, text, time, it.stops[segment])
    }
    fun passed(from: Request?, pieces: List<List<Spoken>>) = answered(from, Role.Second, transcript?.lines?.map { it.segment }.orEmpty()) { request ->
        awaited.set(0) // One result for one request.
        machine(request.session, { now -> now.lines.all { line -> request.stops[line.segment].let { it == null || it == line.roles[Role.Stop] } } }) { it.passed(pieces, millis()) }
    }

    private fun known(from: Request?, role: Role) = from != null && from.role == role && from.id >= first && from.session == transcript?.session &&
        (role != Role.Second || from.id == awaited.get())

    private fun answered(from: Request?, role: Role, segments: List<Int>, use: (Request) -> Unit) {
        val met = segments.associateWith { transcript?.line(it)?.shown }
        val before = refused
        if (known(from, role)) use(from!!) else refused++
        if (from != null && from.session == transcript?.session) for ((segment, version) in met) answers += Answer(from.id, role, segment, from.shown[segment], version, refused == before)
    }

    /** Only a text that reaches the screen. One that is skipped to draw less often was never seen. */
    fun partial(take: Int, segment: Int, text: String) = update { it.partial(take, segment, text, millis()) }

    /** The live pass closed a segment. Counts in every phase, also after Pause, and never starts anything. */
    fun finish(session: String, segment: Int, text: String, time: Time? = null, stop: Int? = null) =
        machine(session, { it.expects(segment, Role.Finish, stop) }) { it.machine(segment, text, Role.Finish, millis(), time) }

    /** One segment of a second pass that is known to match. TinyASR does not know the version at [stop], a test does. */
    fun second(session: String, segment: Int, text: String, stop: Int? = null) =
        machine(session, { it.expects(segment, Role.Second, stop) }) { it.machine(segment, text, Role.Second, millis()) }

    /** The whole second pass, in the pieces and with the times the recognizer gave. */
    fun passed(session: String, pieces: List<List<Spoken>>) = machine(session, { true }) { it.passed(pieces, millis()) }

    private fun machine(session: String, expected: (Transcript) -> Boolean, change: (Transcript) -> Transcript) {
        val old = transcript
        if (old?.session != session || saved || !expected(old)) { refused++; return }
        val at = clock()
        update(change = change)
        for (line in transcript!!.lines) if (line.closed && line.text.isNotBlank() && line.shown != old.line(line.segment)?.takeIf { it.closed }?.shown) {
            line.key(session)?.let { listener.trace(Step.Commit, it, at) }
        }
    }

    fun pause() = update { it.pause() }
    fun resume() = update { it.resume() }
    fun stop() = update { it.stop() }
    fun ended(failed: Boolean = false) {
        if (transcript?.let { it.phase == Phase.Stopped && !it.over } != true) return
        update { it.ended(millis(), failed) }
        save(transcript!!.lines.map { it.segment }) // Each stored segment said that more may come.
    }
    private fun millis() = clock() / 1_000_000

    /** AudioRecord is released. */
    fun microphoneClosed() { micClosed = true; summarize() }
    /** The second pass is done or has failed. */
    fun passesOver() { passesOver = true; summarize() }
    private fun summarize() {
        val now = transcript ?: return
        if (summed || !micClosed || !passesOver || now.phase != Phase.Stopped) return
        summed = true
        val marks = now.lines.mapNotNull { it.marks }
        val event = Summary(now.session, marks.filter { it.since == Role.Stop }.sumOf { it.places },
            marks.filter { it.since == Role.Heard }.sumOf { it.places }, marks.sumOf { it.tones })
        if (event.sinceStop + event.sinceHeard > 0) listener.summary(event)
    }

    fun turn(to: Direction?) = update { it.turn(to) }

    // Person

    /** Scrolling changes nothing. Everything else keeps the machine away from the text of the whole draft. */
    fun act(what: Act) { if (what.holds) update(Author.Person) { it.hold() } }

    fun touch(segment: Int, caret: Caret? = null) = person(segment) { it.touch(caret) }
    fun edit(segment: Int, text: String, caret: Caret? = null) = person(segment) { it.edit(text, caret) }
    /** Put another reading on screen, for example a machine suggestion or the text at Stop. No reading is lost. Refuses by itself, see [Transcript.offers]. */
    fun use(segment: Int, version: Int) = update(Author.Person) { it.use(segment, version) }
    fun use(segment: Int, role: Role) { transcript?.line(segment)?.roles?.get(role)?.let { use(segment, it) } }
    fun editTranslation(segment: Int, text: String) =
        person(segment) { it.translatedByHand(text) }

    /** Open another reading in the comparison. The screen stays, the reading is translated once and then kept. */
    fun look(segment: Int, role: Role) {
        lookAway()
        act(Act.Compare)
        val now = transcript ?: return
        val line = now.line(segment) ?: return
        val version = line.roles[role] ?: return
        val key = line.key(now.session, version) ?: return
        if (version == line.shown || !line.wants(version) || key.direction in halted) return
        looking = key
        if (running?.let { it.job.key == key && !it.stopped } != true) {
            queue.ask(Job(key, line.version(version)!!.text, true))
            trace(Step.Enqueued, key)
        }
        pump()
    }

    fun lookAway() {
        val key = looking ?: return
        looking = null
        if (transcript?.line(key.segment)?.key(key.session) == key) return
        queue.removeIf { it.key == key }
        running?.let { if (it.job.key == key) it.stopped = true }
    }

    private fun wanted(key: Key) = key == looking || transcript?.let { it.line(key.segment)?.key(it.session) } == key
    private fun person(segment: Int, edit: (Line) -> Line) =
        update(Author.Person) { if (it.line(segment) != null) it.hold().change(segment, edit) else if (it.lines.isEmpty()) it.hold() else it }

    /** After a failure, or once a model is in place. */
    fun retry() {
        halted.clear()
        transcript = transcript?.let { t -> t.copy(lines = t.lines.map {
            if (it.wait == Wait.Failed || it.wait == Wait.NoModel) it.copy(wait = Wait.Deferred, tries = 0) else it
        }) }
        if (unsaved.isNotEmpty()) save(emptyList())
        tell()
        pump()
    }

    private fun update(author: Author = Author.Machine, change: (Transcript) -> Transcript) {
        val old = transcript ?: return
        val new = change(old)
        if (new == old) return
        transcript = new
        val moved = new.lines.filter { it !== old.line(it.segment) }
        for (line in moved) {
            val was = old.line(line.segment)
            announce(new, was, line, author)
            if (was == null || was.shown != line.shown || was.current.target != line.current.target ||
                was.closed != line.closed || was.direction != line.direction ||
                (line.wait == Wait.Settling && was.caret != line.caret)) settle(line.segment, was, author)
        }
        // Words in an open segment change all the time and are not stored, unless a person wrote them.
        save(moved.filter { (it.closed || Role.Stop in it.roles || it.typed) && it.copy(live = null) != old.line(it.segment)?.copy(live = null) }.map { it.segment })
        tell()
        pump()
    }

    private fun announce(now: Transcript, was: Line?, line: Line, author: Author) {
        if (!line.closed) return
        val before = was?.text.orEmpty()
        val parts = difference(before, line.text)
        val closing = was?.closed != true && now.phase != Phase.Stopped
        val marks = line.marks
        if (if (closing) marks == null else !parts.replaced) return
        listener.changed(Changed(SegmentId(now.session, line.segment), author, was?.shown ?: 0, line.shown,
            before, line.text, parts, marks))
    }

    // Translation

    private fun settle(segment: Int, was: Line?, author: Author) {
        val now = transcript ?: return
        val line = now.line(segment) ?: return
        val key = line.key(now.session)
        val typing = author == Author.Person && line.shown == line.roles[Role.Person] &&
            (was?.text != line.text || line.wait == Wait.Settling)
        if (looking?.let { it.segment == segment && (line.version(it.version) == null || line.direction != it.direction) } == true) looking = null
        fun gone(job: Job) = job.key.segment == segment && job.key != looking && !(whole(job, line) && job.key == key && line.wants) && !leads(job, line)
        quiet.remove(segment)?.cancel()
        coalesce(queue.removeIf(::gone))
        running?.let { if (gone(it.job)) it.stopped = true }
        when {
            !line.closed && !line.held -> if (limits.partials) { rest(segment, line.shown) { offerPartial(segment) }; pace(line) }
            !line.wants -> wait(segment, Wait.None)
            // Someone is typing. Translate once the text rests and the input method has let go of it.
            typing -> {
                wait(segment, Wait.Settling)
                if (line.caret?.composing == null) rest(segment, line.shown) { admit(segment) }
            }
            else -> admit(segment)
        }
    }

    // Every change of the segment cancels the timer first, so a timer that fires still speaks about the current text.
    private fun rest(segment: Int, version: Int, action: () -> Unit) {
        val session = transcript?.session
        quiet[segment] = timer.after(limits.quietMs) {
            quiet.remove(segment)
            if (transcript?.session == session && transcript?.line(segment)?.shown == version) {
                action()
                tell()
                pump()
            }
        }
    }

    private fun offerPartial(segment: Int) {
        val line = transcript?.line(segment) ?: return
        val key = line.key(transcript!!.session) ?: return
        if (line.closed || !line.wants || running?.let { it.job.key == key && whole(it.job, line) && !it.stopped } == true || key.direction in halted) return
        if (limits.maxWaitMs != null) paced[segment] = Pace(millis(), line.text)
        coalesce(queue.offer(Job(key, line.text, false)))
        trace(Step.Enqueued, key)
    }

    /** False for a translation of only the first words, see [pace]. */
    private fun whole(job: Job, line: Line) = line.version(job.key.version)?.text == job.text

    /**
     * May the translation of older or fewer words of an open segment still be shown? Only while they are the first words on
     * screen, and the text there has no translation of its own. A closed segment and one in which someone writes wait for theirs.
     */
    private fun leads(job: Job, line: Line) = limits.maxWaitMs != null && !job.final && !line.closed && !line.held &&
        line.direction == job.key.direction && line.current.target == null && line.text.startsWithWords(job.text)

    /** The text has just changed. If its last way to the engine is long ago, the words that no longer change go there now. */
    private fun pace(line: Line) {
        val limit = limits.maxWaitMs ?: return
        val now = millis()
        val last = paced.getOrPut(line.segment) { Pace(now, "") }
        val key = line.key(transcript!!.session) ?: return
        if (now - last.at < limit || !line.wants || key.direction in halted) return
        val text = line.steady(now - limits.quietMs)
        // Nothing new: the same words again, or fewer than those that are already on their way or on screen.
        if (text.isEmpty() || last.text.isNotEmpty() && line.text.startsWithWords(last.text) && last.text.startsWithWords(text)) return
        paced[line.segment] = Pace(now, text)
        coalesce(queue.offer(Job(key, text, false)))
        trace(Step.Enqueued, key)
    }

    private fun coalesce(job: Job?) {
        if (job == null) return
        coalesced++
        trace(Step.Coalesced, job.key)
    }

    private fun admit(segment: Int) {
        val now = transcript ?: return
        val line = now.line(segment) ?: return
        val key = line.key(now.session) ?: return
        running?.let {
            if (it.job.key == key && !it.stopped) return wait(segment, Wait.Running)
            // A closed segment does not wait behind a guess.
            if (!it.job.final && now.line(it.job.key.segment)?.closed != true) it.stopped = true
        }
        if (key.direction in halted) return wait(segment, Wait.NoModel)
        wait(segment, Wait.Deferred)
        refill()
        if (transcript?.line(segment)?.wait == Wait.Deferred) {
            deferred++
            trace(Step.Deferred, key)
        }
    }

    // The transcript is the backlog, the queue is a bounded window on it. Repeated failures go to the back.
    private fun refill() {
        while (queue.hasRoom) {
            val now = transcript ?: return
            val line = now.lines.filter { it.wait == Wait.Deferred }.minWithOrNull(compareBy({ it.tries }, { it.segment })) ?: return
            val key = line.key(now.session)!!
            coalesce(queue.offer(Job(key, line.text, true)))
            wait(line.segment, Wait.Queued)
            trace(Step.Enqueued, key)
        }
    }

    private fun pump() {
        if (closed || running != null) return
        refill()
        val job = queue.poll() ?: return
        val ticket = Ticket(job)
        running = ticket
        if (job.final && transcript?.line(job.key.segment)?.shown == job.key.version) wait(job.key.segment, Wait.Running)
        worker.execute {
            val end = work(ticket)
            main.execute { land(ticket, end) }
        }
        refill()
    }

    private fun work(ticket: Ticket): End {
        if (ticket.stopped) return GaveUp
        val key = ticket.job.key
        trace(Step.Started, key)
        return guarded {
            val result = load(key.direction).translate(ticket.job.text.trim()) { ticket.stopped }
            when {
                result == null -> GaveUp
                result.text.isBlank() -> Threw
                else -> Done(result).also { trace(Step.Finished, key, result) }
            }
        }!!
    }

    private fun load(direction: Direction): Translator {
        engine?.let { if (engineFor == direction) return it }
        shut() // One model in memory at a time.
        return engines.open(direction).also { engine = it; engineFor = direction }
    }

    // Never reuse an engine that failed halfway.
    private inline fun guarded(action: () -> End?): End? = try {
        action()
    } catch (e: ModelUnavailable) {
        shut()
        Broken(e.missing)
    } catch (_: LinkageError) {
        shut()
        Broken(false)
    } catch (_: Throwable) {
        shut()
        Threw
    }

    private fun shut() {
        val old = engine
        engine = null
        engineFor = null
        if (old != null) attempt { old.close() }
    }

    private fun land(ticket: Ticket, end: End) {
        running = null
        val key = ticket.job.key
        val line = transcript?.line(key.segment)
        if (end is Broken) halt(key.direction)
        val shown = line?.key(transcript!!.session) == key
        if (line != null && key != looking && leads(ticket.job, line) && !(shown && whole(ticket.job, line))) {
            if (end is Done) change(key.segment) { it.led(Target(end.result.text.trim())) }
            trace(when (end) { is Done -> Step.Applied; GaveUp -> Step.Stopped; Threw -> Step.Failed; is Broken -> Step.Unavailable }, key, (end as? Done)?.result)
        } else if (line == null || !whole(ticket.job, line) || !wanted(key) || !line.wants(key.version)) {
            dropped++
            trace(Step.Dropped, key)
        } else if (!shown && end !is Done) {
            trace(if (end is Threw) Step.Failed else Step.Stopped, key)
            if (end !== GaveUp) looking = null
        } else {
            when (end) {
                is Done -> {
                    change(key.segment) { it.translated(key.version, Target(end.result.text.trim())) }
                    if (looking == key) looking = null
                    queue.removeIf { it.key == key }
                    trace(Step.Applied, key, end.result)
                    if (transcript!!.line(key.segment)!!.closed) save(listOf(key.segment))
                }
                GaveUp -> { trace(Step.Stopped, key); again(line, key) }
                Threw -> {
                    trace(Step.Failed, key)
                    change(key.segment) { it.copy(tries = it.tries + 1) }
                    if (line.closed || line.held) {
                        wait(key.segment, if (line.tries + 1 >= limits.tries) Wait.Failed else Wait.Deferred)
                        save(listOf(key.segment))
                    }
                }
                is Broken -> trace(Step.Unavailable, key)
            }
        }
        tell()
        pump()
    }

    private fun again(line: Line, key: Key) {
        if (line.closed || line.held) { if (line.wait == Wait.Running) wait(key.segment, Wait.Deferred) } else offerPartial(key.segment)
    }

    private fun halt(direction: Direction) {
        halted[direction] = true
        queue.removeIf { it.key.direction == direction }
        transcript = transcript?.let { t -> t.copy(lines = t.lines.map {
            if (it.direction == direction && (it.closed || it.held) && it.wants && it.wait != Wait.Settling) it.copy(wait = Wait.NoModel) else it
        }) }
    }

    private fun wait(segment: Int, value: Wait) = change(segment) { it.copy(wait = value) }
    private fun change(segment: Int, edit: (Line) -> Line) { transcript = transcript?.change(segment, edit) }

    // Storage

    private fun save(segments: List<Int>) {
        val now = transcript ?: return
        val due = (unsaved + segments).toSortedSet()
        if (due.isEmpty()) return
        val lines = due.mapNotNull { now.line(it) }.map { it.copy(unfinished = !now.over || now.broken) }
        unsaved.clear()
        disk.execute {
            val done = attempt { vault.save(now.session, lines) }
            main.execute {
                if (transcript?.session == now.session) {
                    if (done) unsaved -= due else unsaved += due
                    listener.storage(unsaved.isNotEmpty())
                }
            }
        }
    }

    private inline fun attempt(action: () -> Unit) = try { action(); true } catch (_: Exception) { false }

    private fun tell() { transcript?.let(listener::state) }
    private fun trace(step: Step, key: Key, result: Translation? = null) = listener.trace(step, key, clock(), result)
}
