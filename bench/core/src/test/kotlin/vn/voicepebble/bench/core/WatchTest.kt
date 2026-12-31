package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

/** Real threads and short waits. The engine of mt itself is not part of it. */
class WatchTest {
    @Test fun theModelStopsWhenAsked() {
        val stopped = CountDownLatch(1)
        Watch(1) { stopped.countDown() }.use { watch -> assertTrue(watch.during({ true }) { stopped.await(60, SECONDS) }) }
    }

    @Test fun nothingIsCancelledWithoutAReason() {
        val cancelled = AtomicInteger()
        val asked = CountDownLatch(5)
        Watch(1) { cancelled.incrementAndGet() }.use { watch ->
            assertTrue(watch.during({ asked.countDown(); false }) { asked.await(60, SECONDS) })
        }
        assertEquals(0, cancelled.get())
    }

    /** The question is still being answered when the first sentence ends. Its answer must not reach the second one. */
    @Test fun aLateStopNeverHitsTheNextSentence() {
        var sentence = 0
        val hit = java.util.Collections.synchronizedList(ArrayList<Int>())
        Watch(1) { hit += sentence }.use { watch ->
            repeat(40) { round ->
                sentence = 2 * round
                val asked = CountDownLatch(1)
                watch.during({ asked.countDown(); Thread.sleep(3); true }) { assertTrue(asked.await(60, SECONDS)) }
                sentence = 2 * round + 1
                watch.during({ false }) { Thread.sleep(2) }
            }
        }
        assertTrue("the first ones were cancelled", hit.isNotEmpty())
        assertEquals(emptyList<Int>(), hit.filter { it % 2 == 1 })
    }

    @Test fun anErrorEndsTheWatchToo() {
        val cancelled = AtomicInteger()
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        Watch(1) { cancelled.incrementAndGet() }.use { watch ->
            assertThrows(IllegalStateException::class.java) { watch.during({ stop.get() }) { error("x") } }
            stop.set(true)
            Thread.sleep(20)
        }
        assertEquals(0, cancelled.get())
    }
}
