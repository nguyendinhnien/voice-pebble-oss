package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** For tests of everything else in the summary: every run counts. The app has no such short way, it must say what it knows. */
internal fun Report.summary(reports: List<JSONObject>): JSONArray = summary(reports) { true }

/** The target is a result, so only runs whose times may count can meet or miss it. */
class SummaryTest {
    private val results: File = Files.createTempDirectory("summary").toFile()
    @After fun clear() { results.deleteRecursively() }

    private val texts = Plans.trial.indexOfFirst { it.arm == Arm(Direction.EnVi, Mode.Texts) }

    /** One finished batch with [n] translated texts from English in it, each on the screen after [ms]. */
    private fun batch(name: String, plan: String, plugged: Any? = false, n: Int = 50, ms: Long = 200, valid: Boolean = true) {
        val folder = File(results, name).apply { mkdirs() }
        Course(Plans.trial, plan) { Tally.note(folder, it) }.apply {
            checked(JSONObject().put("complete", true).put("parts", JSONArray(Preflight.Part.entries.map { JSONObject().put("part", it.code).put("ok", true) })))
            repeat(runs.size) { ran() }
        }
        val rows = List(n) { JSONObject().put("segment", it).put("clip", "en-vi.a$it").put("fate", "Shown").put("asrCommit", 0).put("started", 10).put("finished", ms * 900).put("applied", ms * 900).put("frame", ms * 1000) }
        File(folder, Tally.file(texts)).writeText(JSONObject().put("run", Plans.trial[texts].json()).put("valid", valid).put("problems", JSONArray(if (valid) emptyList() else listOf("storage")))
            .put("segments", JSONArray(rows)).put("phoneAfter", JSONObject().put("plugged", plugged)).toString())
        File(folder, Tally.file(texts) + ".before").writeText(JSONObject().put("plugged", plugged).put("airplane", true).put("autoBrightness", 0).toString())
    }

    /** As the main screen does it: the files, what [Tally] says of them, and both into the summary. */
    private fun summary(): JSONObject {
        val reports = results.walkTopDown().filter { it.name.endsWith(".json") }.sortedBy { it.path }.map { JSONObject(it.readText()).put("file", it.relativeTo(results).path) }.toList()
        val sum = Report.summary(reports, Tally.measures(Tally.all(results))).getJSONObject(0)
        // Whatever is said about the target, every other line is that of the same runs without a doubt.
        val plain = Report.summary(reports) { true }.getJSONObject(0)
        for (key in plain.keys()) if ("target" !in (key as String)) assertEquals(key, plain.get(key).toString(), sum.get(key).toString())
        assertEquals(plain.length(), sum.length())
        return sum
    }
    private fun JSONObject.target() = listOf("engine", "screen").map { getString("$it: target 1500 ms") }
    private fun both(what: String) = listOf(what, what)

    /** On d1c9f3d: "đạt", right below "Kế hoạch này không phải số đo". */
    @Test fun twoTriesWithACableAreNoResult() {
        batch("1", "Thử app", plugged = true)
        assertEquals("said before the number of samples", both("không xét, 1/1 lượt không đủ điều kiện đo"), summary().target())
        batch("2", "Thử app", plugged = true)
        val sum = summary()
        assertEquals(listOf(2, 0, 100, 0), listOf("runs", "left out", "screen: n", "screen: missing").map { sum.get(it) })
        assertEquals(both("không xét, 2/2 lượt không đủ điều kiện đo"), sum.target())
        assertEquals("the numbers stay", "200 / 200 ms, n = 100", sum.getString("screen: p50 / p95"))
    }

    @Test fun aTryIsNoResultWithoutACableEither() {
        batch("1", "Thử app"); batch("2", "Thử app")
        assertEquals(both("không xét, 2/2 lượt không đủ điều kiện đo"), summary().target())
    }

    @Test fun oneRunThatMayNotCountIsEnough() {
        batch("1", "Đo nhanh"); batch("2", "Đo nhanh", plugged = true); batch("3", "Đo nhanh")
        assertEquals(both("không xét, 1/3 lượt không đủ điều kiện đo"), summary().target())
        batch("3", "Đo nhanh", plugged = JSONObject.NULL)
        assertEquals("not known is counted apart", both("không xét, 1/3 lượt không đủ điều kiện đo, chưa rõ 1 lượt"), summary().target())
        batch("2", "Đo nhanh")
        assertEquals("and is no yes", both("không xét, 0/3 lượt không đủ điều kiện đo, chưa rõ 1 lượt"), summary().target())
        File(results, "3").deleteRecursively(); batch("4", "Đo nhanh", plugged = true, valid = false)
        assertEquals("a run that is left out has no say", listOf(3, 1) to both("đạt"), summary().let { listOf(it.get("runs"), it.get("left out")) to it.target() })
    }

    @Test fun runsThatAllMayCountAreJudgedAsBefore() {
        batch("1", "Đo nhanh"); assertEquals("50 are too few", both("Chưa đủ mẫu"), summary().target())
        batch("2", "Đo đủ"); assertEquals(both("đạt"), summary().target())
        batch("2", "Đo đủ", ms = 1600); assertEquals("the engine took 1440 ms", listOf("đạt", "không đạt"), summary().target())
        batch("1", "Đo nhanh", valid = false); batch("2", "Đo đủ", valid = false); assertEquals("nothing to judge", both("Chưa đủ mẫu"), summary().target())
    }

    /** Who does not find the answer must not take it for a yes. */
    @Test fun aRunThatNoPlanKnowsIsUnknown() {
        batch("1", "Đo nhanh"); batch("2", "Đo nhanh")
        val known = Tally.measures(Tally.all(results))
        val file = "1/${Tally.file(texts)}"
        assertEquals(listOf(true, null, null, null), listOf(file, Tally.file(texts), "3/${Tally.file(texts)}", "").map { known(JSONObject().put("file", it)) })
        assertEquals(null, known(JSONObject()))
        assertEquals("a run without a file has no answer but no", false, known(JSONObject().put("file", "1/000.json")))
        val report = Tally.read(File(results, file))!!
        assertEquals(both("không xét, 0/2 lượt không đủ điều kiện đo, chưa rõ 2 lượt"), Report.summary(listOf(report, report), known).getJSONObject(0).target())
    }
}
