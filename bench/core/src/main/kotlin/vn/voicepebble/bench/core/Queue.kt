package vn.voicepebble.bench.core

class Job(val key: Key, val text: String, val final: Boolean)

/**
 * At most [capacity] closed segments, one reading the person asked to see and one partial, in this order of priority.
 * A newer request or partial replaces the waiting one. Ask [hasRoom] before offering a closed segment. Overflow stays
 * Deferred in the transcript and in storage. Main thread only.
 */
class Queue(val capacity: Int) {
    private val finals = ArrayDeque<Job>()
    private var asked: Job? = null
    private var partial: Job? = null
    var highWater = 0; private set

    init { require(capacity > 0) }

    val size get() = finals.size + listOfNotNull(asked, partial).size
    val waitingFinals get() = finals.size
    val hasRoom get() = finals.size < capacity

    operator fun contains(key: Key) = finals.any { it.key == key } || asked?.key == key || partial?.key == key

    /** Returns the partial that will never run because this one replaced it. */
    fun offer(job: Job): Job? {
        val replaced = partial.takeIf { !job.final || it?.key == job.key }
        if (job.final) {
            check(hasRoom)
            if (asked?.key == job.key) asked = null
            if (partial?.key == job.key) partial = null
            finals.addLast(job)
        } else {
            partial = job
        }
        highWater = maxOf(highWater, size)
        return replaced
    }

    fun ask(job: Job) {
        asked = job
        highWater = maxOf(highWater, size)
    }

    fun poll(): Job? = finals.removeFirstOrNull() ?: asked?.also { asked = null } ?: partial?.also { partial = null }

    /** Returns the partial if it was among the removed. */
    fun removeIf(test: (Job) -> Boolean): Job? {
        finals.removeAll(test)
        asked?.let { if (test(it)) asked = null }
        return partial?.takeIf(test)?.also { partial = null }
    }

    fun clear() { removeIf { true } }
}
