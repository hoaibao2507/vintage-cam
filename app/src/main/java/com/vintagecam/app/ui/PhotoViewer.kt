package com.vintagecam.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.app.camera.Gallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

private val ViewerBackdrop = Color(0xFF050707)
private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f
/** Pulled down further than this share of the screen, the viewer closes on release… */
private const val PULL_CLOSE_SHARE = 0.15f
/** …or flicked down faster than this (px/s). */
private const val PULL_CLOSE_SPEED = 1800f

/**
 * Full-size photos recently opened in the viewer, so swiping back doesn't decode again. Holds the
 * page on screen, the neighbours decoded ahead and a couple behind; the decoder hands out
 * hardware bitmaps, so they sit in graphics memory rather than on the Java heap.
 */
private object FullImages {
    private val cache = LruCache<String, ImageBitmap>(5)
    fun get(uri: Uri): ImageBitmap? = cache.get(uri.toString())
    fun put(uri: Uri, image: ImageBitmap) { cache.put(uri.toString(), image) }
}

/**
 * One photo decodes at a time: the page on screen asks first, so it is never held up by the
 * neighbours decoding ahead, and a big JPEG decode doesn't take every core from the UI.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val DecodeDispatcher = Dispatchers.IO.limitedParallelism(1)

/**
 * The photos taken with the app, full screen, without leaving it. Swipe between them, pinch or
 * double-tap to zoom, pull down to close, tap to hide the controls. A photo still being saved
 * shows its quick preview and can't be shared or deleted yet.
 *
 * Deleting is immediate on screen but can be undone for a few seconds ([undoPending], [onUndo],
 * which returns the restored photo's position); the caller does the actual deletion afterwards.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoViewer(
    photos: List<Photo>,
    startIndex: Int,
    onClose: () -> Unit,
    onDelete: (Photo) -> Unit,
    undoPending: Boolean,
    onUndo: () -> Int?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)
    // the last photo deleted: stay while it can still be undone
    LaunchedEffect(photos.isEmpty(), undoPending) { if (photos.isEmpty() && !undoPending) onClose() }

    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, max(0, photos.lastIndex))) { photos.size }
    var chrome by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(note) { if (note != null) { delay(2200); note = null } }

    // Pull down to close: the photo follows the finger and the backdrop thins out.
    var pull by remember { mutableFloatStateOf(0f) }
    var screenH by remember { mutableIntStateOf(1) }
    fun pullShare() = (pull / screenH).coerceIn(0f, 1f)

    // After an undo, go to the restored photo once it is back in the list.
    var scrollTo by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(scrollTo, photos.size) {
        val i = scrollTo ?: return@LaunchedEffect
        if (i < photos.size) {
            pager.scrollToPage(i)
            scrollTo = null
        }
    }

    val current = photos.getOrNull(pager.currentPage)
    val saving = current != null && current.uri == null
    val info by produceState<Gallery.Info?>(null, current?.uri, showInfo) {
        val uri = current?.uri
        value = if (uri == null || !showInfo) null else withContext(Dispatchers.IO) { Gallery.info(context, uri) }
    }

    Box(Modifier.fillMaxSize().onSizeChanged { screenH = max(1, it.height) }) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - 0.9f * pullShare() }
                .background(ViewerBackdrop),
        )
        HorizontalPager(
            state = pager,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = pull
                    val s = 1f - 0.15f * pullShare()
                    scaleX = s
                    scaleY = s
                },
            key = { i -> photos.getOrNull(i)?.key ?: i },
            // the photos either side are composed (and decoded) ahead, so a swipe lands on a
            // sharp picture instead of a spinner or the small preview
            beyondViewportPageCount = 1,
        ) { page ->
            photos.getOrNull(page)?.let { photo ->
                ZoomableImage(
                    photo,
                    onTap = { chrome = !chrome },
                    onPull = { dy -> pull = max(0f, pull + dy) },
                    onPullEnd = { speed ->
                        if (pull > screenH * PULL_CLOSE_SHARE || speed > PULL_CLOSE_SPEED) {
                            onClose()
                        } else {
                            scope.launch { animate(pull, 0f, animationSpec = tween(200)) { v, _ -> pull = v } }
                        }
                    },
                )
            }
        }
        if (photos.isEmpty()) {
            Text("Không còn ảnh", style = UiLabel.copy(color = TextSecondary), modifier = Modifier.align(Alignment.Center))
        }

        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .graphicsLayer { alpha = (1f - pullShare() * 4f).coerceIn(0f, 1f) },
        ) {
            // top: close · position or saving state · info
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { -it / 2 },
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlassIconButton(Icons.Outlined.Close, "Đóng", size = 44.dp, onClick = onClose)
                        Spacer(Modifier.weight(1f))
                        if (photos.isNotEmpty()) {
                            Text(
                                if (saving) "Đang lưu…" else "${pager.currentPage + 1} / ${photos.size}",
                                style = Spec.copy(color = if (saving) AccentBright else TextPrimary),
                                modifier = Modifier
                                    .glass(RoundedCornerShape(50), GlassTone.DARK)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        GlassIconButton(
                            Icons.Outlined.Info,
                            "Thông tin ảnh",
                            size = 44.dp,
                            active = showInfo,
                            enabled = current?.uri != null,
                        ) { showInfo = !showInfo }
                    }
                    AnimatedVisibility(
                        visible = showInfo && current?.uri != null,
                        enter = fadeIn(uiTween()) + expandVertically(uiTween()),
                        exit = fadeOut(uiTween()) + shrinkVertically(uiTween()),
                    ) {
                        InfoCard(info, Modifier.padding(top = 10.dp))
                    }
                }
            }

            // bottom: undo · share · open in the gallery app · delete
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AnimatedVisibility(
                    visible = undoPending,
                    enter = fadeIn(uiTween()) + slideInVertically(uiTween()) { it / 2 },
                    exit = fadeOut(uiTween()),
                ) {
                    UndoBar { onUndo()?.let { scrollTo = it } }
                }
                AnimatedVisibility(
                    visible = chrome,
                    enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                    exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 2 },
                ) {
                    GlassGroup {
                        GroupIconButton(Icons.Outlined.Share, "Chia sẻ", size = 52.dp, enabled = current?.uri != null) {
                            current?.uri?.let { shareImage(context, it) { msg -> note = msg } }
                        }
                        GroupIconButton(Icons.Outlined.PhotoLibrary, "Mở trong Thư viện ảnh", size = 52.dp, enabled = current?.uri != null) {
                            current?.uri?.let { openInGallery(context, it) { msg -> note = msg } }
                        }
                        GroupIconButton(Icons.Outlined.Delete, "Xóa", size = 52.dp, enabled = current?.uri != null, tint = Danger) {
                            current?.let { if (it.uri != null) onDelete(it) }
                        }
                    }
                }
            }

            note?.let {
                Text(
                    it,
                    style = UiLabel,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .glass(RoundedCornerShape(22.dp), GlassTone.DARK)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/** "Photo deleted · Undo", for the few seconds the deletion can still be taken back. */
@Composable
private fun UndoBar(onUndo: () -> Unit) {
    Row(
        Modifier
            .glass(RoundedCornerShape(50), GlassTone.DARK)
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Đã xóa ảnh", style = UiLabel)
        Spacer(Modifier.width(10.dp))
        Text(
            "Hoàn tác",
            style = UiLabel.copy(color = Accent, fontWeight = FontWeight.Bold),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onUndo)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** The look, time, size and place of the photo on screen. */
@Composable
private fun InfoCard(info: Gallery.Info?, modifier: Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(22.dp), GlassTone.DARK)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (info == null) {
            Text("Đang đọc…", style = UiCaption)
            return@Column
        }
        Text(
            info.look ?: "Không rõ tông màu",
            style = UiLabel.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (info.look != null) Accent else TextSecondary),
        )
        if (info.imported) Text("Ảnh có sẵn, đã áp màu lại", style = UiCaption)
        info.taken?.let { Text(TakenFormat.get()!!.format(Date(it)), style = UiLabel) }
        val size = buildList {
            if (info.width > 0 && info.height > 0) add("${info.width} × ${info.height}")
            if (info.bytes > 0) add(String.format(Locale.US, "%.1f MB", info.bytes / 1_000_000.0))
        }
        if (size.isNotEmpty()) Text(size.joinToString(" · "), style = Spec.copy(color = TextPrimary))
        info.folder?.let { Text(it.trimEnd('/'), style = UiCaption) }
    }
}

private val TakenFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("HH:mm · dd/MM/yyyy", Locale.US)
}

/**
 * One photo that fits the screen, with pinch and double-tap zoom. At 1× a mostly downward
 * one-finger drag is a pull to close: [onPull] gets each step (px), [onPullEnd] the downward speed.
 */
@Composable
private fun ZoomableImage(
    photo: Photo,
    onTap: () -> Unit,
    onPull: (Float) -> Unit,
    onPullEnd: (Float) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember(photo.key) { mutableStateOf(false) }
    // Show the in-memory preview (or a cached full image) at once; swap in the full photo when ready.
    val image by produceState(initialValue = photo.preview ?: photo.uri?.let { FullImages.get(it) }, photo.uri) {
        val uri = photo.uri ?: return@produceState
        FullImages.get(uri)?.let { value = it; return@produceState }
        val side = context.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) }
        val full = withContext(DecodeDispatcher) {
            // Decode up to 4096 px into a hardware bitmap so pinch-zooming shows true full detail.
            runCatching { Gallery.load(context, uri, (side * 2f).toInt().coerceIn(2048, 4096)).asImageBitmap() }.getOrNull()
        }
        if (full != null) {
            FullImages.put(uri, full)
            value = full
        } else if (value == null) {
            failed = true
        }
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1f) / 2f
        val my = box.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            // Pinch (or pan while zoomed) and the pull to close are ours; a sideways swipe at 1×
            // goes to the pager.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    var decided = false
                    var pulling = false
                    val tracker = VelocityTracker()
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (!pulling && (fingers > 1 || scale > 1.01f)) {
                            decided = true
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val newScale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                            val centroid = event.calculateCentroid()
                            var o = offset + pan
                            if (centroid != Offset.Unspecified && scale > 0f) {
                                // keep the point under the fingers where it is
                                val rel = centroid - Offset(box.width / 2f, box.height / 2f)
                                o = rel - (rel - offset) * (newScale / scale) + pan
                            }
                            scale = newScale
                            offset = clamp(o, newScale)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (!decided || pulling) {
                            val c = event.changes.firstOrNull { it.id == down.id } ?: continue
                            if (!decided) {
                                val d = c.position - down.position
                                if (d.getDistance() > slop) {
                                    decided = true
                                    pulling = !c.isConsumed && d.y > 0f && abs(d.y) > abs(d.x) * 1.2f
                                }
                            }
                            if (pulling && c.pressed) {
                                tracker.addPosition(c.uptimeMillis, c.position)
                                onPull(c.positionChange().y)
                                c.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (pulling) onPullEnd(tracker.calculateVelocity().y)
                    if (scale < 1.03f) {
                        scale = 1f
                        offset = Offset.Zero
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        val s0 = scale
                        val o0 = offset
                        val target = if (s0 > 1.2f) 1f else DOUBLE_TAP_ZOOM
                        val rel = tap - Offset(box.width / 2f, box.height / 2f)
                        val oT = if (target == 1f) Offset.Zero else clamp(rel * (1f - target), target)
                        scope.launch {
                            animate(0f, 1f, animationSpec = tween(260)) { f, _ ->
                                scale = s0 + (target - s0) * f
                                offset = o0 + (oT - o0) * f
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        when {
            img != null -> Image(
                bitmap = img,
                contentDescription = "Ảnh đã chụp",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
            failed -> Text("Không mở được ảnh", style = UiLabel.copy(color = TextSecondary))
            else -> CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
        }
    }
}

private fun shareImage(context: Context, uri: Uri, onError: (String) -> Unit) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(send, "Chia sẻ ảnh"))
    } catch (e: ActivityNotFoundException) {
        onError("Không có app nào để chia sẻ")
    }
}

/** Hands the photo to the phone's gallery app (editing, albums…). */
fun openInGallery(context: Context, uri: Uri, onError: (String) -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        onError("Không tìm thấy app xem ảnh")
    }
}
