package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * What became of a plan. The screen and the exported file both get it from [of], so they cannot tell different numbers. Every run of
 * the plan is in it, also one that left no file, or a file that nobody can read.
 *
 * It answers two questions and never mixes them. `valid`: the run did all it had to do, as its report says. `measures`: its times may
 * count, because the phone was in the state that PLAN.md asks for in sections 1 and 5. The second answer only uses what the app wrote
 * down. Where nothing is written down it is "Chưa rõ", never yes.
 */
object Tally {
    const val UNKNOWN = "Chưa rõ"
    /** All that is known when there is no result. That a process died is only said next to a record of its end, see [exit]. */
    const val MISSING = "thiếu kết quả"
    private const val PLAN = "plan"
    private val WORDS = mapOf("process died" to "$MISSING, app cũ ghi \"process died\" mà không có bằng chứng", "not in front" to "app không ở trước")
    private val NAME = Regex("""(\d{3})\.json(\.before)?""")

    /** [broken]: what the screen says if it was not so. [known]: what it says if nobody knows. */
    private enum class Need(val key: String, val broken: String, val known: String) {
        Unplugged("unplugged", "máy cắm sạc", "rút sạc"), Airplane("airplane", "không ở chế độ máy bay", "chế độ máy bay"),
        Brightness("fixedBrightness", "độ sáng tự động", "độ sáng cố định"),
        // One mark for both: Android also pauses the activity when the screen goes off.
        Front("inFront", "app không ở trước hoặc màn hình tắt", "app ở trước, màn hình bật"),
    }

    fun file(at: Int) = "%03d.json".format(Locale.ROOT, at)

    /** Null if there is no such file or if it is damaged. */
    fun read(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()

    /** Leaves the list of runs and the state of the plan next to its files. Only so a run without a file can be missed later. */
    fun note(folder: File, course: Course) {
        if (course.runs.isNotEmpty()) File(folder, PLAN).writeText(JSONObject().put("plan", course.name).put("state", course.state.name)
            .put("runs", JSONArray(course.runs.map { it.json() })).toString())
    }

    /** Every plan that still has files, the oldest first. A check alone is no plan. */
    fun all(results: File): List<JSONObject> = results.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.map(::of).filter { it.getJSONArray("runs").length() > 0 }

    fun of(folder: File): JSONObject {
        val plan = read(File(folder, PLAN))
        val listed = plan?.optJSONArray("runs")
        // Without the list only the files are known, and nobody can say how many are missing after the last one.
        val count = listed?.length() ?: folder.list().orEmpty().mapNotNull { NAME.matchEntire(it)?.groupValues?.get(1)?.toInt() }.maxOrNull()?.plus(1) ?: 0
        val state = plan?.optString("state")?.let { name -> Course.State.entries.firstOrNull { it.name == name } }
        val name = plan?.optString("plan")
        val runs = List(count) { run(folder, it, listed?.optJSONObject(it), state, Plans.measures(name)) }
        return JSONObject().put("batch", folder.name).put("plan", name ?: UNKNOWN).put("state", state?.name ?: UNKNOWN).put("planned", listed?.length() ?: UNKNOWN)
            .put("opened", runs.count { it.getBoolean("opened") }).put("valid", runs.count { it.getBoolean("valid") })
            .put("measures", runs.count { it.get("measures") == true }).put("measuresUnknown", runs.count { it.get("measures") == UNKNOWN })
            .put("planMeasures", Plans.measures(name) ?: UNKNOWN).put("runs", JSONArray(runs))
    }

    /** The second answer of [of] for the report of a run, found by its `file`. Null: unknown, also for a file that is in none of [plans]. */
    fun measures(plans: List<JSONObject>): (JSONObject) -> Boolean? {
        val known = plans.flatMap { plan -> plan.getJSONArray("runs").let { all -> List(all.length()) { all.getJSONObject(it) } }.map { "${plan.getString("batch")}/${it.getString("file")}" to it.get("measures") as? Boolean } }.toMap()
        return { known[it.optString("file")] }
    }

    private fun run(folder: File, at: Int, planned: JSONObject?, state: Course.State?, plan: Boolean?): JSONObject {
        val file = File(folder, file(at))
        val early = File(file.path + ".before")
        val report = read(file)
        val valid = report?.optBoolean("valid") == true
        val opened = file.exists() || early.exists()
        val problems = report?.optJSONArray("problems")?.let { all -> List(all.length()) { all.getString(it) } }
        val because = when {
            valid -> emptyList()
            report != null -> problems.orEmpty().ifEmpty { listOf("tệp kết quả không ghi lý do") }
            file.exists() -> listOf("tệp kết quả hỏng, không đọc được")
            opened -> listOf(MISSING)
            state == Course.State.Stopped -> listOf("chưa chạy, kế hoạch bị hủy")
            state == Course.State.Refused -> listOf("chưa chạy, nạp thử không đạt")
            state == Course.State.Check || state == Course.State.Runs -> listOf("chưa chạy")
            else -> listOf("$MISSING, không thấy dấu lượt này đã mở")
        }
        val needs = needs(report, read(early), problems)
        val arm = (planned ?: report?.optJSONObject("run"))?.let { runCatching { Run.of(it).arm.code }.getOrNull() }
        return JSONObject().put("run", at + 1).put("file", file(at)).put("arm", arm ?: UNKNOWN).put("opened", opened).put("valid", valid).put("because", JSONArray(because))
            // A record without a process ID is from a time when any run could get the record of another one.
            .apply { if (report?.has("exit") == true || (opened && !file.exists())) put("exit", report?.optJSONObject("exit")?.takeIf { it.has("pid") } ?: UNKNOWN) }
            .put("measures", if (!valid || plan == false || false in needs.values) false else if (plan == null || null in needs.values) UNKNOWN else true)
            .put("needs", JSONObject(needs.entries.associate { it.key.key to (it.value ?: UNKNOWN) }))
    }

    /** Null: nobody wrote it down. */
    private fun needs(report: JSONObject?, before: JSONObject?, problems: List<String>?): Map<Need, Boolean?> {
        val after = report?.optJSONObject("phoneAfter")
        val during = report?.optJSONObject("health")?.optJSONArray("phone")?.let { all -> List(all.length()) { all.optJSONObject(it) } }.orEmpty()
        // Before and after are always asked for, in between only in long runs. One look with a cable is enough.
        val cable = (during + before + after).map { it?.opt("plugged") as? Boolean }
        return mapOf(
            Need.Unplugged to if (true in cable) false else if (null in cable) null else true,
            Need.Airplane to before?.opt("airplane") as? Boolean,
            Need.Brightness to before?.let { when (it.optInt("autoBrightness", -1)) { 0 -> true; 1 -> false; else -> null } },
            // The run says when it was paused. That it says nothing only counts if it lived to its end.
            Need.Front to if (problems == null) null else if ("not in front" in problems) false else if (after == null) null else true,
        )
    }

    /** Made from the result alone. */
    fun text(result: JSONObject): String {
        val runs = result.getJSONArray("runs").let { all -> List(all.length()) { all.getJSONObject(it) } }
        val name = result.getString("plan")
        val planned = result.get("planned")
        val lines = ArrayList<String>()
        lines += when (result.getString("state")) {
            Course.State.Done.name -> "Xong $name."
            Course.State.Stopped.name -> "ĐÃ HỦY $name sau ${result.get("opened")}/$planned lượt."
            Course.State.Refused.name -> "KHÔNG ĐO $name. Nạp thử không đạt."
            UNKNOWN -> "Chưa rõ kế hoạch, chỉ thấy tệp của ${result.get("opened")} lượt."
            else -> "$name chưa xong, đã mở ${result.get("opened")}/$planned lượt."
        }
        lines += "Hợp lệ: ${result.get("valid")}/${if (planned == UNKNOWN) "chưa rõ" else planned} lượt."
        fun which(some: List<JSONObject>) = "Lượt " + ranges(some.map { it.getInt("run") }) + if (some.size == 1) " (${some[0].getString("arm")})" else ""
        for ((why, some) in runs.filter { !it.getBoolean("valid") }.groupBy { run ->
            val because = run.getJSONArray("because").let { all -> List(all.length()) { all.getString(it) } }.joinToString("; ") { WORDS[it] ?: it }
            because + when (val exit = run.opt("exit")) { null -> ""; is JSONObject -> ". Tiến trình kết thúc: lý do ${exit.opt("reason")}, mã ${exit.opt("status")}"; else -> ". Tiến trình kết thúc: $exit" }
        }) lines += "${which(some)}: $why."
        val open = result.getInt("measuresUnknown")
        lines += "Đủ điều kiện đo: ${result.get("measures")} lượt" + (if (open > 0) ", chưa rõ $open lượt." else ".")
        if (result.get("planMeasures") == false) lines += "Kế hoạch này không phải số đo."
        for (need in Need.entries) for ((value, label) in listOf<Pair<Any, String>>(false to need.broken, UNKNOWN to "chưa rõ ${need.known}")) {
            val some = runs.filter { it.getBoolean("valid") && it.getJSONObject("needs").get(need.key) == value }
            if (some.isNotEmpty()) lines += "${which(some)}: $label."
        }
        return lines.joinToString("\n")
    }

    /** 1, 2, 3, 7 is "1–3, 7". */
    private fun ranges(numbers: List<Int>) = numbers.withIndex().groupBy { it.value - it.index }.values.joinToString(", ") { part ->
        part.first().value.let { from -> part.last().value.let { to -> if (from == to) "$from" else "$from–$to" } }
    }

    // The end of a process

    /** The record of the process with the ID that the run left when it opened, and only if that process ended later. Otherwise nobody knows. */
    fun exit(began: JSONObject?, records: List<JSONObject>): JSONObject? {
        val pid = began?.opt("pid") as? Int ?: return null
        val from = began.optLong("wallMs", Long.MAX_VALUE)
        return records.filter { it.optInt("pid") == pid && it.optLong("atMs") > from }.minByOrNull { it.getLong("atMs") }
    }

    /**
     * Puts the exit records into the files of runs and checks without a result. Android writes a record on its own time, perhaps after the main
     * screen heard of the end, and adds to it later. So this is done again each time before the files are read.
     */
    fun explain(results: File, records: List<JSONObject>) {
        for (file in results.walkTopDown().filter { it.name.endsWith(".json") || it.name.endsWith(".check") }) {
            val report = read(file)?.takeIf { it.has("exit") } ?: continue
            val exit = exit(read(File(file.path + ".began")), records) ?: continue
            if (exit.toString() != report.get("exit").toString()) file.writeText(report.put("exit", exit).toString())
        }
    }
}
