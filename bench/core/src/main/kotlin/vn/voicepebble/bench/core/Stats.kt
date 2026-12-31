package vn.voicepebble.bench.core

import kotlin.math.ceil

/**
 * Nearest-rank percentiles. A null sample never arrived. It counts as later than everything else and is never left out.
 * Null as a result means exactly that: the rank falls on a sample that never arrived.
 */
class Stats(samples: List<Long?>) {
    val n = samples.size
    val missing = samples.count { it == null }
    private val sorted = samples.filterNotNull().sorted()

    fun rank(p: Double): Int { require(n > 0 && p > 0 && p <= 1); return ceil(p * n - 1e-9).toInt() }
    fun at(p: Double): Long? = sorted.getOrNull(rank(p) - 1)
    val max get() = if (missing > 0) null else sorted.lastOrNull()

    /** The sample that lies above the true percentile with at least [sure], or null when there are too few. */
    fun upper(p: Double, sure: Double = 0.95): Int? = (1..n).firstOrNull { below(it - 1, n, p) >= sure }

    /** Missing samples forbid a pass, whatever the percentile says. */
    fun meets(limit: Long, p: Double = 0.95) = n > 0 && missing == 0 && at(p)!! <= limit

    companion object {
        /** P(at most [k] of [n]) for a binomial with chance [p]. Logarithms, because 0.95^n vanishes for large n. */
        internal fun below(k: Int, n: Int, p: Double): Double {
            var term = n * Math.log1p(-p)
            var sum = 0.0
            for (i in 0..k) {
                sum += Math.exp(term)
                if (i < n) term += Math.log((n - i).toDouble() / (i + 1)) + Math.log(p) - Math.log1p(-p)
            }
            return sum.coerceAtMost(1.0)
        }
    }
}
