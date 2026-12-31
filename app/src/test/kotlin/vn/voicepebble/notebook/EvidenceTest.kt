package vn.voicepebble.notebook

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The marks for QA and the recording that plays in the place of the microphone. */
class EvidenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyFramesCountAndEachOnlyAtItsOwnTime() {
        val e = Evidence()
        assertNull(e.marks)
        e.began(1_000)
        assertEquals(listOf(Seen(0, true, null)), e.look(listOf(Seen(0, true, null))))
        assertTrue(e.look(listOf(Seen(0, true, null))).isEmpty())
        assertNull("The words are there, but no frame has come back yet", e.marks!!.words)
        e.presented(listOf(Seen(0, true, null)), 5_000)
        val fresh = e.look(listOf(Seen(0, true, 7)))
        e.stopped(9_000, true, 1, 160)
        assertFalse(e.marks!!.translationBeforeStop)
        e.presented(fresh, 8_000) // Reported after Stop, shown before.
        assertEquals(8_000L, e.marks!!.translation)
        assertTrue(e.marks!!.let { it.wordsBeforeStop && it.translationBeforeStop && it.translated == 1 && it.renewals == 1 })
        e.presented(e.look(listOf(Seen(0, true, 8), Seen(1, true, 9))), 9_500)
        assertEquals("Behind Stop nothing is counted any more", 1 to 1, e.marks!!.let { it.translated to it.renewals })
    }

    @Test fun aTranslationThatCameAfterStopOrWasNeverTimedDoesNotPass() {
        val e = Evidence()
        e.began(0)
        e.presented(e.look(listOf(Seen(0, true, 1))), null)
        assertEquals(2, e.marks!!.untimed)
        e.stopped(100, false, 1, 0)
        assertFalse(e.marks!!.translationBeforeStop)
        e.presented(e.look(listOf(Seen(0, true, 2))), 200)
        assertFalse(e.marks!!.translationBeforeStop)
        val text = e.marks!!.report("Mốc đo", "Mẫu", "thử", judged = true)
        assertTrue(text, "Bản dịch trước Dừng: CHƯA ĐẠT" in text && "Số mốc không đo được: 2" in text && "hết mẫu" in text)
        assertFalse("A recording by microphone is not judged", "ĐẠT" in e.marks!!.report("Mốc đo", "Ghi bằng mic", "thử", judged = false))
    }

    @Test fun howFarTheRecognizerIsBehindStandsStillAtStop() {
        val e = Evidence()
        e.began(0)
        e.behind(48_000, 12_800); e.behind(64_000, 48_000)
        e.stopped(1, true, 0, 64_000)
        e.behind(64_000, 0)
        assertEquals(1_000L to 2_200L, e.marks!!.let { it.behind to it.most })
        e.clear()
        assertNull(e.marks)
    }

    @Test fun oneWholeLineHasToBeInSight() {
        assertTrue(aLineIn(0f, 80f, 80f, 100))
        assertFalse("the lower edge cuts the only line", aLineIn(40f, 120f, 80f, 100))
        assertFalse("the upper edge does", aLineIn(-10f, 70f, 80f, 100))
        assertTrue("the second line is whole", aLineIn(-10f, 150f, 80f, 160))
        assertFalse("neither of two is", aLineIn(-40f, 120f, 80f, 100))
        assertFalse(aLineIn(500f, 580f, 80f, 100))
        assertFalse(aLineIn(0f, 0f, 80f, 100))
    }

    @Test fun aSampleComesAtTheSpeedOfTheSoundByteForByteAndGoesOnAfterAPause() {
        val file = File(folder.root, "a.pcm").apply { writeBytes(ByteArray(3_000) { (it * 7).toByte() }) } // 1,500 samples: no whole number of frames.
        var now = 0L
        var over = 0
        fun play(from: Long, ms: Int): List<Short> {
            val out = ArrayList<Short>()
            val player = Player(file, from, { now }) { over++ }
            player.start()
            val start = now
            val buffer = ShortArray(FRAME)
            repeat(ms) {
                now += 1_000_000
                val count = player.read(buffer, 0)
                repeat(count) { i -> out += buffer[i] }
                assertTrue("never before its time", out.size <= (now - start) / 1_000_000 * 16)
                assertTrue("and never more than two frames late", out.size >= (now - start) / 1_000_000 * 16 - 2 * FRAME)
            }
            player.close()
            return out
        }
        val sound = file.readBytes().toList().chunked(2) { (a, b) -> ((a.toInt() and 255) or (b.toInt() shl 8)).toShort() }
        val first = play(0, 45)
        assertEquals(sound.take(first.size), first)
        assertEquals(0, over)
        val rest = play(first.size.toLong(), 120)
        assertEquals(sound.drop(first.size), rest.take(1_500 - first.size))
        assertTrue(rest.drop(1_500 - first.size).all { it == 0.toShort() })
        assertEquals(1, over)
    }
}
