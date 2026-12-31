package vn.voicepebble.notebook

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
private fun reducedMotion(): Boolean {
    var reduced by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    val resolver = LocalContext.current.contentResolver
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = !ValueAnimator.areAnimatorsEnabled()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

@Composable
internal fun NotebookScreen(
    controller: Controller,
    mic: () -> Unit,
    settings: () -> Unit,
    copy: (String) -> Unit,
    share: (String) -> Unit,
) {
    val s = controller.state
    var query by remember { mutableStateOf("") }
    val positions = rememberLazyListState()
    var showPauseOptions by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val large = LocalDensity.current.fontScale > 1.3f
    val reduced = reducedMotion()
    val live = controller.live
    LaunchedEffect(s.page, s.message) {
        if (s.page == Page.Library && s.message == "Đã lưu trên máy") {
            query = ""
            positions.scrollToItem(0)
        }
        if (s.page == Page.Paused && s.message == "Đã khôi phục bản nháp.") showPauseOptions = true
        if (s.page == Page.Ready || s.page == Page.Editor) showPauseOptions = false
    }
    BackHandler(s.page in listOf(Page.Opening, Page.Recording, Page.Paused, Page.Pausing)) {
        controller.pause()
        showPauseOptions = true
    }
    MaterialTheme(colorScheme = lightColorScheme(primary = Jade, surface = Paper, background = Paper, onSurface = Ink)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Paper)
            .windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.TopCenter) {
            val height = maxHeight
            val compact = height < 660.dp
            Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 24.dp)
                .padding(top = if (compact) 4.dp else 10.dp, bottom = if (compact) 8.dp else 24.dp)) {
                if (s.page != Page.Editor) s.storageError?.let { Feedback(it, Red) }
                if (live?.active == true) LiveScreen(live, mic, settings, copy, share, height, large, ime, reduced)
                else when (s.page) {
                    Page.Loading -> Caption("Đang mở sổ…")
                    Page.ReadError -> Action("Thử mở lại", onClick = controller::restore)
                    Page.Ready -> Ready(s, controller, mic, settings, height, large)
                    Page.Opening, Page.Recording, Page.Pausing, Page.Paused ->
                        CaptureScreen(s, controller, mic, settings, height, large, reduced)
                    Page.Editor -> Editor(s, controller, copy, share, ime, large)
                    Page.Library -> LibraryScreen(s, controller, query, { query = it }, positions, ime)
                }
            }
        }
        if (showPauseOptions && s.page == Page.Paused && s.prompt == null) {
            Choice(if (s.message == "Đã khôi phục bản nháp.") "Có bản nháp chưa xong" else "Đã tạm dừng",
                "${duration(s.samples)} · Mic đã tắt. $PRIVACY", "Ở lại", { showPauseOptions = false },
                "Dừng và sửa", "Tiếp tục ghi", { showPauseOptions = false; mic() }) {
                showPauseOptions = false
                controller.stop()
            }
        }
        live?.let { LivePrompts(it) }
        when (s.prompt) {
            Prompt.SaveVisible -> Choice("Lưu bản đang thấy?", PRIVACY,
                "Tiếp tục sửa", controller::dismiss, "Lưu", confirm = controller::confirm)
            Prompt.SaveEarly -> Choice("Lưu bản đang thấy?", "Kết quả nhận dạng đến sau sẽ không đổi bản lưu. $PRIVACY",
                "Chờ", controller::dismiss, "Lưu ngay", confirm = controller::confirm)
            Prompt.Discard -> Choice("Bỏ thay đổi?", "Chữ chưa lưu và âm tạm sẽ bị xóa. Ghi chú đã lưu vẫn được giữ.",
                "Hủy", controller::dismiss, "Bỏ bản nháp", confirm = controller::confirm)
            Prompt.Delete -> Choice("Xóa ghi chú?", "“${controller.original?.label}” và dữ liệu liên quan sẽ bị xóa. Không thể hoàn tác.",
                "Hủy", controller::dismiss, "Xóa vĩnh viễn", confirm = controller::confirm)
            null -> Unit
        }
    }
}

@Composable
internal fun Feedback(message: String, color: Color = Jade) {
    Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (color == Red) Symbol(Mark.Warning, Red)
        if (message == "Đã lưu trên máy") Symbol(Mark.Check)
        Caption(message, color, bold = true)
    }
}

@Composable
private fun Brand() {
    Text("Voice Pebble", color = Ink, fontSize = 20.sp, lineHeight = 28.sp,
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
}

@Composable
private fun ColumnScope.Ready(s: Notebook, c: Controller, mic: () -> Unit, settings: () -> Unit,
    height: Dp, large: Boolean) {
    val live = c.live
    val direction = live?.state?.mode
    val message = s.message ?: live?.state?.message
    val tight = height < 660.dp || large || message != null || live != null
    val width = when {
        large -> 154.dp
        tight -> 222.dp
        else -> 270.dp
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            if (!large) Brand()
            Action("Thư viện", Modifier.semantics { traversalIndex = 3f }, Mark.Books, onClick = c::library)
        }
        live?.let {
            Spacer(Modifier.height(8.dp))
            Modes(it, large)
        }
        Spacer(Modifier.height(if (tight) 18.dp else 74.dp))
        Text(if (direction == null) "Thu nhanh" else "Dịch trực tiếp", Modifier.semantics { heading() }, Ink, 28.sp, fontWeight = FontWeight.Bold,
            lineHeight = 38.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Caption("Chạm vào viên sỏi để ghi.")
        if (direction != null) Caption("$TRIAL · Nói ${direction.spoken}, hiện ${direction.into} cùng lúc", Jade, bold = true)
        Spacer(Modifier.height(if (tight) 8.dp else 56.dp))
        Column(Modifier.clickable(role = Role.Button, onClick = mic),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Pebble(width, start = true)
            Text("Bắt đầu ghi", color = Jade, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 30.sp)
        }
        if (direction != null && live.state.model == Model.Missing) Feedback("Thiếu tệp dịch trong app. Vẫn ghi và nhận dạng lời gốc.", Red)
        if (direction != null && live.state.model == Model.Broken) Feedback("Không mở được bộ dịch. Vẫn ghi và nhận dạng lời gốc.", Red)
        message?.let {
            Feedback(it, Red)
            if (it.contains("quyền")) Action("Mở cài đặt", onClick = settings)
        }
        if (live != null) Action("Phát mẫu thử", mark = Mark.Play, onClick = live::showSamples)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!large) Caption(if (direction == null) "Nhận dạng tiếng Việt trên máy" else "Nhận dạng ${direction.spoken} và dịch trên máy")
        Caption(PRIVACY, Ink)
    }
}

internal fun duration(samples: Long): String {
    val seconds = samples / SAMPLE_RATE
    return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

@Composable
private fun ColumnScope.CaptureScreen(s: Notebook, c: Controller, mic: () -> Unit, settings: () -> Unit,
    height: Dp, large: Boolean, reduced: Boolean) {
    val compact = height < 660.dp || large
    val paused = s.page == Page.Paused
    var canResume by remember { mutableStateOf(paused) }
    LaunchedEffect(paused) {
        canResume = false
        if (paused) {
            kotlinx.coroutines.delay(android.view.ViewConfiguration.getDoubleTapTimeout().toLong())
            canResume = true
        }
    }
    val interrupted = paused && s.message != null && !s.message.startsWith("Đã khôi phục")
    val status = when (s.page) {
        Page.Opening -> "Đang chuẩn bị…"
        Page.Pausing -> "Đang tạm dừng"
        Page.Paused -> if (interrupted) "Đã gián đoạn" else "Đã tạm dừng"
        else -> "Đang ghi"
    }
    val detail = if (paused) {
        if (s.message?.contains("Không xác nhận") == true) "" else "Mic đã tắt"
    } else s.reading?.sound?.label.orEmpty()
    val clock = duration(s.samples)
    if (!compact) {
        Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) { Brand() }
        Spacer(Modifier.height(32.dp))
    }
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$status, $clock. $detail" },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            if (s.page == Page.Recording) {
                Box(Modifier.size(11.dp).background(Red, CircleShape))
                Spacer(Modifier.width(10.dp))
            }
            Text(status, Modifier.weight(1f, fill = false), Ink, 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
            Text("  │  $clock", color = Ink, fontSize = 18.sp, lineHeight = 25.sp)
        }
        if (!compact) Spacer(Modifier.height(12.dp))
        if (height > 370.dp) Pebble(
            when { large -> 104.dp; compact -> 188.dp; else -> 270.dp },
            paused = paused, interrupted = interrupted, reading = s.reading, reduced = reduced,
        )
        Caption(detail, modifier = Modifier.heightIn(min = 22.dp))
    }
    Spacer(Modifier.height(if (compact) 6.dp else 32.dp))
    val text = s.draft?.body?.text.orEmpty()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll.maxValue) { if (follow) scroll.scrollTo(scroll.maxValue) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress }.collect { if (!it) follow = !scroll.canScrollForward }
    }
    Column(Modifier.weight(1f).fillMaxWidth().semantics { traversalIndex = 3f }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Caption("Bản tạm", Jade, bold = true)
            if (!follow && scroll.canScrollForward) Action("Về cuối") { scope.launch { scroll.scrollTo(scroll.maxValue) } }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
            s.message?.let { Feedback(it, if (interrupted) Red else Jade) }
            if (paused) {
                Caption(PRIVACY)
                if (s.message?.contains("quyền") == true) Action("Mở cài đặt", onClick = settings)
                Action("Bỏ bản nháp…", onClick = c::discard)
            }
            if (text.isNotEmpty()) Text(text, Modifier.padding(top = 8.dp), Ink, 25.sp, lineHeight = 37.sp)
            else if (s.page == Page.Recording && s.samples > 6L * SAMPLE_RATE)
                Caption("Chưa có chữ. Hãy thử nói gần mic hơn ở nơi yên tĩnh.")
        }
    }
    if (s.page == Page.Opening) {
        Action("Hủy", Modifier.fillMaxWidth(), outline = true) { c.pause() }
        return
    }
    val left: @Composable (Modifier) -> Unit = { mod ->
        if (paused) Action("Tiếp tục", mod, Mark.Play, outline = true, enabled = canResume, onClick = mic)
        else Action("Tạm dừng", mod, Mark.Pause, outline = true, enabled = s.page == Page.Recording) { c.pause() }
    }
    if (large) {
        left(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Action("Dừng", Modifier.fillMaxWidth(), Mark.Stop, primary = true, onClick = c::stop)
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        left(Modifier.weight(1f))
        Action("Dừng", Modifier.weight(1f), Mark.Stop, primary = true, onClick = c::stop)
    }
}
