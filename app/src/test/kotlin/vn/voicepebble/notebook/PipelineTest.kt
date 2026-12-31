package vn.voicepebble.notebook

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class PipelineTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "draft.pcm")
    private val key = Take("A", 1)
    private val pass = Pass("A", 3, 0)
    private val work = ArrayDeque<Runnable>()
    private val worker = Executor { work.addLast(it) }
    private fun runAll() { while (work.isNotEmpty()) work.removeFirst().run() }
    private val events = mutableListOf<String>()
    private val received = mutableListOf<Short>()
    private val fake = object : Speech {
        override fun start() { events += "start" }
        override fun push(samples: ShortArray, count: Int): String {
            received.addAll(samples.take(count))
            return "tạm"
        }
        override fun finish(): String { events += "finished"; return "lượt một" }
        override fun secondPass(file: File): String {
            assertTrue(file.exists())
            events += "second"
            return "lượt hai"
        }
        override fun cancel() { events += "cancel" }
        override fun close() { events += "close" }
    }
    private val callback = object : Results {
        override fun partial(key: Take, text: String) { events += "${key.generation}:$text" }
        override fun unavailable(key: Take) { events += "unavailable" }
        override fun finished(key: Pass, text: String?, complete: Boolean, error: String?) {
            assertEquals(pass, key)
            events += "$text:$complete"
        }
    }
    private fun transcriber() = Transcription(file, worker, { fake }, callback)

    @Test fun readSplitsKeepTrailingSamplesAndCloseBeforeReturning() {
        val mic = object : Microphone {
            var reads = 0
            override fun start() { events += "start" }
            override fun interrupted() = false
            override fun read(buffer: ShortArray, offset: Int): Int {
                when (++reads) {
                    1 -> { buffer[0] = Short.MIN_VALUE; return 1 }
                    2 -> { buffer[FRAME - 2] = Short.MAX_VALUE; return FRAME - 1 }
                    3 -> { buffer[0] = 0x1234; return 1 }
                    else -> return -1
                }
            }
            override fun close() { events += "release" }
        }
        val closed = Capture(key, file, { mic }, { 1L }).run({ events += "opened" }) { samples, level ->
            assertEquals(FRAME.toLong(), samples)
            assertTrue(level.amplitude > 0.0)
            events += "frame"
        }
        assertEquals(listOf("start", "opened", "frame", "release"), events)
        assertTrue(closed.released)
        assertNotNull(closed.error)
        assertEquals(321L, closed.samples)
        assertArrayEquals(byteArrayOf(0, -128), file.readBytes().copyOfRange(0, 2))
        assertArrayEquals(byteArrayOf(-1, 127, 52, 18), file.readBytes().takeLast(4).toByteArray())
    }

    @Test fun backgroundWhileOpeningDoesNotStartMic() {
        val capture = Capture(key, file, { error("must not open") }, { 1L })
        capture.stop()
        val result = capture.run({ fail() }) { _, _ -> fail() }
        assertNull(result.error)
        assertTrue(result.released)
        assertEquals(0L, result.samples)
    }

    @Test fun missingDataOnlyAfter120MillisecondsAndNotSilence() {
        var now = 0L
        lateinit var capture: Capture
        val mic = object : Microphone {
            override fun start() = Unit
            override fun interrupted() = false
            override fun read(buffer: ShortArray, offset: Int): Int {
                now = if (now == 0L) 120L else 121L
                return 0
            }
            override fun close() = Unit
        }
        capture = Capture(key, file, { mic }, { now })
        val result = capture.run({}) { _, level ->
            assertEquals(Sound.Waiting, level.sound)
            assertEquals(121L, now)
            capture.stop()
        }
        assertNull(result.error)
        assertTrue(result.released)
    }

    @Test fun coalescingRetainsAllPcmAndSecondPassFollowsTail() {
        file.writeBytes(byteArrayOf(0, -128, -1, -1, -1, 127, 52, 18))
        val t = transcriber()
        t.available(key, 1)
        t.available(key, 2)
        assertEquals(1, work.size)
        runAll()
        t.available(key.copy(generation = 2), 3)
        runAll()
        t.finish(pass, recovered = false)
        runAll()
        assertEquals(listOf(Short.MIN_VALUE, (-1).toShort(), Short.MAX_VALUE, 0x1234.toShort()), received)
        assertEquals(listOf("start", "1:tạm", "2:tạm", "finished", "lượt một:false",
            "second", "lượt hai:true", "close"), events)
    }

    @Test fun savedEarlyCancelsAndClosesBeforeDeletingAudio() {
        file.writeBytes(byteArrayOf(1, 0, 2, 0))
        val t = transcriber()
        t.available(key, 1)
        runAll()
        t.finish(pass, recovered = false)
        t.cancel { events += "cleanup"; assertTrue(file.delete()) }
        assertTrue(file.exists())
        runAll()
        assertFalse(file.exists())
        assertEquals(listOf("start", "1:tạm", "cancel", "close", "cleanup"), events)
    }

    @Test fun restoredEditorCanRunOfflineSecondPassWithoutMic() {
        file.writeBytes(byteArrayOf(1, 0))
        transcriber().finish(pass, recovered = true)
        runAll()
        assertEquals(listOf("second", "lượt hai:true", "close"), events)
        assertTrue(file.exists())
    }

    @Test fun recognitionFailureKeepsAudioForRecovery() {
        file.writeBytes(byteArrayOf(1, 0))
        Transcription(file, worker, { throw java.io.IOException() }, callback).finish(pass, true)
        runAll()
        assertEquals(listOf("null:true"), events)
        assertTrue(file.exists())
    }
}
