package vn.voicepebble.notebook

import android.app.Application
import android.os.Handler
import android.os.SystemClock
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import vn.voicepebble.bench.core.Cancel
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Timer
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

// Process-scoped: configuration changes cannot duplicate a mic, a DB writer or native sessions.
class PebbleApp : Application() {
    internal val controller by lazy {
        val handler = Handler(Looper.getMainLooper())
        val main = Executor { handler.post(it) }
        val store = Store(this)
        val disk = Executors.newSingleThreadExecutor()
        val recorder = Executors.newSingleThreadExecutor()
        val recognition = Executors.newSingleThreadExecutor()
        val choice = getSharedPreferences("choice", MODE_PRIVATE)
        // Both controllers get the same threads. One writes to the storage, one has the microphone and one the recognizer.
        Controller(store, main, disk, recorder, recognition) { NativeSpeech(this) }.apply {
            live = Live(store, main, disk, recorder, recognition, Executors.newSingleThreadExecutor(), Timer { ms, task ->
                val run = Runnable(task)
                handler.postDelayed(run, ms)
                Cancel { handler.removeCallbacks(run) }
            }, MtEngines(this@PebbleApp), { NativeEars(this@PebbleApp, it) }, PackedSamples(this@PebbleApp),
                remember = { choice.edit().putString("mode", it?.code).apply() }).also {
                it.desk = this
                it.choose(Direction.of(choice.getString("mode", null)))
            }
        }
    }
}

internal class Controller(
    private val store: NotebookStore,
    private val main: Executor,
    private val disk: Executor = Executors.newSingleThreadExecutor(),
    private val recorder: Executor = Executors.newSingleThreadExecutor(),
    private val recognition: Executor = Executors.newSingleThreadExecutor(),
    private val microphone: () -> Microphone = ::AndroidMic,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val factory: () -> Speech,
) : Results, Desk {
    /** Live translation, with the same storage and threads. Null in tests of v0.1 alone. */
    var live: Live? = null
    /** Notes with translated segments. They open there. */
    private var pairs = emptySet<String>()
    private var generation = 0L
    private var foreground = false
    private var capture: Capture? = null
    private var transcription: Transcription? = null
    private var draftFile: File? = null
    private var selected: Note? = null
    private var releaseFailed = false
    var state by mutableStateOf(Notebook())
        private set

    init { restore() }

    private fun <T> io(
        task: () -> T,
        failure: (String) -> Unit = { state = state.failed(it) },
        success: (T) -> Unit,
    ) {
        disk.execute {
            val result = try {
                task()
            } catch (error: Exception) {
                post { failure(storageMessage(error)) }
                return@execute
            }
            post { success(result) }
        }
    }

    fun restore() {
        state = Notebook()
        io({
            val data = store.load()
            val cleaned = runCatching { store.clean() }.isSuccess
            Triple(data, data.draft?.let { store.audio(it.id) }, cleaned)
        }, { state = Notebook(page = Page.ReadError, storageError = it) }) { (data, file, clean) ->
            val d = data.draft
            pairs = data.pairs
            if (d != null && data.live) {
                state = Notebook(page = Page.Ready, notes = data.notes, storageError = if (clean) null else CLEANUP_FAILED)
                live?.restored(d, data.notes.firstOrNull { it.id == d.original }, data.samples)
                return@io
            }
            draftFile = file
            state = Notebook(
                notes = data.notes, draft = d, samples = data.samples,
                page = when {
                    d == null -> Page.Ready
                    d.editing -> Page.Editor
                    else -> Page.Paused
                },
                message = if (d == null) null else "Đã khôi phục bản nháp.",
                storageError = if (clean) null else CLEANUP_FAILED,
            )
            if (d?.editing == true && d.original == null && data.samples > 0) retry()
        }
    }

    fun foreground(visible: Boolean) {
        foreground = visible
        if (!visible) pause("Đã tạm dừng khi rời ứng dụng.")
    }

    fun denied() {
        state = state.copy(message = "Chưa có quyền dùng mic. Hãy thử lại hoặc cấp quyền trong Cài đặt.")
    }

    fun notice(message: String) { state = state.copy(message = message) }

    fun record() {
        if (!foreground || state.busy || live?.active == true || state.page !in listOf(Page.Ready, Page.Paused)) return
        if (releaseFailed) return notice("Không xác nhận được mic đã đóng. Hãy khởi động lại ứng dụng.")
        val d = state.draft ?: Draft()
        val wasNew = state.draft == null
        state = state.open(d, ++generation)
        val key = checkNotNull(state.take)
        fun aborted(reason: String? = null) {
            if (wasNew) {
                transcription?.cancel {}
                transcription = null
            }
            state = state.copy(page = if (wasNew) Page.Ready else Page.Paused, take = null,
                closingMic = false, draft = if (wasNew) null else d, message = reason ?: state.message)
        }
        io({
            val file = store.audio(d.id)
            if (file.parentFile!!.usableSpace < SAMPLE_RATE * 2L) throw SQLiteFullException()
            file
        }, { aborted(it) }) { file ->
            if (!foreground || state.take != key) return@io aborted()
            val session = transcription ?: Transcription(file, recognition, factory, this).also { transcription = it }
            session.prepare { ready ->
                post {
                    if (!ready) return@post aborted("Chưa thể nhận dạng tiếng Việt trên máy.")
                    if (!foreground || state.take != key) return@post aborted()
                    io({ store.checkpoint(d) }, { aborted(it) }) {
                        draftFile = file
                        if (state.draft == d && state.storageError != CLEANUP_FAILED) {
                            state = state.copy(storageError = null)
                        }
                        if (foreground && state.take == key) startMic(key, file, session)
                        else state = state.copy(page = Page.Paused, take = null, closingMic = false)
                    }
                }
            }
        }
    }

    private fun startMic(key: Take, file: File, session: Transcription) {
        val mic = Capture(key, file, microphone, clock)
        capture = mic
        recorder.execute {
            val outcome = mic.run({ post { state = state.started(key) } }) { count, value ->
                session.available(key, count)
                post { state = state.level(key, count, value, clock()) }
            }
            post { closed(mic, outcome) }
        }
    }

    private fun closed(mic: Capture, result: Closed) {
        if (capture !== mic) return
        capture = null
        releaseFailed = !result.released
        if (state.take != null) state = state.pause()
        state = state.copy(
            page = if (state.page == Page.Pausing) Page.Paused else state.page,
            closingMic = false, samples = result.samples,
            message = when {
                releaseFailed -> "Không xác nhận được mic đã đóng. Hãy khởi động lại ứng dụng."
                else -> result.error ?: state.message
            },
        )
        if (state.page == Page.Editor) finish()
    }

    fun pause(reason: String? = null) {
        if (state.take == null) return
        state = state.pause(reason)
        capture?.stop()
        if (capture != null) checkpoint()
    }

    fun stop() {
        if (state.page != Page.Recording && state.page != Page.Paused && !(state.page == Page.Pausing && capture != null)) return
        state = state.edit(++generation)
        capture?.stop()
        checkpoint()
        if (!state.closingMic) finish()
    }

    private fun finish() {
        val key = state.pass ?: return
        val file = draftFile ?: return
        val recovered = transcription == null
        if (recovered) transcription = Transcription(file, recognition, factory, this)
        checkNotNull(transcription).finish(key, recovered)
    }

    fun retry() {
        val d = state.draft ?: return
        if (state.page != Page.Editor || state.pass != null || state.busy || d.original != null) return
        state = state.copy(pass = Pass(d.id, ++generation, d.revision), message = null)
        transcription = null
        finish()
    }

    override fun partial(key: Take, text: String) = post {
        update(state.partial(key, text))
    }

    override fun unavailable(key: Take) = post {
        if (key == state.take) notice("Chưa nhận dạng trực tiếp được. Sẽ thử lại khi dừng.")
    }

    override fun finished(key: Pass, text: String?, complete: Boolean, error: String?) = post {
        update(state.result(key, text, complete, error))
    }

    private fun post(action: () -> Unit) { main.execute { action() } }

    fun interact(title: TextFieldValue? = null, body: TextFieldValue? = null) {
        update(state.interact(title, body))
    }

    private fun update(next: Notebook) {
        val changed = next.draft != state.draft
        state = next
        if (changed && !state.busy) checkpoint()
    }

    private fun checkpoint() {
        val d = state.draft ?: return
        io({ store.checkpoint(d) }, {
            if (state.draft?.id == d.id) state = state.copy(storageError = "$it Thay đổi mới có thể chỉ còn trong bộ nhớ.")
        }) {
            if (state.draft == d) state = state.copy(storageError = null)
        }
    }

    fun requestSave(fromIme: Boolean = false) {
        if (!state.canSave) return
        update(state.requestSave(fromIme))
        if (state.busy) retire(save = true)
    }

    fun protect() {
        if (state.draft?.revision == 0L) interact()
    }

    fun returnToLibrary() {
        if (unchanged && !state.busy) retire(false)
    }

    val original get() = state.notes.firstOrNull { it.id == state.draft?.original }
    val unchanged get() = original?.let {
        it.text == state.draft?.body?.text && it.title == state.draft?.title?.text
    } == true

    fun discard() {
        if (state.busy || state.closingMic || state.page !in listOf(Page.Editor, Page.Paused)) return
        state = state.copy(prompt = Prompt.Discard)
    }

    fun dismiss() { selected = null; state = state.copy(prompt = null) }

    fun confirm() {
        if (state.busy) return
        when (state.prompt) {
            Prompt.SaveEarly, Prompt.SaveVisible -> {
                state = state.confirmSave()
                if (state.busy) retire(save = true)
            }
            Prompt.Discard -> retire(save = false)
            Prompt.Delete -> delete()
            null -> Unit
        }
    }

    private fun retire(save: Boolean) {
        val d = state.draft ?: return
        val saved = if (save) d.note(System.currentTimeMillis()) else null
        state = state.copy(prompt = null, busy = true)
        io({ store.retire(d.id, saved) }) {
            val notes = if (saved == null) state.notes else listOf(saved) + state.notes.filterNot { it.id == saved.id }
            val cleanup = {
                io({ store.clean(d.id) }, { state = state.copy(storageError = CLEANUP_FAILED) }) {}
            }
            transcription?.cancel { post(cleanup) } ?: cleanup()
            transcription = null
            draftFile = null
            state = Notebook(
                page = if (save || d.original != null) Page.Library else Page.Ready,
                notes = notes, message = if (save) "Đã lưu trên máy" else null,
            )
        }
    }

    fun library() {
        if (state.page == Page.Ready) state = state.copy(page = Page.Library, message = null)
    }

    fun home() {
        if (state.page == Page.Library && !state.busy) state = state.copy(page = Page.Ready, message = null)
    }

    fun open(note: Note) {
        if (state.page != Page.Library || state.busy || live?.active == true) return
        if (note.id in pairs) live?.let { return it.edit(note) }
        val d = Draft(original = note.id, title = TextFieldValue(note.title),
            body = TextFieldValue(note.text), editing = true)
        state = state.copy(busy = true)
        io({ store.checkpoint(d) }) {
            state = Notebook(page = Page.Editor, notes = state.notes, draft = d)
        }
    }

    fun askDelete(note: Note) {
        if (state.busy || !unchanged || original != note) return
        selected = note
        state = state.copy(prompt = Prompt.Delete)
    }

    private fun delete() {
        val note = selected ?: return
        selected = null
        state = state.copy(busy = true, prompt = null)
        val draft = checkNotNull(state.draft)
        // Queue behind cancel/close of any earlier recording before touching cleanup tickets.
        recognition.execute {
            io({ store.delete(note, draft.id) }) {
                state = Notebook(page = Page.Library, notes = state.notes - note, message = "Đã xóa ghi chú.")
            }
        }
    }

    override val free get() = state.page in listOf(Page.Ready, Page.Library) && state.draft == null && !state.busy && capture == null

    override fun returned(library: Boolean, message: String?, saved: Note?, deleted: Note?) {
        if (saved != null) pairs = pairs + saved.id
        if (deleted != null) pairs = pairs - deleted.id
        state = Notebook(
            page = if (library) Page.Library else Page.Ready, message = message,
            notes = listOfNotNull(saved) + state.notes.filterNot { it.id == saved?.id || it.id == deleted?.id },
        )
    }

    private companion object {
        const val CLEANUP_FAILED = "Chưa dọn được âm nháp. Ứng dụng sẽ thử lại khi mở lần sau."
    }
}
