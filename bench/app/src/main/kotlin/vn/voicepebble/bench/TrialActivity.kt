package vn.voicepebble.bench

import android.app.Activity
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import vn.voicepebble.bench.core.Direction
import vn.voicepebble.bench.core.Preflight
import vn.voicepebble.bench.core.Run
import java.io.File
import java.io.IOException

/**
 * Runs once in its own process and leaves a file with numbers, and one with words if the recordings are those of the APK.
 * The process ends with it.
 */
open class TrialActivity : Activity() {
    private var trial: Trial? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val out = File(filesDir, "results/" + intent.getStringExtra(OUT)!!)
        if (state != null || out.exists()) return finish() // Never repeats a run by itself.
        // Before anything can go wrong, so that the record of the end of a process can be matched with this run. See Tally.exit.
        write(File(out.path + ".began"), JSONObject().put("pid", Process.myPid()).put("wallMs", System.currentTimeMillis()))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (intent.getBooleanExtra(CHECK, false)) return check(out)
        val run = Run.of(JSONObject(intent.getStringExtra(RUN)!!))
        val files = Files(this)
        val own = intent.getBooleanExtra(OWN, false)
        val head = TextView(this).apply { text = "${run.arm.code} · ${if (run.cold) "lạnh" else "ấm"} · lượt ${run.index + 1}\nĐang chạy mẫu trong app. Không dùng mic."; textSize = 13f; setPadding(24, 24, 24, 8) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; addView(head) }
        setContentView(box)
        val began = System.nanoTime()
        try {
            val pack = files.pack(own)
            trial = Trial(this, run, pack, files, files.sentences(), engines(this, files)) { report, words ->
                // An imported pack may hold anything, so its words never leave this process.
                if (words != null && !own) write(File(out.path.removeSuffix(".json") + ".words"), words.put("pack", pack.digest))
                save(out, report.put("pack", pack.digest))
            }.also {
                box.addView(it.board.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                it.start()
            }
        } catch (e: IOException) {
            save(out, JSONObject().put("run", run.json()).put("valid", false).put("problems", org.json.JSONArray(listOf("pack ${e.javaClass.simpleName}"))))
        }
        android.util.Log.i("bench", "set up in ${(System.nanoTime() - began) / 1_000_000} ms")
    }

    /** Everything a plan needs, once, in a process like that of a run. See [Preflight]. */
    private fun check(out: File) {
        val view = TextView(this).apply { text = CHECKING; textSize = 16f; setPadding(32, 32, 32, 32) }
        setContentView(LinearLayout(this).apply { fitsSystemWindows = true; addView(view) })
        Thread({
            val files = Files(this)
            val pack by lazy { files.pack(false) }
            val mt = engines(this, files)
            fun hear(lang: String) = hearing({ assets.open(it) }, lang) { Preflight.sample(pack.clips, lang).let { Preflight.excerpt(it, files.sound(pack, it)) } }
            fun say(direction: Direction) = Preflight.saying(mt, direction) { files.sentences().first { it.direction == direction && it.text.isNotBlank() }.text }
            val tries = mapOf(Preflight.Part.HearVi to hear("vi"), Preflight.Part.HearEn to hear("en"), Preflight.Part.ToEn to say(Direction.ViEn), Preflight.Part.ToVi to say(Direction.EnVi))
            val report = Preflight.run(tries) { soFar ->
                write(out, soFar)
                runOnUiThread { view.text = CHECKING + Preflight.lines(soFar).joinToString("\n") }
            }
            runOnUiThread { save(out, report) }
        }, "bench-check").start()
    }

    private fun save(out: File, report: JSONObject) {
        report.put("wallMs", System.currentTimeMillis()).put("phoneAfter", Health.phone(this))
        write(out, report)
        setResult(RESULT_OK)
        finish()
    }

    private fun write(out: File, what: JSONObject) {
        val part = File(out.path + ".part")
        part.writeText(what.toString())
        if (!part.renameTo(out)) part.delete()
    }

    /** Someone left the app or a call came in. The numbers after that are not comparable. */
    override fun onPause() { super.onPause(); if (!isFinishing) trial?.problem("not in front") }

    override fun onDestroy() { super.onDestroy(); if (isFinishing) Process.killProcess(Process.myPid()) }

    companion object {
        const val RUN = "run"; const val OUT = "out"; const val OWN = "own"; const val CHECK = "check"
        private const val CHECKING = "Đang nạp thử bốn phần. Đây không phải số đo.\n\n"
    }
}

/**
 * The check before a plan, in a process that no run ever uses. A process ends itself some time after its result, and takes along what
 * opened in it by then. The first run opens right after the check.
 */
class CheckActivity : TrialActivity()
