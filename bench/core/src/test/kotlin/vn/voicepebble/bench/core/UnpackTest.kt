package vn.voicepebble.bench.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.refused
import vn.voicepebble.bench.speaks
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream

/** Files of the APK on their way to the recognizer. Made-up bytes, no engine. After each test all memory must be back, each piece once. */
class UnpackTest {
    /** Like malloc and free: it notices what is given back twice, was never taken or is still out. [room]: how often it has something. */
    private class Count(var room: Int = Int.MAX_VALUE, private val fail: Throwable? = null) : Memory {
        val out = ArrayList<ByteBuffer>()
        var taken = 0
        override fun take(size: Int): ByteBuffer? {
            if (room-- <= 0) { fail?.let { throw it }; return null }
            taken++
            return ByteBuffer.allocateDirect(size).also { out += it }
        }
        override fun give(buffer: ByteBuffer) { assertTrue("given back twice, or never taken", out.removeIf { it === buffer }) }
    }

    private val memories = ArrayList<Count>()
    private fun count(room: Int = Int.MAX_VALUE, fail: Throwable? = null) = Count(room, fail).also { memories += it }
    @After fun nothingIsLeft() { for (memory in memories) assertEquals("still taken", 0, memory.out.size) }

    private val plain = java.util.Random(7).let { random -> ByteArray(200_000) { random.nextInt(20).toByte() } }
    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
    private val good = gzip(plain)
    private val file = Packed("asr/x.z", plain.size)
    private var open = 0
    private fun files(vararg all: Pair<String, ByteArray>): (String) -> InputStream = { name ->
        val bytes = all.toMap()[name] ?: throw FileNotFoundException("/data/private/$name")
        open++
        object : InputStream() {
            val inner = bytes.inputStream()
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, minOf(len, 999))
            override fun close() { open-- }
        }
    }
    private fun flaw(bytes: ByteArray?, size: Int = plain.size, memory: Count = count()): Fault {
        val fault = assertThrows(Fault::class.java) { unpack(Packed("asr/x.z", size), if (bytes == null) files() else files("asr/x.z" to bytes), memory) }
        assertTrue("the file is named: ${fault.message}", "asr/x.z" in fault.message!! && fault.message!!.startsWith(fault.flaw.code))
        assertEquals("the stream is closed", 0, open)
        return fault
    }

    @Test fun theEngineGetsTheUnpackedBytes() {
        val memory = count()
        val target = unpack(file, files("asr/x.z" to good), memory)
        assertEquals("from the start, all of it", 0 to plain.size, target.position() to target.remaining())
        assertArrayEquals(plain, ByteArray(plain.size).also { target.duplicate().get(it) })
        assertEquals(1 to 0, memory.out.size to open)
        memory.give(target)
    }

    @Test fun everyFlawHasItsName() {
        assertEquals(Flaw.Open, flaw(null).flaw)
        assertEquals("what c3007c4 gave to the engine, the other way round: a file that is not packed", Flaw.Format, flaw(plain).flaw)
        assertEquals(Flaw.Missing, flaw(ByteArray(0)).flaw)
        assertEquals("the archive is cut", Flaw.Missing, flaw(good.copyOf(good.size / 2)).flaw)
        assertEquals("only its last bytes are gone", Flaw.Missing, flaw(good.copyOf(good.size - 3)).flaw)
        assertEquals("whole, but of a smaller file", Flaw.Missing, flaw(gzip(plain.copyOf(plain.size - 1))).flaw)
        assertEquals(Flaw.Extra, flaw(gzip(plain + 1)).flaw)
        assertEquals(Flaw.Checksum, flaw(good.copyOf().also { it[good.size - 8] = (it[good.size - 8] + 1).toByte() }).flaw)
        assertEquals("the head is right, the rest is no archive", Flaw.Format, flaw(good.copyOf().also { it[10] = -1 }).flaw)
        for (at in 1..20) flaw(good.copyOf().also { it[at * 4000] = (it[at * 4000] + 1).toByte() }) // Damaged somewhere: never taken for good.
        assertEquals("one byte of the plain file differs, everything else fits", Flaw.Checksum, flaw(gzip(plain.copyOf().also { it[7]++ }).also { good.copyInto(it, it.size - 8, good.size - 8) }).flaw)
    }

    @Test fun noMemoryIsNamedToo() {
        assertEquals(Flaw.Memory, flaw(good, memory = count(0)).flaw)
        assertEquals("Java cannot wrap it", Flaw.Memory, flaw(good, memory = count(0, OutOfMemoryError())).flaw)
    }

    /** The second file, the engine, and an error that is no exception: each time both pieces come back, each once. */
    @Test fun bothFilesAreGivenBackOnce() {
        val vad = Packed("asr/v.z", 1000)
        val both = files("asr/x.z" to good, "asr/v.z" to gzip(plain.copyOf(1000)))
        val memory = count()
        assertEquals(plain.size to 1000, loading(file, vad, both, memory) { a, b -> assertEquals(2, memory.out.size); a.capacity() to b.capacity() })
        assertEquals(2 to 0, memory.taken to memory.out.size)
        for ((name, second) in listOf("missing" to null, "cut" to gzip(plain.copyOf(1000)).copyOf(50), "too long" to gzip(plain.copyOf(1001)), "not packed" to plain)) {
            val some = count()
            val fault = assertThrows(name, Fault::class.java) { loading(file, vad, if (second == null) files("asr/x.z" to good) else files("asr/x.z" to good, "asr/v.z" to second), some) { _, _ -> fail("$name: the engine must not run") } }
            assertTrue("it is the second file: ${fault.message}", "asr/v.z" in fault.message!!)
            assertEquals(name, 2 to 0, some.taken to some.out.size)
        }
        val tight = count(1)
        assertEquals(Flaw.Memory, assertThrows(Fault::class.java) { loading(file, vad, both, tight) { _, _ -> } }.flaw)
        assertEquals(1 to 0, tight.taken to tight.out.size)
        for (wrong in listOf(Fault(Flaw.Model, "x"), IllegalStateException(), OutOfMemoryError(), UnsatisfiedLinkError())) {
            val some = count()
            assertSame(wrong, assertThrows(Throwable::class.java) { loading(file, vad, both, some) { _, _ -> throw wrong } })
            assertEquals(2 to 0, some.taken to some.out.size)
        }
    }

    @Test fun aReportHasTheReasonAndNothingElse() {
        assertEquals("wrong checksum: asr/vi.tzf.z", reason(Fault(Flaw.Checksum, "asr/vi.tzf.z")))
        assertEquals("the message may quote what it was working on", "IllegalStateException", reason(IllegalStateException("gửi cho Lan")))
        assertEquals(listOf("FileNotFoundException", "OutOfMemoryError"), listOf(FileNotFoundException("/data/x"), OutOfMemoryError("y")).map(::reason))
        assertEquals(listOf("model missing", "model broken"), listOf(true, false).map { reason(ModelUnavailable(it)) })
        val long = reason(Fault(Flaw.Model, "a\u0000b\nc" + "d".repeat(5000)))
        assertTrue(long, long.startsWith("engine refused the model: abcd") && long.length < 250)
        assertFalse("the path on the phone stays out", "/data" in flaw(null).message!!)
    }

    @Test fun theEngineSaysWhichFileItRefused() {
        for (why in listOf("ONNX model: unsupported field type", "not an ONNX model", "silero_vad.onnx: weights not found (Silero VAD v5 or v6 expected)", "no VAD model")) assertEquals(why, Flaw.Vad, refused(why).flaw)
        for (why in listOf("not a tinyasr model file (TZF1/TZF2)", "model file: unknown language set", "no recognizer model", "no reason given")) assertEquals(why, Flaw.Model, refused(why).flaw)
        speaks(10)
        assertEquals("other engine API: 9 instead of 10", assertThrows(Fault::class.java) { speaks(9) }.message)
    }

    @Test fun everyLanguageHasItsModel() {
        assertEquals(listOf("asr/vi.tzf.z" to 41_179_177, "asr/en-ru-uk.tzf.z" to 38_257_705), listOf("vi", "en").map { Speech.model(it).let { file -> file.asset to file.bytes } })
        assertEquals("the size v0.1 checks as well", 2_204_103, Speech.vad.bytes)
        assertThrows(IOException::class.java) { throw Fault(Flaw.Open, "") }
    }
}
