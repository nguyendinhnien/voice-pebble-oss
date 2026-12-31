package vn.voicepebble.bench

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import vn.voicepebble.bench.core.Course
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Packs
import vn.voicepebble.bench.core.Plans
import vn.voicepebble.bench.core.Preflight
import vn.voicepebble.bench.core.Report
import vn.voicepebble.bench.core.Run
import vn.voicepebble.bench.core.Selfcheck
import vn.voicepebble.bench.core.Tally
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Picks a plan, starts one run after another, each in its own process, and exports numbers. */
class MainActivity : Activity() {
    private val files by lazy { Files(this) }
    private val disk = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var table: TextView
    private val directions = LinkedHashMap<Direction, CheckBox>()
    private lateinit var own: CheckBox
    private val handler by lazy { Handler(mainLooper) }

    private var batch = ""
    private var course = Course(emptyList()).apply { stop() }
    private var asked: String? = null
    private var pause: Runnable? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        fun text(size: Float) = TextView(this).apply { textSize = size; setTextIsSelectable(true); setPadding(0, 8, 0, 8); box.addView(this) }
        fun button(name: String, action: () -> Unit) = box.addView(Button(this).apply { text = name; isAllCaps = false; setOnClickListener { action() } })
        text(15f).text = head()
        for (d in Direction.entries) directions[d] = CheckBox(this).apply { text = if (d == Direction.ViEn) "Việt → Anh" else "Anh → Việt"; isChecked = true; box.addView(this) }
        own = CheckBox(this).apply { text = "Dùng gói mẫu đã nhập. Chỉ có số đo, không ghi chữ."; isEnabled = files.imported.exists(); box.addView(this) }
        for ((name, runs) in Plans.all) button("$name · ${runs.size} lượt") { begin(name, runs) }
        button("Dừng sau lượt này") { course.stop(); pause?.let(handler::removeCallbacks); pause = null; over() }
        button("Nạp thử bốn phần, không đo") { begin("", emptyList()) }
        button("Kiểm SQLite trên máy") { check() }
        button("Nhập gói mẫu") { pick(Intent.ACTION_OPEN_DOCUMENT, "application/zip", null, IMPORT) }
        button("Xuất số đo") { pick(Intent.ACTION_CREATE_DOCUMENT, "application/json", "vp-bench-${files.build.getString("variant")}-${files.build.getString("commit").take(7)}.json", EXPORT) }
        button("Xuất chữ và bản dịch") { pick(Intent.ACTION_CREATE_DOCUMENT, "application/json", "vp-bench-words-${files.build.getString("variant")}-${files.build.getString("commit").take(7)}.json", WORDS) }
        button("Xoá số đo và chữ") { if (!course.busy) disk.execute { files.results.deleteRecursively(); show() } }
        status = text(16f)
        table = text(12f)
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(box) })
        show()
    }

    private fun head(): String = files.build.let {
        "Engine ${it.getString("engine")}${if (it.getBoolean("real")) "" else ". KHÔNG phải bằng chứng về dịch"}\nCommit ${it.getString("commit").take(12)}\nKhông mic. Không mạng. Chỉ phát mẫu trong app."
    }

    private fun tell(what: String) = runOnUiThread { status.text = what }

    // Runs

    private fun begin(name: String, runs: List<Run>) {
        if (course.busy) return
        batch = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val folder = File(files.results, batch).apply { mkdirs() }
        course = Course(runs.filter { directions[it.arm.direction]!!.isChecked }, name) { Tally.note(folder, it) }
        // First everything is loaded once. The runs begin in ended(), if all of it worked.
        tell("Nạp thử bốn phần trước khi đo")
        asked = "$batch/load.check"
        startActivityForResult(Intent(this, CheckActivity::class.java).putExtra(TrialActivity.CHECK, true).putExtra(TrialActivity.OUT, asked), TRIAL)
    }

    private fun advance() {
        pause = null
        val run = course.run ?: return over()
        asked = "$batch/${Tally.file(course.over)}"
        tell("Lượt ${course.over + 1}/${course.runs.size}: ${run.arm.code}")
        File(files.results, "$asked.before").writeText(conditions().toString())
        startActivityForResult(Intent(this, TrialActivity::class.java).putExtra(TrialActivity.RUN, run.json().toString())
            .putExtra(TrialActivity.OUT, asked).putExtra(TrialActivity.OWN, own.isChecked), TRIAL)
    }

    @Deprecated("The replacement needs AndroidX")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data
        when {
            request == TRIAL -> ended()
            result != RESULT_OK || uri == null -> Unit
            request == IMPORT -> import(uri)
            request == EXPORT -> export(uri)
            request == WORDS -> words(uri)
        }
    }

    /** The run is over. Without a file its result is missing, and that is a result too. Why it is missing only an exit record can say, see [plans]. */
    private fun ended() {
        val name = asked ?: return
        asked = null
        val out = File(files.results, name)
        if (name.endsWith(".check")) return checked(out)
        val run = course.run
        if (!out.exists() && run != null) out.writeText(JSONObject().put("run", run.json()).put("valid", false)
            .put("problems", JSONArray(listOf(Tally.MISSING))).put("exit", Tally.UNKNOWN).toString())
        course.ran()
        if (course.state == Course.State.Stopped) return over()
        show()
        cool(if (course.busy) run?.rest ?: 0 else 0)
    }

    /** The check before the plan is over, or it ended in one of the parts. The file has all parts that were tried. */
    private fun checked(out: File) {
        val report = runCatching { JSONObject(out.readText()) }.getOrElse { JSONObject() }
        if (!report.optBoolean("complete")) out.writeText(report.put("problems", JSONArray(listOf(Tally.MISSING))).put("exit", Tally.UNKNOWN).toString())
        course.checked(report)
        if (!course.busy) show() // Not beside the first run.
        val lines = Preflight.lines(report).joinToString("\n")
        when (course.state) {
            Course.State.Runs -> advance()
            Course.State.Stopped -> over()
            Course.State.Refused -> tell("KHÔNG ĐO. Nạp thử có phần lỗi, nên không lượt nào chạy.\n$lines")
            else -> tell("Nạp thử xong. Đây không phải số đo.\n$lines")
        }
    }

    private fun cool(seconds: Int) {
        if (seconds > 0) tell("Nghỉ nguội $seconds giây, rồi tới lượt ${course.over + 1}/${course.runs.size}")
        pause = Runnable { if (seconds > 0) cool(seconds - 1) else advance() }.also { handler.postDelayed(it, if (seconds > 0) 1000 else 0) }
    }

    /** Every process of this app that Android remembers. Which one belongs to a run is decided in [Tally.exit]. */
    private fun exits() = if (Build.VERSION.SDK_INT < 30) emptyList() else getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(packageName, 0, 0).map {
        JSONObject().put("pid", it.pid).put("atMs", it.timestamp).put("process", it.processName).put("reason", it.reason).put("status", it.status).put("pssKb", it.pss).put("rssKb", it.rss)
    }

    /** What became of each plan. Everything that tells it, on the screen or in the file, comes from here. */
    private fun plans(): List<JSONObject> { Tally.explain(files.results, exits()); return Tally.all(files.results) }

    /** The plan is over, whether it came to its end or not. */
    private fun over() {
        val mine = batch
        disk.execute { tell(plans().firstOrNull { it.getString("batch") == mine }?.let { Tally.text(it) + "\nHãy xuất số đo." } ?: "Đã dừng.") }
        show()
    }

    private fun conditions() = Health.phone(this)
        .put("loadedBefore", true) // By the check, so no run meets a cold file cache.
        .put("airplane", Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
        .put("autoBrightness", Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, -1))
        .put("brightness", Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1))
        .put("freeBytes", filesDir.usableSpace)

    // Files

    private fun pick(action: String, type: String, name: String?, code: Int) {
        if (course.busy) return
        startActivityForResult(Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(type).apply { if (name != null) putExtra(Intent.EXTRA_TITLE, name) }, code)
    }

    private fun import(uri: Uri) = disk.execute {
        tell(try {
            val pack = contentResolver.openInputStream(uri)!!.use { Packs.install(it, files.imported) }
            runOnUiThread { own.isEnabled = true; own.isChecked = true }
            "Đã nhập ${pack.clips.size} mẫu. SHA256 ${pack.digest}"
        } catch (e: Exception) { "Không nhập được gói: ${e.message}. Gói cũ giữ nguyên." })
    }

    private fun reports() = files.results.walkTopDown().filter { it.name.endsWith(".json") }.sortedBy { it.path }.mapNotNull { file ->
        runCatching {
            JSONObject(file.readText()).put("file", file.relativeTo(files.results).path)
                .put("before", Tally.read(File(file.path + ".before")) ?: JSONObject.NULL).put("began", Tally.read(File(file.path + ".began")) ?: JSONObject.NULL)
        }.getOrNull()
    }.toList()

    private fun export(uri: Uri) = disk.execute {
        tell(try {
            val plans = plans()
            val all = reports()
            val phone = JSONObject().put("model", Build.MODEL).put("device", Build.DEVICE).put("soc", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "Chưa rõ")
                .put("sdk", Build.VERSION.SDK_INT).put("build", Build.DISPLAY).put("ramBytes", ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem)
                .put("refreshHz", @Suppress("DEPRECATION") windowManager.defaultDisplay.refreshRate.toDouble())
            val result = JSONObject().put("format", 1).put("build", files.build).put("phone", phone).put("sizes", files.sizes()).put("plans", JSONArray(plans)).put("summary", Report.summary(all, Tally.measures(plans))).put("runs", JSONArray(all))
                .put("checks", JSONArray(files.results.walkTopDown().filter { it.name.endsWith(".check") }.sortedBy { it.path }.mapNotNull { file -> runCatching { JSONObject(file.readText()).put("file", file.relativeTo(files.results).path).put("began", Tally.read(File(file.path + ".began")) ?: JSONObject.NULL) }.getOrNull() }.toList()))
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(result.toString(1).toByteArray()) }
            "Đã xuất tệp của ${all.size} lượt, ${plans.sumOf { it.getInt("valid") }} lượt hợp lệ. Tệp chỉ có số, khoá mẫu và lớp."
        } catch (e: Exception) { "Không xuất được: ${e.javaClass.simpleName}" })
    }

    /** Only what was recognized and translated from the recordings and sentences inside the APK. */
    private fun words(uri: Uri) = disk.execute {
        tell(try {
            val all = files.results.walkTopDown().filter { it.name.endsWith(".words") }.sortedBy { it.path }
                .map { JSONObject(it.readText()).put("file", it.relativeTo(files.results).path) }.toList()
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(JSONObject().put("format", 1).put("build", files.build).put("runs", JSONArray(all)).toString(1).toByteArray()) }
            "Đã xuất chữ của ${all.size} lượt. Chỉ từ mẫu có sẵn trong app."
        } catch (e: Exception) { "Không xuất được: ${e.javaClass.simpleName}" })
    }

    private fun show() = disk.execute {
        val plans = plans()
        val sum = Report.summary(reports(), Tally.measures(plans))
        val text = (plans.map { "${it.getString("batch")}\n${Tally.text(it)}" } + (0 until sum.length()).map { at -> sum.getJSONObject(at).let { row -> row.keys().asSequence().joinToString("\n") { "$it: ${row.get(it)}" } } }).joinToString("\n\n")
        runOnUiThread { table.text = text }
    }

    private fun check() = disk.execute {
        val file = File(noBackupFilesDir, "selfcheck.db")
        val all = listOf("", "-journal", "-wal", "-shm").map { File(file.path + it) }
        fun delete() = all.forEach { it.delete() }
        delete()
        val results = Selfcheck({ all.filter { it.exists() }.map { it.readBytes() } }) { AndroidDb(file).let { db -> db to { db.close() } } }.run()
        val version = AndroidDb(file).use { db -> db.rows("SELECT sqlite_version()") { it.text(0) }.single() }
        delete()
        tell("SQLite $version trên máy này\n" + results.entries.joinToString("\n") { "${if (it.value) "ĐẠT" else "TRƯỢT"} · ${it.key}" })
    }

    override fun onDestroy() { super.onDestroy(); disk.shutdown() }

    private companion object { const val TRIAL = 1; const val IMPORT = 2; const val EXPORT = 3; const val WORDS = 4 }
}
