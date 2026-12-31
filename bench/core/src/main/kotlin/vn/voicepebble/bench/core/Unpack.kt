package vn.voicepebble.bench.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

/** Why something could not be loaded or used. [code] is what stands in a report. */
enum class Flaw(val code: String) {
    Open("file not read"), Format("not gzip, or damaged"), Checksum("wrong checksum"), Missing("too short"), Extra("too long"), Memory("no memory"),
    Model("engine refused the model"), Vad("engine refused the VAD"), Version("other engine API"), Session("engine refused the session"), Silent("no words came out"),
}

/** [detail] names a file of the APK or repeats the engine, which only speaks about its files. Never anything a person said. */
class Fault(val flaw: Flaw, detail: String) : IOException("${flaw.code}: ${detail.filter { !it.isISOControl() }.take(200)}")

/** What a report may say about [e]. The message of any other exception can quote what it was working on, so only its kind is named. */
fun reason(e: Throwable): String = when (e) {
    is Fault -> e.message!!
    is ModelUnavailable -> "model ${e.message}"
    else -> e.javaClass.simpleName
}

/** Memory outside the Java heap, whose limit is smaller than a model on some phones. What was taken is given back exactly once. */
interface Memory {
    fun take(size: Int): ByteBuffer?
    fun give(buffer: ByteBuffer)
}

/** A gzip archive in the APK, there under another name, see bench/stage.py. [bytes]: its size when it is unpacked. */
class Packed(val asset: String, val bytes: Int)

/** The recognizer takes its files unpacked. The model for English is another one. */
object Speech {
    val vi = Packed("asr/vi.tzf.z", 41_179_177)
    val en = Packed("asr/en-ru-uk.tzf.z", 38_257_705)
    val vad = Packed("asr/silero_vad.onnx.z", 2_204_103)
    fun model(lang: String) = if (lang == "vi") vi else en
}

/** The unpacked file, complete and with the right checksum. On any failure its memory is given back and the reason is a [Fault]. */
fun unpack(file: Packed, files: (String) -> InputStream, memory: Memory): ByteBuffer {
    val target = try { memory.take(file.bytes) } catch (e: OutOfMemoryError) { null } ?: throw Fault(Flaw.Memory, "${file.asset}, ${file.bytes} bytes")
    try {
        try { files(file.asset).use { fill(file, it, target) } } catch (e: Fault) { throw e } catch (e: IOException) { throw Fault(Flaw.Open, "${file.asset}, ${e.javaClass.simpleName}") }
        target.rewind()
        return target
    } catch (e: Throwable) {
        memory.give(target)
        throw e
    }
}

private fun fill(file: Packed, source: InputStream, target: ByteBuffer) {
    fun flaw(flaw: Flaw) = Fault(flaw, "${file.asset}, ${target.position()} of ${file.bytes} bytes")
    val input = try { GZIPInputStream(source, 1 shl 16) } catch (e: ZipException) { throw flaw(Flaw.Format) } catch (e: EOFException) { throw flaw(Flaw.Missing) }
    val buffer = ByteArray(1 shl 16)
    while (true) {
        // The stream compares the checksum when it has given everything, so a complaint after the last byte is about that.
        val count = try { input.read(buffer) } catch (e: EOFException) { throw flaw(Flaw.Missing) }
            catch (e: ZipException) { throw flaw(if (target.hasRemaining()) Flaw.Format else Flaw.Checksum) }
        if (count < 0) break
        if (count > target.remaining()) throw flaw(Flaw.Extra)
        target.put(buffer, 0, count)
    }
    if (target.hasRemaining()) throw flaw(Flaw.Missing)
}

/** Both files are in memory only while [load] runs, because the engine copies what it needs. */
fun <T> loading(model: Packed, vad: Packed, files: (String) -> InputStream, memory: Memory, load: (ByteBuffer, ByteBuffer) -> T): T {
    val first = unpack(model, files, memory)
    try {
        val second = unpack(vad, files, memory)
        try { return load(first, second) } finally { memory.give(second) }
    } finally { memory.give(first) }
}
