package vn.voicepebble.notebook

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

enum class Sound(val label: String) { Waiting(""), Audible("Có tiếng"), Quiet("Chưa nghe thấy tiếng") }
data class Reading(val index: Long, val receivedMs: Long, val sound: Sound, val amplitude: Double)

internal fun waveY(x: Float, y: Float, amplitude: Double): Float {
    val base = 56.0 - 2 * (x - 35.0) / 38
    return (base + (0.32 + 0.68 * amplitude.coerceIn(0.0, 1.0)) * (y - base)).toFloat()
}

// GF-R2.1. All counters belong to a single take and use sample time, not UI frame time.
internal class Meter {
    private var amplitude = 0.0
    private var sound = Sound.Waiting
    private var loud = 0
    private var quiet = 0
    private var energy = 0.0
    private var filled = 0
    private var index = 0L

    fun missing(now: Long): Reading {
        amplitude = 0.0
        sound = Sound.Waiting
        loud = 0
        quiet = 0
        energy = 0.0
        filled = 0
        return Reading(++index, now, sound, amplitude)
    }

    fun accept(pcm: ShortArray, count: Int, now: Long): Reading? {
        var last: Reading? = null
        for (i in 0 until count) {
            val x = pcm[i] / 32768.0
            energy += x * x
            if (++filled == FRAME) {
                last = window(20 * log10(sqrt(energy / FRAME).coerceAtLeast(1e-6)), now)
                energy = 0.0
                filled = 0
            }
        }
        return last
    }

    fun window(db: Double, now: Long): Reading {
        val target = ((db + 50) / 34).coerceIn(0.0, 1.0)
        val tau = if (target > amplitude) 40.0 else 160.0
        amplitude += (target - amplitude) * (1 - exp(-20.0 / tau))
        loud = if (db >= -46) minOf(loud + 1, 2) else 0
        quiet = if (db <= -50) minOf(quiet + 1, 40) else 0
        if (loud == 2) sound = Sound.Audible
        if (quiet == 40) sound = Sound.Quiet
        return Reading(++index, now, sound, amplitude)
    }
}
