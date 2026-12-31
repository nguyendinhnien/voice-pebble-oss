package vn.voicepebble.bench.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What the bench says about a plan, on the screen and in the file. */
class TallyTest {
    private val results: File = Files.createTempDirectory("outcome").toFile()
    private val folder = File(results, "20261231-104021").apply { mkdirs() }
    @After fun clear() { results.deleteRecursively() }

    private fun plan(name: String, runs: List<Run> = Plans.all[name]!!, state: Course.State = Course.State.Done, ran: Int = runs.size) = Course(runs, name) { Tally.note(folder, it) }.apply {
        if (state == Course.State.Check) return@apply
        checked(JSONObject().put("complete", true).put("parts", JSONArray(Preflight.Part.entries.map { JSONObject().put("part", it.code).put("ok", state != Course.State.Refused) })))
        repeat(ran) { ran() }
        if (state == Course.State.Stopped) stop()
        assertEquals(state, this.state)
    }
    private fun phone(plugged: Any? = false) = JSONObject().put("plugged", plugged)
    private fun before(plugged: Any? = false, airplane: Any? = true, light: Int = 0) = phone(plugged).put("airplane", airplane).put("autoBrightness", light)
    private fun report(valid: Boolean = true, vararg problems: String) = JSONObject().put("valid", valid).put("problems", JSONArray(problems.toList())).put("phoneAfter", phone())
    private fun leave(at: Int, report: Any? = report(), before: Any? = before()) {
        if (report != null) File(folder, Tally.file(at)).writeText(report.toString())
        if (before != null) File(folder, "${Tally.file(at)}.before").writeText(before.toString())
    }
    /** Six good runs of a plan whose times may count. */
    private fun six(name: String = "Đo nhanh") = plan(name, Plans.trial).also { repeat(6) { leave(it) } }

    /** The numbers of the file, after a look at the screen: every number there must be the same. */
    private fun told(planned: Any, valid: Int, measures: Int, vararg says: String): List<JSONObject> {
        val result = Tally.of(folder)
        val exported = JSONObject(JSONObject().put("plans", JSONArray(Tally.all(results))).toString()).getJSONArray("plans").getJSONObject(0)
        val text = Tally.text(result)
        assertEquals("the file and the screen", text, Tally.text(exported))
        assertEquals(says.joinToString("\n"), text)
        assertEquals(listOf(planned, valid, measures), listOf("planned", "valid", "measures").map { exported.get(it) })
        assertTrue(text, "Hợp lệ: $valid/${if (planned == Tally.UNKNOWN) "chưa rõ" else planned} lượt." in text && "Đủ điều kiện đo: $measures lượt" in text)
        val runs = exported.getJSONArray("runs").let { all -> List(all.length()) { all.getJSONObject(it) } }
        assertEquals("counted once more", valid to measures, runs.count { it.getBoolean("valid") } to runs.count { it.get("measures") == true })
        assertTrue("a reason for each that is not valid", runs.all { it.getBoolean("valid") == (it.getJSONArray("because").length() == 0) })
        return runs
    }

    /** What the phone left on 31/12/2026, only the fields that count. The app at 39983d6 said "Xong 6 lượt". Its records had no process ID. */
    private fun moto() = javaClass.getResourceAsStream("/moto-39983d6.jsonl")!!.bufferedReader().readLines().map(::JSONObject).forEach {
        val file = File(results, it.getString("file"))
        File(file.path + ".before").writeText(it.remove("before").toString())
        file.writeText(it.toString())
    }

    @Test fun fiveOfSixOnTheMoto() {
        plan("Thử app"); moto()
        val runs = told(6, 5, 0, "Xong Thử app.", "Hợp lệ: 5/6 lượt.", "Lượt 1 (vi-en/loi-chuan): thiếu kết quả, app cũ ghi \"process died\" mà không có bằng chứng. Tiến trình kết thúc: Chưa rõ.",
            "Đủ điều kiện đo: 0 lượt.", "Kế hoạch này không phải số đo.", "Lượt 2–6: máy cắm sạc.")
        assertEquals("what that app wrote stays as it was", listOf("process died"), runs[0].getJSONArray("because").let { all -> List(all.length()) { all.getString(it) } })
        assertEquals("a record of nobody knows which process", Tally.UNKNOWN, runs[0].get("exit"))
    }

    /** That app left no list of runs. Then nobody knows how many there should have been. */
    @Test fun withoutTheListThePlanIsUnknown() {
        moto()
        told(Tally.UNKNOWN, 5, 0, "Chưa rõ kế hoạch, chỉ thấy tệp của 6 lượt.", "Hợp lệ: 5/chưa rõ lượt.",
            "Lượt 1 (vi-en/loi-chuan): thiếu kết quả, app cũ ghi \"process died\" mà không có bằng chứng. Tiến trình kết thúc: Chưa rõ.", "Đủ điều kiện đo: 0 lượt.", "Lượt 2–6: máy cắm sạc.")
        File(folder, "plan").writeText("{\"plan\":\"Thử app\",\"ru")
        assertEquals("a broken list is no list", Tally.UNKNOWN, Tally.of(folder).get("planned"))
        six(); File(folder, "plan").delete()
        told(Tally.UNKNOWN, 6, 0, "Chưa rõ kế hoạch, chỉ thấy tệp của 6 lượt.", "Hợp lệ: 6/chưa rõ lượt.", "Đủ điều kiện đo: 0 lượt, chưa rõ 6 lượt.")
    }

    @Test fun sixOfSix() {
        six()
        told(6, 6, 6, "Xong Đo nhanh.", "Hợp lệ: 6/6 lượt.", "Đủ điều kiện đo: 6 lượt.")
        six("Thử app")
        told(6, 6, 0, "Xong Thử app.", "Hợp lệ: 6/6 lượt.", "Đủ điều kiện đo: 0 lượt.", "Kế hoạch này không phải số đo.")
    }

    @Test fun aRunThatDiedEarly() {
        six(); leave(2, JSONObject().put("valid", false).put("problems", JSONArray(listOf(Tally.MISSING))).put("exit", JSONObject().put("pid", 7).put("reason", 2).put("status", 9)))
        told(6, 5, 5, "Xong Đo nhanh.", "Hợp lệ: 5/6 lượt.", "Lượt 3 (vi-en/dung-giua-cau): thiếu kết quả. Tiến trình kết thúc: lý do 2, mã 9.", "Đủ điều kiện đo: 5 lượt.")
    }

    @Test fun aFileThatIsNotThere() {
        six(); File(folder, "001.json").delete()
        for (at in 3..4) for (name in listOf("", ".before")) File(folder, Tally.file(at) + name).delete()
        told(6, 3, 3, "Xong Đo nhanh.", "Hợp lệ: 3/6 lượt.", "Lượt 2 (vi-en/cho-chot): thiếu kết quả. Tiến trình kết thúc: Chưa rõ.", "Lượt 4–5: thiếu kết quả, không thấy dấu lượt này đã mở.", "Đủ điều kiện đo: 3 lượt.")
    }

    @Test fun aFileNobodyCanRead() {
        six(); leave(5, report().toString().dropLast(9)); leave(0, "{}")
        told(6, 4, 4, "Xong Đo nhanh.", "Hợp lệ: 4/6 lượt.", "Lượt 1 (vi-en/loi-chuan): tệp kết quả không ghi lý do.", "Lượt 6 (en-vi/dung-giua-cau): tệp kết quả hỏng, không đọc được.", "Đủ điều kiện đo: 4 lượt.")
    }

    @Test fun cancelledInTheMiddle() {
        plan("Đo nhanh", state = Course.State.Stopped, ran = 3); repeat(3) { leave(it) }
        leave(1, report(false, "not in front", "asr load IOException"))
        told(20, 2, 2, "ĐÃ HỦY Đo nhanh sau 3/20 lượt.", "Hợp lệ: 2/20 lượt.", "Lượt 2 (vi-en/cho-chot): app không ở trước; asr load IOException.",
            "Lượt 4–20: chưa chạy, kế hoạch bị hủy.", "Đủ điều kiện đo: 2 lượt.")
    }

    @Test fun refusedAndNotOverYet() {
        plan("Thử app", state = Course.State.Refused, ran = 0)
        told(6, 0, 0, "KHÔNG ĐO Thử app. Nạp thử không đạt.", "Hợp lệ: 0/6 lượt.", "Lượt 1–6: chưa chạy, nạp thử không đạt.", "Đủ điều kiện đo: 0 lượt.", "Kế hoạch này không phải số đo.")
        plan("Đo nhanh", Plans.trial, Course.State.Runs, 1); leave(0); leave(1, null)
        told(6, 1, 1, "Đo nhanh chưa xong, đã mở 2/6 lượt.", "Hợp lệ: 1/6 lượt.", "Lượt 2 (vi-en/cho-chot): thiếu kết quả. Tiến trình kết thúc: Chưa rõ.", "Lượt 3–6: chưa chạy.", "Đủ điều kiện đo: 1 lượt.")
        plan("", emptyList())
        assertTrue(File(results, "check-only").mkdirs())
        assertEquals("a check alone is no plan", 1, Tally.all(results).size)
    }

    /** Whether a run did its work and whether its times may count are two questions, and no data is no yes. PLAN.md, lines 11 and 106. */
    @Test fun validIsNotYetAMeasurement() {
        fun sampled(vararg plugged: Boolean) = report().put("health", JSONObject().put("phone", JSONArray(plugged.map(::phone))))
        six(); leave(0, sampled(false, true, false)); leave(1, before = before(airplane = false)); leave(2, before = before(light = 1)); leave(3, sampled(false, false))
        leave(4, before = before(plugged = true)); leave(5, report().put("phoneAfter", phone(true)))
        told(6, 6, 1, "Xong Đo nhanh.", "Hợp lệ: 6/6 lượt.", "Đủ điều kiện đo: 1 lượt.", "Lượt 1, 5–6: máy cắm sạc.",
            "Lượt 2 (vi-en/cho-chot): không ở chế độ máy bay.", "Lượt 3 (vi-en/dung-giua-cau): độ sáng tự động.")
        six(); leave(0, before = null); File(folder, "000.json.before").delete(); leave(1, before = before(plugged = null)); leave(2, before = before(light = -1))
        leave(3, report().apply { remove("phoneAfter") }); leave(4, report().apply { remove("problems") }); leave(5, before = JSONObject())
        assertEquals(6, Tally.of(folder).get("measuresUnknown"))
        told(6, 6, 0, "Xong Đo nhanh.", "Hợp lệ: 6/6 lượt.", "Đủ điều kiện đo: 0 lượt, chưa rõ 6 lượt.", "Lượt 1–2, 4, 6: chưa rõ rút sạc.", "Lượt 1, 6: chưa rõ chế độ máy bay.",
            "Lượt 1, 3, 6: chưa rõ độ sáng cố định.", "Lượt 4–5: chưa rõ app ở trước, màn hình bật.")
    }

    // Which record of an ended process belongs to a run

    private fun record(pid: Int, at: Long) = JSONObject().put("pid", pid).put("atMs", at).put("process", "x:trial").put("reason", 2).put("status", 9)
    private fun began(pid: Int, at: Long) = JSONObject().put("pid", pid).put("wallMs", at)

    @Test fun anOldRecordIsNotTaken() {
        val records = listOf(record(12, 900), record(11, 800), record(10, 700)) // The newest first, as Android gives them.
        assertEquals(800L, Tally.exit(began(11, 750), records)!!.get("atMs"))
        assertNull("of another process, though it is the newest", Tally.exit(began(13, 100), records))
        assertNull("the same number, but it ended before this run opened", Tally.exit(began(11, 800), records))
        assertEquals("the number was used again later", 800L, Tally.exit(began(11, 750), listOf(record(11, 5000)) + records)!!.get("atMs"))
        assertNull(Tally.exit(began(11, 750), emptyList()))
    }

    @Test fun withoutAProcessIdNobodyKnows() {
        val records = listOf(record(0, 900), record(11, 800))
        for (began in listOf(null, JSONObject(), JSONObject().put("wallMs", 5), JSONObject().put("pid", 11), JSONObject().put("pid", JSONObject.NULL).put("wallMs", 5)))
            assertNull("$began", Tally.exit(began, records))
    }

    /** Android may write the record after the main screen heard of the end. */
    @Test fun theRecordMayComeLater() {
        val died = JSONObject().put("valid", false).put("problems", JSONArray(listOf(Tally.MISSING))).put("exit", Tally.UNKNOWN)
        six(); leave(0, died)
        File(folder, "000.json.began").writeText(began(6703, 1000).toString())
        File(folder, "load.check").writeText(JSONObject().put("exit", Tally.UNKNOWN).toString()); File(folder, "load.check.began").writeText(began(6600, 400).toString())
        val good = File(folder, "001.json").readText()
        fun exit(name: String = "000.json") = Tally.read(File(folder, name))!!.get("exit")
        Tally.explain(results, listOf(record(6600, 500), record(6703, 900)))
        assertEquals("not that of an earlier process", Tally.UNKNOWN to 6600, exit() to (exit("load.check") as JSONObject).get("pid"))
        assertTrue("thiếu kết quả. Tiến trình kết thúc: Chưa rõ." in Tally.text(Tally.of(folder)))
        Tally.explain(results, listOf(record(6703, 1783), record(6600, 500)))
        assertEquals(1783, (exit() as JSONObject).get("atMs"))
        Tally.explain(results, emptyList())
        assertEquals("Android forgets, the file does not", 1783, (exit() as JSONObject).get("atMs"))
        assertTrue("thiếu kết quả. Tiến trình kết thúc: lý do 2, mã 9." in Tally.text(Tally.of(folder)))
        assertEquals("a run that ended well is not touched", good, File(folder, "001.json").readText())
        assertFalse(File(folder, "001.json.began").exists())
    }
}
