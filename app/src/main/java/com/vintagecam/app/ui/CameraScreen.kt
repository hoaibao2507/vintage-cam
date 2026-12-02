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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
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

private val ViewfinderCorner = 30.dp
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

    // Ambient light behind the glass, tinted by the current look.
    val ambient by animateColorAsState(PresetSwatch.ambient(preset), tween(600), label = "ambient")

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .background(Brush.radialGradient(listOf(ambient.copy(alpha = 0.22f), Color.Transparent), radius = 1300f, center = Offset(200f, -200f)))
            .background(Brush.radialGradient(listOf(ambient.copy(alpha = 0.16f), Color.Transparent), radius = 1500f, center = Offset(1100f, 3000f))),
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {

            // ── top bar ───────────────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassGroup {
                    GroupIconButton(
                        icon = flashIcon(s.flash),
                        contentDescription = "Flash",
                        active = s.flash != ImageCapture.FLASH_MODE_OFF,
                    ) {
                        val next = nextFlash(s.flash)
                        store.update { it.copy(flash = next) }
                        showHint(flashLabel(next, front))
                    }
                    GroupIconButton(
                        icon = if (s.timer > 0) Icons.Rounded.Timer else Icons.Rounded.TimerOff,
                        contentDescription = "Hẹn giờ",
                        active = s.timer > 0,
                        badge = if (s.timer > 0) "${s.timer}" else null,
                    ) {
                        val next = when (s.timer) { 0 -> 3; 3 -> 10; else -> 0 }
                        store.update { it.copy(timer = next) }
                        showHint(if (next == 0) "Hẹn giờ: tắt" else "Hẹn giờ ${next}s")
                    }
                    GroupIconButton(
                        icon = Icons.Rounded.BurstMode,
                        contentDescription = "Chụp liên tiếp",
                        active = s.burst > 1,
                        badge = if (s.burst > 1) "${s.burst}" else null,
                    ) {
                        val next = when (s.burst) { 1 -> 3; 3 -> 5; else -> 1 }
                        store.update { it.copy(burst = next) }
                        showHint(if (next == 1) "Chụp đơn" else "Chụp liên tiếp ×$next")
                    }
                }
                Spacer(Modifier.weight(1f))
                GlassGroup {
                    GroupIconButton(Icons.Rounded.PhotoLibrary, "Áp màu cho ảnh có sẵn") {
                        pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    val update by AppUpdater.state.collectAsStateWithLifecycle()
                    Box {
                        GroupIconButton(Icons.Rounded.Settings, "Cài đặt") { showSettings = true }
                        if (update is AppUpdater.State.Available) {
                            Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(8.dp).clip(CircleShape).background(Amber))
                        }
                    }
                }
            }

            // ── viewfinder ────────────────────────────────────────────
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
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

                    // glass rim around the picture
                    Box(
                        Modifier
                            .fillMaxSize()
                            .border(
                                1.dp,
                                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))),
                                RoundedCornerShape(ViewfinderCorner),
                            ),
                    )

                    // status, top-left
                    Row(
                        Modifier.align(Alignment.TopStart).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${s.resolution.label} · ${s.ratio.label}",
                            style = Lcd,
                            modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                        AnimatedVisibility(pendingSaves > 0, enter = fadeIn(), exit = fadeOut()) {
                            Text(
                                "● LƯU" + if (pendingSaves > 1) " $pendingSaves" else "",
                                style = Lcd.copy(color = Amber),
                                modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }

                    ZoomCapsule(cam, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))

                    // short feedback after toggling a control
                    // (fully qualified: the outer Column's scope would otherwise be picked)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = hint != null,
                        enter = fadeIn() + slideInVertically { -it / 2 },
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 52.dp),
                    ) {
                        Text(
                            hint ?: "",
                            style = UiLabel.copy(color = Color.White),
                            modifier = Modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }

                    if (countdown > 0) {
                        Text(
                            "$countdown",
                            style = Lcd.copy(fontSize = 110.sp, color = Amber, fontWeight = FontWeight.Black),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    PresetNameFlash(preset.name, Modifier.align(Alignment.Center))
                    (importing ?: message)?.let {
                        Text(
                            it,
                            style = UiLabel.copy(color = Color.White),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(28.dp)
                                .glass(RoundedCornerShape(20.dp), GlassTone.DARK)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    // shutter blink, read in the draw phase only
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.White))
                }

                UpdateBanner(Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            }

            // ── slider drawer ─────────────────────────────────────────
            AnimatedVisibility(
                visible = drawer != Drawer.NONE,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .glass(RoundedCornerShape(50), GlassTone.DARK)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (drawer == Drawer.EV) {
                        Text("EV", style = UiCaption.copy(color = SilverDark))
                        Slider(
                            value = s.ev,
                            onValueChange = { v -> store.update { it.copy(ev = (v * 3).roundToInt() / 3f) } },
                            valueRange = -2f..2f,
                            steps = 11,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text(evLabel(s.ev), style = UiLabel.copy(color = Amber), modifier = Modifier.width(36.dp))
                    } else {
                        Text("Màu", style = UiCaption.copy(color = SilverDark))
                        Slider(
                            value = look.intensity,
                            onValueChange = { v ->
                                store.update { it.copy(intensities = it.intensities + (preset.id to (v * 20).roundToInt() / 20f)) }
                            },
                            valueRange = 0f..1f,
                            colors = sliderColors(),
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text("${(look.intensity * 100).roundToInt()}%", style = UiLabel.copy(color = Amber), modifier = Modifier.width(36.dp))
                    }
                }
            }

            // ── tool dock ─────────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .glass(RoundedCornerShape(50), GlassTone.DARK)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                DockItem(Icons.Rounded.Exposure, evLabel(s.ev), active = drawer == Drawer.EV || abs(s.ev) > 0.01f) {
                    drawer = if (drawer == Drawer.EV) Drawer.NONE else Drawer.EV
                }
                DockItem(Icons.Rounded.Tune, "${(look.intensity * 100).roundToInt()}%", active = drawer == Drawer.INTENSITY) {
                    drawer = if (drawer == Drawer.INTENSITY) Drawer.NONE else Drawer.INTENSITY
                }
                DockItem(wbIcon(s.wb), wbShort(s.wb), active = s.wb != WhiteBalance.AUTO) {
                    val next = WhiteBalance.entries[(s.wb.ordinal + 1) % WhiteBalance.entries.size]
                    store.update { it.copy(wb = next) }
                    showHint("Cân bằng trắng: ${if (next == WhiteBalance.AUTO) "Tự động" else next.label}")
                }
                DockItem(Icons.Rounded.AspectRatio, s.ratio.label, active = s.ratio != AspectRatio.R4_3) {
                    val next = AspectRatio.entries[(s.ratio.ordinal + 1) % AspectRatio.entries.size]
                    store.update { it.copy(ratio = next) }
                    showHint("Tỉ lệ ${next.label}")
                }
                DockItem(Icons.Rounded.Today, "Ngày", active = s.dateOn) {
                    store.update { it.copy(dateOn = !it.dateOn) }
                    showHint(if (!s.dateOn) "In ngày lên ảnh" else "Tắt in ngày")
                }
                DockItem(Icons.Rounded.GridOn, "Lưới", active = s.grid) {
                    store.update { it.copy(grid = !it.grid) }
                }
            }

            // ── look picker ───────────────────────────────────────────
            PresetPicker(
                presets = allPresets,
                selectedId = preset.id,
                onSelect = { p -> store.update { it.copy(presetId = p.id) } },
                onLongPress = { p -> if (p.isUserLut) lutToDelete = p },
            )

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
                    Icons.Rounded.Cameraswitch,
                    "Đổi camera",
                    size = 56.dp,
                    modifier = Modifier.rotate(turn),
                ) {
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
            style = UiLabel.copy(fontSize = 30.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp, color = Color.White, shadow = Lcd.shadow),
        )
    }
}

@Composable
private fun ZoomCapsule(cam: VintageCamera, modifier: Modifier) {
    val zoom by cam.zoom.collectAsStateWithLifecycle()
    val stops = listOf(1f, 2f, 4f).filter { it <= zoom.max + 0.01f }
    if (stops.size < 2) return
    Row(
        modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        stops.forEach { z ->
            val next = stops.firstOrNull { it > z } ?: Float.MAX_VALUE
            val selected = zoom.ratio >= z - 0.05f && zoom.ratio < next - 0.05f
            val bg by animateColorAsState(if (selected) Color.White.copy(alpha = 0.2f) else Color.Transparent, label = "zbg")
            Box(
                Modifier
                    .size(if (selected) 38.dp else 32.dp)
                    .align(Alignment.CenterVertically)
                    .clip(CircleShape)
                    .background(bg)
                    .clickable { cam.setZoom(z) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (selected && abs(zoom.ratio - z) > 0.05f) String.format(Locale.US, "%.1f×", zoom.ratio)
                    else if (selected) "${z.toInt()}×" else "${z.toInt()}",
                    style = UiLabel.copy(fontSize = if (selected) 12.sp else 11.sp, fontWeight = FontWeight.Bold, color = if (selected) Amber else Color.White),
                )
            }
        }
    }
}

@Composable
private fun DockItem(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(if (active) Amber else Color.White, label = "dock")
    Column(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp)
            .width(44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, style = UiCaption.copy(color = tint.copy(alpha = if (active) 1f else 0.75f)), maxLines = 1)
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
        contentPadding = PaddingValues(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(presets, key = { _, p -> p.id }) { _, p ->
            val selected = p.id == selectedId
            val swatch = remember(p) { PresetSwatch.of(p) }
            val fg by animateColorAsState(if (selected) OnLight else Color.White.copy(alpha = 0.8f), label = "pfg")
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .then(
                        if (selected) Modifier.glass(RoundedCornerShape(50), GlassTone.LIGHT)
                        else Modifier.glass(RoundedCornerShape(50), GlassTone.CLEAR)
                    )
                    .combinedClickable(onClick = { onSelect(p) }, onLongClick = { onLongPress(p) })
                    .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Brush.sweepGradient(swatch + swatch.first()))
                        .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (p.isUserLut) "◆ ${p.name}" else p.name,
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
                ) { Icon(Icons.Rounded.SystemUpdate, null, tint = Amber, modifier = Modifier.size(18.dp)) }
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
                    ) { Icon(Icons.Rounded.Close, "Để sau", tint = SilverDark, modifier = Modifier.size(18.dp)) }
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
    Box(
        Modifier
            .size(56.dp)
            .glass(RoundedCornerShape(18.dp), GlassTone.CLEAR)
            .clickable(enabled = shot != null) { shot?.let(onOpen) },
        contentAlignment = Alignment.Center,
    ) {
        if (shot != null) {
            Image(
                bitmap = shot.thumbnail.asImageBitmap(),
                contentDescription = "Ảnh vừa chụp",
                modifier = Modifier.fillMaxSize().padding(3.dp).clip(RoundedCornerShape(15.dp)),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(Icons.Rounded.PhotoLibrary, null, tint = Color.White.copy(alpha = 0.35f), modifier = Modifier.size(22.dp))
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
                Icon(Icons.Rounded.CameraAlt, null, tint = Amber, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text("Vintage Cam", style = UiLabel.copy(fontSize = 30.sp, fontWeight = FontWeight.Black, color = Color.White))
            Spacer(Modifier.height(8.dp))
            Text(
                "Màu máy ảnh CCD đầu những năm 2000.\nCho phép camera để bắt đầu chụp.",
                style = UiLabel.copy(color = SilverDark, fontWeight = FontWeight.Normal, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            Spacer(Modifier.height(32.dp))
            GlassButton("Cho phép camera", Modifier.fillMaxWidth(0.8f), icon = Icons.Rounded.AutoAwesome, onClick = onRequest)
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
    ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
    ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
    else -> Icons.Rounded.FlashOff
}

private fun flashLabel(mode: Int, front: Boolean): String = when (mode) {
    ImageCapture.FLASH_MODE_ON -> if (front) "Flash màn hình: bật" else "Flash: bật"
    ImageCapture.FLASH_MODE_AUTO -> if (front) "Flash màn hình: tự động" else "Flash: tự động"
    else -> "Flash: tắt"
}

private fun wbIcon(wb: WhiteBalance): ImageVector = when (wb) {
    WhiteBalance.AUTO -> Icons.Rounded.WbAuto
    WhiteBalance.DAYLIGHT -> Icons.Rounded.WbSunny
    WhiteBalance.CLOUDY -> Icons.Rounded.WbCloudy
    WhiteBalance.TUNGSTEN -> Icons.Rounded.WbIncandescent
    WhiteBalance.FLUORESCENT -> Icons.Rounded.WbIridescent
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
