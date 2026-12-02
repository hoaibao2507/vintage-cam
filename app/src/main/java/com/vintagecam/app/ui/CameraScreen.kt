package com.vintagecam.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaActionSound
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Exposure
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WbAuto
import androidx.compose.material.icons.outlined.WbCloudy
import androidx.compose.material.icons.outlined.WbIncandescent
import androidx.compose.material.icons.outlined.WbIridescent
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vintagecam.app.camera.GlViewfinder
import com.vintagecam.app.camera.LutStore
import com.vintagecam.app.camera.PhotoDeveloper
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.SettingsStore
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.app.settings.WhiteBalance
import com.vintagecam.app.update.AppUpdater
import com.vintagecam.filter.Preset
import com.vintagecam.filter.Presets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val ViewfinderCorner = 24.dp
private enum class Drawer { NONE, EV, INTENSITY }

@Composable
fun CameraScreen(cam: VintageCamera, store: SettingsStore, luts: LutStore, shutterKeys: Flow<Unit>) {
    val context = LocalContext.current
    val activity = context as? Activity
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val s by store.state.collectAsStateWithLifecycle()
    val lutPresets by luts.presets.collectAsStateWithLifecycle()
    val allPresets = remember(lutPresets) { Presets.ALL + lutPresets }
    val preset = allPresets.firstOrNull { it.id == s.presetId } ?: Presets.IXUS
    val look = s.look(preset)
    val stamp = if (s.dateOn) VintageCamera.Stamp(s.stampFormat, s.stampColor, s.customDate) else null
    val smooth = s.viewfinder == ViewfinderMode.SMOOTH

    var lens by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var glView by remember { mutableStateOf<GlViewfinder?>(null) }
    var bindGen by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var pendingSaves by remember { mutableIntStateOf(0) }
    var lastShot by remember { mutableStateOf<VintageCamera.Shot?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var hintGen by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf<String?>(null) }
    var countdown by remember { mutableIntStateOf(0) }
    var screenFlash by remember { mutableStateOf(false) }
    var drawer by remember { mutableStateOf(Drawer.NONE) }
    var showSettings by remember { mutableStateOf(false) }
    var lutToDelete by remember { mutableStateOf<Preset?>(null) }
    var flipTurns by remember { mutableIntStateOf(0) }
    val blink = remember { Animatable(0f) }
    val front = lens == CameraSelector.LENS_FACING_FRONT

    fun showHint(text: String) {
        hint = text
        hintGen++
    }

    LaunchedEffect(Unit) { luts.load() }
    LaunchedEffect(Unit) { AppUpdater.check(context, manual = false) }
    LaunchedEffect(look) { cam.look = look }
    LaunchedEffect(stamp) { cam.stamp = stamp }
    LaunchedEffect(s.resolution, s.ratio, s.jpeg, s.saveTo) {
        cam.output = VintageCamera.Output(s.resolution.longSide, s.ratio, s.jpeg.value, s.saveTo.relativePath)
    }
    LaunchedEffect(s.flash) { cam.setFlash(s.flash) }
    LaunchedEffect(s.ev) { cam.setEv(s.ev) }
    LaunchedEffect(s.wb) { cam.setWhiteBalance(s.wb) }
    LaunchedEffect(lens, smooth, glView, bindGen) {
        if (smooth && glView == null) return@LaunchedEffect
        val mode = if (smooth) ViewfinderMode.SMOOTH else ViewfinderMode.LCD
        cam.bind(owner, lens, mode, if (smooth) glView else null) { message = it }
    }
    LaunchedEffect(message) { if (message != null) { delay(3000); message = null } }
    LaunchedEffect(hintGen) { if (hint != null) { delay(1400); hint = null } }

    // Pause/resume the GL thread with the activity, and rebind the camera after returning.
    DisposableEffect(owner, glView) {
        var seenStart = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { if (seenStart) bindGen++; seenStart = true }
                Lifecycle.Event.ON_RESUME -> {
                    glView?.onResume()
                    scope.launch { AppUpdater.onResume(context) }
                }
                Lifecycle.Event.ON_PAUSE -> glView?.onPause()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val sound = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    DisposableEffect(Unit) { onDispose { sound.release() } }

    val shoot: () -> Unit = shoot@{
        if (busy) return@shoot
        busy = true
        drawer = Drawer.NONE
        val cfg = s
        val useScreenFlash = lens == CameraSelector.LENS_FACING_FRONT && cfg.flash != ImageCapture.FLASH_MODE_OFF
        scope.launch {
            try {
                for (n in cfg.timer downTo 1) {
                    countdown = n
                    delay(1000)
                }
                countdown = 0
                if (useScreenFlash) {
                    screenFlash = true
                    setBrightness(activity, 1f)
                    delay(450)
                }
                for (i in 0 until cfg.burst) {
                    // Don't let a burst queue up more full-size frames than memory comfortably holds.
                    while (pendingSaves >= 2) delay(40)
                    sound.play(MediaActionSound.SHUTTER_CLICK)
                    // shutter dim: hold 80 ms, then lift
                    launch { blink.snapTo(0.6f); delay(80); blink.animateTo(0f, tween(160)) }
                    pendingSaves++
                    val ok = cam.captureAwait(
                        onSaved = { lastShot = it; pendingSaves-- },
                        onFailure = { message = it; pendingSaves-- },
                    )
                    if (!ok) break
                    if (i < cfg.burst - 1) delay(120)
                }
            } finally {
                countdown = 0
                if (useScreenFlash) {
                    screenFlash = false
                    setBrightness(activity, WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
                }
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { shutterKeys.collect { shoot() } }

    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val lookNow = look
        val stampNow = stamp
        val longSide = s.resolution.longSide
        val quality = s.jpeg.value
        val saveTo = s.saveTo
        scope.launch {
            var failed = 0
            uris.forEachIndexed { i, uri ->
                importing = "Đang xử lý ${i + 1}/${uris.size}"
                try {
                    lastShot = withContext(Dispatchers.Default) {
                        PhotoDeveloper.importPhoto(context, uri, lookNow, stampNow, longSide, quality, saveTo.relativePath)
                    }
                } catch (t: Throwable) {
                    failed++
                }
            }
            importing = null
            message = if (failed == 0) "Đã lưu ${uris.size} ảnh vào ${saveTo.label.lowercase()}"
            else "Xong, lỗi $failed/${uris.size} ảnh"
        }
    }
    val pickLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val p = luts.import(uri)
                store.update { it.copy(presetId = p.id) }
                message = "Đã thêm LUT ${p.name}"
            } catch (t: Throwable) {
                message = "File LUT lỗi: ${t.message}"
            }
        }
    }

    // A faint warm light behind the glass, tinted by the current look.
    val ambient by animateColorAsState(PresetSwatch.ambient(preset), tween(600), label = "ambient")
    val haptic = rememberHaptic()

    Box(
        Modifier
            .fillMaxSize()
            .background(CanvasColor)
            .background(Brush.radialGradient(listOf(ambient.copy(alpha = 0.10f), Color.Transparent), radius = 1400f, center = Offset(540f, 1000f))),
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {

            // ── top utility bar ───────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassGroup {
                    GroupIconButton(
                        icon = flashIcon(s.flash),
                        contentDescription = "Flash",
                        active = s.flash != ImageCapture.FLASH_MODE_OFF,
                    ) {
                        haptic(false)
                        val next = nextFlash(s.flash)
                        store.update { it.copy(flash = next) }
                        showHint(flashLabel(next, front))
                    }
                    GroupIconButton(
                        icon = if (s.timer > 0) Icons.Outlined.Timer else Icons.Outlined.TimerOff,
                        contentDescription = "Hẹn giờ",
                        active = s.timer > 0,
                        badge = if (s.timer > 0) "${s.timer}" else null,
                    ) {
                        haptic(false)
                        val next = when (s.timer) { 0 -> 3; 3 -> 10; else -> 0 }
                        store.update { it.copy(timer = next) }
                        showHint(if (next == 0) "Hẹn giờ: tắt" else "Hẹn giờ ${next}s")
                    }
                    GroupIconButton(Icons.Outlined.GridOn, "Lưới bố cục", active = s.grid) {
                        haptic(false)
                        store.update { it.copy(grid = !it.grid) }
                        showHint(if (!s.grid) "Lưới: bật" else "Lưới: tắt")
                    }
                }
                Spacer(Modifier.weight(1f))
                GlassGroup {
                    GroupIconButton(Icons.Outlined.PhotoLibrary, "Áp màu cho ảnh có sẵn") {
                        pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    val update by AppUpdater.state.collectAsStateWithLifecycle()
                    Box {
                        GroupIconButton(Icons.Outlined.Settings, "Cài đặt") { showSettings = true }
                        if (update is AppUpdater.State.Available) {
                            Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(8.dp).clip(CircleShape).background(Accent))
                        }
                    }
                }
            }

            // ── live viewfinder ───────────────────────────────────────
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .aspectRatio(s.ratio.portrait)
                        .clip(RoundedCornerShape(ViewfinderCorner))
                        .viewfinderGestures(cam),
                ) {
                    if (smooth) {
                        AndroidView(
                            factory = { ctx ->
                                GlViewfinder(ctx).also { v ->
                                    v.cornerRadiusPx = ViewfinderCorner.value * ctx.resources.displayMetrics.density
                                    v.outsideColor = floatArrayOf(CanvasColor.red, CanvasColor.green, CanvasColor.blue)
                                    v.onError = { msg ->
                                        message = msg
                                        store.update { it.copy(viewfinder = ViewfinderMode.LCD) }
                                    }
                                    glView = v
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                            update = { v ->
                                v.look = look
                                v.mirror = front
                                v.stamp = stamp?.let { GlViewfinder.Stamp(it.text(), it.color) }
                            },
                            onRelease = { if (glView === it) glView = null },
                        )
                    } else {
                        LcdPreview(cam)
                    }
                    if (s.grid) GridOverlay()
                    FocusIndicator()

                    // thin rim that separates the picture from the canvas
                    Box(Modifier.fillMaxSize().border(1.dp, BorderSubtle, RoundedCornerShape(ViewfinderCorner)))

                    // spec badge, top-left
                    Row(
                        Modifier.align(Alignment.TopStart).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${s.resolution.label} · ${s.ratio.label}",
                            style = Spec.copy(fontSize = 11.sp),
                            modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                        AnimatedVisibility(pendingSaves > 0, enter = fadeIn(), exit = fadeOut()) {
                            Text(
                                "● Đang lưu" + if (pendingSaves > 1) " $pendingSaves" else "",
                                style = Spec.copy(fontSize = 11.sp, color = Accent),
                                modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    ZoomCapsule(cam, haptic, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))

                    // short feedback after toggling a control
                    // (fully qualified: the outer Column's scope would otherwise be picked)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = hint != null,
                        enter = fadeIn(uiTween()) + slideInVertically(uiTween()) { -it / 2 },
                        exit = fadeOut(uiTween()),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
                    ) {
                        Text(
                            hint ?: "",
                            style = UiLabel,
                            modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }

                    if (countdown > 0) {
                        Text("$countdown", style = LcdBig, modifier = Modifier.align(Alignment.Center))
                    }
                    PresetNameFlash(preset.name, Modifier.align(Alignment.Center))
                    (importing ?: message)?.let {
                        Text(
                            it,
                            style = UiLabel,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(28.dp)
                                .glass(RoundedCornerShape(20.dp), GlassTone.DARK)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    // shutter dim, read in the draw phase only
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.Black))
                }

                UpdateBanner(Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            }

            // ── control dock ──────────────────────────────────────────
            Spacer(Modifier.height(6.dp))
            PresetPicker(
                presets = allPresets,
                selectedId = preset.id,
                onSelect = { p ->
                    if (p.id != preset.id) haptic(false)
                    store.update { it.copy(presetId = p.id) }
                },
                onLongPress = { p -> if (p.isUserLut) lutToDelete = p },
            )

            // slider for EV / look strength, right above the tools
            AnimatedVisibility(
                visible = drawer != Drawer.NONE,
                enter = expandVertically(uiTween()) + fadeIn(uiTween()),
                exit = shrinkVertically(uiTween()) + fadeOut(uiTween()),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .glass(RoundedCornerShape(50), GlassTone.DARK)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (drawer == Drawer.EV) {
                        Text("EV", style = UiCaption)
                        Slider(
                            value = s.ev,
                            onValueChange = { v -> store.update { it.copy(ev = (v * 3).roundToInt() / 3f) } },
                            valueRange = -2f..2f,
                            steps = 11,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text(evLabel(s.ev), style = Spec.copy(color = Accent), modifier = Modifier.width(38.dp))
                    } else {
                        Text("Màu", style = UiCaption)
                        Slider(
                            value = look.intensity,
                            onValueChange = { v ->
                                store.update { it.copy(intensities = it.intensities + (preset.id to (v * 20).roundToInt() / 20f)) }
                            },
                            valueRange = 0f..1f,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text("${(look.intensity * 100).roundToInt()}%", style = Spec.copy(color = Accent), modifier = Modifier.width(38.dp))
                    }
                }
            }

            // quick tools: icons, with a short value only where it carries information
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolPill(
                    Icons.Outlined.Exposure, "Bù sáng", value = evLabel(s.ev),
                    active = abs(s.ev) > 0.01f, open = drawer == Drawer.EV,
                ) {
                    haptic(false)
                    drawer = if (drawer == Drawer.EV) Drawer.NONE else Drawer.EV
                }
                ToolPill(
                    Icons.Outlined.Tune, "Độ đậm màu", value = "${(look.intensity * 100).roundToInt()}%",
                    active = look.intensity < 0.99f, open = drawer == Drawer.INTENSITY,
                ) {
                    haptic(false)
                    drawer = if (drawer == Drawer.INTENSITY) Drawer.NONE else Drawer.INTENSITY
                }
                ToolPill(Icons.Outlined.AspectRatio, "Tỉ lệ khung", value = s.ratio.label) {
                    haptic(false)
                    val next = AspectRatio.entries[(s.ratio.ordinal + 1) % AspectRatio.entries.size]
                    store.update { it.copy(ratio = next) }
                    showHint("Tỉ lệ ${next.label}")
                }
                ToolPill(wbIcon(s.wb), "Cân bằng trắng", active = s.wb != WhiteBalance.AUTO) {
                    haptic(false)
                    val next = WhiteBalance.entries[(s.wb.ordinal + 1) % WhiteBalance.entries.size]
                    store.update { it.copy(wb = next) }
                    showHint("Cân bằng trắng: ${if (next == WhiteBalance.AUTO) "tự động" else next.label}")
                }
                ToolPill(Icons.Outlined.CalendarToday, "In ngày", active = s.dateOn) {
                    haptic(false)
                    store.update { it.copy(dateOn = !it.dateOn) }
                    showHint(if (!s.dateOn) "In ngày: bật" else "In ngày: tắt")
                }
                ToolPill(
                    Icons.Outlined.BurstMode, "Chụp liên tiếp", active = s.burst > 1,
                    badge = if (s.burst > 1) "×${s.burst}" else null,
                ) {
                    haptic(false)
                    val next = when (s.burst) { 1 -> 3; 3 -> 5; else -> 1 }
                    store.update { it.copy(burst = next) }
                    showHint(if (next == 1) "Chụp đơn" else "Chụp liên tiếp ×$next")
                }
            }

            // ── shutter row ───────────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Thumbnail(lastShot) { shot -> openInGallery(context, shot) { message = it } }
                Spacer(Modifier.weight(1f))
                ShutterButton(enabled = !busy && importing == null, countdown = countdown, onClick = shoot)
                Spacer(Modifier.weight(1f))
                val turn by animateFloatAsState(flipTurns * 180f, tween(380), label = "flip")
                GlassIconButton(
                    Icons.Outlined.Cameraswitch,
                    "Đổi camera",
                    size = 48.dp,
                    tone = GlassTone.DARK,
                    modifier = Modifier.rotate(turn),
                ) {
                    haptic(false)
                    flipTurns++
                    lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                    else CameraSelector.LENS_FACING_BACK
                }
            }
        }

        // Front-camera "flash": the whole screen turns white for the shot.
        if (screenFlash) Box(Modifier.fillMaxSize().background(Color.White))
    }

    if (showSettings) {
        SettingsSheet(
            s = s,
            store = store,
            luts = lutPresets,
            onImportLut = { pickLut.launch(arrayOf("*/*")) },
            onDeleteLut = { lutToDelete = it },
            onDismiss = { showSettings = false },
        )
    }

    lutToDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { lutToDelete = null },
            containerColor = Panel,
            title = { Text("Xóa LUT ${p.name}?") },
            text = { Text("File LUT sẽ bị xóa khỏi app. Ảnh đã chụp không bị ảnh hưởng.") },
            confirmButton = {
                TextButton(onClick = {
                    luts.delete(p)
                    if (s.presetId == p.id) store.update { it.copy(presetId = Presets.IXUS.id) }
                    lutToDelete = null
                }) { Text("Xóa", color = Amber) }
            },
            dismissButton = { TextButton(onClick = { lutToDelete = null }) { Text("Hủy", color = Silver) } },
        )
    }
}

/** Tap to focus + pinch to zoom. Focus position is published for [FocusIndicator]. */
private fun Modifier.viewfinderGestures(cam: VintageCamera): Modifier = this
    .pointerInput(cam) {
        detectTapGestures { o ->
            FocusState.point.value = o
            FocusState.stamp.value = System.nanoTime()
            cam.focusAt(o.x / size.width, o.y / size.height, size.width.toFloat() / size.height)
        }
    }
    .pointerInput(cam) {
        detectTransformGestures { _, _, zoomChange, _ ->
            if (zoomChange != 1f) cam.setZoom(cam.zoom.value.ratio * zoomChange)
        }
    }

private object FocusState {
    val point = mutableStateOf<Offset?>(null)
    val stamp = mutableStateOf(0L)
}

/** LCD frames update ~25×/s; reading them here keeps recomposition local to this node. */
@Composable
private fun LcdPreview(cam: VintageCamera) {
    val frame by cam.lcdFrame.collectAsStateWithLifecycle()
    frame?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    } ?: Box(Modifier.fillMaxSize().background(Color.Black))
}

@Composable
private fun FocusIndicator() {
    val point by FocusState.point
    val stamp by FocusState.stamp
    LaunchedEffect(stamp) {
        if (point != null) { delay(1200); FocusState.point.value = null }
    }
    point?.let { FocusBox(it, stamp) }
}

/** Shows the look's name large for a moment after it changes. */
@Composable
private fun PresetNameFlash(name: String, modifier: Modifier) {
    var shown by remember { mutableStateOf<String?>(null) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(name) {
        if (first) { first = false; return@LaunchedEffect }
        shown = name
        delay(900)
        shown = null
    }
    AnimatedVisibility(
        visible = shown != null,
        enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.9f),
        exit = fadeOut(tween(300)) + scaleOut(targetScale = 1.05f),
        modifier = modifier,
    ) {
        Text(
            shown ?: name,
            style = UiLabel.copy(fontSize = 28.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp, color = TextPrimary, shadow = Lcd.shadow),
        )
    }
}

@Composable
private fun ZoomCapsule(cam: VintageCamera, haptic: (Boolean) -> Unit, modifier: Modifier) {
    val zoom by cam.zoom.collectAsStateWithLifecycle()
    val stops = listOf(1f, 2f, 4f).filter { it <= zoom.max + 0.01f }
    if (stops.size < 2) return
    Row(
        modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        stops.forEach { z ->
            val next = stops.firstOrNull { it > z } ?: Float.MAX_VALUE
            val selected = zoom.ratio >= z - 0.05f && zoom.ratio < next - 0.05f
            val bg by animateColorAsState(if (selected) Accent else Color.Transparent, uiTween(), label = "zbg")
            val fg by animateColorAsState(if (selected) OnAccent else TextPrimary, uiTween(), label = "zfg")
            Box(
                Modifier
                    .height(32.dp)
                    .widthIn(min = 32.dp)
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .clickable {
                        if (!selected) haptic(false)
                        cam.setZoom(z)
                    }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (selected && abs(zoom.ratio - z) > 0.05f) String.format(Locale.US, "%.1f×", zoom.ratio)
                    else if (selected) "${z.toInt()}×" else "${z.toInt()}",
                    style = Spec.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = fg),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetPicker(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onLongPress: (Preset) -> Unit,
) {
    val listState = rememberLazyListState()
    val selectedIndex = presets.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    LaunchedEffect(selectedIndex, presets.size) {
        // keep the selected look comfortably in view
        listState.animateScrollToItem((selectedIndex - 1).coerceAtLeast(0))
    }
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(presets, key = { _, p -> p.id }) { _, p ->
            val selected = p.id == selectedId
            val swatch = remember(p) { PresetSwatch.of(p) }
            val fg by animateColorAsState(if (selected) OnAccent else TextSecondary, uiTween(), label = "pfg")
            Row(
                Modifier
                    .height(38.dp)
                    .glass(RoundedCornerShape(50), if (selected) GlassTone.SOLID else GlassTone.CLEAR)
                    .combinedClickable(onClick = { onSelect(p) }, onLongClick = { onLongPress(p) })
                    .padding(start = 6.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Brush.sweepGradient(swatch + swatch.first()))
                        .border(1.5.dp, if (selected) OnAccent.copy(alpha = 0.35f) else BorderSubtle, CircleShape),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = (if (p.isUserLut) "◆ ${p.name}" else p.name).uppercase(),
                    style = UiLabel.copy(
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        color = fg,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

/** Banner that offers a new version found on GitHub. */
@Composable
private fun UpdateBanner(modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    val visible = state is AppUpdater.State.Available || state is AppUpdater.State.Downloading ||
        state is AppUpdater.State.NeedsPermission || state is AppUpdater.State.Installing ||
        (state is AppUpdater.State.Failed && (state as AppUpdater.State.Failed).release != null)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
        modifier = modifier,
    ) {
        Column(
            Modifier
                .padding(horizontal = 12.dp)
                .fillMaxWidth()
                .glass(RoundedCornerShape(24.dp), GlassTone.DARK)
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).glass(CircleShape, GlassTone.ACCENT),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.SystemUpdate, null, tint = Amber, modifier = Modifier.size(18.dp)) }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    val s = state
                    val title = when (s) {
                        is AppUpdater.State.Available -> "Có bản mới ${s.release.versionName}"
                        is AppUpdater.State.Downloading -> "Đang tải ${s.release.versionName}… ${(s.progress * 100).roundToInt()}%"
                        is AppUpdater.State.NeedsPermission -> "Cho phép cài bản cập nhật"
                        is AppUpdater.State.Installing -> "Đang cài ${s.release.versionName}"
                        is AppUpdater.State.Failed -> "Cập nhật chưa xong"
                        else -> ""
                    }
                    val sub = when (s) {
                        is AppUpdater.State.Available -> "Bạn đang dùng ${AppUpdater.currentVersion}"
                        is AppUpdater.State.NeedsPermission -> "Bật \"Cho phép từ nguồn này\" rồi quay lại"
                        is AppUpdater.State.Installing -> "Xác nhận trong hộp thoại hệ thống"
                        is AppUpdater.State.Failed -> s.message
                        else -> null
                    }
                    Text(title, style = UiLabel.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    if (sub != null) Text(sub, style = UiCaption.copy(fontSize = 11.sp, color = SilverDark), maxLines = 2)
                }
                when (val s = state) {
                    is AppUpdater.State.Available, is AppUpdater.State.Failed -> {
                        val release = (s as? AppUpdater.State.Available)?.release ?: (s as AppUpdater.State.Failed).release
                        GlassButton("Cập nhật", Modifier.padding(start = 6.dp)) {
                            release?.let { r -> scope.launch { AppUpdater.install(context, r) } }
                        }
                    }
                    is AppUpdater.State.NeedsPermission -> GlassButton("Mở", Modifier.padding(start = 6.dp)) {
                        runCatching { context.startActivity(AppUpdater.permissionIntent(context)) }
                    }
                    else -> Unit
                }
                if (state !is AppUpdater.State.Downloading && state !is AppUpdater.State.Installing) {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).clickable { AppUpdater.dismiss(context) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Close, "Để sau", tint = SilverDark, modifier = Modifier.size(18.dp)) }
                }
            }
            val s = state
            if (s is AppUpdater.State.Downloading) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { s.progress },
                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp).height(4.dp).clip(RoundedCornerShape(50)),
                    color = Amber,
                    trackColor = Color.White.copy(alpha = 0.12f),
                )
            }
        }
    }
}

@Composable
fun sliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Amber,
    inactiveTrackColor = Color.White.copy(alpha = 0.16f),
    activeTickColor = Color.Black.copy(alpha = 0.25f),
    inactiveTickColor = Color.White.copy(alpha = 0.3f),
)

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.28f)
        val w = size.width
        val h = size.height
        for (i in 1..2) {
            drawLine(c, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 0.8.dp.toPx())
            drawLine(c, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 0.8.dp.toPx())
        }
    }
}

@Composable
private fun Thumbnail(shot: VintageCamera.Shot?, onOpen: (VintageCamera.Shot) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(52.dp)
            .clip(shape)
            .background(Surface)
            .border(1.dp, BorderSubtle, shape)
            .clickable(enabled = shot != null) { shot?.let(onOpen) },
        contentAlignment = Alignment.Center,
    ) {
        if (shot != null) {
            Image(
                bitmap = shot.thumbnail.asImageBitmap(),
                contentDescription = "Ảnh vừa chụp",
                modifier = Modifier.fillMaxSize().clip(shape),
                contentScale = ContentScale.Crop,
            )
            Box(Modifier.fillMaxSize().border(1.dp, BorderSubtle, shape))
        } else {
            Icon(Icons.Outlined.PhotoLibrary, null, tint = TextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun FocusBox(at: Offset, key: Long) {
    val half = 38.dp
    val grow = remember(key) { Animatable(1.35f) }
    LaunchedEffect(key) { grow.animateTo(1f, tween(220)) }
    Canvas(
        Modifier
            .offset { IntOffset((at.x - half.toPx()).roundToInt(), (at.y - half.toPx()).roundToInt()) }
            .size(half * 2)
            .graphicsLayer { scaleX = grow.value; scaleY = grow.value },
    ) {
        val c = Amber
        val r = size.width / 2f - 1.dp.toPx()
        drawCircle(c.copy(alpha = 0.12f), radius = r)
        drawCircle(c, radius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
        drawCircle(c, radius = 2.5.dp.toPx())
    }
}

@Composable
fun PermissionScreen(showSettings: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .background(Brush.radialGradient(listOf(Amber.copy(alpha = 0.18f), Color.Transparent), radius = 1200f, center = Offset(540f, 700f))),
    ) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(88.dp).glass(RoundedCornerShape(28.dp), GlassTone.CLEAR), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.CameraAlt, null, tint = Amber, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text("Vintage Cam", style = UiLabel.copy(fontSize = 30.sp, fontWeight = FontWeight.Black, color = Color.White))
            Spacer(Modifier.height(8.dp))
            Text(
                "Màu máy ảnh CCD đầu những năm 2000.\nCho phép camera để bắt đầu chụp.",
                style = UiLabel.copy(color = SilverDark, fontWeight = FontWeight.Normal, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(32.dp))
            GlassButton("Cho phép camera", Modifier.fillMaxWidth(0.8f), icon = Icons.Outlined.AutoAwesome, onClick = onRequest)
            if (showSettings) {
                Spacer(Modifier.height(12.dp))
                GlassButton("Mở cài đặt", Modifier.fillMaxWidth(0.8f), accent = false, onClick = onOpenSettings)
            }
        }
    }
}

private fun setBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = value }
}

private fun flashIcon(mode: Int): ImageVector = when (mode) {
    ImageCapture.FLASH_MODE_ON -> Icons.Outlined.FlashOn
    ImageCapture.FLASH_MODE_AUTO -> Icons.Outlined.FlashAuto
    else -> Icons.Outlined.FlashOff
}

private fun flashLabel(mode: Int, front: Boolean): String = when (mode) {
    ImageCapture.FLASH_MODE_ON -> if (front) "Flash màn hình: bật" else "Flash: bật"
    ImageCapture.FLASH_MODE_AUTO -> if (front) "Flash màn hình: tự động" else "Flash: tự động"
    else -> "Flash: tắt"
}

private fun wbIcon(wb: WhiteBalance): ImageVector = when (wb) {
    WhiteBalance.AUTO -> Icons.Outlined.WbAuto
    WhiteBalance.DAYLIGHT -> Icons.Outlined.WbSunny
    WhiteBalance.CLOUDY -> Icons.Outlined.WbCloudy
    WhiteBalance.TUNGSTEN -> Icons.Outlined.WbIncandescent
    WhiteBalance.FLUORESCENT -> Icons.Outlined.WbIridescent
}

private fun wbShort(wb: WhiteBalance): String = when (wb) {
    WhiteBalance.AUTO -> "WB"
    WhiteBalance.DAYLIGHT -> "Nắng"
    WhiteBalance.CLOUDY -> "Mây"
    WhiteBalance.TUNGSTEN -> "Đèn"
    WhiteBalance.FLUORESCENT -> "Neon"
}

private fun nextFlash(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
    else -> ImageCapture.FLASH_MODE_OFF
}

private fun evLabel(ev: Float): String =
    if (abs(ev) < 0.01f) "±0" else String.format(Locale.US, "%+.1f", ev)

private fun openInGallery(context: Context, shot: VintageCamera.Shot, onError: (String) -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(shot.uri, "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        onError("Không tìm thấy app xem ảnh")
    }
}
