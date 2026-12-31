package vn.voicepebble.bench

import android.content.Context
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Engines
import vn.voicepebble.bench.core.ModelUnavailable
import vn.voicepebble.bench.core.Translation
import vn.voicepebble.bench.core.Translator
import vn.voicepebble.bench.core.Watch
import vn.voicepebble.mt.ModelFiles
import vn.voicepebble.mt.Translator.MtException
import java.io.IOException
import vn.voicepebble.mt.Translator as Mt

internal fun engines(context: Context, files: Files): Engines = MtEngines(context, files)

/** The engine of mt behind the interface of the bench. Codes: docs/v0.2/models/API.md, "Lỗi". */
private class MtEngines(private val context: Context, private val files: Files) : Engines {
    override val name: String = files.build.getString("engine")
    override val real = true

    override fun open(direction: Direction): Translator {
        val way = Mt.Direction.entries.first { it.id == direction.code }
        var last: MtException? = null
        repeat(2) { // A damaged copy is made again once.
            try {
                return Running(Mt.load(ModelFiles.install({ context.assets.open(it) }, files.models, way), way))
            } catch (e: MtException) {
                last = e
                if (e.code != MtException.Code.CORRUPT) throw ModelUnavailable(e.code == MtException.Code.MISSING)
                ModelFiles.delete(files.models.resolve("mt/${way.id}"))
            } catch (e: IOException) {
                throw ModelUnavailable(true)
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
