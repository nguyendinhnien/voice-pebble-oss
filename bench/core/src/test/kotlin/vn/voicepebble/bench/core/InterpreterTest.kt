package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*

class InterpreterTest {
    private val lab = Lab()
    private val app get() = lab.app
    private val calls get() = lab.engines.calls.map { it.second }
    private fun shown(segment: Int = 0) = lab.line(segment).translation?.let { it.text to it.stale }
    private fun fresh(text: String, direction: Direction = ViEn) = Scripted.expected(direction, text) to false
    private fun stale(text: String, direction: Direction = ViEn) = Scripted.expected(direction, text) to true

    @Test fun closedSegmentIsTranslatedAndStored() {
        app.begin("a", ViEn)
        app.finish(0, "mai gửi bản thử")
        assertEquals(Wait.Running, lab.line().wait)
        lab.drain()
        assertEquals(fresh("mai gửi bản thử"), shown())
        assertEquals("more may come", lab.line().copy(unfinished = true), lab.vault.load("a").single())
    }

    @Test fun noDirectionMeansNoTranslation() {
        app.begin("a", null)
        app.finish(0, "chỉ ghi chú")
        lab.idle()
        assertTrue(calls.isEmpty())
        assertEquals(0, lab.engines.opened)
        assertEquals("chỉ ghi chú", lab.vault.load("a").single().text)
    }

    @Test fun partialsWaitUntilTheTextRests() {
        app.begin("a", ViEn)
        for (text in listOf("mai", "mai g", "mai gửi", "mai gửi bản")) { lab.speak(0, text); lab.pass(100); lab.drain() }
        assertTrue("no call per change", calls.isEmpty())
        lab.pass(lab.limits.quietMs); lab.drain()
        assertEquals(listOf("mai gửi bản"), calls)
        lab.pass(10_000); lab.speak(0, "mai gửi bản"); lab.pass(10_000); lab.drain()
        assertEquals("one job per stable version", 1, calls.size)
        lab.speak(0, "mai gửi bản thử")
        assertEquals(stale("mai gửi bản"), shown())
        lab.pass(lab.limits.quietMs); lab.drain()
        assertEquals(fresh("mai gửi bản thử"), shown())
        assertEquals(2, calls.size)
    }

    @Test fun finalWithTheSameWordsReusesTheTranslation() {
        app.begin("a", ViEn)
        lab.speak(0, "mai gửi"); lab.pass(400); lab.drain()
        app.finish(0, "mai gửi"); lab.idle()
        assertEquals(1, calls.size)
        assertEquals(fresh("mai gửi"), shown())
        assertNotNull(lab.vault.load("a").single().current.target)
    }

    @Test fun finalPromotesAPartialAlreadyRunning() {
        app.begin("a", ViEn)
        lab.speak(0, "mai gửi"); lab.pass(400)
        app.finish(0, "mai gửi")
        app.finish(1, "câu hai") // Must not push the promoted one aside.
        assertEquals(Wait.Running, lab.line(0).wait)
        lab.idle()
        assertEquals(listOf("mai gửi", "câu hai"), calls)
    }

    @Test fun finalsGoBeforePartialsAndInterruptARunningOne() {
        app.begin("a", ViEn)
        lab.speak(1, "đang nói"); lab.pass(400)
        assertTrue(app.busy)
        app.finish(0, "đã chốt")
        lab.idle()
        assertEquals("the partial stops before it starts and runs again last", listOf("đã chốt", "đang nói"), calls)
        assertEquals(fresh("đang nói"), shown(1))
    }

    @Test fun newerPartialReplacesTheWaitingOne() {
        app.begin("a", ViEn)
        app.finish(0, "bận")
        for (i in 1..5) { lab.speak(1, "tạm $i"); lab.pass(400) }
        assertEquals(1, app.queue.size)
        lab.idle()
        assertEquals(listOf("bận", "tạm 5"), calls)
    }

    @Test fun lateResultOfAnOlderVersionIsDropped() {
        lab.engines.obeysStop = false
        app.begin("a", ViEn)
        app.finish(0, "bản cũ")
        lab.worker.step() // The result is on its way to the main thread.
        app.second(0, "bản mới")
        lab.main.step()
        assertNull(shown())
        assertEquals(1, app.dropped)
        lab.idle()
        assertEquals(fresh("bản mới"), shown())
    }

    @Test fun engineIsAskedToStopWhenItsTextIsGone() {
        app.begin("a", ViEn)
        lab.engines.during = { if (it == "bản cũ") app.second(0, "bản mới") }
        app.finish(0, "bản cũ")
        lab.idle()
        assertEquals(1, lab.count(Step.Dropped))
        assertEquals(fresh("bản mới"), shown())
    }

    @Test fun partialAfterFinalIsIgnored() {
        app.begin("a", ViEn)
        app.finish(0, "đã chốt")
        lab.speak(0, "đã ch")
        lab.idle()
        assertEquals("đã chốt", lab.line().text)
        assertEquals(1, calls.size)
    }

    @Test fun secondPassBeforeTheFirstTranslationCostsOneCall() {
        app.begin("a", ViEn)
        app.finish(9, "bận") // Keeps the worker busy.
        app.finish(0, "bản live"); app.second(0, "bản hai")
        lab.idle()
        assertEquals(listOf("bận", "bản hai"), calls)
        assertEquals("bản live", lab.line().reading(Role.Finish)!!.text)
    }

    @Test fun finishAfterSecondPassDoesNotGoBack() {
        app.begin("a", ViEn)
        lab.speak(0, "bản tạm"); app.second(0, "bản hai"); app.finish(0, "bản live")
        lab.idle()
        assertEquals("bản hai", lab.line().text)
        assertEquals("bản live", lab.line().reading(Role.Finish)!!.text)
        assertEquals(listOf("bản hai"), calls)
    }

    @Test fun duplicateFinalChangesNothing() {
        app.begin("a", ViEn)
        repeat(3) { app.finish(0, "một lần") }
        lab.idle()
        app.finish(0, "một lần"); lab.idle()
        assertEquals(1, calls.size)
    }

    @Test fun lateFailureCannotUndoASuccess() {
        lab.engines.obeysStop = false
        lab.engines.fail = { if (it == "tạm") RuntimeException() else null }
        app.begin("a", ViEn)
        lab.speak(0, "tạm"); lab.pass(400)
        app.finish(0, "đã chốt")
        lab.idle()
        assertEquals(fresh("đã chốt"), shown())
        assertEquals(Wait.None, lab.line().wait)
        assertEquals(0, lab.line().tries)
    }

    @Test fun turningAroundKeepsClosedSegmentsAndDropsTheOpenGuess() {
        app.begin("a", ViEn)
        app.finish(0, "câu một")
        lab.drain()
        lab.speak(1, "hello"); lab.pass(400)
        lab.worker.step() // vi-en result for segment 1 is waiting on the main thread
        app.turn(EnVi)
        lab.drain()
        assertNull("old direction must not show", shown(1))
        app.finish(1, "hello"); app.finish(2, "world")
        lab.idle()
        assertEquals(fresh("câu một"), shown(0))
        assertEquals(fresh("hello", EnVi), shown(1))
        assertEquals(fresh("world", EnVi), shown(2))
        assertEquals(1, lab.engines.live)
        assertEquals(2, lab.engines.opened)
    }

    @Test fun reusedSegmentNumbersInAnotherSessionStayApart() {
        lab.engines.obeysStop = false
        app.begin("a", ViEn)
        app.finish(0, "cùng chữ")
        lab.worker.step()
        app.begin("b", EnVi)
        app.finish(0, "cùng chữ")
        lab.main.step()
        assertNull(shown())
        lab.idle()
        assertEquals(fresh("cùng chữ", EnVi), shown())
        assertNull("a is still pending in storage", lab.vault.load("a").single().current.target)
    }

    @Test fun pauseIgnoresOldPartialsButNotFinals() {
        app.begin("a", ViEn)
        lab.speak(0, "một hai")
        val old = app.transcript!!.take
        app.pause()
        app.partial(old, 0, "một hai ba")
        assertEquals("một hai", lab.line().text)
        app.finish(0, "một hai ba")
        app.resume()
        app.partial(old, 1, "cũ")
        assertNull(app.transcript!!.line(1))
        lab.speak(1, "mới")
        lab.idle()
        assertEquals("một hai ba", lab.line(0).text)
        assertEquals("mới", lab.line(1).text)
        assertEquals(fresh("một hai ba"), shown())
    }

    @Test fun afterStopPendingWorkStillEnds() {
        app.begin("a", ViEn)
        for (i in 0..3) app.finish(i, "câu $i")
        lab.speak(4, "dở dang")
        app.stop(); app.stop()
        lab.speak(4, "muộn")
        app.finish(4, "dở dang xong"); app.ended()
        lab.idle()
        for (i in 0..3) assertEquals(fresh("câu $i"), shown(i))
        assertEquals(fresh("dở dang xong"), shown(4))
    }

    @Test fun recognizerFailureAtStopKeepsWhatWasSeen() {
        app.begin("a", ViEn)
        lab.speak(0, "chữ đang thấy")
        app.stop(); app.ended()
        lab.idle()
        assertEquals("chữ đang thấy", lab.line().text)
        assertEquals(fresh("chữ đang thấy"), shown())
        assertEquals("chữ đang thấy", lab.vault.load("a").single().text)
    }

    @Test fun discardLeavesNothingBehind() {
        lab.engines.obeysStop = false
        app.begin("a", ViEn)
        app.finish(0, "bỏ"); app.finish(1, "bỏ nữa"); lab.speak(2, "tạm")
        lab.worker.step()
        app.discard()
        lab.idle()
        assertNull(app.transcript)
        assertTrue(lab.vault.rows.isEmpty())
        assertEquals(1, calls.size)
    }

    @Test fun overloadKeepsOrderAndLosesNothing() {
        val cap = lab.limits.finals
        app.begin("a", ViEn)
        lab.engines.during = { text ->
            if (text == "câu 0") for (i in 1..cap + 10) {
                app.finish(i, "câu $i")
                lab.speak(1000, "tạm $i"); lab.pass(400)
                lab.check()
            }
        }
        app.finish(0, "câu 0")
        assertTrue(lab.worker.step())
        assertEquals(cap, app.queue.waitingFinals)
        assertEquals(10, app.deferred)
        assertEquals(cap + 1, app.queue.highWater)
        assertEquals(cap + 9, app.coalesced)
        assertEquals(10, app.transcript!!.lines.count { it.wait == Wait.Deferred })
        while (lab.disk.step()) Unit
        assertEquals("overflow is in storage", cap + 11, lab.vault.load("a").size)
        lab.idle()
        assertEquals((0..cap + 10).map { "câu $it" } + "tạm ${cap + 10}", calls)
        assertTrue(app.transcript!!.lines.none { it.wants })
    }

    @Test fun oneBadSentenceDoesNotHoldTheOthers() {
        lab.engines.fail = { if (it == "hỏng") IllegalStateException() else null }
        app.begin("a", ViEn)
        app.finish(0, "hỏng"); app.finish(1, "tốt"); app.finish(2, "tốt nữa")
        lab.idle()
        assertEquals(listOf("hỏng", "tốt", "tốt nữa", "hỏng"), calls)
        assertEquals(Wait.Failed, lab.line(0).wait)
        assertEquals("hỏng", lab.line(0).text)
        assertEquals("replaced after the first failure, dropped after the second", 2, lab.engines.opened)
        assertEquals(0, lab.engines.live)
        lab.engines.fail = { null }
        app.retry(); lab.idle()
        assertEquals(fresh("hỏng"), shown(0))
        assertEquals(3, lab.engines.opened)
    }

    @Test fun failedSegmentGoesBehindTheBacklog() {
        val lab = Lab(Limits(finals = 1))
        lab.engines.fail = { if (it == "hỏng") IllegalStateException() else null }
        lab.app.begin("a", ViEn)
        listOf("hỏng", "một", "hai", "ba").forEachIndexed { i, text -> lab.app.finish(i, text) }
        lab.idle()
        assertEquals(listOf("hỏng", "một", "hai", "ba", "hỏng"), lab.engines.calls.map { it.second })
    }

    @Test fun emptyOutputCountsAsFailure() {
        val blank = object : Engines {
            override val name = "blank"
            override val real = false
            override fun open(direction: Direction) = object : Translator {
                override fun translate(text: String, stop: () -> Boolean) = Translation("  ")
                override fun close() = Unit
            }
        }
        val app = Interpreter(lab.main, lab.worker, lab.disk, { _, _ -> Cancel {} }, blank, lab.vault)
        app.begin("a", ViEn); app.finish(0, "có chữ"); lab.drain()
        assertEquals(Wait.Failed, app.transcript!!.line(0)!!.wait)
        assertNull(app.transcript!!.line(0)!!.translation)
    }

    @Test fun missingModelDoesNotStopTheNote() {
        lab.engines.missing += ViEn
        app.begin("a", ViEn)
        app.finish(0, "một"); app.finish(1, "hai"); lab.idle()
        app.finish(2, "ba"); lab.speak(3, "bốn"); lab.idle()
        assertEquals(listOf("một", "hai", "ba", "bốn"), app.transcript!!.lines.map { it.text })
        assertEquals(List(3) { Wait.NoModel }, app.transcript!!.lines.take(3).map { it.wait })
        assertEquals(1, lab.count(Step.Unavailable))
        app.turn(EnVi); app.finish(3, "four"); lab.idle()
        assertEquals("the other direction works", fresh("four", EnVi), shown(3))
        lab.engines.missing.clear()
        app.retry(); lab.idle()
        for ((i, text) in listOf("một", "hai", "ba").withIndex()) assertEquals(fresh(text), shown(i))
    }

    @Test fun preparingShowsAMissingModelBeforeSpeech() {
        lab.engines.missing += ViEn
        val ready = ArrayList<Boolean>()
        app.begin("a", ViEn)
        app.prepare(ViEn) { ready += it }; lab.drain()
        app.finish(0, "một")
        assertEquals(Wait.NoModel, lab.line().wait)
        app.prepare(EnVi) { ready += it }; lab.drain()
        assertEquals(listOf(false, true), ready)
        assertTrue(calls.isEmpty())
    }

    @Test fun unloadableLibraryIsAMissingEngineNotACrash() {
        lab.engines.fail = { UnsatisfiedLinkError() }
        app.begin("a", ViEn); app.finish(0, "một"); lab.idle()
        assertEquals(Wait.NoModel, lab.line().wait)
        assertEquals(0, lab.engines.live)
    }

    @Test fun fullDiskKeepsTheTextAndSavesItLater() {
        lab.vault.broken = true
        app.begin("a", ViEn); app.finish(0, "một"); lab.idle()
        assertTrue(lab.storageFailed)
        assertEquals(fresh("một"), shown())
        assertTrue(lab.vault.rows.isEmpty())
        lab.vault.broken = false
        app.finish(1, "hai"); lab.idle()
        assertFalse(lab.storageFailed)
        assertEquals(app.transcript!!.lines, lab.vault.load("a").map { it.copy(unfinished = false) })
    }

    @Test fun closingTheAppFreesTheEngineAndKeepsPendingWork() {
        app.begin("a", ViEn)
        app.finish(0, "một"); app.finish(1, "hai")
        lab.engines.during = { app.close(); app.close() }
        lab.idle()
        assertEquals(0, lab.engines.live)
        val again = Lab(vault = lab.vault)
        again.app.restore("a", ViEn, lab.vault.load("a")); again.idle()
        assertEquals(listOf("một", "hai"), again.engines.calls.map { it.second })
        assertTrue(again.app.transcript!!.lines.none { it.wants })
    }

    @Test fun repeatedFailuresStayFailedAfterRestart() {
        lab.engines.fail = { RuntimeException() }
        app.begin("a", ViEn); app.finish(0, "hỏng"); lab.idle()
        val again = Lab(vault = lab.vault)
        again.app.restore("a", ViEn, lab.vault.load("a")); again.idle()
        assertEquals(Wait.Failed, again.line().wait)
        assertTrue(again.engines.calls.isEmpty())
        again.app.retry(); again.idle()
        assertFalse(again.line().wants)
    }

    @Test fun typingIsTranslatedOnceItRests() {
        app.begin("a", ViEn); app.finish(0, "quyt"); app.stop(); app.ended(); lab.idle()
        for (text in listOf("quýt", "quýt n", "quýt ng", "quýt ngọt")) { app.edit(0, text); lab.pass(100); lab.drain() }
        assertEquals(1, calls.size)
        assertEquals(stale("quyt"), shown())
        assertEquals(Wait.Settling, lab.line().wait)
        lab.idle()
        assertEquals(listOf("quyt", "quýt ngọt"), calls)
        assertEquals(fresh("quýt ngọt"), shown())
    }

    @Test fun translationEditedByHandIsKept() {
        app.begin("a", ViEn); app.finish(0, "một"); app.stop(); app.ended()
        app.editTranslation(0, "one, by hand")
        lab.idle()
        app.second(0, "một hai"); lab.idle()
        assertEquals("một", lab.line().text)
        assertEquals(Visible("one, by hand", Author.Person, false), lab.line().translation)
        app.edit(0, "một hai ba"); lab.idle()
        assertEquals(fresh("một hai ba"), shown())
        assertTrue("the hand-made one is still there", lab.line().readings.any { it.target?.text == "one, by hand" })
    }
}
