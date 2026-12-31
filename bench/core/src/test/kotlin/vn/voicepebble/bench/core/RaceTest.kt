package vn.voicepebble.bench.core

import org.junit.Assert.*
import org.junit.Test
import vn.voicepebble.bench.core.Direction.*
import java.util.Random

internal class Choice(val personal: Boolean, val act: () -> Unit)

internal class World(val lab: Lab, val actors: List<List<() -> Unit>>, val person: List<() -> Unit> = emptyList(), val slowDisk: Boolean = true) {
    private val all = actors + listOf(person)
    private val at = IntArray(all.size)
    fun choices(): List<Choice> = buildList {
        for (i in all.indices) if (at[i] < all[i].size) add(Choice(i == actors.size) { all[i][at[i]++]() })
        if (!slowDisk) while (lab.disk.step()) Unit
        for (lane in listOf(lab.main, lab.worker, lab.disk)) if (lane.tasks.isNotEmpty()) add(Choice(false) { lane.step() })
        if (lab.hasAlarm) add(Choice(false) { lab.alarm() })
    }
}

/** One recording with random pauses, turns, passes and a person who gets in between. */
internal fun story(lab: Lab, random: Random): World {
    val app = lab.app
    app.begin("a", ViEn)
    val asr = ArrayList<() -> Unit>()
    val person = ArrayList<() -> Unit>()
    val segments = 5 + random.nextInt(14)
    for (s in 0 until segments) {
        repeat(random.nextInt(3)) { n -> asr += { lab.speak(s, "đoạn $s tạm $n") } }
        if (random.nextInt(8) == 0) asr += { app.turn(if (random.nextBoolean()) ViEn else EnVi) }
        if (random.nextInt(8) == 0) { asr += { app.pause() }; asr += { app.resume() } }
        asr += { app.finish(s, if (random.nextInt(9) == 0) "" else "đoạn $s chốt") }
    }
    asr += { app.stop() }
    asr += { app.microphoneClosed() }
    asr += { app.ended() }
    for (s in 0 until segments) if (random.nextInt(3) > 0) asr += { app.second(s, listOf("đoạn $s chốt", "đoạn $s hai", "")[random.nextInt(3)]) }
    asr += { app.passesOver() }
    repeat(random.nextInt(8)) {
        val s = random.nextInt(segments)
        val act: () -> Unit = when (random.nextInt(7)) {
            0 -> ({ app.touch(s, Caret(0, 1)) })
            1 -> ({ app.edit(s, "người sửa $s ${random.nextInt(3)}") })
            2 -> ({ app.use(s, Role.entries[random.nextInt(5)]) })
            3 -> ({ if (app.transcript?.line(s)?.text?.isNotBlank() == true) app.editTranslation(s, "dịch tay $s") })
            4 -> ({ app.look(s, Role.entries[random.nextInt(5)]) })
            5 -> ({ app.lookAway(); app.act(Act.entries[random.nextInt(Act.entries.size)]) })
            else -> ({ app.retry() })
        }
        person.add(act)
    }
    val failing = random.nextInt(4)
    lab.engines.obeysStop = random.nextBoolean()
    lab.engines.fail = { if (failing == 0 && random.nextInt(5) == 0) RuntimeException() else null }
    return World(lab, listOf(asr), person)
}

/** Every order of a small story, then many seeded orders of a long one. A failure prints the choices to replay. */
class RaceTest {
    /**
     * Depth-first over all choices, replaying from the start each time. Returns the number of complete orders.
     * Storage answers at once here, or the orders would be too many. The seeded stories vary it as well.
     */
    private fun everyOrder(limit: Int, make: () -> World, end: (World) -> Unit): Int {
        val path = ArrayList<IntArray>() // choice, number of choices
        var count = 0
        while (true) {
            val world = make()
            var depth = 0
            try {
                while (true) {
                    val options = world.choices()
                    if (options.isEmpty()) break
                    if (depth == path.size) path += intArrayOf(0, options.size)
                    options[path[depth++][0]].act()
                    world.lab.check()
                }
                end(world)
            } catch (e: Throwable) {
                throw AssertionError("order ${path.take(depth).map { it[0] }}: ${e.message}", e)
            }
            check(++count <= limit) { "more than $limit orders" }
            while (path.isNotEmpty() && path.last()[0] + 1 == path.last()[1]) path.removeAt(path.lastIndex)
            if (path.isEmpty()) return count
            path.last()[0]++
        }
    }

    private fun settled(lab: Lab) {
        val now = lab.app.transcript!!
        assertTrue(now.lines.none { it.wants })
        val stored = lab.vault.load(now.session)
        assertEquals("storage equals memory", now.lines.filter { it.closed }, stored.map { it.copy(unfinished = false) })
        assertTrue("and knows whether the end came", stored.all { it.unfinished == (now.rest == Rest.Working || now.rest == Rest.Failed) })
        assertTrue(lab.engines.live <= 1)
    }

    @Test fun finishSecondPassAndResultsInAnyOrder() {
        for (obeys in listOf(true, false)) {
            val orders = everyOrder(200_000, {
                val lab = Lab().apply { engines.obeysStop = obeys }
                lab.app.begin("a", ViEn); lab.speak(0, "một hai"); lab.app.stop()
                World(lab, listOf(
                    listOf({ lab.app.finish(0, "một ba") }, { lab.app.second(0, "một bốn") }, { lab.app.ended() }),
                ), slowDisk = false)
            }) {
                settled(it.lab)
                assertEquals("một bốn", it.lab.line().text)
                assertEquals(listOf("hai" to "ba", "ba" to "bốn"), it.lab.events.map { e -> e.parts.single().let { p -> p.before to p.after } })
            }
            println("finish and second pass, engine obeys stop=$obeys: $orders orders")
            assertTrue(orders > 100)
        }
    }

    @Test fun touchAndSecondPassInAnyOrder() {
        val seen = HashSet<String>()
        val orders = everyOrder(200_000, {
            val lab = Lab()
            lab.app.begin("a", ViEn); lab.speak(0, "một hai"); lab.app.stop(); lab.app.ended()
            World(lab, listOf(listOf({ lab.app.second(0, "một ba") })), listOf({ lab.app.edit(0, lab.line().text + " x") }), slowDisk = false)
        }) {
            settled(it.lab)
            val text = it.lab.line().text
            assertTrue(text, text == "một hai x" || text == "một ba x")
            assertEquals("một ba", it.lab.line().reading(Role.Second)!!.text)
            seen += text
        }
        println("edit against second pass: $orders orders")
        assertEquals("both orders were met", 2, seen.size)
    }

    @Test fun turningAndClosingInAnyOrder() {
        val orders = everyOrder(200_000, {
            val lab = Lab().apply { engines.obeysStop = false }
            lab.app.begin("a", ViEn); lab.speak(0, "xin chào")
            World(lab, listOf(listOf({ lab.app.turn(EnVi) }), listOf({ lab.app.finish(0, "xin chào") })), slowDisk = false)
        }) { settled(it.lab) }
        println("turn against final: $orders orders")
    }

    /** Once held, a text may only change through the person. */
    private fun guard(lab: Lab, choice: Choice) {
        val before = lab.app.transcript?.lines.orEmpty().filter { it.held }.associate { it.segment to (it.text to it.caret) }
        choice.act()
        if (!choice.personal) for ((segment, held) in before) {
            val line = lab.app.transcript?.line(segment) ?: continue
            assertEquals("machine changed a held segment", held, line.text to line.caret)
        }
    }

    @Test fun longStoriesInSeededOrders() {
        var calls = 0
        repeat(4000) { seed ->
            val random = Random(seed.toLong())
            val lab = Lab(Limits(finals = 1 + random.nextInt(4), partials = random.nextInt(4) > 0), caution = Caution(Ask.entries[seed % 4], Ask.entries[seed / 4 % 4], whole = seed / 16 % 2 == 1))
            val world = story(lab, random)
            try {
                while (true) {
                    val options = world.choices()
                    if (options.isEmpty()) break
                    guard(lab, options[random.nextInt(options.size)])
                    lab.check()
                }
                lab.engines.fail = { null }
                lab.app.retry(); lab.idle(); lab.check()
                settled(lab)
                calls += lab.engines.calls.size
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
        println("4000 seeded stories, $calls engine calls")
    }

    @Test fun processDeathAtAnyMoment() {
        var recovered = 0
        repeat(3000) { seed ->
            val random = Random(50_000L + seed)
            val lab = Lab(Limits(finals = 1 + random.nextInt(4)))
            val world = story(lab, random)
            lab.engines.fail = { null }
            var left = random.nextInt(120)
            while (left-- > 0) {
                val options = world.choices()
                if (options.isEmpty()) break
                options[random.nextInt(options.size)].act()
            }
            // The process is gone: memory, queues and timers with it. Only finished transactions remain.
            val stored = lab.vault.load("a")
            val done = stored.filter { !it.wants }.map { it.segment }
            val next = Lab(lab.limits, lab.vault)
            next.app.restore("a", ViEn, stored); next.check(); next.idle()
            try {
                assertEquals(stored.map { it.segment to it.text }, next.app.transcript!!.lines.map { it.segment to it.text })
                assertEquals("in order, once each, finished ones not again",
                    stored.filter { it.wants && it.tries < next.limits.tries }.map { it.text }, next.engines.calls.map { it.second })
                settled(next)
                assertTrue(done.all { next.line(it).translation != null || next.line(it).direction == null || next.line(it).text.isBlank() })
                recovered += next.engines.calls.size
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
        println("3000 process deaths, $recovered pending segments recovered")
        assertTrue(recovered > 1000)
    }
}
