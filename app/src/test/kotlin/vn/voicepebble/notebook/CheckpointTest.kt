package vn.voicepebble.notebook

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

// Run the app's Controller, checkpoint guard, Capture and Transcription synchronously.
// Only the database, mic, clock and recognizer are simulated. PCM is in a fresh test directory.
class CheckpointTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Fault { None, Refused, Thrown }

    private class Storage(val pcm: File, var durable: Draft? = null) : NotebookStore() {
        var fault = Fault.None
        var saved: Note? = null
        var cleanups = 0
        override fun audio(id: String) = pcm
        override fun load() = Library(emptyList(), durable, pcm.length() / 2)
        override fun insertDraft(d: Draft): Long = when (fault) {
            Fault.Refused -> -1L
            Fault.Thrown -> throw IOException("ENOSPC")
            Fault.None -> { durable = d; 1L }
        }
        override fun retire(id: String, saved: Note?) {
            if (fault != Fault.None) throw IOException("ENOSPC")
            check(id == durable?.id)
            this.saved = saved
            durable = null
        }
        override fun clean(id: String?) { if (id != null) cleanups++ }
        override fun delete(note: Note, editing: String?) = error("Unexpected delete")
    }

    private val inlineExecutor = Executor { it.run() }
    private lateinit var controller: Controller
    private var starts = 0
    private var releases = 0
    private var onFirstRead: () -> Unit = {}

    private fun setup(d: Draft? = null): Storage {
        val storage = Storage(File(folder.root, "fixture.pcm"), d)
        controller = Controller(
            storage, main = inlineExecutor, disk = inlineExecutor,
            recorder = inlineExecutor, recognition = inlineExecutor, clock = { 20L },
            microphone = {
                object : Microphone {
                    private var first = true
                    override fun start() { starts++ }
                    override fun interrupted() = false
                    override fun read(buffer: ShortArray, offset: Int): Int {
                        if (first) {
                            first = false
                            onFirstRead()
                            buffer[0] = 123
                            return FRAME
                        }
                        controller.pause()
                        return 0
                    }
                    override fun close() { releases++ }
                }
            },
        ) {
            object : Speech {
                override fun start() = Unit
                override fun push(samples: ShortArray, count: Int) = "Bản tạm"
                override fun finish() = "Bản tạm"
                override fun secondPass(file: File) = ""
                override fun cancel() = Unit
                override fun close() = Unit
            }
        }
        controller.foreground(true)
        return storage
    }

    private fun firstCheckpoint(fault: Fault) {
        val db = setup()
        db.fault = fault
        controller.record()
        val failed = controller.state
        assertEquals(Page.Ready, failed.page)
        assertNull(failed.draft)
        assertNull(failed.take)
        assertNotNull(failed.message)
        if (fault == Fault.Thrown) assertTrue(failed.message!!.contains("Hết chỗ"))
        assertEquals(0, starts)
        assertFalse(db.pcm.exists())
        assertNull(db.durable)
        assertNull(db.saved)
        db.fault = Fault.None
        controller.record()
        assertEquals(1, starts)
        assertEquals(1, releases)
        assertEquals(Page.Paused, controller.state.page)
        assertNotNull(db.durable)
        assertEquals(controller.state.draft, db.durable)
    }

    private fun duringRecording(fault: Fault) {
        val db = setup()
        onFirstRead = { db.fault = fault }
        controller.record()
        val paused = controller.state
        assertEquals(Page.Paused, paused.page)
        assertNotNull(paused.storageError)
        assertEquals("Bản tạm", paused.draft!!.body.text)
        assertEquals("", db.durable!!.body.text)
        assertEquals(paused.draft!!.id, db.durable!!.id)
        assertNull(db.saved)
        assertEquals(0, db.cleanups)
        val audio = db.pcm.readBytes()
        assertEquals(FRAME * 2, audio.size)
        controller.record() // Resume must also wait for a successful checkpoint.
        assertEquals(1, starts)
        assertEquals(Page.Paused, controller.state.page)
        assertEquals(paused.draft, controller.state.draft)
        assertArrayEquals(audio, db.pcm.readBytes())
        db.fault = Fault.None
        onFirstRead = {}
        controller.record()
        assertEquals(2, starts)
        assertEquals(2, releases)
        assertNull(controller.state.storageError)
        assertEquals(paused.draft, db.durable)
        assertArrayEquals(audio + audio, db.pcm.readBytes())
    }

    private fun whileEditing(fault: Fault) {
        val original = Draft(editing = true).transcript("Nháp")
        val db = setup(original)
        db.fault = fault
        val field = TextFieldValue("Bản sửa", TextRange(7, 4), TextRange(4, 7))
        controller.interact(body = field)
        assertNotNull(controller.state.storageError)
        assertSame(field, controller.state.draft!!.body)
        assertEquals(original, db.durable)
        controller.requestSave() // Force the final transaction to fail too.
        val failed = controller.state
        assertEquals(Page.Editor, failed.page)
        assertNotEquals("Đã lưu trên máy", failed.message)
        assertNotNull(failed.storageError)
        assertSame(field, failed.draft!!.body)
        assertTrue(failed.canSave)
        assertEquals(original, db.durable)
        assertNull(db.saved)
        assertEquals(0, db.cleanups)
        db.fault = Fault.None
        controller.requestSave()
        assertEquals(field.text, db.saved!!.text)
        assertEquals(Page.Library, controller.state.page)
        assertEquals("Đã lưu trên máy", controller.state.message)
        assertEquals(1, db.cleanups)
    }

    @Test fun firstRefused() = firstCheckpoint(Fault.Refused)
    @Test fun firstThrown() = firstCheckpoint(Fault.Thrown)
    @Test fun recordingRefused() = duringRecording(Fault.Refused)
    @Test fun recordingThrown() = duringRecording(Fault.Thrown)
    @Test fun editingRefused() = whileEditing(Fault.Refused)
    @Test fun editingThrown() = whileEditing(Fault.Thrown)
}
