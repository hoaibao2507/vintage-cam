package com.vintagecam.app.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.vintagecam.app.camera.Gallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

private val ViewerBackdrop = Color(0xFF050707)
private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Full-size photos recently opened in the viewer, so swiping back doesn't decode again. */
private object FullImages {
    private val cache = LruCache<String, ImageBitmap>(3)
    fun get(uri: Uri): ImageBitmap? = cache.get(uri.toString())
    fun put(uri: Uri, image: ImageBitmap) { cache.put(uri.toString(), image) }
}

/**
 * The photos taken with the app, full screen, without leaving it. Swipe between them, pinch or
 * double-tap to zoom, tap to hide the controls. A photo still being saved shows its quick
 * preview and can't be shared or deleted yet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoViewer(
    photos: List<Photo>,
    startIndex: Int,
    onClose: () -> Unit,
    onDeleted: (Photo) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)
    LaunchedEffect(photos.isEmpty()) { if (photos.isEmpty()) onClose() }

    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, max(0, photos.lastIndex))) { photos.size }
    var chrome by remember { mutableStateOf(true) }
    var askDelete by remember { mutableStateOf<Photo?>(null) }
    var awaitingSystem by remember { mutableStateOf<Photo?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(note) { if (note != null) { delay(2200); note = null } }

    // Only needed if the system wants the user to confirm (e.g. the app was reinstalled).
    val systemDelete = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val p = awaitingSystem
        awaitingSystem = null
        if (r.resultCode == Activity.RESULT_OK && p != null) onDeleted(p)
    }

    fun delete(p: Photo) {
        val uri = p.uri ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Gallery.delete(context, uri) } }
            result.onSuccess { onDeleted(p) }.onFailure { e ->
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
                    note = "Không xóa được ảnh"
                }
            }
        }
    }

    val current = photos.getOrNull(pager.currentPage)
    val saving = current != null && current.uri == null

    Box(Modifier.fillMaxSize().background(ViewerBackdrop)) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            key = { i -> photos.getOrNull(i)?.key ?: i },
        ) { page ->
            photos.getOrNull(page)?.let { ZoomableImage(it, onTap = { chrome = !chrome }) }
        }

        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // top: close · position · saving state
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { -it / 2 },
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(Icons.Outlined.Close, "Đóng", size = 44.dp, onClick = onClose)
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (saving) "Đang lưu…" else "${pager.currentPage + 1} / ${photos.size}",
                        style = Spec.copy(color = if (saving) AccentBright else TextPrimary),
                        modifier = Modifier
                            .glass(RoundedCornerShape(50), GlassTone.DARK, elevation = 8.dp)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Spacer(Modifier.size(44.dp))
                }
            }

            // bottom: share · open in the gallery app · delete
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 2 },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassGroup {
                        GroupIconButton(Icons.Outlined.Share, "Chia sẻ", size = 52.dp, enabled = !saving) {
                            current?.uri?.let { shareImage(context, it) { msg -> note = msg } }
                        }
                        GroupIconButton(Icons.Outlined.PhotoLibrary, "Mở trong Thư viện ảnh", size = 52.dp, enabled = !saving) {
                            current?.uri?.let { openInGallery(context, it) { msg -> note = msg } }
                        }
                        GroupIconButton(Icons.Outlined.Delete, "Xóa", size = 52.dp, enabled = !saving, tint = Danger) {
                            askDelete = current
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
                        .glass(RoundedCornerShape(20.dp), GlassTone.DARK, elevation = 8.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }

    askDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            containerColor = Panel,
            title = { Text("Xóa ảnh này?") },
            text = { Text("Ảnh sẽ bị xóa khỏi máy, kể cả trong Thư viện ảnh. Không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = { askDelete = null; delete(p) }) { Text("Xóa", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Hủy", color = Silver) } },
        )
    }
}

/** One photo that fits the screen, with pinch and double-tap zoom. */
@Composable
private fun ZoomableImage(photo: Photo, onTap: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember(photo.key) { mutableStateOf(false) }
    // Show the in-memory preview (or a cached full image) at once; swap in the full photo when ready.
    val image by produceState(initialValue = photo.preview ?: photo.uri?.let { FullImages.get(it) }, photo.uri) {
        val uri = photo.uri ?: return@produceState
        FullImages.get(uri)?.let { value = it; return@produceState }
        val side = context.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) }
        val full = withContext(Dispatchers.IO) {
            runCatching { Gallery.load(context, uri, (side * 1.25f).toInt().coerceIn(1600, 2600)).asImageBitmap() }.getOrNull()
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
            // Pinch (or pan while zoomed) is ours; a one-finger swipe at 1× goes to the pager.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers > 1 || scale > 1.01f) {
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
                        }
                    } while (event.changes.any { it.pressed })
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
