package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A simulation on the host of the order in which the bench opens activities and in which their processes end. It is not Android and shows
 * nothing about a phone. It knows two rules: an activity opens in the process with the name from the manifest if that one still lives, and
 * whatever is open in a process ends with it. From the app it takes the manifest, the names that the main screen starts, [Course] and the rests.
 */
class ProcessOrderTest {
    private val app = File(System.getProperty("repo"), "bench/app/src/main")
    private val processes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(app, "AndroidManifest.xml")).getElementsByTagName("activity")
        .let { all -> List(all.length) { all.item(it).attributes } }.associate { it.getNamedItem("android:name").nodeValue.substringAfterLast('.') to it.getNamedItem("android:process")?.nodeValue }
    private val screen = File(app, "kotlin/vn/voicepebble/bench/MainActivity.kt").readText()
    private fun process(extra: String) = processes[Regex("""Intent\(this, (\w+)::class\.java\)\.putExtra\(TrialActivity\.$extra,""").findAll(screen).single().groupValues[1]]!!

    /** [late]: from the result of an activity to the end of its process, in milliseconds. */
    private class Host(val late: Long) {
        var now = 0L
        private val ends = HashMap<String, Long>()
        /** Null: it ran to its end in a new process. Otherwise what went wrong. */
        fun open(process: String, takes: Long): String? {
            val end = ends[process]?.takeIf { it > now }
            if (end != null && end <= now + takes) { now = end; return "killed" }
            now += takes
            ends[process] = if (late == NEVER) NEVER else now + late
            return if (end != null) "not a new process" else null
        }
    }

    /** What went wrong with the runs of a plan, by their place in it. */
    private fun simulate(runs: List<Run>, late: Long): Map<Int, String> {
        val host = Host(late)
        val wrong = LinkedHashMap<Int, String>()
        val course = Course(runs)
        assertEquals(null, host.open(process("CHECK"), 9_000))
        course.checked(JSONObject().put("complete", true).put("parts", JSONArray(Preflight.Part.entries.map { JSONObject().put("part", it.code).put("ok", true) })))
        while (true) {
            val run = course.run ?: return wrong
            host.open(process("RUN"), 12_000)?.let { wrong[course.over] = it }
            course.ran()
            host.now += run.rest * 1000L
        }
    }

    /** 677 to 783 ms were seen on the Moto. The others are made up: longer than any rest, and a process that never ends. */
    @Test fun inTheSimulationALateEndOfTheCheckDoesNotReachTheFirstRun() {
        for ((name, runs) in Plans.all) for (late in listOf(677L, 783L, 12_000L, 600_000L, NEVER))
            assertEquals("$name, the check ends $late ms after its result", null, simulate(runs, late)[0])
    }

    /** Between two runs nothing but the rest helps, the shortest is 5 s. That has been enough so far, and this shows where it would stop. */
    @Test fun inTheSimulationTheRestIsAllThatIsBetweenTwoRuns() {
        for ((name, runs) in Plans.all) for (late in listOf(677L, 783L, 4_999L)) assertEquals("$name, $late ms", emptyMap<Int, String>(), simulate(runs, late).filterKeys { it > 0 })
        assertEquals("a cold run after a cold run", "killed", simulate(Plans.screening, 5_001)[1])
        assertEquals("the other plan with short rests has 60 s", emptyMap<Int, String>(), simulate(Plans.trial, 59_999).filterKeys { it > 0 })
    }

    private companion object { const val NEVER = Long.MAX_VALUE }
}
