package vn.voicepebble.notebook

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StoreTest {
    // Only test-APK storage. Never open, enumerate or delete a user's database.
    private val sandbox = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().context) {
        private val folder = File(baseContext.noBackupFilesDir, UUID.randomUUID().toString())
        override fun getNoBackupFilesDir() = folder.apply { mkdirs() }
    }

    @Test fun processRecoveryRollbackCommitAndDelayedCleanup() {
        val store = Store(sandbox)
        val d = Draft(body = TextFieldValue("Không gửi bản cũ.", TextRange(9, 6)), editing = true, revision = 4)
        store.checkpoint(d)
        val pcm = store.audio(d.id)
        pcm.writeBytes(byteArrayOf(1, 0, 2, 0))
        val recovered = Store(sandbox)
        assertEquals(Library(emptyList(), d, 2), recovered.load())
        val note = d.note(4)
        // Simulate a stale session. Both the note insertion and cleanup ticket must roll back.
        assertTrue(runCatching { recovered.retire(UUID.randomUUID().toString(), note) }.isFailure)
        recovered.clean()
        assertEquals(Library(emptyList(), d, 2), recovered.load())
        assertTrue(pcm.exists())
        recovered.retire(d.id, note)
        assertTrue(pcm.exists())
        val afterCommit = Store(sandbox)
        assertEquals(Library(listOf(note), null, 0), afterCommit.load())
        afterCommit.clean()
        assertFalse(pcm.exists())
        afterCommit.clean()
        afterCommit.delete(note)
        assertTrue(Store(sandbox).load().notes.isEmpty())
    }

    @Test fun confirmedDiscardOfEditPreservesSavedOriginal() {
        val store = Store(sandbox)
        val d = Draft().transcript("Thử")
        store.checkpoint(d)
        store.retire(d.id, d.note(1))
        val edit = Draft(original = d.id, editing = true).transcript("Thay đổi")
        store.checkpoint(edit)
        store.retire(edit.id, null)
        store.clean()
        assertEquals(listOf(d.note(1)), store.load().notes)
        assertNull(store.load().draft)
    }

    @Test fun ignoredCheckpointFailsAndPreservesLastDurableDraftUntilRetry() {
        val store = Store(sandbox)
        val original = Draft(body = TextFieldValue("Nháp", TextRange(3, 1)), editing = true, revision = 1)
        store.checkpoint(original)
        val pcm = store.audio(original.id)
        val bytes = byteArrayOf(1, 0, 2, 0)
        pcm.writeBytes(bytes)
        val changed = original.interact(body = TextFieldValue("Bản sửa", TextRange(7)))

        // Only the test database sees these triggers. Neither simulates a physically full device.
        SQLiteDatabase.openOrCreateDatabase(File(sandbox.noBackupFilesDir, "pebble.db"), null).use { db ->
            db.execSQL("CREATE TRIGGER block_checkpoint BEFORE INSERT ON drafts BEGIN SELECT RAISE(IGNORE); END")
            val failure = runCatching { store.checkpoint(changed) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals(Library(emptyList(), original, 2), Store(sandbox).load())
            store.clean()
            assertArrayEquals(bytes, pcm.readBytes())
            db.execSQL("DROP TRIGGER block_checkpoint")
            db.execSQL("CREATE TRIGGER abort_checkpoint BEFORE INSERT ON drafts BEGIN SELECT RAISE(ABORT, 'test'); END")
            val thrown = runCatching { store.checkpoint(changed) }.exceptionOrNull()
            assertTrue(thrown is android.database.SQLException)
            assertEquals(Library(emptyList(), original, 2), Store(sandbox).load())
            assertArrayEquals(bytes, pcm.readBytes())
            db.execSQL("DROP TRIGGER abort_checkpoint")
        }
        store.checkpoint(changed)
        assertEquals(Library(emptyList(), changed, 2), Store(sandbox).load())
    }
}
