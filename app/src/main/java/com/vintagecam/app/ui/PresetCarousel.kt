package com.vintagecam.app.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.filter.Preset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** How long the chosen look must be held before the picture without it shows. */
private const val HOLD_MS = 260L

/** Width each look occupies on the dial. */
private val PageWidth = 108.dp
/** How many times the list repeats each way: far more than anyone will ever swipe. */
private const val LOOPS = 1000

/** Fades the dial out toward both edges. */
private val EdgeFade = Brush.horizontalGradient(
    0f to Color.Transparent,
    0.16f to Color.Black,
    0.84f to Color.Black,
    1f to Color.Transparent,
)

/**
 * The looks as an endless typographic dial: just names, no chips. The chosen one sits in the
 * middle in full white with its three colour dots (skin, sky, foliage) under it; its neighbours
 * shrink and fade away to both sides. Swiping picks the look under the centre straight away (with
 * a detent tick); tapping a neighbour brings it to the middle; tapping the middle one calls
 * [onTapSelected]; holding the middle one calls [onHold] with true, and with false on release
 * (the viewfinder shows the picture without the look meanwhile).
 */
@Composable
fun PresetCarousel(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onTapSelected: () -> Unit,
    onHold: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (presets.isEmpty()) return
    // A different list (a LUT added or removed) starts a fresh dial centred on the selection.
    key(presets) {
        Dial(presets, selectedId, onSelect, onTapSelected, onHold, modifier)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Dial(
    presets: List<Preset>,
    selectedId: String,
    onSelect: (Preset) -> Unit,
    onTapSelected: () -> Unit,
    onHold: (Boolean) -> Unit,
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
                .height(50.dp)
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(EdgeFade, blendMode = BlendMode.DstIn)
                },
        ) { page ->
            val p = presets[page.mod(n)]
            DialName(
                preset = p,
                page = page,
                pager = pager,
                onClick = { centred ->
                    if (centred) onTapSelected()
                    else scope.launch { pager.animateScrollToPage(page) }
                },
                onHold = onHold,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DialName(
    preset: Preset,
    page: Int,
    pager: PagerState,
    onClick: (centred: Boolean) -> Unit,
    onHold: (Boolean) -> Unit,
) {
    /** Signed distance from the centre in pages: negative = left of it. Read in the draw phase. */
    fun distance(): Float = (page - pager.currentPage) - pager.currentPageOffsetFraction

    val centred by remember(page, pager) { derivedStateOf { abs(distance()) < 0.5f } }
    val fg by animateColorAsState(if (centred) TextPrimary else TextSecondary, uiTween(), label = "dialFg")
    val swatch = remember(preset) { PresetSwatch.of(preset) }
    val interaction = remember { MutableInteractionSource() }

    // Holding the chosen look shows the picture without it, for as long as the finger stays.
    val pressed by interaction.collectIsPressedAsState()
    val currentOnHold by rememberUpdatedState(onHold)
    val holding = remember { booleanArrayOf(false) }
    LaunchedEffect(pressed) {
        if (pressed && centred) {
            delay(HOLD_MS)
            holding[0] = true
            currentOnHold(true)
        } else if (holding[0]) {
            holding[0] = false
            currentOnHold(false)
        }
    }
    DisposableEffect(Unit) {
        onDispose { if (holding[0]) currentOnHold(false) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = { onClick(centred) },
                // a hold is the comparison above, not a tap
                onLongClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.graphicsLayer {
                val a = abs(distance()).coerceAtMost(3f)
                val s = 1f - 0.16f * a.coerceAtMost(1f)
                scaleX = s
                scaleY = s
                // full at the centre, 0.42 one step away, gone by the third
                alpha = if (a <= 1f) 1f - 0.58f * a else (0.42f * (3f - a) / 2f).coerceAtLeast(0f)
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = (if (preset.isUserLut) "◆ ${preset.name}" else preset.name).uppercase(),
                style = UiLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = if (centred) FontWeight.SemiBold else FontWeight.Medium,
                    letterSpacing = 1.8.sp,
                    color = fg,
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(PageWidth - 8.dp),
            )
            // the look's colour fingerprint, only on the chosen one
            Row(
                Modifier.graphicsLayer { alpha = (1f - abs(distance()) * 2f).coerceIn(0f, 1f) },
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                swatch.forEach { c ->
                    Box(Modifier.size(5.dp).clip(CircleShape).background(c))
                }
            }
        }
    }
}
