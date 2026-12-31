package vn.voicepebble.notebook

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import vn.voicepebble.bench.core.Act
import vn.voicepebble.bench.core.Author
import vn.voicepebble.bench.core.Caret
import vn.voicepebble.bench.core.Caution
import vn.voicepebble.bench.core.Clip
import vn.voicepebble.bench.core.Content
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Engines
import vn.voicepebble.bench.core.Interpreter
import vn.voicepebble.bench.core.Limits
import vn.voicepebble.bench.core.Line
import vn.voicepebble.bench.core.Listener
import vn.voicepebble.bench.core.ModelUnavailable
import vn.voicepebble.bench.core.Pack
import vn.voicepebble.bench.core.Preview
import vn.voicepebble.bench.core.Request
import vn.voicepebble.bench.core.Rest
import vn.voicepebble.bench.core.Role
import vn.voicepebble.bench.core.Saving
import vn.voicepebble.bench.core.Time
import vn.voicepebble.bench.core.Timer
import vn.voicepebble.bench.core.Transcript
import vn.voicepebble.bench.core.Translator
import vn.voicepebble.bench.core.Wait
import vn.voicepebble.bench.core.export
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor

internal enum class LivePage { Idle, Samples, Opening, Recording, Pausing, Paused, Review }
internal enum class LivePrompt { Save, Discard, Delete }

internal val Direction.title get() = if (this == Direction.ViEn) "Việt → Anh" else "Anh → Việt"
internal val Direction.spoken get() = if (this == Direction.ViEn) "tiếng Việt" else "tiếng Anh"
internal val Direction.into get() = if (this == Direction.ViEn) "tiếng Anh" else "tiếng Việt"

/** Everything the screens of live translation show. [mode] is the choice on the first screen, null for the notes of v0.1. */
internal data class LiveState(
    val mode: Direction? = null,
    val page: LivePage = LivePage.Idle,
    val direction: Direction = Direction.ViEn,
    val transcript: Transcript? = null,
    /** The sound comes from this recording of the test build and not from the microphone. */
    val clip: Clip? = null,
    val clips: List<Clip> = emptyList(),
    val original: Note? = null,
    /** The sentences of [original] as they are stored. */
    val stored: List<Pair<String, String?>> = emptyList(),
    val title: TextFieldValue = TextFieldValue(),
    val samples: Long = 0,
    val reading: Reading? = null,
    val model: Model = Model.Loading,
    val closingMic: Boolean = false,
    /** After Stop: the recognizer has not worked through all the sound yet. */
    val listening: Boolean = false,
    /** It broke off, and the sound is still there to try again. */
    val cut: Boolean = false,
    val busy: Boolean = false,
    val prompt: LivePrompt? = null,
    val seen: Preview? = null,
    val message: String? = null,
    val storageError: String? = null,
    val marks: Marks? = null,
) {
    val lines get() = transcript?.lines.orEmpty()
    val waiting get() = lines.any { it.wait == Wait.Queued || it.wait == Wait.Running || it.wait == Wait.Deferred || it.wait == Wait.Settling }
    val canEdit get() = page == LivePage.Review && !busy && !closingMic
    val canSave get() = canEdit && lines.any { it.text.isNotBlank() }
    val unchanged get() = original != null && title.text == original.title && lines.pairs() == stored
}

internal fun List<Line>.pairs() = map { it.text to it.current.target?.text }

/** The other half of the app: the notes and drafts of v0.1. */
internal interface Desk {
    /** Nothing of v0.1 is open, so its microphone and its recognizer are closed or are about to be on the same threads. */
    val free: Boolean
    /** Live translation is done with its draft. */
    fun returned(library: Boolean, message: String?, saved: Note? = null, deleted: Note? = null)
}

/**
 * Speaks one language and shows the other while the person is still speaking. It stands beside [Controller] of v0.1 and
 * shares its storage, its connection and its threads. That is what keeps two microphones or two recognizers from being open
 * at once: both controllers open and close theirs on the same single thread, and each only starts when the other has nothing
 * open. The sound takes the way of v0.1: [Capture] writes the file, and the recognizer reads it from there.
 */
internal class Live(
    private val store: PairStore,
    private val main: Executor,
    private val disk: Executor,
    private val recorder: Executor,
    private val recognition: Executor,
    translation: Executor,
    timer: Timer,
    engines: Engines,
    private val ears: (Direction) -> Ears,
    private val samples: Samples,
    private val microphone: () -> Microphone = ::AndroidMic,
    private val remember: (Direction?) -> Unit = {},
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val nanos: () -> Long = System::nanoTime,
    private val now: () -> Long = System::currentTimeMillis,
    limits: Limits = Limits(maxWaitMs = MAX_WAIT_MS, caution = Caution(whole = true)),
) {
    lateinit var desk: Desk
    var state by mutableStateOf(LiveState())
        private set
    private val evidence = Evidence()
    private var foreground = false
    private var generation = 0L
    private var id = ""
    private var take: Take? = null
    private var capture: Capture? = null
    private var hearing: Hearing? = null
    private var file: File? = null
    private var pack: Pack? = null
    private var releaseFailed = false
    @Volatile private var missing = false

    private val listener = object : Listener {
        override fun state(transcript: Transcript) {
            if (transcript.session != id) return
            state = state.copy(transcript = transcript)
            settle()
        }
        override fun storage(failed: Boolean) {
            state = state.copy(storageError = if (failed) "Chưa ghi được bản nháp. Thay đổi mới có thể chỉ còn trong bộ nhớ." else null)
        }
    }

    // Remembers why an engine did not open, because the two reasons need different words.
    private val known = object : Engines by engines {
        override fun open(direction: Direction): Translator = try { engines.open(direction) } catch (e: ModelUnavailable) { missing = e.missing; throw e }
    }
    private val tries = limits.tries
    private val app = Interpreter(main, translation, disk, timer, known, store.vault, listener, nanos, limits)

    val active get() = state.page != LivePage.Idle

    private fun post(action: () -> Unit) = main.execute { action() }

    private fun <T> io(task: () -> T, failure: (String) -> Unit, success: (T) -> Unit) = disk.execute {
        val result = try { task() } catch (error: Exception) { return@execute post { failure(storageMessage(error)) } }
        post { success(result) }
    }

    // The first screen

    fun choose(mode: Direction?) {
        if (active) return
        state = state.copy(mode = mode, message = null)
        remember(mode)
        if (mode == null) app.unload() else prepare(mode)
    }

    private fun prepare(direction: Direction) {
        state = state.copy(model = Model.Loading)
        app.prepare(direction) { ready ->
            if (direction == (if (active) state.direction else state.mode)) state = state.copy(model = if (ready) Model.Ready else if (missing) Model.Missing else Model.Broken)
        }
    }

    fun foreground(visible: Boolean) {
        foreground = visible
        if (!visible) pause("Đã tạm dừng khi rời ứng dụng.")
        else if (!active) state.mode?.let(::prepare)
    }

    fun notice(message: String) { state = state.copy(message = message) }
    fun denied() = notice("Chưa có quyền dùng mic. Hãy thử lại hoặc cấp quyền trong Cài đặt.")

    // Samples

    fun showSamples() {
        if (active || !desk.free) return
        state = state.copy(page = LivePage.Samples, message = null)
        if (pack == null) io({ samples.open() }, { state = state.copy(message = "Không mở được mẫu thử.") }) { pack = it; state = state.copy(clips = it.clips) }
    }

    fun hideSamples() { if (state.page == LivePage.Samples) state = state.copy(page = LivePage.Idle, message = null) }

    /** The way of a real recording from here on. Only the microphone is another one. */
    fun play(clip: Clip) {
        if (state.page != LivePage.Samples || pack == null) return
        state = state.copy(page = LivePage.Idle)
        start(Direction.entries.first { it.source == clip.lang }, clip)
    }

    /** Who made the recordings and under which licence. They may only be played together with this. */
    fun credits(show: (String) -> Unit) = io({ samples.credits() }, { notice("Không mở được phần ghi công.") }, show)

    // Recording

    fun record() { if (active) resume() else state.mode?.let { start(it, null) } }

    private fun start(direction: Direction, clip: Clip?) {
        if (!foreground || active || !desk.free || capture != null) return
        if (releaseFailed) return notice(NOT_RELEASED)
        id = UUID.randomUUID().toString()
        evidence.clear()
        file = null
        state = LiveState(state.mode, LivePage.Opening, direction, clip = clip, clips = state.clips, model = state.model)
        val key = Take(id, ++generation).also { take = it }
        app.begin(id, direction)
        prepare(direction)
        fun aborted(reason: String? = null) {
            hearing?.cancel {}
            hearing = null
            app.release()
            take = null
            state = LiveState(state.mode, clips = state.clips, model = state.model, message = reason ?: state.message)
        }
        io({
            val file = store.audio(key.session)
            if (file.parentFile!!.usableSpace < SAMPLE_RATE * 2L) throw android.database.sqlite.SQLiteFullException()
            file
        }, ::aborted) { file ->
            if (!foreground || take != key) return@io aborted()
            val session = listen(file, direction, Place())
            session.prepare { ready ->
                post {
                    if (!ready) return@post aborted("Chưa thể nhận dạng ${direction.spoken} trên máy.")
                    if (!foreground || take != key) return@post aborted()
                    io({ store.begin(key.session, null) }, ::aborted) {
                        this.file = file
                        if (foreground && take == key) open(key, file, session)
                        else state = state.copy(page = LivePage.Paused, closingMic = false).also { take = null; app.pause() }
                    }
                }
            }
        }
    }

    private fun resume() {
        val file = file ?: return
        val session = hearing ?: return
        if (!foreground || state.page != LivePage.Paused || capture != null) return
        if (releaseFailed) return notice(NOT_RELEASED)
        val key = Take(id, ++generation).also { take = it }
        state = state.copy(page = LivePage.Opening, message = null, reading = null)
        app.resume()
        open(key, file, session)
    }

    private fun listen(file: File, direction: Direction, from: Place) = Hearing(file, recognition, { ears(direction) }, from, app::send, object : Hearing.Heard {
        override fun partial(request: Request?, segment: Int, text: String) = post { app.partial(request, segment, text) }
        override fun closed(request: Request?, segment: Int, text: String, time: Time) = post { app.finish(request, segment, text, time) }
        override fun broken() = post { if (active) notice("Nhận dạng trực tiếp bị ngắt. Sẽ nghe lại khi dừng.") }
    }).also { hearing = it }

    private fun open(key: Take, file: File, session: Hearing) {
        val clip = state.clip
        val already = file.length() / 2
        val source: () -> Microphone = if (clip == null) microphone else ({
            Player(File(checkNotNull(pack).folder, clip.file), already, nanos) { post { if (take == key) end(byPerson = false) } }
        })
        val mic = Capture(key, file, source, clock)
        capture = mic
        recorder.execute {
            val outcome = mic.run({ nanos().let { at -> post { if (take == key) { evidence.began(at); state = state.copy(page = LivePage.Recording) } } } }) { count, value ->
                session.available(count)
                post { level(key, count, value) }
            }
            post { closed(mic, outcome) }
        }
    }

    private fun level(key: Take, count: Long, value: Reading) {
        if (take != key || state.page != LivePage.Recording || value.index <= (state.reading?.index ?: 0L)) return
        hearing?.let { evidence.behind(count, it.cursor) }
        val fresh = clock() - value.receivedMs in 0L..120L
        state = state.copy(samples = count, reading = if (fresh) value else value.copy(sound = Sound.Waiting, amplitude = 0.0))
    }

    private fun closed(mic: Capture, result: Closed) {
        if (capture !== mic) return
        capture = null
        releaseFailed = !result.released
        app.microphoneClosed()
        if (take != null) { take = null; app.pause(); state = state.copy(page = LivePage.Pausing) }
        state = state.copy(
            page = if (state.page == LivePage.Pausing) LivePage.Paused else state.page, closingMic = false, reading = null, samples = result.samples,
            message = if (releaseFailed) NOT_RELEASED else result.error ?: state.message,
        )
        if (state.page == LivePage.Review) finish() else hearing?.available(result.samples)
    }

    fun pause(reason: String? = null) {
        if (take == null) return
        take = null
        app.pause()
        state = state.copy(page = LivePage.Pausing, closingMic = true, reading = null, message = reason)
        capture?.stop()
    }

    fun stop() = end(byPerson = true)

    private fun end(byPerson: Boolean) {
        if (state.page != LivePage.Recording && state.page != LivePage.Paused && !(state.page == LivePage.Pausing && capture != null)) return
        hearing?.let { evidence.behind(state.samples, it.cursor) }
        evidence.stopped(nanos(), byPerson, state.lines.count { it.text.isNotBlank() }, state.samples)
        take = null
        app.stop()
        state = state.copy(page = LivePage.Review, closingMic = capture != null, reading = null, listening = true, message = null, marks = evidence.marks)
        capture?.stop()
        if (!state.closingMic) finish()
    }

    private fun finish() {
        val key = id
        hearing?.finish { complete -> post { if (id == key) over(complete) } }
    }

    private fun over(complete: Boolean) {
        hearing = null
        if (state.page != LivePage.Review) return
        app.ended(failed = !complete)
        app.passesOver()
        state = state.copy(listening = false, cut = !complete, message = if (complete) state.message else CUT)
        if (complete) heard()
        settle()
    }

    private fun heard() {
        val key = id
        val title = state.title.text
        io({ store.title(key, title, heard = true) }, { state = state.copy(storageError = it) }) {}
    }

    private fun settle() {
        if (state.page != LivePage.Review || state.listening || state.transcript?.over != true || state.waiting) return
        evidence.settled(nanos())
        state = state.copy(marks = evidence.marks)
    }

    // What was drawn, see Evidence

    fun look(rows: List<Seen>) = evidence.look(rows)
    fun presented(rows: List<Seen>, at: Long?) {
        evidence.presented(rows, at)
        if (state.page == LivePage.Review) state = state.copy(marks = evidence.marks)
    }

    // Editing

    fun title(value: TextFieldValue) {
        if (!state.canEdit) return
        val changed = value.text != state.title.text
        state = state.copy(title = value)
        if (!changed) return
        app.act(Act.Edit)
        val key = id
        val heard = !state.listening && !state.cut
        io({ store.title(key, value.text, heard) }, { state = state.copy(storageError = it) }) {}
    }

    fun edit(segment: Int, value: TextFieldValue) {
        if (!state.canEdit) return
        val caret = Caret(value.selection.start, value.selection.end, value.composition?.let { it.start..it.end })
        val line = state.transcript?.line(segment)
        if (value.text == line?.text) return app.touch(segment, caret)
        app.edit(segment, value.text, caret)
        // Without words there is nothing to translate anew. A translation that the person wrote stays, on the screen and in the note.
        line?.translation?.let { if (value.text.isBlank() && it.author == Author.Person) app.editTranslation(segment, it.text) }
    }

    fun editTranslation(segment: Int, text: String) {
        if (state.canEdit && text != state.transcript?.line(segment)?.translation?.text) app.editTranslation(segment, text)
    }

    /** After a failure of the engine, or for sentences of a saved note that never had a translation. */
    fun translate() {
        app.retry()
        prepare(state.direction)
    }

    /** Null: a sentence has no translation of its own words yet, so there is no complete one. */
    fun text(what: Content) = state.lines.export(what)?.takeIf { it.isNotBlank() }
    fun copied() = app.act(Act.Copy)
    /** Puts the words the recognizer found at the end, and that are not in the draft, on screen. The text before is kept. */
    fun complete(segment: Int) { if (state.canEdit) app.use(segment, Role.Finish) }
    fun completes(segment: Int) = state.transcript?.let { now -> now.line(segment)?.roles?.get(Role.Finish)?.let { now.offers(segment, it) } } == true

    // Saving

    fun save() {
        if (!state.canSave) return
        // What the input method still holds is on screen, so it counts as written, as in v0.1.
        for (line in state.lines) line.caret?.takeIf { it.composing != null }?.let { app.touch(line.segment, it.copy(composing = null)) }
        when (val answer = app.askToSave()) {
            is Saving.Go -> if (state.waiting || state.listening) state = state.copy(prompt = LivePrompt.Save, seen = answer.preview) else store(answer.preview)
            is Saving.Ask -> state = state.copy(prompt = LivePrompt.Save, seen = answer.preview)
            else -> Unit
        }
    }

    /** Why the app asks before it saves. */
    val question: String get() = when {
        state.listening || state.transcript?.rest == Rest.Working -> "Kết quả nhận dạng đến sau sẽ không đổi bản lưu. $PRIVACY"
        state.transcript?.rest == Rest.Failed -> "Chưa nhận dạng được phần cuối. Lưu ngay sẽ chỉ giữ chữ đang có trong bản nháp. $PRIVACY"
        state.transcript?.rest == Rest.Unapplied -> "Bản nháp chưa có phần cuối. Lưu ngay sẽ bỏ phần đó. $PRIVACY"
        else -> "Còn câu chưa dịch xong. Lưu ngay thì bản lưu không có bản dịch của câu đó. $PRIVACY"
    }

    private fun store(preview: Preview) {
        val key = id
        val direction = state.direction
        val original = state.original
        val listening = state.listening
        val lines = checkNotNull(app.transcript).lines.map { it.copy(unfinished = listening || state.cut, live = null) }
        val note = Note(original?.id ?: key, state.title.text, preview.text, now())
        // From here on nothing that comes back can reach the note: neither words nor a translation.
        app.release()
        hearing?.cancel {}
        hearing = null
        state = state.copy(prompt = null, seen = null, busy = true, listening = false, storageError = null)
        io({ store.vault.save(key, lines); store.retirePairs(key, note) }, {
            app.restore(key, direction, lines)
            state = state.copy(busy = false, storageError = it, cut = state.cut || listening)
        }) { left(key, library = true, "Đã lưu trên máy", saved = note) }
    }

    /** The draft is gone from the storage. Its sound goes when the recognizer has let go of it. */
    private fun left(key: String, library: Boolean, message: String?, saved: Note? = null, deleted: Note? = null) {
        id = ""
        file = null
        val problem: (String) -> Unit = { notice("Chưa dọn được âm nháp. Ứng dụng sẽ thử lại khi mở lần sau.") }
        recognition.execute { io({ store.clean(key) }, problem) {} }
        state = LiveState(state.mode, clips = state.clips, model = state.model)
        desk.returned(library, message, saved, deleted)
    }

    fun discard() { if (!state.busy && !state.closingMic && (state.page == LivePage.Review || state.page == LivePage.Paused)) state = state.copy(prompt = LivePrompt.Discard) }
    fun askDelete() { if (state.canEdit && state.unchanged) state = state.copy(prompt = LivePrompt.Delete) }
    fun dismiss() { state = state.copy(prompt = null, seen = null) }

    fun confirm() {
        if (state.busy) return
        when (state.prompt) {
            LivePrompt.Save -> when (val answer = app.askToSave(state.seen)) {
                is Saving.Go -> if (answer.preview == state.seen) store(answer.preview) else state = state.copy(seen = answer.preview)
                is Saving.Ask -> state = state.copy(seen = answer.preview) // Something came in meanwhile. The person sees it and is asked again.
                else -> dismiss()
            }
            LivePrompt.Discard -> drop()
            LivePrompt.Delete -> delete()
            null -> Unit
        }
    }

    /** Back to the library with nothing changed. */
    fun leave() { if (state.canEdit && state.unchanged) drop() }

    private fun drop() {
        val key = id
        val library = state.original != null
        val direction = state.direction
        val lines = app.transcript?.lines.orEmpty()
        app.release()
        hearing?.cancel {}
        hearing = null
        state = state.copy(prompt = null, busy = true)
        io({ store.retirePairs(key, null) }, {
            app.restore(key, direction, lines)
            state = state.copy(page = LivePage.Review, busy = false, listening = false, storageError = it)
        }) { left(key, library, null) }
    }

    private fun delete() {
        val note = state.original ?: return
        val key = id
        val lines = app.transcript?.lines.orEmpty()
        app.release()
        state = state.copy(prompt = null, busy = true)
        io({ store.deletePairs(note, key) }, {
            app.restore(key, state.direction, lines)
            state = state.copy(busy = false, storageError = it)
        }) { left(key, library = true, "Đã xóa ghi chú.", deleted = note) }
    }

    // Drafts and notes that are already there

    fun edit(note: Note) {
        if (active || !desk.free) return
        val key = UUID.randomUUID().toString()
        id = key
        evidence.clear()
        state = LiveState(state.mode, LivePage.Review, original = note, title = TextFieldValue(note.title), clips = state.clips, model = state.model, busy = true)
        io({ store.begin(key, note); store.vault.load(key) }, {
            id = ""
            state = LiveState(state.mode, clips = state.clips, model = state.model)
            desk.returned(true, it)
        }) { lines ->
            val direction = lines.firstNotNullOfOrNull { it.direction } ?: Direction.ViEn
            state = state.copy(direction = direction, stored = lines.pairs(), busy = false)
            // Opening a note changes nothing in it. What never got a translation gets one when the person asks for it.
            app.restore(key, direction, lines.map { if (it.wants) it.copy(tries = tries) else it })
        }
    }

    /** The draft that was open when the process died. It opens for editing, and what was not heard yet is heard now. */
    fun restored(draft: Draft, original: Note?, samples: Long) {
        id = draft.id
        evidence.clear()
        state = LiveState(state.mode, LivePage.Review, title = TextFieldValue(draft.title.text), samples = samples, busy = true, message = RESTORED, model = state.model)
        io({ Triple(store.vault.load(draft.id), store.audio(draft.id), original?.let { store.vault.load(it.id) }.orEmpty()) }, { state = state.copy(busy = false, storageError = it) }) { (lines, sound, stored) ->
            val direction = lines.firstNotNullOfOrNull { it.direction } ?: state.mode ?: Direction.ViEn
            file = sound
            state = state.copy(direction = direction, busy = false, original = original, stored = stored.pairs())
            app.restore(draft.id, direction, lines)
            if (draft.original == null && !draft.editing && samples > 0) again()
        }
    }

    /** Listens to the sound from the end of the last closed segment. Segments that a person wrote in stay as they are. */
    fun again() {
        val sound = file ?: return
        val lines = app.transcript?.lines ?: return
        if (state.page != LivePage.Review || state.busy || state.listening || hearing != null) return
        val key = id
        // Words that were on screen at the end but whose segment never closed come again as a whole.
        val open = lines.filter { it.time == null && !it.typed }
        val kept = lines - open.toSet()
        app.restore(key, state.direction, kept)
        val from = Place(kept.mapNotNull { it.time?.to }.maxOrNull()?.times(SAMPLE_RATE / 1000) ?: 0, (kept.maxOfOrNull { it.segment } ?: -1) + 1)
        state = state.copy(listening = true, cut = false)
        listen(sound, state.direction, from).finish { complete ->
            post {
                if (id != key) return@post
                hearing = null
                if (complete) { app.recovered(); heard() } else app.restore(key, state.direction, app.transcript?.lines.orEmpty().filter { line -> open.none { it.segment == line.segment } } + open)
                state = state.copy(listening = false, cut = !complete, message = if (complete) RESTORED else CUT)
                settle()
            }
        }
    }

    companion object {
        /** Someone who speaks without a pause sees a new translation about this often. See docs/v0.2/live/LIVE.md. */
        const val MAX_WAIT_MS = 1_000L
        const val RESTORED = "Đã khôi phục bản nháp."
        const val CUT = "Chưa nhận dạng được phần cuối."
        private const val NOT_RELEASED = "Không xác nhận được mic đã đóng. Hãy khởi động lại ứng dụng."
    }
}
