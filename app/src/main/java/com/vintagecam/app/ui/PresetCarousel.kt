package com.vintagecam.app.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.filter.Preset
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** Width each look occupies on the dial; the chip itself is a little narrower. */
private val PageWidth = 124.dp
private val ChipWidth = 118.dp
private val ChipHeight = 44.dp
/** How many times the list repeats each way: far more than anyone will ever swipe. */
private const val LOOPS = 1000

/** Fades the dial out toward both screen edges. */
private val EdgeFade = Brush.horizontalGradient(
    0f to Color.Transparent,
    0.13f to Color.Black,
    0.87f to Color.Black,
    1f to Color.Transparent,
)

/**
 * The looks as an endless dial. The chosen one sits in the middle, biggest and highest, in
 * filled aqua glass; its neighbours shrink, drop and fade along a gentle arc. Swiping picks the
 * look under the centre straight away (with a detent tick); tapping a neighbour brings it to the
 * middle; tapping the middle one calls [onTapSelected]; a long press calls [onLongPress].
 */
@Composable
fun PresetCarousel(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onTapSelected: () -> Unit,
    onLongPress: (Preset) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (presets.isEmpty()) return
    // A different list (a LUT added or removed) starts a fresh dial centred on the selection.
    key(presets) {
        Dial(presets, selectedId, onSelect, onTapSelected, onLongPress, modifier)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Dial(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onTapSelected: () -> Unit,
    onLongPress: (Preset) -> Unit,
    modifier: Modifier,
) {
    val n = presets.size
    val selectedIndex = presets.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = (LOOPS / 2) * n + selectedIndex) { n * LOOPS }
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    val currentSelectedId by rememberUpdatedState(selectedId)
    val currentOnSelect by rememberUpdatedState(onSelect)
    /** When the dial itself last changed the look, so that echo isn't mistaken for an outside change. */
    val lastPush = remember { longArrayOf(0L) }

    // Swiping is choosing: whatever passes the centre becomes the look, like a mode dial.
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { page ->
            val p = presets[page.mod(n)]
            if (p.id != currentSelectedId) {
                lastPush[0] = SystemClock.uptimeMillis()
                haptic(false)
                currentOnSelect(p)
            }
        }
    }
    // Chosen elsewhere (rare): turn the dial to it without spinning through the others.
    LaunchedEffect(selectedIndex) {
        if (pager.isScrollInProgress) return@LaunchedEffect
        if (SystemClock.uptimeMillis() - lastPush[0] < 800) return@LaunchedEffect
        val cur = pager.currentPage
        var d = ((selectedIndex - cur.mod(n)) % n + n) % n
        if (d > n / 2) d -= n
        if (d != 0) pager.scrollToPage(cur + d)
    }

    val density = LocalDensity.current
    val metrics = remember(density) { DialMetrics(density) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val side = ((maxWidth - PageWidth) / 2).coerceAtLeast(0.dp)
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = side),
            pageSize = PageSize.Fixed(PageWidth),
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                pagerSnapDistance = PagerSnapDistance.atMost(4),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(EdgeFade, blendMode = BlendMode.DstIn)
                },
        ) { page ->
            val p = presets[page.mod(n)]
            DialChip(
                preset = p,
                page = page,
                pager = pager,
                metrics = metrics,
                onClick = { centred ->
                    if (centred) onTapSelected()
                    else scope.launch { pager.animateScrollToPage(page) }
                },
                onLongClick = { onLongPress(p) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DialChip(
    preset: Preset,
    page: Int,
    pager: PagerState,
    metrics: DialMetrics,
    onClick: (centred: Boolean) -> Unit,
    onLongClick: () -> Unit,
) {
    /** Signed distance from the centre in pages: negative = left of it. Read in the draw phase. */
    fun distance(): Float = (page - pager.currentPage) - pager.currentPageOffsetFraction

    val centred by remember(page, pager) { derivedStateOf { abs(distance()) < 0.5f } }
    val fg by animateColorAsState(if (centred) OnAccent else TextPrimary, uiTween(), label = "dialFg")
    val swatch = remember(preset) { PresetSwatch.of(preset) }
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .graphicsLayer {
                    val d = distance()
                    val a = abs(d).coerceAtMost(3f)
                    val s = metrics.scale(a)
                    scaleX = s
                    scaleY = s
                    alpha = metrics.alpha(a)
                    translationX = sign(d) * metrics.pull(a)
                    translationY = metrics.drop(a)
                }
                .width(ChipWidth)
                .height(ChipHeight)
                .glass(shape, GlassTone.CLEAR, elevation = 6.dp)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = { onClick(centred) },
                    onLongClick = onLongClick,
                ),
        ) {
            // The aqua fill rises as the chip reaches the centre.
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = (1f - abs(distance()) * 1.8f).coerceIn(0f, 1f) }
                    .glass(shape, GlassTone.SOLID),
            )
            Row(
                Modifier.fillMaxSize().padding(start = 7.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Brush.sweepGradient(swatch + swatch.first()))
                        .border(1.5.dp, if (centred) Color.White.copy(alpha = 0.7f) else BorderSubtle, CircleShape),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = (if (preset.isUserLut) "◆ ${preset.name}" else preset.name).uppercase(),
                    style = UiLabel.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        color = fg,
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Shape of the dial, by distance from the centre (0 = centre, 1 = neighbour, …): chips shrink,
 * fade and drop along an arc, and are pulled inward so the smaller ones keep an even gap.
 */
private class DialMetrics(density: Density) {
    private val scales = floatArrayOf(1f, 0.8f, 0.66f, 0.56f)
    private val alphas = floatArrayOf(1f, 0.85f, 0.4f, 0f)
    private val drops = with(density) { floatArrayOf(0f, 6.dp.toPx(), 13.dp.toPx(), 19.dp.toPx()) }
    private val pulls = with(density) {
        val chip = ChipWidth.toPx()
        val page = PageWidth.toPx()
        val gap = 7.dp.toPx()
        // Where each chip's centre should sit for an even gap, minus where the pager puts it.
        val centres = FloatArray(4)
        for (i in 1..3) centres[i] = centres[i - 1] + chip * scales[i - 1] / 2f + gap + chip * scales[i] / 2f
        FloatArray(4) { i -> centres[i] - i * page }
    }

    fun scale(a: Float) = at(scales, a)
    fun alpha(a: Float) = at(alphas, a)
    fun drop(a: Float) = at(drops, a)
    fun pull(a: Float) = at(pulls, a)

    private fun at(v: FloatArray, a: Float): Float {
        val i = a.toInt().coerceIn(0, v.size - 2)
        val t = (a - i).coerceIn(0f, 1f)
        return v[i] + (v[i + 1] - v[i]) * t
    }
}
