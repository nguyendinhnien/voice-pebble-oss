package vn.voicepebble.notebook

import org.junit.Assert.*
import org.junit.Test

class MeterTest {
    private val meter = Meter()

    @Test fun splitPcmMatchesCombinedAndLossDropsPartialFrame() {
        val samples = ShortArray(640) { Short.MIN_VALUE }
        assertNull(meter.accept(samples, 160, 0))
        val combined = Meter().accept(samples, 640, 40)!!
        assertEquals(combined, meter.accept(samples, 480, 40))
        assertEquals(.632, combined.amplitude, .001)
        assertEquals(Sound.Audible, combined.sound)
        meter.accept(samples, 160, 50)
        assertEquals(Sound.Waiting, meter.missing(171).sound)
        assertEquals(Sound.Waiting, meter.accept(samples, 480, 210)!!.sound)
    }

    @Test fun attackAndReleaseUseSampleTime() {
        assertEquals(.393, meter.window(-16.0, 20).amplitude, .001)
        assertEquals(.632, meter.window(-16.0, 40).amplitude, .001)
        repeat(3) { meter.window(-16.0, 100) }
        assertEquals(.950, meter.window(-16.0, 120).amplitude, .001)
        repeat(60) { meter.window(0.0, 500) }
        repeat(7) { meter.window(-120.0, 640) }
        assertEquals(.368, meter.window(-50.0, 660).amplitude, .001)
        repeat(15) { meter.window(-50.0, 960) }
        assertEquals(.050, meter.window(-50.0, 980).amplitude, .001)
    }

    @Test fun thresholdsAreInclusiveAndIntermediateLevelResetsBothCounters() {
        fun check(db: Double, sound: Sound) = assertEquals(sound, meter.window(db, 0).sound)
        for (initial in listOf(Sound.Waiting, Sound.Quiet)) {
            check(-46.0, initial)
            check(-48.0, initial)
            check(-46.0, initial)
            check(-46.0, Sound.Audible)
            repeat(39) { check(-50.0, Sound.Audible) }
            check(-48.0, Sound.Audible)
            repeat(39) { check(-50.0, Sound.Audible) }
            check(-50.0, Sound.Quiet)
        }
        meter.missing(121)
        repeat(39) { assertEquals(Sound.Waiting, meter.accept(ShortArray(320), 320, 0)!!.sound) }
        assertEquals(Sound.Quiet, meter.accept(ShortArray(320), 320, 0)!!.sound)
    }

    @Test fun anchorsStayFixedAndMidpointsMatchGfR21() {
        val expected = listOf(listOf(52.44, 57.92, 50.55), listOf(49.22, 60.96, 46.28), listOf(46.0, 64.0, 42.0))
        for ((i, e) in listOf(0.0, .5, 1.0).withIndex()) {
            assertEquals(56f, waveY(35f, 56f, e), 0f)
            assertEquals(54f, waveY(73f, 54f, e), 0f)
            for ((j, p) in listOf(45f to 46f, 53f to 64f, 62f to 42f).withIndex())
                assertEquals(expected[i][j], waveY(p.first, p.second, e).toDouble(), .01)
        }
    }
}
