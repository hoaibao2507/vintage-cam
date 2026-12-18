package com.vintagecam.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.app.camera.DepthFinder
import com.vintagecam.app.camera.PhotoDeveloper
import com.vintagecam.app.camera.SubjectFinder
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.app.settings.JpegQuality
import com.vintagecam.filter.DepthMap
import com.vintagecam.filter.Preset
import com.vintagecam.filter.SubjectMask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Long side of the big preview and of the base it is rendered from. */
private const val PREVIEW_SIDE = 1600
/** Long side of the small per-look previews. */
private const val THUMB_SIDE = 220
/** Keep native resolution (up to 16 MP) and near-lossless JPEG quality when saving imported photos. */
private const val IMPORT_MAX_SIDE = 4624
private const val IMPORT_JPEG_QUALITY = 98

/**
 * Re-colouring photos from the gallery, in two steps. First the first picked photo is shown
 * with each look (small, in a row) and large with the chosen one, so the look can be picked
 * on the actual picture; then every photo is developed with it and saved, with a progress bar
 * and a stop button. [onSaved] gets each saved photo; [onFinish] a message for the user, or
 * null if nothing was done.
 */
@Composable
fun ImportFlow(
    uris: List<Uri>,
    presets: List<Preset>,
    startPreset: Preset,
    settings: AppSettings,
    stamp: VintageCamera.Stamp?,
    subjects: SubjectFinder,
    depths: DepthFinder? = null,
    onSaved: (VintageCamera.Shot) -> Unit,
    onFinish: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = uris.first()
    var chosen by remember { mutableStateOf(startPreset) }
    var keepSharpness by remember { mutableStateOf(true) }
    val intensities = remember { mutableStateMapOf<String, Float>() }
    val chosenIntensity = intensities[chosen.id] ?: settings.intensityFor(chosen.id)
    val chosenLook = remember(chosen, chosenIntensity, settings, keepSharpness) {
        settings.look(chosen).copy(intensity = chosenIntensity).let {
            if (keepSharpness) it.keepOriginalSharpness() else it
        }
    }
    val hasFlash = chosen.flashRelight > 0f || chosen.flash > 0f
    var aim by remember(first) { mutableStateOf<Offset?>(null) }
    var previewBoxSize by remember { mutableStateOf(IntSize(1, 1)) }
    /** One render at a time: the previews share the CPU with each other and with the camera. */
    val renderLock = remember { Mutex() }

    var base by remember { mutableStateOf<Bitmap?>(null) }
    var baseImg by remember { mutableStateOf<ImageBitmap?>(null) }
    var baseFailed by remember { mutableStateOf(false) }
    var mask by remember { mutableStateOf<SubjectMask?>(null) }
    var depth by remember { mutableStateOf<DepthMap?>(null) }
    var maskReady by remember { mutableStateOf(false) }
    LaunchedEffect(first) {
        maskReady = false
        mask = null
        depth = null
        val decoded = withContext(Dispatchers.IO) {
            runCatching { PhotoDeveloper.decodeImport(context, first, PREVIEW_SIDE) }.getOrNull()
        }
        base = decoded
        baseImg = decoded?.asImageBitmap()
        if (decoded == null) {
            baseFailed = true
            maskReady = true
        } else {
            mask = withContext(Dispatchers.Default) {
                runCatching { subjects.find(decoded) }.getOrNull()
            }
            depth = withContext(Dispatchers.Default) {
                runCatching { depths?.find(decoded) }.getOrNull()
            }
            maskReady = true
        }
    }

    // the chosen look, large; the previous picture stays up while the next one renders
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var rendering by remember { mutableStateOf(false) }
    LaunchedEffect(base, maskReady, chosenLook, aim) {
        val b = base ?: return@LaunchedEffect
        if (!maskReady) return@LaunchedEffect
        rendering = true
        val curAim = if (hasFlash) aim else null
        val out = renderLock.withLock {
            withContext(Dispatchers.Default) {
                runCatching {
                    PhotoDeveloper.previewImport(
                        context, first, b, chosenLook, stamp,
                        cachedMask = mask, aimX = curAim?.x, aimY = curAim?.y,
                        depths = depths, cachedDepth = depth,
                    )
                }.getOrNull()
            }
        }
        out?.let { preview = it.asImageBitmap() }
        rendering = false
    }

    // every look, small, starting with the chosen one
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(base, maskReady) {
        val b = base ?: return@LaunchedEffect
        if (!maskReady) return@LaunchedEffect
        val s = THUMB_SIDE.toFloat() / max(b.width, b.height)
        val small = Bitmap.createScaledBitmap(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true)
        val order = listOf(startPreset) + presets.filter { it.id != startPreset.id }
        for (p in order) {
            val t = renderLock.withLock {
                withContext(Dispatchers.Default) {
                    runCatching {
                        PhotoDeveloper.previewImport(
                            context, first, small, settings.look(p), null,
                            cachedMask = mask, depths = depths, cachedDepth = depth,
                        )
                    }.getOrNull()
                }
            }
            t?.let { thumbs[p.id] = it.asImageBitmap() }
        }
    }

    // ── developing and saving ──
    var job by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableIntStateOf(0) }
    var stopping by remember { mutableStateOf(false) }

    fun start() {
        val look = chosenLook
        // Preserve native photo resolution (up to 16 MP) on gallery imports instead of downscaling
        // to the camera capture setting, and save near-lossless unless the user explicitly asked
        // for retro OLD compression on a non-FLASH+ look.
        val longSide = max(settings.resolution.longSide, IMPORT_MAX_SIDE)
        val quality = if (!keepSharpness && settings.jpeg == JpegQuality.OLD && chosen.flashRelight <= 0f) {
            settings.jpeg.value
        } else {
            max(settings.jpeg.value, IMPORT_JPEG_QUALITY)
        }
        val saveTo = settings.saveTo
        val curAim = if (hasFlash) aim else null
        job = scope.launch {
            var saved = 0
            var failed = 0
            try {
                uris.forEachIndexed { i, uri ->
                    done = i
                    // A photo that has started is finished and saved; stopping waits for it.
                    val shot = withContext(NonCancellable + Dispatchers.Default) {
                        runCatching {
                            PhotoDeveloper.importPhoto(
                                context, uri, look, stamp, longSide, quality, saveTo.relativePath, subjects,
                                cachedMask = if (i == 0) mask else null, aimX = curAim?.x, aimY = curAim?.y,
                                depths = depths, cachedDepth = if (i == 0) depth else null,
                            )
                        }.getOrNull()
                    }
                    if (shot != null) {
                        saved++
                        onSaved(shot)
                    } else {
                        failed++
                    }
                    ensureActive()
                }
                onFinish(
                    if (failed == 0) "Đã lưu $saved ảnh vào ${saveTo.label.lowercase()}"
                    else "Xong, lỗi $failed/${uris.size} ảnh",
                )
            } catch (c: CancellationException) {
                onFinish("Đã dừng: lưu $saved/${uris.size} ảnh")
                throw c
            }
        }
    }

    val working = job != null
    val compareInteraction = remember { MutableInteractionSource() }
    val comparing by compareInteraction.collectIsPressedAsState()
    BackHandler {
        if (!working) onFinish(null)
        else if (!stopping) { stopping = true; job?.cancel() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF050707))
            // swallow touches so nothing behind reacts
            .clickable(enabled = true, indication = null, interactionSource = null) {},
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(Icons.Outlined.Close, "Hủy", size = 44.dp, enabled = !working) { onFinish(null) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Áp màu cho ảnh có sẵn", style = UiLabel.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold))
                    val sub = when {
                        hasFlash && uris.size == 1 -> "Chạm ảnh để chọn điểm đánh flash"
                        uris.size == 1 -> "1 ảnh · xem trước bên dưới"
                        else -> "${uris.size} ảnh · xem trước ảnh đầu tiên"
                    }
                    Text(sub, style = UiCaption)
                }
                if (hasFlash && aim != null && !working) {
                    GlassChip("Tự động", icon = Icons.Outlined.FlashOn) { aim = null }
                    Spacer(Modifier.width(6.dp))
                }
                if (preview != null && baseImg != null) {
                    Text(
                        "Gốc",
                        style = UiLabel.copy(color = if (comparing) OnAccent else TextPrimary),
                        modifier = Modifier
                            .glass(RoundedCornerShape(50), if (comparing) GlassTone.SOLID else GlassTone.CLEAR)
                            .clickable(interactionSource = compareInteraction, indication = null, onClick = {})
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }

            // the picture with the chosen look
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .onSizeChanged { previewBoxSize = it }
                    .pointerInput(hasFlash, working, base) {
                        if (!hasFlash || working) return@pointerInput
                        detectTapGestures { offset ->
                            val b = base ?: return@detectTapGestures
                            val bw = previewBoxSize.width.toFloat()
                            val bh = previewBoxSize.height.toFloat()
                            val s = min(bw / b.width, bh / b.height)
                            val dw = b.width * s
                            val dh = b.height * s
                            val left = (bw - dw) * 0.5f
                            val top = (bh - dh) * 0.5f
                            val u = (offset.x - left) / dw
                            val v = (offset.y - top) / dh
                            if (u in 0f..1f && v in 0f..1f) aim = Offset(u, v)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val img = if (comparing) baseImg else preview
                when {
                    img != null -> Image(
                        bitmap = img,
                        contentDescription = if (comparing) "Ảnh gốc" else "Xem trước ${chosen.name}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)),
                    )
                    baseFailed -> Text("Không mở được ảnh để xem trước", style = UiLabel.copy(color = TextSecondary))
                    else -> CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                }
                if (!comparing && hasFlash && aim != null && base != null) {
                    val b = base!!
                    val curAim = aim!!
                    Canvas(Modifier.fillMaxSize()) {
                        val s = min(size.width / b.width, size.height / b.height)
                        val dw = b.width * s
                        val dh = b.height * s
                        val cx = (size.width - dw) * 0.5f + curAim.x * dw
                        val cy = (size.height - dh) * 0.5f + curAim.y * dh
                        drawCircle(Accent.copy(alpha = 0.85f), radius = 14.dp.toPx(), center = Offset(cx, cy), style = Stroke(1.5.dp.toPx()))
                        drawCircle(Accent, radius = 3.dp.toPx(), center = Offset(cx, cy))
                    }
                }
                if (comparing) {
                    Text(
                        "ẢNH GỐC",
                        style = UiLabel.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .glass(RoundedCornerShape(50), GlassTone.DARK)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                if (rendering && img != null) {
                    CircularProgressIndicator(
                        color = Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(18.dp),
                    )
                }
            }

            // the looks, each on the actual picture
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = max(0, presets.indexOfFirst { it.id == startPreset.id } - 1))
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                items(presets, key = { it.id }) { p ->
                    LookThumb(p, thumbs[p.id], selected = p.id == chosen.id, enabled = !working) { chosen = p }
                }
            }

            // strength slider & keep-original-sharpness chip for fine-tuning on the imported picture
            if (!working) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (hasFlash) "Flash" else "Màu", style = UiCaption, modifier = Modifier.width(38.dp))
                    GlassSlider(
                        value = chosenIntensity,
                        onValueChange = { v -> intensities[chosen.id] = (v * 20).roundToInt() / 20f },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(chosenIntensity * 100).roundToInt()}%",
                        style = Spec.copy(color = Accent, textAlign = TextAlign.End),
                        modifier = Modifier.width(42.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassChip(
                        "Giữ nét gốc",
                        icon = Icons.Outlined.HighQuality,
                        active = keepSharpness,
                    ) { keepSharpness = !keepSharpness }
                    Text(
                        if (keepSharpness) "Chỉ chỉnh màu, giữ nguyên độ nét" else "Áp kèm ánh sáng glow & nét của tông",
                        style = UiCaption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (!working) {
                    GlassButton(
                        "Áp ${chosen.name} cho ${uris.size} ảnh",
                        Modifier.fillMaxWidth(),
                        icon = Icons.Outlined.AutoAwesome,
                    ) { start() }
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .glass(RoundedCornerShape(24.dp), GlassTone.DARK)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (stopping) "Đang dừng sau ảnh này…" else "Đang xử lý ${done + 1}/${uris.size}",
                                style = UiLabel,
                                modifier = Modifier.weight(1f),
                            )
                            if (!stopping) {
                                GlassButton("Dừng", accent = false) {
                                    stopping = true
                                    job?.cancel()
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { (done.toFloat() / uris.size).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                            color = Accent,
                            trackColor = Color.White.copy(alpha = 0.12f),
                        )
                    }
                }
            }
        }
    }
}

/** One look on the picture: a small render with the look's name under it. */
@Composable
private fun LookThumb(preset: Preset, image: ImageBitmap?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .width(76.dp)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(76.dp)
                .clip(shape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(if (selected) 2.dp else 1.dp, if (selected) Accent else BorderSubtle, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(image, preset.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(shape))
                if (selected) Box(Modifier.fillMaxSize().border(2.dp, Accent, shape))
            } else {
                CircularProgressIndicator(color = TextSecondary, strokeWidth = 1.5.dp, modifier = Modifier.size(16.dp))
            }
        }
        Text(
            preset.name.uppercase(),
            style = UiCaption.copy(
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                color = if (selected) Accent else TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp, bottom = 2.dp),
        )
    }
}
