package vn.voicepebble.notebook

import android.content.Context
import vn.voicepebble.bench.Recognizer
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Engines
import vn.voicepebble.bench.core.ModelUnavailable
import vn.voicepebble.bench.core.Pack
import vn.voicepebble.bench.core.Packs
import vn.voicepebble.bench.core.Translation
import vn.voicepebble.bench.core.Translator
import vn.voicepebble.bench.core.Watch
import vn.voicepebble.mt.ModelFiles
import vn.voicepebble.mt.Translator.MtException
import java.io.File
import java.io.IOException
import vn.voicepebble.mt.Translator as Mt

/** The Vietnamese model and the VAD are in the APK once, under the names of v0.1. The bytes are the same. */
private val PACKED = mapOf("asr/vi.tzf.z" to "tinyasr/vi.tzf.gz", "asr/silero_vad.onnx.z" to "tinyasr/silero_vad.onnx.gz")

/** One recognizer for the language that is spoken, with one live pass. Unlike v0.1 the engine gets a clock, see docs/v0.2/live/HOST.md. */
internal class NativeEars(context: Context, direction: Direction) : Ears {
    private val recognizer = Recognizer({ context.assets.open(PACKED[it] ?: it) }, direction.source)
    private val stream = try { recognizer.live() } catch (e: Throwable) { recognizer.close(); throw e }
    override fun push(samples: FloatArray, count: Int) = stream.feed(samples, count)
    override fun end() = stream.end()
    override fun close() { try { stream.close() } finally { recognizer.close() } }
}

/** The translation engine of mt. Its models have to be files, so they are copied out of the APK once. Codes: docs/v0.2/models/API.md. */
internal class MtEngines(private val context: Context) : Engines {
    override val name = "marian"
    override val real = true
    private val models by lazy { File(context.noBackupFilesDir, "models") }

    override fun open(direction: Direction): Translator {
        val way = Mt.Direction.entries.first { it.id == direction.code }
        var last: MtException? = null
        repeat(2) { // A damaged copy is made again once.
            try {
                return Running(Mt.load(ModelFiles.install({ context.assets.open(it) }, models, way), way))
            } catch (e: MtException) {
                last = e
                if (e.code != MtException.Code.CORRUPT) throw ModelUnavailable(e.code == MtException.Code.MISSING)
                ModelFiles.delete(models.resolve("mt/${way.id}"))
            } catch (e: IOException) {
                throw ModelUnavailable(e is java.io.FileNotFoundException)
            }
        }
        throw ModelUnavailable(last?.code == MtException.Code.MISSING)
    }

    private class Running(private val engine: Mt) : Translator {
        private val watch = Watch { engine.cancel() }

        override fun translate(text: String, stop: () -> Boolean): Translation? = if (stop()) null else watch.during(stop) {
            try {
                engine.translate(text).let { Translation(it.text, it.tokenizeNs, it.inferNs, it.detokenizeNs, it.truncated) }
            } catch (e: MtException) {
                if (e.code == MtException.Code.CANCELLED) null else throw e
            }
        }

        override fun close() { watch.close(); engine.close() }
    }
}

/** The recordings in the APK, unpacked once and checked against their table every time. */
internal class PackedSamples(private val context: Context) : Samples {
    override fun credits() = context.assets.open("notices/Audio.txt").bufferedReader().use { it.readText() }

    override fun open(): Pack {
        val folder = File(context.noBackupFilesDir, "samples")
        val table = File(folder, Packs.TABLE)
        val current = context.assets.open("clips/${Packs.TABLE}").use { it.readBytes() }
        fun copy() {
            folder.deleteRecursively()
            File(folder, "audio").mkdirs()
            for (name in context.assets.list("clips/audio").orEmpty()) context.assets.open("clips/audio/$name").use { source ->
                File(folder, "audio/$name").outputStream().use(source::copyTo)
            }
            table.writeBytes(current) // Last, so that a copy cut short starts again.
        }
        if (!table.isFile || !table.readBytes().contentEquals(current)) copy()
        return try { Packs.check(folder) } catch (_: IOException) { copy(); Packs.check(folder) }
    }
}
