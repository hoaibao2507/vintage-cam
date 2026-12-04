package com.vintagecam.app.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.media.MediaActionSound
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.material.icons.outlined.Palette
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vintagecam.app.camera.Gallery
import com.vintagecam.app.camera.GlViewfinder
import com.vintagecam.app.camera.LutStore
import com.vintagecam.app.camera.PowerGuard
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.SettingsStore
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.app.settings.WhiteBalance
import com.vintagecam.app.update.AppUpdater
import com.vintagecam.filter.Look
import com.vintagecam.filter.Preset
import com.vintagecam.filter.Presets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val ViewfinderCorner = 24.dp
private enum class Drawer { NONE, EV, INTENSITY }

@Composable
fun CameraScreen(
    cam: VintageCamera,
    store: SettingsStore,
    luts: LutStore,
    shutterKeys: Flow<Unit>,
    /** The phone's turn from upright (0/90/180/270), for the icons. */
    deviceTurn: StateFlow<Int>,
) {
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
    /** The in-app film strip, newest first: shots still saving, then the app's saved photos. */
    var photos by remember { mutableStateOf<List<Photo>>(emptyList()) }
    val shotKeys = remember { longArrayOf(0L) }
    /** Shots whose capture failed: a postview snapshot arriving after that must not bring them back. */
    val failedShots = remember { HashSet<Long>() }
    var viewerOpen by remember { mutableStateOf(false) }
    var viewerStart by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var hintGen by remember { mutableIntStateOf(0) }
    /** Photos picked for re-colouring: the import screen is open while this is set. */
    var importUris by remember { mutableStateOf<List<Uri>?>(null) }
    /** Holding the look's name: the viewfinder shows the picture without the look. */
    var comparing by remember { mutableStateOf(false) }
    var focus by remember { mutableStateOf<FocusMark?>(null) }
    /** Bumped by every touch on the focus mark (exposure drags), to keep it up a while longer. */
    var focusTouch by remember { mutableIntStateOf(0) }
    /** Exposure while dragging on the picture, unrounded (the setting snaps to ⅓ EV). */
    var evDrag by remember { mutableFloatStateOf(0f) }
    var vfSize by remember { mutableStateOf(IntSize(1, 1)) }
    /** A photo deleted in the viewer but not yet from the phone: it can still be undone. */
    var pendingDelete by remember { mutableStateOf<PendingDelete?>(null) }
    var countdown by remember { mutableIntStateOf(0) }
    var screenFlash by remember { mutableStateOf(false) }
    var drawer by remember { mutableStateOf(Drawer.NONE) }
    var tuneOpen by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var lutToDelete by remember { mutableStateOf<Preset?>(null) }
    var flipTurns by remember { mutableIntStateOf(0) }
    val blink = remember { Animatable(0f) }
    val front = lens == CameraSelector.LENS_FACING_FRONT
    val aeAfLocked by cam.aeAfLocked.collectAsStateWithLifecycle()
    val turn by deviceTurn.collectAsStateWithLifecycle()
    val iconTurn = rememberIconTurn(turn)

    fun showHint(text: String) {
        hint = text
        hintGen++
    }

    suspend fun refreshPhotos() {
        val stored = withContext(Dispatchers.IO) { Gallery.recent(context) }
        // a photo waiting to be deleted is still in the gallery: keep it out of the list
        val hidden = pendingDelete?.photo?.uri
        photos = mergePhotos(photos, if (hidden == null) stored else stored.filterNot { it == hidden })
    }

    // ── deleting with undo ──
    /** Only needed if the system wants the user to confirm (e.g. the app was reinstalled). */
    var awaitingSystem by remember { mutableStateOf<PendingDelete?>(null) }
    val systemDelete = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val p = awaitingSystem
        awaitingSystem = null
        // declined: the photo is still there, so it comes back
        if (r.resultCode != Activity.RESULT_OK && p != null) photos = restored(photos, p)
    }

    fun commitDelete(p: PendingDelete) {
        val uri = p.photo.uri ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Gallery.delete(context, uri) } }
            result.onFailure { e ->
                val sender: IntentSender? = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> runCatching {
                        MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender
                    }.getOrNull()
                    e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                    else -> null
                }
                if (sender != null) {
                    awaitingSystem = p
                    systemDelete.launch(IntentSenderRequest.Builder(sender).build())
                } else {
                    photos = restored(photos, p)
                    message = "Không xóa được ảnh"
                }
            }
        }
    }

    /** Deletes whatever is waiting now, without the undo window (the viewer closed, the app left). */
    fun flushDelete() {
        pendingDelete?.let {
            pendingDelete = null
            commitDelete(it)
        }
    }

    fun deleteWithUndo(photo: Photo) {
        flushDelete()
        val index = photos.indexOfFirst { it.key == photo.key }
        if (index < 0) return
        photos = photos.filterNot { it.key == photo.key }
        pendingDelete = PendingDelete(photo, index)
    }

    fun undoDelete(): Int? {
        val p = pendingDelete ?: return null
        pendingDelete = null
        photos = restored(photos, p)
        return p.index.coerceIn(0, photos.lastIndex)
    }

    LaunchedEffect(pendingDelete) {
        val p = pendingDelete ?: return@LaunchedEffect
        delay(UNDO_MS)
        if (pendingDelete === p) flushDelete()
    }

    fun closeViewer() {
        viewerOpen = false
        flushDelete()
    }

    fun openViewer(index: Int) {
        if (photos.isEmpty()) return
        drawer = Drawer.NONE
        tuneOpen = false
        viewerStart = index
        viewerOpen = true
        scope.launch { refreshPhotos() }
    }

    // Heat and Battery Saver: the viewfinder backs off before the system has to throttle.
    val power = remember { PowerGuard(context.applicationContext) }
    // Only while the app is on screen: in the background the camera is off anyway.
    DisposableEffect(power, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> power.start()
                Lifecycle.Event.ON_STOP -> power.stop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            power.stop()
        }
    }
    val powerStatus by power.status.collectAsStateWithLifecycle()
    // Back off at once, but only work harder again after things have stayed calm for a while,
    // so a phone hovering at a threshold doesn't keep resizing the viewfinder.
    var powerLevel by remember { mutableStateOf(PowerGuard.Level.NORMAL) }
    LaunchedEffect(powerStatus.level) {
        val target = powerStatus.level
        if (target < powerLevel) delay(20_000)
        if (target > powerLevel) powerStatus.reason?.let { showHint("$it: khung ngắm giảm tải") }
        powerLevel = target
    }
    LaunchedEffect(powerLevel, glView) {
        glView?.setQuality(powerLevel.ordinal)
        cam.lcdMaxFps = when (powerLevel) {
            PowerGuard.Level.NORMAL -> 20
            PowerGuard.Level.WARM -> 12
            PowerGuard.Level.HOT -> 8
        }
        // The sensor too: fewer frames for the sensor, the ISP and the viewfinder at once.
        cam.setMaxFrameRate(
            when (powerLevel) {
                PowerGuard.Level.NORMAL -> null
                PowerGuard.Level.WARM -> 24
                PowerGuard.Level.HOT -> 15
            },
        )
    }

    // The viewer covers the viewfinder: after a moment, let the camera sleep. A quick look
    // keeps it running so closing the viewer doesn't flash black.
    var cameraAsleep by remember { mutableStateOf(false) }
    val covered = viewerOpen || importUris != null
    LaunchedEffect(covered) {
        if (covered) {
            delay(1500)
            cameraAsleep = true
        } else {
            cameraAsleep = false
        }
    }
    // Meanwhile the viewfinder stops drawing as soon as the viewer has grown over it: rendering
    // the look (and, in LCD mode, running the CPU engine) under an opaque screen made the
    // viewer's opening and first swipes stutter. Uncovering redraws the last frame at once.
    var viewfinderHidden by remember { mutableStateOf(false) }
    LaunchedEffect(covered) {
        if (covered) {
            delay(VIEWER_OPEN_MS)
            viewfinderHidden = true
        } else {
            viewfinderHidden = false
        }
    }
    LaunchedEffect(viewfinderHidden, glView) {
        glView?.hidden = viewfinderHidden
        cam.lcdPaused = viewfinderHidden
    }

    LaunchedEffect(Unit) { luts.load() }
    LaunchedEffect(Unit) { refreshPhotos() }
    LaunchedEffect(Unit) { AppUpdater.check(context, manual = false) }
    LaunchedEffect(look) { cam.look = look }
    LaunchedEffect(comparing) { cam.compare = comparing }
    // a new session (other lens, woken up, rebound) starts with no focus mark
    LaunchedEffect(lens, cameraAsleep, bindGen) { focus = null }
    // The focus mark stays a moment after the last touch; a locked one stays until released.
    LaunchedEffect(focus?.id, focusTouch, aeAfLocked) {
        val f = focus ?: return@LaunchedEffect
        if (f.lock && aeAfLocked) return@LaunchedEffect
        delay(if (f.lock) 6000 else 2500)
        if (focus?.id == f.id) focus = null
    }
    // The saving ring only shows when saving runs long (a burst queueing up, a slow or hot
    // phone): each shot can already be viewed from its thumbnail, so a ring at every shot only
    // made the camera look slow.
    var slowSave by remember { mutableStateOf(false) }
    LaunchedEffect(pendingSaves > 0) {
        slowSave = false
        if (pendingSaves > 0) {
            delay(SLOW_SAVE_MS)
            slowSave = true
        }
    }
    LaunchedEffect(stamp) { cam.stamp = stamp }
    LaunchedEffect(s.resolution, s.ratio, s.jpeg, s.saveTo) {
        cam.output = VintageCamera.Output(s.resolution.longSide, s.ratio, s.jpeg.value, s.saveTo.relativePath)
    }
    LaunchedEffect(s.flash) { cam.setFlash(s.flash) }
    LaunchedEffect(s.ev) { cam.setEv(s.ev) }
    LaunchedEffect(s.wb) { cam.setWhiteBalance(s.wb) }
    LaunchedEffect(s.lowLight) { cam.setLowLightBoost(s.lowLight) }
    val lowLightSupported by cam.lowLightSupported.collectAsStateWithLifecycle()
    val bokehSupported by cam.bokehSupported.collectAsStateWithLifecycle()
    // The still stream is sized to the chosen resolution and portrait mode is a different
    // camera selector, so changing either rebinds the camera.
    LaunchedEffect(lens, smooth, glView, bindGen, s.resolution, s.bokeh, cameraAsleep) {
        if (cameraAsleep) {
            cam.unbind()
            return@LaunchedEffect
        }
        if (smooth && glView == null) return@LaunchedEffect
        val mode = if (smooth) ViewfinderMode.SMOOTH else ViewfinderMode.LCD
        cam.bind(owner, lens, mode, if (smooth) glView else null, s.resolution.longSide, s.bokeh) { message = it }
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
                // leaving the app ends the undo window
                Lifecycle.Event.ON_STOP -> flushDelete()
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
        // the postview is taken from the viewfinder: it must show the look
        comparing = false
        drawer = Drawer.NONE
        tuneOpen = false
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
                    // Waiting shots only hold their JPEG; still, don't let a burst queue up too many.
                    while (pendingSaves >= 4) delay(40)
                    sound.play(MediaActionSound.SHUTTER_CLICK)
                    // shutter dim: hold 80 ms, then lift
                    launch { blink.snapTo(0.6f); delay(80); blink.animateTo(0f, tween(160)) }
                    pendingSaves++
                    val key = ++shotKeys[0]
                    // Postview: the viewfinder frame of this moment shows at once, and the
                    // developed shot replaces it a moment later.
                    val askedAt = SystemClock.uptimeMillis()
                    val onSnapshot: (Bitmap?) -> Unit = { bmp ->
                        // Late (the viewfinder was paused) or the shot already failed: drop it.
                        if (bmp != null && SystemClock.uptimeMillis() - askedAt < POSTVIEW_MAX_WAIT_MS && key !in failedShots) {
                            photos = withShotPicture(photos, key, bmp.asImageBitmap(), replace = false)
                        }
                    }
                    val view = glView
                    if (smooth && view != null) view.snapshot(POSTVIEW_SIDE, onSnapshot)
                    else onSnapshot(cam.lcdSnapshot(POSTVIEW_SIDE))
                    val ok = cam.captureAwait(
                        // A small developed copy arrives next: it takes the snapshot's place.
                        onPreview = { bmp -> photos = withShotPicture(photos, key, bmp.asImageBitmap(), replace = true) },
                        onSaved = { shot ->
                            pendingSaves--
                            photos = if (photos.any { it.key == key }) {
                                photos.map { if (it.key == key) it.copy(uri = shot.uri) else it }
                            } else {
                                trimPreviews(listOf(Photo(key, shot.uri, shot.thumbnail.asImageBitmap())) + photos)
                            }
                        },
                        onFailure = { msg ->
                            message = msg
                            pendingSaves--
                            failedShots += key
                            photos = photos.filterNot { it.key == key && it.uri == null }
                        },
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
    LaunchedEffect(Unit) {
        shutterKeys.collect {
            // In the viewer the camera may be asleep: a press first brings the viewfinder back.
            when {
                importUris != null -> Unit
                viewerOpen -> closeViewer()
                else -> shoot()
            }
        }
    }

    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) {
            drawer = Drawer.NONE
            tuneOpen = false
            importUris = uris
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

    // Soft pools of light behind the glass: the look's own colour, amber, and a cool shadow.
    val ambient by animateColorAsState(PresetSwatch.ambient(preset), tween(600), label = "ambient")
    val haptic = rememberHaptic()
    // The glass panels over the picture register here; the GPU viewfinder frosts what is behind them.
    val frost = remember { FrostRegistry() }
    var glOrigin by remember { mutableStateOf(Offset.Zero) }

    fun toggleTune() {
        haptic(false)
        tuneOpen = !tuneOpen
        if (!tuneOpen) drawer = Drawer.NONE
    }

    CompositionLocalProvider(LocalFrost provides frost, LocalIconTurn provides iconTurn) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(CanvasColor)
                    drawRect(
                        Brush.radialGradient(
                            listOf(ambient.copy(alpha = 0.20f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.34f),
                            radius = size.maxDimension * 0.55f,
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(Accent.copy(alpha = 0.16f), Color.Transparent),
                            center = Offset(size.width * 0.95f, size.height * 0.98f),
                            radius = size.width,
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(Color(0xFF5B7CFF).copy(alpha = 0.14f), Color.Transparent),
                            center = Offset(0f, size.height * 0.86f),
                            radius = size.width * 0.95f,
                        )
                    )
                },
        ) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {

                // ── top bar: what to shoot with (left), how to tune it (right) ──
                val update by AppUpdater.state.collectAsStateWithLifecycle()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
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
                    }
                    Spacer(Modifier.weight(1f))
                    GlassGroup {
                        GroupIconButton(Icons.Outlined.Tune, "Chỉnh ảnh", active = tuneOpen) { toggleTune() }
                        Box {
                            GroupIconButton(Icons.Outlined.Settings, "Cài đặt") { showSettings = true }
                            if (update is AppUpdater.State.Available) {
                                Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(7.dp).clip(CircleShape).background(Accent))
                            }
                        }
                    }
                }

                // ── the picture; only short-lived things float on it ───────
                Box(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .aspectRatio(s.ratio.portrait)
                            .clip(RoundedCornerShape(ViewfinderCorner))
                            .onSizeChanged { vfSize = it }
                            .viewfinderGestures(
                                onTap = { o ->
                                    evDrag = store.state.value.ev
                                    val id = System.nanoTime()
                                    focus = FocusMark(o, id, lock = false)
                                    cam.focusAt(o.x / vfSize.width, o.y / vfSize.height, vfSize.width.toFloat() / vfSize.height) { ok ->
                                        focus = focus?.takeIf { it.id == id }?.copy(state = if (ok) FocusMark.State.FOUND else FocusMark.State.MISSED)
                                    }
                                },
                                onLongPress = { o ->
                                    haptic(true)
                                    evDrag = store.state.value.ev
                                    val id = System.nanoTime()
                                    focus = FocusMark(o, id, lock = true)
                                    cam.focusAt(o.x / vfSize.width, o.y / vfSize.height, vfSize.width.toFloat() / vfSize.height, lock = true) { ok ->
                                        focus = focus?.takeIf { it.id == id }?.copy(state = if (ok) FocusMark.State.FOUND else FocusMark.State.MISSED)
                                    }
                                },
                                canDragExposure = { focus != null },
                                onExposureDrag = { share ->
                                    evDrag += share * EV_PER_HEIGHT
                                    val next = ((evDrag * 3).roundToInt() / 3f).coerceIn(-2f, 2f)
                                    evDrag = evDrag.coerceIn(-2f, 2f)
                                    if (abs(next - store.state.value.ev) > 0.01f) {
                                        haptic(false)
                                        store.update { it.copy(ev = next) }
                                    }
                                    focusTouch++
                                },
                                onExposureDragEnd = { evDrag = store.state.value.ev },
                                onZoom = { z -> cam.setZoom(cam.zoom.value.ratio * z) },
                            )
                            .onGloballyPositioned { glOrigin = it.positionInRoot() },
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
                                    v.compare = comparing
                                    v.mirror = front
                                    v.stamp = stamp?.let { GlViewfinder.Stamp(it.text(), it.color) }
                                    v.setFrostRects(frost.toArray(glOrigin))
                                },
                                onRelease = { if (glView === it) glView = null },
                            )
                        } else {
                            LcdPreview(cam)
                        }
                        if (s.grid) GridOverlay()
                        focus?.let { FocusMarker(it, locked = it.lock && aeAfLocked, ev = s.ev, viewWidth = vfSize.width) }

                        // the camera's info line, as on a compact's screen (out of the way of the tune panel)
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !tuneOpen && !comparing,
                            enter = fadeIn(uiTween()),
                            exit = fadeOut(uiTween()),
                            modifier = Modifier.align(Alignment.TopCenter),
                        ) {
                            LcdStatusStrip(s, locked = aeAfLocked)
                        }
                        if (comparing) {
                            Text(
                                "ẢNH GỐC · KHÔNG CÓ TÔNG",
                                style = UiLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 12.dp)
                                    .frosted("compare")
                                    .glass(RoundedCornerShape(50), GlassTone.DARK)
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }

                        // hairline that separates the picture from the canvas
                        Box(Modifier.fillMaxSize().border(1.dp, BorderSubtle, RoundedCornerShape(ViewfinderCorner)))

                        UpdateBanner(Modifier.align(Alignment.TopCenter).padding(top = 8.dp))

                        // short feedback after toggling a control
                        // (fully qualified: the outer Column's scope would otherwise be picked)
                        androidx.compose.animation.AnimatedVisibility(
                            visible = hint != null,
                            enter = fadeIn(uiTween()) + slideInVertically(uiTween()) { -it / 2 },
                            exit = fadeOut(uiTween()),
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 42.dp),
                        ) {
                            Text(
                                hint ?: "",
                                style = UiLabel,
                                modifier = Modifier
                                    .frosted("hint")
                                    .glass(RoundedCornerShape(50), GlassTone.DARK)
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }

                        if (countdown > 0) {
                            Text("$countdown", style = LcdBig, modifier = Modifier.align(Alignment.Center).turnWithDevice())
                        }
                        PresetNameFlash(preset.name, Modifier.align(Alignment.Center).turnWithDevice())
                        message?.let {
                            Text(
                                it,
                                style = UiLabel,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(28.dp)
                                    .glass(RoundedCornerShape(22.dp), GlassTone.DARK)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }

                        // bottom: the tune panel, when it is open
                        Column(
                            Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp).padding(bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AnimatedVisibility(
                                visible = tuneOpen,
                                enter = fadeIn(uiTween()) + slideInVertically(uiTween()) { it / 3 },
                                exit = fadeOut(uiTween()) + slideOutVertically(uiTween()) { it / 3 },
                            ) {
                                TunePanel(
                                    s = s,
                                    look = look,
                                    preset = preset,
                                    store = store,
                                    drawer = drawer,
                                    onDrawer = { drawer = it },
                                    haptic = haptic,
                                    showHint = ::showHint,
                                    onImport = {
                                        pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    },
                                )
                            }
                        }

                        // shutter dim, read in the draw phase only
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.Black))
                    }
                }

                // ── zoom steps: a small glass capsule floating just above the dock ──
                ZoomCapsule(cam, haptic, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp))

                // ── dock: the looks, then the shutter row ─────────────────
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .padding(bottom = 8.dp)
                        .glass(RoundedCornerShape(34.dp), GlassTone.CLEAR)
                        .padding(top = 6.dp, bottom = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PresetCarousel(
                        presets = allPresets,
                        selectedId = preset.id,
                        onSelect = { p -> store.update { it.copy(presetId = p.id) } },
                        // tapping the look in the middle opens its strength slider
                        onTapSelected = {
                            haptic(false)
                            if (tuneOpen && drawer == Drawer.INTENSITY) {
                                tuneOpen = false
                                drawer = Drawer.NONE
                            } else {
                                tuneOpen = true
                                drawer = Drawer.INTENSITY
                            }
                        },
                        onHold = { on ->
                            if (on) haptic(false)
                            comparing = on
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 26.dp).padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Thumbnail(photos.firstOrNull(), saving = slowSave) { openViewer(0) }
                        Spacer(Modifier.weight(1f))
                        ShutterButton(enabled = !busy, countdown = countdown, onClick = shoot)
                        Spacer(Modifier.weight(1f))
                        FlipCameraButton(flipTurns) {
                            haptic(false)
                            flipTurns++
                            lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                            else CameraSelector.LENS_FACING_BACK
                        }
                    }
                }
            }

            // Front-camera "flash": the whole screen turns white for the shot.
            if (screenFlash) Box(Modifier.fillMaxSize().background(Color.White))

            // The photos, viewed in the app; it grows out of the thumbnail in the bottom-left corner.
            // (fully qualified, like above: keeps the call unscoped)
            androidx.compose.animation.AnimatedVisibility(
                visible = viewerOpen && (photos.isNotEmpty() || pendingDelete != null),
                enter = fadeIn(tween(200)) + scaleIn(tween(260), initialScale = 0.88f, transformOrigin = ThumbOrigin),
                exit = fadeOut(tween(180)) + scaleOut(tween(220), targetScale = 0.92f, transformOrigin = ThumbOrigin),
            ) {
                PhotoViewer(
                    photos = photos,
                    startIndex = viewerStart,
                    onClose = ::closeViewer,
                    onDelete = ::deleteWithUndo,
                    undoPending = pendingDelete != null,
                    onUndo = ::undoDelete,
                )
            }

            importUris?.let { uris ->
                ImportFlow(
                    uris = uris,
                    presets = allPresets,
                    startPreset = preset,
                    settings = s,
                    stamp = stamp,
                    subjects = cam.subjects,
                    onSaved = { shot ->
                        photos = trimPreviews(listOf(Photo(++shotKeys[0], shot.uri, shot.thumbnail.asImageBitmap())) + photos)
                    },
                    onFinish = { msg ->
                        importUris = null
                        if (msg != null) message = msg
                    },
                )
            }
        }
    }

    if (showSettings) {
        SettingsSheet(
            s = s,
            store = store,
            luts = lutPresets,
            lowLightSupported = lowLightSupported,
            bokehSupported = bokehSupported,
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

/**
 * The tune panel: a slider when exposure or colour strength is open, then eight square controls.
 * Everything that used to sit in a row of pills under the picture lives here, out of the way.
 */
@Composable
private fun TunePanel(
    s: AppSettings,
    look: Look,
    preset: Preset,
    store: SettingsStore,
    drawer: Drawer,
    onDrawer: (Drawer) -> Unit,
    haptic: (Boolean) -> Unit,
    showHint: (String) -> Unit,
    onImport: () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .frosted("tune", 28.dp)
            .glass(shape, GlassTone.DARK)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(visible = drawer != Drawer.NONE) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (drawer == Drawer.EV) {
                    Text("EV", style = UiCaption, modifier = Modifier.width(30.dp))
                    GlassSlider(
                        value = s.ev,
                        onValueChange = { v -> store.update { it.copy(ev = (v * 3).roundToInt() / 3f) } },
                        valueRange = -2f..2f,
                        steps = 11,
                        modifier = Modifier.weight(1f),
                    )
                    Text(evLabel(s.ev), style = Spec.copy(color = Accent, textAlign = TextAlign.End), modifier = Modifier.width(42.dp))
                } else {
                    Text("Màu", style = UiCaption, modifier = Modifier.width(30.dp))
                    GlassSlider(
                        value = look.intensity,
                        onValueChange = { v ->
                            store.update { it.copy(intensities = it.intensities + (preset.id to (v * 20).roundToInt() / 20f)) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text("${(look.intensity * 100).roundToInt()}%", style = Spec.copy(color = Accent, textAlign = TextAlign.End), modifier = Modifier.width(42.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TuneTile(
                Icons.Outlined.Exposure, evLabel(s.ev), "Bù sáng", Modifier.weight(1f),
                active = abs(s.ev) > 0.01f, open = drawer == Drawer.EV,
            ) {
                haptic(false)
                onDrawer(if (drawer == Drawer.EV) Drawer.NONE else Drawer.EV)
            }
            TuneTile(
                Icons.Outlined.Palette, "${(look.intensity * 100).roundToInt()}%", "Độ đậm màu", Modifier.weight(1f),
                active = look.intensity < 0.99f, open = drawer == Drawer.INTENSITY,
            ) {
                haptic(false)
                onDrawer(if (drawer == Drawer.INTENSITY) Drawer.NONE else Drawer.INTENSITY)
            }
            TuneTile(Icons.Outlined.AspectRatio, s.ratio.label, "Tỉ lệ khung", Modifier.weight(1f)) {
                haptic(false)
                val next = AspectRatio.entries[(s.ratio.ordinal + 1) % AspectRatio.entries.size]
                store.update { it.copy(ratio = next) }
                showHint("Tỉ lệ ${next.label}")
            }
            TuneTile(wbIcon(s.wb), wbShort(s.wb), "Cân bằng trắng", Modifier.weight(1f), active = s.wb != WhiteBalance.AUTO) {
                haptic(false)
                val next = WhiteBalance.entries[(s.wb.ordinal + 1) % WhiteBalance.entries.size]
                store.update { it.copy(wb = next) }
                showHint("Cân bằng trắng: ${if (next == WhiteBalance.AUTO) "tự động" else next.label}")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TuneTile(Icons.Outlined.CalendarToday, "Ngày", "In ngày", Modifier.weight(1f), active = s.dateOn) {
                haptic(false)
                store.update { it.copy(dateOn = !it.dateOn) }
                showHint(if (!s.dateOn) "In ngày: bật" else "In ngày: tắt")
            }
            TuneTile(
                Icons.Outlined.BurstMode, if (s.burst > 1) "×${s.burst}" else "Đơn", "Chụp liên tiếp",
                Modifier.weight(1f), active = s.burst > 1,
            ) {
                haptic(false)
                val next = when (s.burst) { 1 -> 3; 3 -> 5; else -> 1 }
                store.update { it.copy(burst = next) }
                showHint(if (next == 1) "Chụp đơn" else "Chụp liên tiếp ×$next")
            }
            TuneTile(Icons.Outlined.GridOn, "Lưới", "Lưới bố cục", Modifier.weight(1f), active = s.grid) {
                haptic(false)
                store.update { it.copy(grid = !it.grid) }
                showHint(if (!s.grid) "Lưới: bật" else "Lưới: tắt")
            }
            TuneTile(Icons.Outlined.PhotoLibrary, "Nhập", "Áp màu cho ảnh có sẵn", Modifier.weight(1f)) {
                haptic(false)
                onImport()
            }
        }
    }
}

/** A photo taken off the film strip, and where it was, while its deletion can be undone. */
private data class PendingDelete(val photo: Photo, val index: Int)

/** [p]'s photo back in its place. */
private fun restored(photos: List<Photo>, p: PendingDelete): List<Photo> {
    if (photos.any { it.key == p.photo.key }) return photos
    return photos.toMutableList().apply { add(p.index.coerceIn(0, size), p.photo) }
}

/** How long a deletion can be undone. */
private const val UNDO_MS = 4000L

/** The viewer's opening animation (scale 260 ms), plus a frame: after it the viewfinder is covered. */
private const val VIEWER_OPEN_MS = 300L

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
            style = UiLabel.copy(fontSize = 30.sp, fontWeight = FontWeight.Light, letterSpacing = 9.sp, color = TextPrimary, shadow = Lcd.shadow),
        )
    }
}

@Composable
private fun ZoomCapsule(cam: VintageCamera, haptic: (Boolean) -> Unit, modifier: Modifier) {
    val zoom by cam.zoom.collectAsStateWithLifecycle()
    val stops = listOf(1f, 2f, 4f).filter { it <= zoom.max + 0.01f }
    if (stops.size < 2) return
    Row(
        modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        stops.forEach { z ->
            val next = stops.firstOrNull { it > z } ?: Float.MAX_VALUE
            val selected = zoom.ratio >= z - 0.05f && zoom.ratio < next - 0.05f
            val bead by animateFloatAsState(if (selected) 1f else 0f, uiTween(), label = "zbead")
            val fg by animateColorAsState(if (selected) Accent else TextPrimary, uiTween(), label = "zfg")
            Box(
                Modifier
                    .height(38.dp)
                    .widthIn(min = 52.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable {
                        if (!selected) haptic(false)
                        cam.setZoom(z)
                    },
                contentAlignment = Alignment.Center,
            ) {
                // the chosen step: a faint amber disc behind the number
                if (bead > 0.01f) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .graphicsLayer { alpha = bead; scaleX = 0.8f + 0.2f * bead; scaleY = 0.8f + 0.2f * bead }
                            .background(Accent.copy(alpha = 0.20f), RoundedCornerShape(50)),
                    )
                }
                Text(
                    if (selected && abs(zoom.ratio - z) > 0.05f) String.format(Locale.US, "%.1f×", zoom.ratio)
                    else if (selected) "${z.toInt()}×" else "${z.toInt()}",
                    style = Spec.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = fg),
                    modifier = Modifier.padding(horizontal = 10.dp).turnWithDevice(),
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
                .glass(RoundedCornerShape(24.dp), GlassTone.DARK, elevation = 12.dp)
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
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.22f)
        val w = size.width
        val h = size.height
        for (i in 1..2) {
            drawLine(c, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 0.6.dp.toPx())
            drawLine(c, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 0.6.dp.toPx())
        }
    }
}

/** Its own composable, so the half-turn animation redraws only this button, not the screen. */
@Composable
private fun FlipCameraButton(turns: Int, onClick: () -> Unit) {
    val turn by animateFloatAsState(turns * 180f, tween(380), label = "flip")
    GlassIconButton(
        Icons.Outlined.Cameraswitch,
        "Đổi camera",
        size = 50.dp,
        tone = GlassTone.CLEAR,
        iconRotation = turn,
        onClick = onClick,
    )
}

/** Where the photo viewer grows from: the thumbnail, bottom-left. */
private val ThumbOrigin = TransformOrigin(0.14f, 0.93f)

/** Long side of the postview snapshot: plenty for the thumbnail and a first look in the viewer. */
private const val POSTVIEW_SIDE = 720
/** A snapshot answered later than this (the viewfinder was paused) is out of date. */
private const val POSTVIEW_MAX_WAIT_MS = 1000L
/** Photos saving for longer than this, without a break, bring up the saving ring. */
private const val SLOW_SAVE_MS = 1500L

/**
 * The newest photo in a glass frame; tap to view it in the app. It pops in as soon as the quick
 * preview of a shot is ready, and an aqua ring turns while [saving] runs long.
 */
@Composable
private fun Thumbnail(photo: Photo?, saving: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(17.dp)
    val image by produceState<ImageBitmap?>(photo?.preview, photo?.key, photo?.uri, photo?.preview) {
        value = photo?.preview
        val uri = photo?.uri
        if (value == null && uri != null) {
            value = withContext(Dispatchers.IO) {
                runCatching { Gallery.thumbnail(context, uri, 256).asImageBitmap() }.getOrNull()
            }
        }
    }
    val pop = remember { Animatable(1f) }
    LaunchedEffect(photo?.key) {
        if (photo != null && photo.key > 0) {
            pop.snapTo(0.6f)
            pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 500f))
        }
    }
    val interaction = remember { MutableInteractionSource() }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(54.dp)
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                .glass(shape, GlassTone.CLEAR)
                .clickable(interactionSource = interaction, indication = null, enabled = photo != null, onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            val img = image
            if (img != null) {
                Image(
                    bitmap = img,
                    contentDescription = "Xem ảnh vừa chụp",
                    modifier = Modifier.fillMaxSize().turnWithDevice(),
                    contentScale = ContentScale.Crop,
                )
                Box(Modifier.fillMaxSize().border(1.5.dp, Color.White.copy(alpha = 0.40f), shape))
            } else {
                Icon(Icons.Outlined.PhotoLibrary, null, tint = TextSecondary, modifier = Modifier.size(20.dp))
            }
        }
        AnimatedVisibility(saving, enter = fadeIn(uiTween()), exit = fadeOut(uiTween())) {
            SavingRing(Modifier.size(62.dp))
        }
    }
}

/** A short aqua arc running around the thumbnail while photos are being saved. */
@Composable
private fun SavingRing(modifier: Modifier) {
    val spin = rememberInfiniteTransition(label = "saving")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "savingAngle",
    )
    Canvas(modifier) {
        val w = 2.dp.toPx()
        drawArc(
            brush = Brush.sweepGradient(listOf(Color.Transparent, Accent, AccentBright)),
            startAngle = angle,
            sweepAngle = 110f,
            useCenter = false,
            style = Stroke(w, cap = StrokeCap.Round),
            topLeft = Offset(w / 2f, w / 2f),
            size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
        )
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
            Box(Modifier.size(88.dp).glass(RoundedCornerShape(30.dp), GlassTone.CLEAR), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.CameraAlt, null, tint = Amber, modifier = Modifier.size(38.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text("VINTAGE CAM", style = UiLabel.copy(fontSize = 24.sp, fontWeight = FontWeight.Light, letterSpacing = 6.sp, color = Color.White))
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
