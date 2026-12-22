package com.vintagecam.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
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
import com.vintagecam.filter.DepthMap
import com.vintagecam.filter.Look
import com.vintagecam.filter.Preset
import com.vintagecam.filter.SubjectMask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Long side of the big preview and of the base it is rendered from. */
private const val PREVIEW_SIDE = 1600
/** Long side of the small per-look previews. */
private const val THUMB_SIDE = 220
/** Long side of each photo thumbnail in the imported batch strip. */
private const val STRIP_THUMB_SIDE = 140
/** Maximum full-size preview bases kept hot in memory at once. */
private const val MAX_LOADED_BASES = 4
/** Preserve full native photo resolution (up to 8K / 48 MP) and near-lossless JPEG quality on import. */
private const val IMPORT_MAX_SIDE = 8192
private const val IMPORT_JPEG_QUALITY = 99

private enum class ImportStatus { IDLE, QUEUED, PROCESSING, SAVED, FAILED }

private data class ImportItem(
    val id: Long,
    val uri: Uri,
    val status: ImportStatus = ImportStatus.IDLE,
    val aim: Offset? = null,
    val stripThumb: ImageBitmap? = null,
)

private data class LoadedItem(
    val base: Bitmap,
    val baseImg: ImageBitmap,
    val mask: SubjectMask?,
    val depth: DepthMap?,
)

private data class QueuedSave(
    val itemId: Long,
    val uri: Uri,
    val look: Look,
    val aim: Offset?,
    val cachedMask: SubjectMask?,
    val cachedDepth: DepthMap?,
)

/**
 * Multi-photo import studio:
 * - Swipe through every selected photo in a `HorizontalPager` or jump from the batch strip.
 * - Apply looks to the batch (or only newly added photos), saving directly into the gallery while
 *   staying right on this screen so you can keep importing more photos.
 * - Import more photos and queue them even while a filter batch is actively saving in the background.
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

    val items = remember {
        mutableStateListOf<ImportItem>().apply {
            uris.forEachIndexed { idx, uri -> add(ImportItem(id = idx + 1L, uri = uri)) }
        }
    }
    var nextId by remember { mutableLongStateOf(uris.size + 1L) }

    var chosen by remember { mutableStateOf(startPreset) }
    val intensities = remember { mutableStateMapOf<String, Float>() }
    val chosenIntensity = intensities[chosen.id] ?: settings.intensityFor(chosen.id)
    val chosenLook = remember(chosen, chosenIntensity, settings) {
        settings.look(chosen).copy(intensity = chosenIntensity).keepOriginalSharpness()
    }
    val hasFlash = chosen.flashRelight > 0f || chosen.flash > 0f

    val pagerState = rememberPagerState(pageCount = { items.size })
    val activeIndex = pagerState.currentPage.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val activeItem = items.getOrNull(activeIndex)

    var previewBoxSize by remember { mutableStateOf(IntSize(1, 1)) }
    val renderLock = remember { Mutex() }

    // Bounded LRU cache of decoded 1600 px bases + separate lightweight mask/depth caches
    val loadedBases = remember { mutableStateMapOf<Long, LoadedItem>() }
    val loadedOrder = remember { ArrayDeque<Long>() }
    val failedLoads = remember { mutableStateMapOf<Long, Boolean>() }
    val maskCache = remember { HashMap<Long, SubjectMask?>() }
    val depthCache = remember { HashMap<Long, DepthMap?>() }

    // Active photo's rendered preview & per-look thumbnail row
    val previews = remember { mutableStateMapOf<Long, ImageBitmap>() }
    var rendering by remember { mutableStateOf(false) }
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    var thumbsItemId by remember { mutableLongStateOf(-1L) }

    // Drop stale rendered previews on non-active pages whenever the look changes so swiping
    // never briefly flashes a previous preset.
    LaunchedEffect(chosenLook) {
        val keepId = activeItem?.id
        val keepBmp = keepId?.let { previews[it] }
        previews.clear()
        if (keepId != null && keepBmp != null) previews[keepId] = keepBmp
    }

    // Inline banner message (auto-dismisses while keeping the user on this screen)
    var toast by remember { mutableStateOf<String?>(null) }
    var toastGen by remember { mutableIntStateOf(0) }
    fun showToast(msg: String) {
        toast = msg
        toastGen++
    }
    LaunchedEffect(toastGen) {
        if (toast != null) {
            delay(3200)
            toast = null
        }
    }

    fun updateItem(itemId: Long, transform: (ImportItem) -> ImportItem) {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx >= 0) items[idx] = transform(items[idx])
    }

    fun rememberLoaded(itemId: Long, loaded: LoadedItem) {
        loadedBases[itemId] = loaded
        loadedOrder.remove(itemId)
        loadedOrder.addLast(itemId)
        while (loadedOrder.size > MAX_LOADED_BASES) {
            val evict = loadedOrder.pollFirst() ?: break
            if (evict != activeItem?.id) loadedBases.remove(evict)
        }
    }

    // Load tiny thumbnails for the batch strip (fast & tiny memory footprint)
    val stripItemIds = items.map { it.id }
    LaunchedEffect(stripItemIds) {
        for (item in items.toList()) {
            if (item.stripThumb != null || failedLoads[item.id] == true) continue
            val bmp = withContext(Dispatchers.IO) {
                runCatching { PhotoDeveloper.decodeImport(context, item.uri, STRIP_THUMB_SIDE) }.getOrNull()
            }
            if (bmp != null) {
                updateItem(item.id) { it.copy(stripThumb = bmp.asImageBitmap()) }
            }
        }
    }

    // Decode + run segmentation/depth for the currently viewed photo
    val activeId = activeItem?.id
    val activeUri = activeItem?.uri
    LaunchedEffect(activeId) {
        val id = activeId ?: return@LaunchedEffect
        val uri = activeUri ?: return@LaunchedEffect
        if (loadedBases.containsKey(id) || failedLoads[id] == true) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            runCatching { PhotoDeveloper.decodeImport(context, uri, PREVIEW_SIDE) }.getOrNull()
        }
        if (decoded == null) {
            failedLoads[id] = true
            return@LaunchedEffect
        }
        val m = if (maskCache.containsKey(id)) maskCache[id] else withContext(Dispatchers.Default) {
            runCatching { subjects.find(decoded) }.getOrNull().also { maskCache[id] = it }
        }
        val d = if (depthCache.containsKey(id)) depthCache[id] else withContext(Dispatchers.Default) {
            runCatching { depths?.find(decoded) }.getOrNull().also { depthCache[id] = it }
        }
        rememberLoaded(id, LoadedItem(decoded, decoded.asImageBitmap(), m, d))
    }

    // Render large preview for active item whenever look or aim changes
    val activeLoaded = activeId?.let { loadedBases[it] }
    val activeAim = activeItem?.aim
    LaunchedEffect(activeId, activeLoaded, chosenLook, activeAim) {
        val id = activeId ?: return@LaunchedEffect
        val uri = activeUri ?: return@LaunchedEffect
        val loaded = activeLoaded ?: return@LaunchedEffect
        rendering = true
        val curAim = if (hasFlash) activeAim else null
        val out = renderLock.withLock {
            withContext(Dispatchers.Default) {
                runCatching {
                    PhotoDeveloper.previewImport(
                        context, uri, loaded.base, chosenLook, stamp,
                        cachedMask = loaded.mask, aimX = curAim?.x, aimY = curAim?.y,
                        depths = depths, cachedDepth = loaded.depth,
                    )
                }.getOrNull()
            }
        }
        out?.let { previews[id] = it.asImageBitmap() }
        rendering = false
    }

    // Render per-look small thumbnails for the active photo
    LaunchedEffect(activeId, activeLoaded) {
        val id = activeId ?: return@LaunchedEffect
        val uri = activeUri ?: return@LaunchedEffect
        val loaded = activeLoaded ?: return@LaunchedEffect
        if (thumbsItemId != id) {
            thumbs.clear()
            thumbsItemId = id
        }
        val b = loaded.base
        val s = THUMB_SIDE.toFloat() / max(b.width, b.height)
        val small = Bitmap.createScaledBitmap(
            b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true,
        )
        val order = listOf(chosen) + presets.filter { it.id != chosen.id }
        for (p in order) {
            val t = renderLock.withLock {
                withContext(Dispatchers.Default) {
                    runCatching {
                        PhotoDeveloper.previewImport(
                            context, uri, small, settings.look(p).keepOriginalSharpness(), null,
                            cachedMask = loaded.mask, depths = depths, cachedDepth = loaded.depth,
                        )
                    }.getOrNull()
                }
            }
            if (thumbsItemId == id) t?.let { thumbs[p.id] = it.asImageBitmap() }
        }
    }

    // ── Dynamic background queue (supports adding more photos mid-save) ──
    val queueLock = remember { Any() }
    val pendingQueue = remember { ArrayDeque<QueuedSave>() }
    val stopRequested = remember { AtomicBoolean(false) }
    var workerJob by remember { mutableStateOf<Job?>(null) }
    var batchTotal by remember { mutableIntStateOf(0) }
    var batchDone by remember { mutableIntStateOf(0) }
    var batchSaved by remember { mutableIntStateOf(0) }
    var batchFailed by remember { mutableIntStateOf(0) }
    var stopping by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { stopRequested.set(true) }
    }

    fun enqueue(targets: List<ImportItem>) {
        if (targets.isEmpty()) return
        val look = chosenLook
        val longSide = max(settings.resolution.longSide, IMPORT_MAX_SIDE)
        val quality = max(settings.jpeg.value, IMPORT_JPEG_QUALITY)
        val saveTo = settings.saveTo
        val useAim = hasFlash

        synchronized(queueLock) {
            for (item in targets) {
                if (item.status == ImportStatus.QUEUED || item.status == ImportStatus.PROCESSING) continue
                updateItem(item.id) { it.copy(status = ImportStatus.QUEUED) }
                pendingQueue.addLast(
                    QueuedSave(
                        itemId = item.id,
                        uri = item.uri,
                        look = look,
                        aim = if (useAim) item.aim else null,
                        cachedMask = maskCache[item.id],
                        cachedDepth = depthCache[item.id],
                    ),
                )
                batchTotal++
            }
        }

        if (workerJob?.isActive == true) {
            showToast("Đã thêm ${targets.size} ảnh vào hàng đợi")
            return
        }

        stopRequested.set(false)
        stopping = false
        workerJob = scope.launch {
            var drainedCount = 0
            while (true) {
                val task = synchronized(queueLock) {
                    if (stopRequested.get()) {
                        val drained = ArrayList<Long>(pendingQueue.size)
                        while (pendingQueue.isNotEmpty()) drained.add(pendingQueue.removeFirst().itemId)
                        drainedCount = drained.size
                        drained.forEach { id ->
                            updateItem(id) { it.copy(status = ImportStatus.IDLE) }
                        }
                        null
                    } else if (pendingQueue.isEmpty()) {
                        null
                    } else {
                        pendingQueue.removeFirst()
                    }
                } ?: break

                updateItem(task.itemId) { it.copy(status = ImportStatus.PROCESSING) }
                val shot = withContext(NonCancellable + Dispatchers.Default) {
                    runCatching {
                        PhotoDeveloper.importPhoto(
                            context, task.uri, task.look, stamp, longSide, quality, saveTo.relativePath, subjects,
                            cachedMask = task.cachedMask, aimX = task.aim?.x, aimY = task.aim?.y,
                            depths = depths, cachedDepth = task.cachedDepth,
                        )
                    }.getOrNull()
                }
                if (shot != null) {
                    batchSaved++
                    updateItem(task.itemId) { it.copy(status = ImportStatus.SAVED) }
                    onSaved(shot)
                } else {
                    batchFailed++
                    updateItem(task.itemId) { it.copy(status = ImportStatus.FAILED) }
                }
                batchDone++
            }

            val savedNow = batchSaved
            val failedNow = batchFailed
            val doneNow = batchDone
            val wasStopped = stopRequested.get()
            batchTotal = 0
            batchDone = 0
            batchSaved = 0
            batchFailed = 0
            stopping = false
            stopRequested.set(false)
            workerJob = null

            // Stay right on this screen so the user can keep importing or try another look!
            showToast(
                when {
                    wasStopped -> "Đã dừng · lưu $savedNow/${doneNow + drainedCount} ảnh"
                    failedNow == 0 -> "Đã lưu $savedNow ảnh vào ${saveTo.label.lowercase()}"
                    else -> "Xong · lưu $savedNow, lỗi $failedNow ảnh"
                },
            )
        }
    }

    // Add more photos anytime — including while a batch is actively saving in the background!
    val addMorePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20),
    ) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        val firstNewIdx = items.size
        picked.forEach { uri ->
            items.add(ImportItem(id = nextId++, uri = uri))
        }
        showToast("Đã thêm ${picked.size} ảnh")
        scope.launch { pagerState.animateScrollToPage(firstNewIdx) }
    }

    fun openAddPicker() {
        addMorePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    fun removeItem(itemId: Long) {
        if (items.size <= 1) return
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx < 0) return
        val item = items[idx]
        if (item.status == ImportStatus.QUEUED || item.status == ImportStatus.PROCESSING) return
        items.removeAt(idx)
        loadedBases.remove(itemId)
        loadedOrder.remove(itemId)
        previews.remove(itemId)
        maskCache.remove(itemId)
        depthCache.remove(itemId)
        if (thumbsItemId == itemId) thumbs.clear()
    }

    val savingActive = workerJob != null
    val idleItems = items.filter { it.status == ImportStatus.IDLE || it.status == ImportStatus.FAILED }
    val allSaved = items.isNotEmpty() && idleItems.isEmpty() && !savingActive
    val savedCount = items.count { it.status == ImportStatus.SAVED }

    val compareInteraction = remember { MutableInteractionSource() }
    val comparing by compareInteraction.collectIsPressedAsState()

    fun requestStopOrClose() {
        if (!savingActive) onFinish(null)
        else if (!stopping) {
            stopping = true
            stopRequested.set(true)
        }
    }

    BackHandler { requestStopOrClose() }

    val batchListState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (items.isNotEmpty()) batchListState.animateScrollToItem(max(0, activeIndex - 1))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF050707))
            .clickable(enabled = true, indication = null, interactionSource = null) {},
    ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // ── Header ──
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(
                    Icons.Outlined.Close,
                    if (savingActive) "Dừng" else "Đóng",
                    size = 42.dp,
                ) { requestStopOrClose() }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Áp màu cho ảnh có sẵn",
                        style = UiLabel.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = when {
                        savingActive && stopping -> "Đang dừng sau ảnh này…"
                        savingActive -> "Đang lưu ${min(batchDone + 1, max(1, batchTotal))}/$batchTotal · có thể thêm ảnh"
                        hasFlash -> "Chạm ảnh để chọn điểm flash · vuốt đổi ảnh"
                        savedCount > 0 && idleItems.isEmpty() -> "Đã lưu $savedCount/${items.size} ảnh · thêm để tiếp tục"
                        items.size > 1 -> "${items.size} ảnh · vuốt để xem từng ảnh"
                        else -> "1 ảnh · xem trước bên dưới"
                    }
                    Text(sub, style = UiCaption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(6.dp))
                if (hasFlash && activeAim != null) {
                    GlassChip("Tự động", icon = Icons.Outlined.FlashOn) {
                        activeId?.let { id -> updateItem(id) { it.copy(aim = null) } }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                if (activeId != null && previews[activeId] != null && activeLoaded != null) {
                    Text(
                        "Gốc",
                        style = UiLabel.copy(color = if (comparing) OnAccent else TextPrimary),
                        modifier = Modifier
                            .glass(RoundedCornerShape(50), if (comparing) GlassTone.SOLID else GlassTone.CLEAR)
                            .clickable(interactionSource = compareInteraction, indication = null, onClick = {})
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                GlassIconButton(
                    Icons.Outlined.AddPhotoAlternate,
                    "Thêm ảnh",
                    size = 42.dp,
                    enabled = true,
                ) { openAddPicker() }
            }

            // ── Swipeable Multi-Photo Pager Preview ──
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .onSizeChanged { previewBoxSize = it },
                contentAlignment = Alignment.Center,
            ) {
                HorizontalPager(
                    state = pagerState,
                    key = { page -> items[page].id },
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val item = items[page]
                    val loaded = loadedBases[item.id]
                    val rendered = previews[item.id]
                    val img = if (comparing && page == activeIndex) loaded?.baseImg else (rendered ?: loaded?.baseImg ?: item.stripThumb)
                    val isFailed = failedLoads[item.id] == true
                    val itemAim = if (hasFlash) item.aim else null

                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 2.dp)
                            .pointerInput(hasFlash, loaded?.base, item.id) {
                                if (!hasFlash) return@pointerInput
                                detectTapGestures { offset ->
                                    val b = loaded?.base ?: return@detectTapGestures
                                    val bw = previewBoxSize.width.toFloat()
                                    val bh = previewBoxSize.height.toFloat()
                                    val s = min(bw / b.width, bh / b.height)
                                    val dw = b.width * s
                                    val dh = b.height * s
                                    val left = (bw - dw) * 0.5f
                                    val top = (bh - dh) * 0.5f
                                    val u = (offset.x - left) / dw
                                    val v = (offset.y - top) / dh
                                    if (u in 0f..1f && v in 0f..1f) {
                                        updateItem(item.id) { it.copy(aim = Offset(u, v)) }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            img != null -> Image(
                                bitmap = img,
                                contentDescription = if (comparing) "Ảnh gốc" else "Xem trước ${chosen.name}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)),
                            )
                            isFailed -> Text("Không mở được ảnh để xem trước", style = UiLabel.copy(color = TextSecondary))
                            else -> CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                        }
                        if (!comparing && itemAim != null && loaded != null) {
                            val b = loaded.base
                            Canvas(Modifier.fillMaxSize()) {
                                val s = min(size.width / b.width, size.height / b.height)
                                val dw = b.width * s
                                val dh = b.height * s
                                val cx = (size.width - dw) * 0.5f + itemAim.x * dw
                                val cy = (size.height - dh) * 0.5f + itemAim.y * dh
                                drawCircle(Accent.copy(alpha = 0.85f), radius = 14.dp.toPx(), center = Offset(cx, cy), style = Stroke(1.5.dp.toPx()))
                                drawCircle(Accent, radius = 3.dp.toPx(), center = Offset(cx, cy))
                            }
                        }
                        // Status pill on each photo
                        val statusBadge = when (item.status) {
                            ImportStatus.SAVED -> "Đã lưu" to Color(0xFF4ADE80)
                            ImportStatus.PROCESSING -> "Đang xử lý…" to Accent
                            ImportStatus.QUEUED -> "Trong hàng đợi" to TextSecondary
                            ImportStatus.FAILED -> "Lưu lỗi" to Danger
                            ImportStatus.IDLE -> null
                        }
                        if (statusBadge != null && !comparing) {
                            Row(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(10.dp)
                                    .glass(RoundedCornerShape(50), GlassTone.DARK)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(statusBadge.second))
                                Text(statusBadge.first, style = UiCaption.copy(color = TextPrimary, fontSize = 11.sp))
                            }
                        }
                    }
                }

                if (items.size > 1) {
                    Text(
                        "${activeIndex + 1} / ${items.size}",
                        style = Spec.copy(color = TextPrimary, fontSize = 11.sp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .glass(RoundedCornerShape(50), GlassTone.DARK)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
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

                androidx.compose.animation.AnimatedVisibility(
                    visible = toast != null && !comparing,
                    enter = fadeIn(uiTween()),
                    exit = fadeOut(uiTween()),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                ) {
                    Text(
                        toast ?: "",
                        style = UiLabel.copy(fontSize = 12.sp),
                        modifier = Modifier
                            .glass(RoundedCornerShape(50), GlassTone.DARK)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }

                if (rendering && activeLoaded != null) {
                    CircularProgressIndicator(
                        color = Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(18.dp),
                    )
                }
            }

            // ── Compact batch strip: view all imported photos + always-on "+ Thêm" button ──
            LazyRow(
                state = batchListState,
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                    BatchThumb(
                        item = item,
                        selected = idx == activeIndex,
                        canRemove = items.size > 1 && idx == activeIndex &&
                            item.status != ImportStatus.QUEUED && item.status != ImportStatus.PROCESSING,
                        onSelect = { scope.launch { pagerState.animateScrollToPage(idx) } },
                        onRemove = { removeItem(item.id) },
                    )
                }
                item(key = "add_more") {
                    AddPhotoTile { openAddPicker() }
                }
            }

            // ── Look Carousel (rendered on the active photo) ──
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = max(0, presets.indexOfFirst { it.id == startPreset.id } - 1),
            )
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                items(presets, key = { it.id }) { p ->
                    LookThumb(p, thumbs[p.id], selected = p.id == chosen.id, enabled = true) { chosen = p }
                }
            }

            // ── Strength Slider (always interactive) ──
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

            // ── Action / Background Progress Dock ──
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (savingActive) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .glass(RoundedCornerShape(22.dp), GlassTone.DARK)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (stopping) "Đang dừng sau ảnh này…"
                                else "Đang lưu ${min(batchDone + 1, max(1, batchTotal))}/$batchTotal",
                                style = UiLabel,
                                modifier = Modifier.weight(1f),
                            )
                            if (!stopping) {
                                GlassButton("Dừng", accent = false) {
                                    stopping = true
                                    stopRequested.set(true)
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { (batchDone.toFloat() / max(1, batchTotal)).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                            color = Accent,
                            trackColor = Color.White.copy(alpha = 0.12f),
                        )
                    }
                    if (idleItems.isNotEmpty()) {
                        GlassButton(
                            "Áp thêm ${chosen.name} cho ${idleItems.size} ảnh mới",
                            Modifier.fillMaxWidth(),
                            icon = Icons.Outlined.AutoAwesome,
                        ) { enqueue(idleItems) }
                    }
                } else {
                    val label = when {
                        idleItems.isNotEmpty() && idleItems.size < items.size ->
                            "Áp ${chosen.name} cho ${idleItems.size} ảnh mới"
                        allSaved ->
                            "Áp lại ${chosen.name} cho ${items.size} ảnh"
                        else ->
                            "Áp ${chosen.name} cho ${items.size} ảnh"
                    }
                    GlassButton(
                        label,
                        Modifier.fillMaxWidth(),
                        icon = Icons.Outlined.AutoAwesome,
                    ) {
                        enqueue(if (allSaved) items.toList() else idleItems)
                    }
                }
            }
        }
    }
}

/** One imported photo inside the batch strip with its save status badge. */
@Composable
private fun BatchThumb(
    item: ImportItem,
    selected: Boolean,
    canRemove: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(50.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else BorderSubtle, shape)
            .clickable(onClick = onSelect),
        contentAlignment = Alignment.Center,
    ) {
        if (item.stripThumb != null) {
            Image(
                item.stripThumb,
                contentDescription = "Ảnh đã nhập",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(shape),
            )
        } else {
            CircularProgressIndicator(color = TextSecondary, strokeWidth = 1.5.dp, modifier = Modifier.size(14.dp))
        }

        // Corner status badge
        when (item.status) {
            ImportStatus.SAVED -> Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1A2E22).copy(alpha = 0.92f))
                    .border(1.dp, Color(0xFF4ADE80), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Check, null, tint = Color(0xFF4ADE80), modifier = Modifier.size(11.dp))
            }
            ImportStatus.PROCESSING -> Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            }
            ImportStatus.QUEUED -> Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Schedule, null, tint = Accent, modifier = Modifier.size(11.dp))
            }
            ImportStatus.FAILED -> Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF3A1616).copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.ErrorOutline, null, tint = Danger, modifier = Modifier.size(11.dp))
            }
            ImportStatus.IDLE -> Unit
        }

        if (canRemove) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.75f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Close, "Bỏ ảnh", tint = Color.White, modifier = Modifier.size(10.dp))
            }
        }
    }
}

/** Always-enabled "+ Thêm" tile in the imported batch strip. */
@Composable
private fun AddPhotoTile(onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(50.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Accent.copy(alpha = 0.55f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Add, "Thêm ảnh", tint = Accent, modifier = Modifier.size(22.dp))
    }
}

/** One look on the active picture: a small render with the look's name under it. */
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
