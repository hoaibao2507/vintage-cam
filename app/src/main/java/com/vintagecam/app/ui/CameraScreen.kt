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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbAuto
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbIncandescent
import androidx.compose.material.icons.rounded.WbIridescent
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AlertDialog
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

private val ViewfinderCorner = 28.dp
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
    var importing by remember { mutableStateOf<String?>(null) }
    var countdown by remember { mutableIntStateOf(0) }
    var screenFlash by remember { mutableStateOf(false) }
    var drawer by remember { mutableStateOf(Drawer.NONE) }
    var showSettings by remember { mutableStateOf(false) }
    var lutToDelete by remember { mutableStateOf<Preset?>(null) }
    val blink = remember { Animatable(0f) }
    val front = lens == CameraSelector.LENS_FACING_FRONT

    LaunchedEffect(Unit) { luts.load() }
    LaunchedEffect(look) { cam.look = look }
    LaunchedEffect(stamp) { cam.stamp = stamp }
    LaunchedEffect(s.resolution, s.ratio, s.jpeg) {
        cam.output = VintageCamera.Output(s.resolution.longSide, s.ratio, s.jpeg.value)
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

    // Pause/resume the GL thread with the activity, and rebind the camera after returning.
    DisposableEffect(owner, glView) {
        var seenStart = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { if (seenStart) bindGen++; seenStart = true }
                Lifecycle.Event.ON_RESUME -> glView?.onResume()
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
                    launch { blink.snapTo(0.85f); blink.animateTo(0f, tween(320)) }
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
        scope.launch {
            var failed = 0
            uris.forEachIndexed { i, uri ->
                importing = "Đang xử lý ${i + 1}/${uris.size}"
                try {
                    lastShot = withContext(Dispatchers.Default) {
                        PhotoDeveloper.importPhoto(context, uri, lookNow, stampNow, longSide, quality)
                    }
                } catch (t: Throwable) {
                    failed++
                }
            }
            importing = null
            message = if (failed == 0) "Đã lưu ${uris.size} ảnh vào DCIM/VintageCam"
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

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .background(Brush.radialGradient(listOf(Amber.copy(alpha = 0.10f), Color.Transparent), radius = 1400f, center = Offset(900f, 2600f))),
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {

            // ── viewfinder with floating glass controls ───────────────
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.TopCenter,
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
                                    v.outsideColor = floatArrayOf(Ink.red, Ink.green, Ink.blue)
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

                    // top glass bar
                    Row(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassIconButton(
                            icon = flashIcon(s.flash),
                            contentDescription = "Flash",
                            active = s.flash != ImageCapture.FLASH_MODE_OFF,
                            badge = if (front && s.flash != ImageCapture.FLASH_MODE_OFF) "▢" else null,
                        ) { store.update { it.copy(flash = nextFlash(it.flash)) } }
                        GlassIconButton(
                            icon = if (s.timer > 0) Icons.Rounded.Timer else Icons.Rounded.TimerOff,
                            contentDescription = "Hẹn giờ",
                            active = s.timer > 0,
                            badge = if (s.timer > 0) "${s.timer}" else null,
                        ) { store.update { it.copy(timer = when (it.timer) { 0 -> 3; 3 -> 10; else -> 0 }) } }
                        GlassIconButton(
                            icon = Icons.Rounded.BurstMode,
                            contentDescription = "Chụp liên tiếp",
                            active = s.burst > 1,
                            badge = if (s.burst > 1) "${s.burst}" else null,
                        ) { store.update { it.copy(burst = when (it.burst) { 1 -> 3; 3 -> 5; else -> 1 }) } }
                        Spacer(Modifier.weight(1f))
                        GlassIconButton(Icons.Rounded.PhotoLibrary, "Áp màu cho ảnh có sẵn") {
                            pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                        GlassIconButton(Icons.Rounded.Settings, "Cài đặt") { showSettings = true }
                    }

                    // LCD status, bottom-left
                    Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 18.dp)) {
                        if (pendingSaves > 0) {
                            Text("● SAVING" + if (pendingSaves > 1) " $pendingSaves" else "", style = Lcd.copy(color = Amber))
                        }
                        Text("${preset.name} · ${s.resolution.label} · ${s.ratio.label}", style = Lcd)
                    }
                    ZoomCapsule(cam, Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp))

                    if (countdown > 0) {
                        Text(
                            "$countdown",
                            style = Lcd.copy(fontSize = 110.sp, color = Amber, fontWeight = FontWeight.Black),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    (importing ?: message)?.let {
                        Text(
                            it,
                            style = UiLabel.copy(color = Color.White),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(28.dp)
                                .glass(RoundedCornerShape(18.dp), dark = true)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    // shutter blink, read in the draw phase only
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.White))
                }
            }

            // ── quick tools ───────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassChip("EV ${evLabel(s.ev)}", active = drawer == Drawer.EV, icon = Icons.Rounded.Exposure) {
                    drawer = if (drawer == Drawer.EV) Drawer.NONE else Drawer.EV
                }
                GlassChip("${(look.intensity * 100).roundToInt()}%", active = drawer == Drawer.INTENSITY, icon = Icons.Rounded.Tune) {
                    drawer = if (drawer == Drawer.INTENSITY) Drawer.NONE else Drawer.INTENSITY
                }
                GlassChip(s.wb.label, active = s.wb != WhiteBalance.AUTO, icon = wbIcon(s.wb)) {
                    store.update { it.copy(wb = WhiteBalance.entries[(it.wb.ordinal + 1) % WhiteBalance.entries.size]) }
                }
                GlassChip(s.ratio.label, active = s.ratio != AspectRatio.R4_3, icon = Icons.Rounded.AspectRatio) {
                    store.update { it.copy(ratio = AspectRatio.entries[(it.ratio.ordinal + 1) % AspectRatio.entries.size]) }
                }
                GlassChip("Date", active = s.dateOn, icon = Icons.Rounded.Today) {
                    store.update { it.copy(dateOn = !it.dateOn) }
                }
                GlassChip("Lưới", active = s.grid, icon = Icons.Rounded.GridOn) {
                    store.update { it.copy(grid = !it.grid) }
                }
            }
            AnimatedVisibility(
                visible = drawer != Drawer.NONE,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .glass(RoundedCornerShape(22.dp), dark = true)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (drawer == Drawer.EV) {
                        Text("−2", style = UiLabel.copy(color = SilverDark))
                        Slider(
                            value = s.ev,
                            onValueChange = { v -> store.update { it.copy(ev = (v * 3).roundToInt() / 3f) } },
                            valueRange = -2f..2f,
                            steps = 11,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text("+2", style = UiLabel.copy(color = SilverDark))
                    } else {
                        Text("Nhẹ", style = UiLabel.copy(color = SilverDark))
                        Slider(
                            value = look.intensity,
                            onValueChange = { v ->
                                store.update { it.copy(intensities = it.intensities + (preset.id to (v * 20).roundToInt() / 20f)) }
                            },
                            valueRange = 0f..1f,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text("Đậm", style = UiLabel.copy(color = SilverDark))
                    }
                }
            }

            // ── look carousel ─────────────────────────────────────────
            PresetCarousel(
                presets = allPresets,
                selectedId = preset.id,
                onSelect = { p -> store.update { it.copy(presetId = p.id) } },
                onLongPress = { p -> if (p.isUserLut) lutToDelete = p },
            )

            // ── shutter row ───────────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Thumbnail(lastShot) { shot -> openInGallery(context, shot) { message = it } }
                Spacer(Modifier.weight(1f))
                ShutterButton(enabled = !busy && importing == null, onClick = shoot)
                Spacer(Modifier.weight(1f))
                GlassIconButton(Icons.Rounded.Cameraswitch, "Đổi camera", size = 54.dp) {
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
            title = { Text("Xóa LUT ${p.name}?") },
            text = { Text("File LUT sẽ bị xóa khỏi app. Ảnh đã chụp không bị ảnh hưởng.") },
            confirmButton = {
                TextButton(onClick = {
                    luts.delete(p)
                    if (s.presetId == p.id) store.update { it.copy(presetId = Presets.IXUS.id) }
                    lutToDelete = null
                }) { Text("Xóa") }
            },
            dismissButton = { TextButton(onClick = { lutToDelete = null }) { Text("Hủy") } },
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
    point?.let { FocusBox(it) }
}

@Composable
private fun ZoomCapsule(cam: VintageCamera, modifier: Modifier) {
    val zoom by cam.zoom.collectAsStateWithLifecycle()
    val stops = listOf(1f, 2f, 4f).filter { it <= zoom.max + 0.01f }
    if (stops.size < 2) return
    Row(
        modifier.glass(RoundedCornerShape(50), dark = true).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        stops.forEach { z ->
            val next = stops.firstOrNull { it > z } ?: Float.MAX_VALUE
            val selected = zoom.ratio >= z - 0.05f && zoom.ratio < next - 0.05f
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(50))
                    .then(if (selected) Modifier.glass(RoundedCornerShape(50)) else Modifier)
                    .clickable { cam.setZoom(z) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (selected && abs(zoom.ratio - z) > 0.05f) String.format(Locale.US, "%.1f", zoom.ratio) else "${z.toInt()}×",
                    style = UiLabel.copy(fontSize = 11.sp, color = if (selected) Amber else Color.White),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetCarousel(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onLongPress: (Preset) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        presets.forEach { p ->
            val selected = p.id == selectedId
            Text(
                text = if (p.isUserLut) "◆ ${p.name}" else p.name,
                style = UiLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    letterSpacing = 1.2.sp,
                    color = if (selected) Color(0xFF1A1006) else Color.White.copy(alpha = 0.72f),
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .then(if (selected) Modifier.glass(RoundedCornerShape(50), active = true) else Modifier)
                    .combinedClickable(onClick = { onSelect(p) }, onLongClick = { onLongPress(p) })
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
fun sliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Amber,
    inactiveTrackColor = Color.White.copy(alpha = 0.18f),
    activeTickColor = Color.Black.copy(alpha = 0.35f),
    inactiveTickColor = Color.White.copy(alpha = 0.35f),
)

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.32f)
        val w = size.width
        val h = size.height
        for (i in 1..2) {
            drawLine(c, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 1.dp.toPx())
            drawLine(c, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 1.dp.toPx())
        }
    }
}

@Composable
private fun Thumbnail(shot: VintageCamera.Shot?, onOpen: (VintageCamera.Shot) -> Unit) {
    Box(
        Modifier
            .size(54.dp)
            .glass(RoundedCornerShape(16.dp))
            .clickable(enabled = shot != null) { shot?.let(onOpen) },
    ) {
        shot?.let {
            Image(
                bitmap = it.thumbnail.asImageBitmap(),
                contentDescription = "Ảnh vừa chụp",
                modifier = Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun FocusBox(at: Offset) {
    val half = 36.dp
    Canvas(
        Modifier
            .offset { IntOffset((at.x - half.toPx()).roundToInt(), (at.y - half.toPx()).roundToInt()) }
            .size(half * 2),
    ) {
        val c = Amber
        val r = size.width / 2f
        drawCircle(c.copy(alpha = 0.14f), radius = r)
        drawCircle(c, radius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
        drawCircle(c, radius = 3.dp.toPx())
    }
}

@Composable
fun PermissionScreen(showSettings: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Vintage Cam", style = UiLabel.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White))
        Spacer(Modifier.height(10.dp))
        Text("App cần quyền camera để chụp ảnh.", style = UiLabel.copy(color = SilverDark, fontWeight = FontWeight.Normal))
        Spacer(Modifier.height(28.dp))
        GlassChip("Cho phép camera", active = true, onClick = onRequest)
        if (showSettings) {
            Spacer(Modifier.height(12.dp))
            GlassChip("Mở cài đặt", onClick = onOpenSettings)
        }
        Spacer(Modifier.width(1.dp))
    }
}

private fun setBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = value }
}

private fun flashIcon(mode: Int): ImageVector = when (mode) {
    ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
    ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
    else -> Icons.Rounded.FlashOff
}

private fun wbIcon(wb: WhiteBalance): ImageVector = when (wb) {
    WhiteBalance.AUTO -> Icons.Rounded.WbAuto
    WhiteBalance.DAYLIGHT -> Icons.Rounded.WbSunny
    WhiteBalance.CLOUDY -> Icons.Rounded.WbCloudy
    WhiteBalance.TUNGSTEN -> Icons.Rounded.WbIncandescent
    WhiteBalance.FLUORESCENT -> Icons.Rounded.WbIridescent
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
