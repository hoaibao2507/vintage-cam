package com.vintagecam.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.app.camera.PhotoDeveloper
import com.vintagecam.app.camera.SubjectFinder
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.filter.Preset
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
import kotlin.math.roundToInt

/** Long side of the big preview and of the base it is rendered from. */
private const val PREVIEW_SIDE = 1280
/** Long side of the small per-look previews. */
private const val THUMB_SIDE = 220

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
    onSaved: (VintageCamera.Shot) -> Unit,
    onFinish: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = uris.first()
    var chosen by remember { mutableStateOf(startPreset) }
    /** One render at a time: the previews share the CPU with each other and with the camera. */
    val renderLock = remember { Mutex() }

    var base by remember { mutableStateOf<Bitmap?>(null) }
    var baseFailed by remember { mutableStateOf(false) }
    LaunchedEffect(first) {
        base = withContext(Dispatchers.IO) {
            runCatching { PhotoDeveloper.decodeImport(context, first, PREVIEW_SIDE) }.getOrNull()
        }
        if (base == null) baseFailed = true
    }

    // the chosen look, large; the previous picture stays up while the next one renders
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var rendering by remember { mutableStateOf(false) }
    LaunchedEffect(base, chosen) {
        val b = base ?: return@LaunchedEffect
        rendering = true
        val look = settings.look(chosen)
        val out = renderLock.withLock {
            withContext(Dispatchers.Default) {
                runCatching { PhotoDeveloper.previewImport(context, first, b, look, stamp, subjects) }.getOrNull()
            }
        }
        out?.let { preview = it.asImageBitmap() }
        rendering = false
    }

    // every look, small, starting with the chosen one
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(base) {
        val b = base ?: return@LaunchedEffect
        val s = THUMB_SIDE.toFloat() / max(b.width, b.height)
        val small = Bitmap.createScaledBitmap(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true)
        val order = listOf(startPreset) + presets.filter { it.id != startPreset.id }
        for (p in order) {
            val t = renderLock.withLock {
                withContext(Dispatchers.Default) {
                    runCatching { PhotoDeveloper.previewImport(context, first, small, settings.look(p), null) }.getOrNull()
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
        val look = settings.look(chosen)
        val longSide = settings.resolution.longSide
        val quality = settings.jpeg.value
        val saveTo = settings.saveTo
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
                    Text(
                        if (uris.size == 1) "1 ảnh · xem trước bên dưới" else "${uris.size} ảnh · xem trước ảnh đầu tiên",
                        style = UiCaption,
                    )
                }
            }

            // the picture with the chosen look
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val img = preview
                when {
                    img != null -> Image(
                        bitmap = img,
                        contentDescription = "Xem trước ${chosen.name}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)),
                    )
                    baseFailed -> Text("Không mở được ảnh để xem trước", style = UiLabel.copy(color = TextSecondary))
                    else -> CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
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
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                items(presets, key = { it.id }) { p ->
                    LookThumb(p, thumbs[p.id], selected = p.id == chosen.id, enabled = !working) { chosen = p }
                }
            }

            Box(Modifier.fillMaxWidth().padding(16.dp)) {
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
