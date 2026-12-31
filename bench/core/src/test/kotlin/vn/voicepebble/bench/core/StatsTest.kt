package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test

class StatsTest {
    private fun upTo(n: Int, missing: Int = 0) = Stats((1L..n).toList().shuffled(java.util.Random(1)) + List(missing) { null })

    @Test fun nearestRankWithoutInterpolation() {
        assertEquals(10L to 19L, upTo(20).let { it.at(0.5) to it.at(0.95) })
        assertEquals(50L to 95L, upTo(100).let { it.at(0.5) to it.at(0.95) })
        assertEquals(1L, Stats(listOf(1L)).at(0.95))
        assertEquals(listOf(2L, 2L), Stats(listOf(1L, 2L, 3L)).let { s -> listOf(s.at(0.5), s.at(0.6)) })
        assertEquals(100L, upTo(100).max)
    }

    /** 90 fast answers and 10 that never came are no fast p95. */
    @Test fun missingFramesAreLateNotAbsent() {
        val stats = upTo(90, missing = 10)
        assertEquals(50L, stats.at(0.5))
        assertNull(stats.at(0.95))
        assertNull(stats.max)
        assertFalse(stats.meets(1_000_000))
    }

    @Test fun oneMissingFrameForbidsAPass() {
        val stats = upTo(100, missing = 1)
        assertEquals(96L, stats.at(0.95))
        assertFalse(stats.meets(1500))
        assertTrue(upTo(100).meets(95))
        assertFalse(upTo(100).meets(94))
        assertFalse(Stats(emptyList()).meets(1500))
    }

    /** The table in PLAN.md. */
    @Test fun howMuchASampleCanSay() {
        assertNull("20 cold starts bound nothing", upTo(20).upper(0.95))
        assertEquals(0.642, 1 - Math.pow(0.95, 20.0), 0.001)
        assertNull(upTo(58).upper(0.95))
        assertEquals(listOf(59, 99, 177), listOf(59, 100, 180).map { upTo(it).upper(0.95) })
        assertEquals(1.0, Stats.below(5000, 5000, 0.95), 1e-9)
        assertEquals(0.963, Stats.below(98, 100, 0.95), 0.001)
    }
}
