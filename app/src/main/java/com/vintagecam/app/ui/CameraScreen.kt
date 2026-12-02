package com.vintagecam.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaActionSound
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Presets
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val Body = Color(0xFF161514)
private val Panel = Color(0xFF242321)
private val Silver = Color(0xFFC9CBCE)
private val SilverDark = Color(0xFF7E8287)
private val Orange = Color(0xFFFF8A2A)

private val Lcd = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 13.sp,
    color = Color.White,
    shadow = Shadow(Color.Black, Offset(1f, 1f), 3f),
)

@Composable
fun CameraScreen(cam: VintageCamera, shutterKeys: Flow<Unit>) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("vintagecam", Context.MODE_PRIVATE) }
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var preset by remember { mutableStateOf(Presets.byId(prefs.getString("preset", null))) }
    var dateOn by remember { mutableStateOf(prefs.getBoolean("date", true)) }
    var flash by remember { mutableIntStateOf(prefs.getInt("flash", ImageCapture.FLASH_MODE_OFF)) }
    var lens by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var busy by remember { mutableStateOf(false) }
    var lastShot by remember { mutableStateOf<VintageCamera.Shot?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var focus by remember { mutableStateOf<Offset?>(null) }
    val blink = remember { Animatable(0f) }
    val frame by cam.preview.collectAsStateWithLifecycle()

    LaunchedEffect(preset) { cam.preset = preset; prefs.edit().putString("preset", preset.id).apply() }
    LaunchedEffect(dateOn) { cam.dateStamp = dateOn; prefs.edit().putBoolean("date", dateOn).apply() }
    LaunchedEffect(flash) { cam.setFlash(flash); prefs.edit().putInt("flash", flash).apply() }
    LaunchedEffect(lens) { cam.bind(owner, lens) { message = it } }
    LaunchedEffect(message) { if (message != null) { delay(2800); message = null } }
    LaunchedEffect(focus) { if (focus != null) { delay(1200); focus = null } }

    val sound = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    DisposableEffect(Unit) { onDispose { sound.release() } }

    val shoot: () -> Unit = {
        if (!busy) {
            busy = true
            sound.play(MediaActionSound.SHUTTER_CLICK)
            scope.launch { blink.snapTo(0.9f); blink.animateTo(0f, tween(380)) }
            cam.takePhoto(
                onDone = { lastShot = it; busy = false },
                onFailure = { message = it; busy = false },
            )
        }
    }
    LaunchedEffect(Unit) { shutterKeys.collect { shoot() } }

    Column(
        Modifier
            .fillMaxSize()
            .background(Body)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // ── top bar ────────────────────────────────────────────────
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val flashEnabled = lens == CameraSelector.LENS_FACING_BACK
            Pill(
                text = "⚡ " + flashLabel(flash),
                active = flashEnabled && flash != ImageCapture.FLASH_MODE_OFF,
                dim = !flashEnabled,
            ) {
                if (flashEnabled) flash = nextFlash(flash)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "VINTAGE CAM",
                style = Lcd.copy(fontSize = 15.sp, letterSpacing = 3.sp, color = Silver, shadow = null),
            )
            Spacer(Modifier.weight(1f))
            Pill(text = "DATE", active = dateOn) { dateOn = !dateOn }
        }

        // ── viewfinder ─────────────────────────────────────────────
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black)
                .border(2.dp, Silver.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        focus = o
                        cam.focusAt(o.x / size.width, o.y / size.height)
                    }
                },
        ) {
            frame?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            if (frame == null) {
                Text("…", style = Lcd, modifier = Modifier.align(Alignment.Center))
            }

            // LCD overlay, like the info screen of an old compact.
            Column(Modifier.align(Alignment.TopStart).padding(10.dp)) {
                Text("▣ ${preset.name}", style = Lcd)
                if (flash != ImageCapture.FLASH_MODE_OFF && lens == CameraSelector.LENS_FACING_BACK) {
                    Text("⚡${flashLabel(flash)}", style = Lcd)
                }
            }
            Text("5M ▮▮▮▯", style = Lcd, modifier = Modifier.align(Alignment.TopEnd).padding(10.dp))
            if (busy) {
                Text("● SAVING", style = Lcd.copy(color = Orange), modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
            }
            message?.let {
                Text(
                    it,
                    style = Lcd.copy(fontSize = 12.sp),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                        .padding(10.dp),
                )
            }
            focus?.let { FocusBox(it) }
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = blink.value)))
        }

        // ── film / preset selector ─────────────────────────────────
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Presets.ALL.forEach { p ->
                Pill(text = p.name, active = p.id == preset.id, big = true) { preset = p }
            }
        }

        Spacer(Modifier.weight(1f))

        // ── controls ───────────────────────────────────────────────
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumbnail(lastShot) { shot -> openInGallery(context, shot) { message = it } }
            Spacer(Modifier.weight(1f))
            ShutterButton(enabled = !busy, onClick = shoot)
            Spacer(Modifier.weight(1f))
            RoundButton("↻") {
                lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                else CameraSelector.LENS_FACING_BACK
            }
        }
        Text(
            DateStamp.text().trim() + "  ·  vol − / + = chụp",
            style = Lcd.copy(fontSize = 10.sp, color = SilverDark, shadow = null),
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
        )
    }
}

@Composable
private fun Pill(text: String, active: Boolean, dim: Boolean = false, big: Boolean = false, onClick: () -> Unit) {
    val bg = if (active) Orange else Panel
    val fg = when {
        dim -> SilverDark.copy(alpha = 0.5f)
        active -> Color(0xFF1A1208)
        else -> Silver
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, if (active) Orange else Silver.copy(alpha = 0.18f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = if (big) 16.dp else 12.dp, vertical = if (big) 9.dp else 6.dp),
    ) {
        Text(text, style = Lcd.copy(fontSize = if (big) 14.sp else 12.sp, color = fg, shadow = null, letterSpacing = 1.sp))
    }
}

@Composable
private fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "shutter")
    Box(
        Modifier
            .size(84.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color(0xFF5C5F63), Color(0xFF2A2B2D))))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(66.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xFFF4F5F6), Silver, Color(0xFF9A9EA3)),
                        center = Offset(70f, 60f),
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
        )
    }
}

@Composable
private fun RoundButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(58.dp)
            .clip(CircleShape)
            .background(Panel)
            .border(1.dp, Silver.copy(alpha = 0.2f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Lcd.copy(fontSize = 26.sp, color = Silver, shadow = null))
    }
}

@Composable
private fun Thumbnail(shot: VintageCamera.Shot?, onOpen: (VintageCamera.Shot) -> Unit) {
    Box(
        Modifier
            .size(58.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Panel)
            .border(1.dp, Silver.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
            .clickable(enabled = shot != null) { shot?.let(onOpen) },
    ) {
        shot?.let {
            Image(
                bitmap = it.thumbnail.asImageBitmap(),
                contentDescription = "Ảnh vừa chụp",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun FocusBox(at: Offset) {
    val half = 34.dp
    Canvas(
        Modifier
            .offset { IntOffset((at.x - half.toPx()).roundToInt(), (at.y - half.toPx()).roundToInt()) }
            .size(half * 2),
    ) {
        val c = Color(0xFF7CFF6B)
        val l = size.width * 0.28f
        val s = Stroke(width = 2.dp.toPx())
        val w = size.width
        val h = size.height
        // four corner brackets
        drawLine(c, Offset(0f, 0f), Offset(l, 0f), s.width); drawLine(c, Offset(0f, 0f), Offset(0f, l), s.width)
        drawLine(c, Offset(w, 0f), Offset(w - l, 0f), s.width); drawLine(c, Offset(w, 0f), Offset(w, l), s.width)
        drawLine(c, Offset(0f, h), Offset(l, h), s.width); drawLine(c, Offset(0f, h), Offset(0f, h - l), s.width)
        drawLine(c, Offset(w, h), Offset(w - l, h), s.width); drawLine(c, Offset(w, h), Offset(w, h - l), s.width)
        drawRect(c.copy(alpha = 0.12f), size = Size(w, h))
    }
}

@Composable
fun PermissionScreen(showSettings: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Body).windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("VINTAGE CAM", style = Lcd.copy(fontSize = 22.sp, letterSpacing = 4.sp, color = Silver, shadow = null))
        Spacer(Modifier.height(16.dp))
        Text(
            "App cần quyền dùng camera để chụp ảnh.",
            style = Lcd.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal, color = Silver, shadow = null),
        )
        Spacer(Modifier.height(24.dp))
        Pill(text = "CHO PHÉP CAMERA", active = true, big = true, onClick = onRequest)
        if (showSettings) {
            Spacer(Modifier.height(12.dp))
            Pill(text = "MỞ CÀI ĐẶT", active = false, big = true, onClick = onOpenSettings)
        }
        Spacer(Modifier.width(1.dp))
    }
}

private fun flashLabel(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_ON -> "ON"
    ImageCapture.FLASH_MODE_AUTO -> "AUTO"
    else -> "OFF"
}

private fun nextFlash(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
    else -> ImageCapture.FLASH_MODE_OFF
}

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
