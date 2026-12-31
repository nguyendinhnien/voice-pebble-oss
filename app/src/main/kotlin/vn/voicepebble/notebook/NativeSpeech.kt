package vn.voicepebble.notebook

import android.content.Context
import vn.voicepebble.tinyasr.TinyAsr
import java.io.File

internal class NativeSpeech(context: Context) : Speech {
    private val asr = TinyAsr(context)
    override fun start() = asr.start()
    override fun push(samples: ShortArray, count: Int): String? = asr.push(samples, count)
    override fun finish(): String = asr.finish()
    override fun secondPass(file: File): String = asr.secondPass(file)
    override fun cancel() = asr.cancel()
    override fun close() = asr.close()
}
