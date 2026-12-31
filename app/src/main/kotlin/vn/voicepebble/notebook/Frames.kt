package vn.voicepebble.notebook

import android.hardware.SyncFence
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.SurfaceControl
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.time.Duration
import java.util.concurrent.Executors

/** How the time of a frame was found on this phone. It belongs in every report. */
internal val FRAMES = when {
    Build.VERSION.SDK_INT >= 35 -> "present-fence (lúc khung hình lên màn hình)"
    Build.VERSION.SDK_INT >= 29 -> "frame-commit (lúc khung hình được gửi đi)"
    else -> "ước lượng theo nhịp vẽ"
}

private val waiting by lazy { Executors.newSingleThreadExecutor() }
private val main by lazy { Handler(Looper.getMainLooper()) }

/**
 * Asks before every frame what the last layout put on screen, and gets the time of that frame if something is there for the
 * first time. A row that has just been laid out asks for one more frame. So a time is up to one frame late and never early.
 */
@Composable
internal fun FrameProbe(rows: Rows, look: (List<Seen>) -> List<Seen>, presented: (List<Seen>, Long?) -> Unit) {
    val view = LocalView.current
    DisposableEffect(view, rows) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            val fresh = look(rows.seen())
            if (fresh.isNotEmpty()) time(view) { presented(fresh, it) }
            true
        }
        val observer = view.viewTreeObserver
        observer.addOnPreDrawListener(listener)
        rows.changed = { view.postInvalidateOnAnimation() }
        view.postInvalidateOnAnimation()
        onDispose {
            rows.changed = {}
            (if (observer.isAlive) observer else view.viewTreeObserver).removeOnPreDrawListener(listener)
        }
    }
}

/** Called while a frame is prepared, so that the answer is about this frame. */
private fun time(view: View, done: (Long?) -> Unit) {
    if (Build.VERSION.SDK_INT < 29) {
        // Without a callback of the system: the frame after this one starts when this one has been handed over.
        Choreographer.getInstance().postFrameCallback { Choreographer.getInstance().postFrameCallback { done(System.nanoTime()) } }
        return
    }
    if (Build.VERSION.SDK_INT < 35) return view.viewTreeObserver.registerFrameCommitCallback { System.nanoTime().let { main.post { done(it) } } }
    val surface = view.rootSurfaceControl ?: return done(null)
    val transaction = SurfaceControl.Transaction().addTransactionCompletedListener(waiting) { stats ->
        // A frame that is never shown, for example because the screen went dark, must not hold up the ones after it.
        val at = stats.presentFence.use { fence -> if (fence.await(Duration.ofSeconds(1))) fence.signalTime else SyncFence.SIGNAL_TIME_PENDING }
        main.post { done(at.takeIf { it != SyncFence.SIGNAL_TIME_INVALID && it != SyncFence.SIGNAL_TIME_PENDING }) }
    }
    surface.applyTransactionOnDraw(transaction)
}
