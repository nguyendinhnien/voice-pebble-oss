package vn.voicepebble.notebook

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.*
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private val controller get() = (application as PebbleApp).controller
    private val live get() = checkNotNull(controller.live)
    /** The microphone is for live translation and not for a note of v0.1. */
    private val translating get() = live.active || live.state.mode != null && controller.free
    private fun record() = if (translating) live.record() else controller.record()
    private fun notice(message: String) = if (live.active) live.notice(message) else controller.notice(message)
    private var awaitingPermission = false
    private var startAfterResume = false
    private var explainPermission by mutableStateOf(false)
    private var resumed = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!awaitingPermission) return@registerForActivityResult
        awaitingPermission = false
        when {
            !granted -> if (translating) live.denied() else controller.denied()
            resumed -> record()
            else -> startAfterResume = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(LocalHapticFeedback provides SilentFeedback) {
                NotebookScreen(controller, ::requestMic, ::settings, ::copyText, ::share)
                if (explainPermission) {
                    Choice("Dùng mic để ghi chú?", "Voice Pebble cần mic để nhận dạng ${if (translating) "và dịch " + (if (live.active) live.state.direction else live.state.mode ?: live.state.direction).spoken else "tiếng Việt"} trên máy. Âm nháp riêng giúp khôi phục khi bị ngắt và được dọn sau khi lưu hoặc xác nhận bỏ. $PRIVACY",
                        "Để sau", { explainPermission = false }, "Tiếp tục", confirmFirst = true) {
                        val requested = explainPermission
                        explainPermission = false
                        if (requested && resumed && !awaitingPermission) {
                            awaitingPermission = true
                            permission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }
            }
        }
        silence(window.decorView)
    }

    private fun silence(view: View) {
        view.isSoundEffectsEnabled = false
        view.isHapticFeedbackEnabled = false
        if (view is ViewGroup) for (i in 0 until view.childCount) silence(view.getChildAt(i))
    }

    private object SilentFeedback : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) controller.protect()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) controller.protect()
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER || ev.actionMasked == MotionEvent.ACTION_SCROLL)
            controller.protect()
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun requestMic() {
        if (!resumed || awaitingPermission) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            record()
        } else {
            explainPermission = true
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        controller.foreground(true)
        live.foreground(true)
        if (startAfterResume) {
            startAfterResume = false
            record()
        }
    }

    override fun onPause() {
        resumed = false
        controller.foreground(false)
        live.foreground(false)
        super.onPause()
    }

    override fun onStop() {
        awaitingPermission = false
        startAfterResume = false
        super.onStop()
    }

    private fun settings() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .onFailure { notice("Hãy mở Cài đặt và cấp quyền mic cho Voice Pebble.") }
    }

    private fun copyText(text: String) {
        controller.interact()
        val clip = ClipData.newPlainText("Voice Pebble", text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
            .onSuccess { if (android.os.Build.VERSION.SDK_INT < 33) notice("Đã sao chép văn bản.") }
            .onFailure { notice("Không thể sao chép.") }
    }

    private fun share(text: String) {
        controller.interact()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, "Chia sẻ văn bản")) }
            .onFailure { notice("Không thể mở trình chia sẻ.") }
    }
}
