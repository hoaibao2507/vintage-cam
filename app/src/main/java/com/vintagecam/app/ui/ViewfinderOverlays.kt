package com.vintagecam.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.WbCloudy
import androidx.compose.material.icons.outlined.WbIncandescent
import androidx.compose.material.icons.outlined.WbIridescent
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.JpegQuality
import com.vintagecam.app.settings.WhiteBalance
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// ── focus mark ───────────────────────────────────────────────────────────

/** Where the user last tapped (or long-pressed) to focus, and how it went. */
@Immutable
data class FocusMark(
    /** Position in the viewfinder, in pixels. */
    val at: Offset,
    /** New for every tap, so the mark animates in again. */
    val id: Long,
    /** A long press: focus and exposure are to be held there. */
    val lock: Boolean,
    val state: State = State.SEEKING,
) {
    enum class State { SEEKING, FOUND, MISSED }
}

/** How many EV a drag across the whole viewfinder height moves: the full −2…+2 range. */
const val EV_PER_HEIGHT = 4f

/**
 * The focus frame, like a compact's: amber while it searches, bright when focus is found, grey
 * when it isn't. Beside it, a thin exposure scale with a sun at the current [ev]: dragging up or
 * down on the picture moves it. A locked mark says AE/AF LOCK above it.
 */
@Composable
fun FocusMarker(mark: FocusMark, locked: Boolean, ev: Float, viewWidth: Int) {
    val density = LocalDensity.current
    val half = 36.dp
    val grow = remember(mark.id) { Animatable(1.3f) }
    LaunchedEffect(mark.id) { grow.animateTo(1f, tween(220)) }
    // a short beat when focus is found, as the frame of a compact flashes
    val beat = remember(mark.id) { Animatable(1f) }
    LaunchedEffect(mark.id, mark.state) {
        if (mark.state == FocusMark.State.FOUND) {
            beat.snapTo(1.08f)
            beat.animateTo(1f, tween(180))
        }
    }
    val color by animateColorAsState(
        when (mark.state) {
            FocusMark.State.SEEKING -> Accent
            FocusMark.State.FOUND -> AccentBright
            FocusMark.State.MISSED -> TextSecondary
        },
        uiTween(),
        label = "focusColor",
    )
    val halfPx = with(density) { half.toPx() }
        // the exposure scale goes on the side with room for it
    val barRight = mark.at.x + halfPx + with(density) { (ScaleShift + 8.dp).toPx() } < viewWidth

    Box(
        Modifier
            .offset { IntOffset((mark.at.x - halfPx).roundToInt(), (mark.at.y - halfPx).roundToInt()) }
            .size(half * 2),
    ) {
        Canvas(
            Modifier
                .size(half * 2)
                .graphicsLayer {
                    val s = grow.value * beat.value
                    scaleX = s
                    scaleY = s
                },
        ) {
            val inset = 1.dp.toPx()
            drawRoundRect(
                color = color,
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                cornerRadius = CornerRadius(14.dp.toPx()),
                style = Stroke(if (locked) 2.dp.toPx() else 1.4.dp.toPx()),
            )
        }
        ExposureScale(
            ev = ev,
            color = color,
            modifier = Modifier
                .align(if (barRight) Alignment.CenterEnd else Alignment.CenterStart)
                .offset(x = if (barRight) ScaleShift else -ScaleShift),
        )
        if (locked) {
            Text(
                "AE/AF LOCK",
                style = Lcd.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, color = OnAccent, shadow = null),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (-26).dp)
                    .turnWithDevice()
                    .background(Accent, RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

/** How far the exposure scale sits out from the focus frame's side. */
private val ScaleShift = 26.dp

/** A thin vertical line with a sun on it: −2 EV at the bottom, +2 EV at the top. */
@Composable
private fun ExposureScale(ev: Float, color: Color, modifier: Modifier) {
    val height = 88.dp
    val sun = 16.dp
    Box(modifier.width(sun).height(height), contentAlignment = Alignment.TopCenter) {
        Canvas(Modifier.width(sun).height(height)) {
            val x = size.width / 2f
            val sunPx = sun.toPx()
            val y = size.height / 2f - (ev / 2f).coerceIn(-1f, 1f) * (size.height - sunPx) / 2f
            val stroke = 1.2.dp.toPx()
            val gap = sunPx * 0.7f
            // the line, broken around the sun
            if (y - gap > 0f) drawLine(color.copy(alpha = 0.8f), Offset(x, 0f), Offset(x, y - gap), stroke)
            if (y + gap < size.height) drawLine(color.copy(alpha = 0.8f), Offset(x, y + gap), Offset(x, size.height), stroke)
        }
        val offsetY = with(LocalDensity.current) {
            val travel = (height - sun).toPx() / 2f
            (travel - (ev / 2f).coerceIn(-1f, 1f) * travel).roundToInt()
        }
        Icon(
            Icons.Rounded.WbSunny,
            contentDescription = null,
            tint = color,
            modifier = Modifier.offset { IntOffset(0, offsetY) }.size(sun).turnWithDevice(),
        )
    }
}

// ── gestures ─────────────────────────────────────────────────────────────

private enum class Gesture { UNDECIDED, HELD, EXPOSURE, ZOOM, IGNORED }

/**
 * Every viewfinder gesture in one detector, so they can't fight over a touch:
 * tap → [onTap]; holding still → [onLongPress]; a vertical drag while [canDragExposure] →
 * [onExposureDrag] with the move as a share of the view's height (up is positive), then
 * [onExposureDragEnd]; two fingers → [onZoom] with the pinch factor.
 */
fun Modifier.viewfinderGestures(
    onTap: (Offset) -> Unit,
    onLongPress: (Offset) -> Unit,
    canDragExposure: () -> Boolean,
    onExposureDrag: (Float) -> Unit,
    onExposureDragEnd: () -> Unit,
    onZoom: (Float) -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val slop = viewConfiguration.touchSlop
        val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        var now = down.uptimeMillis
        var mode = Gesture.UNDECIDED
        while (true) {
            val event = if (mode == Gesture.UNDECIDED) {
                withTimeoutOrNull(max(1L, deadline - now)) { awaitPointerEvent() }
            } else {
                awaitPointerEvent()
            }
            if (event == null) {
                // held still long enough
                mode = Gesture.HELD
                onLongPress(down.position)
                continue
            }
            now = event.changes.maxOf { it.uptimeMillis }
            val pressed = event.changes.count { it.pressed }
            if (pressed == 0) {
                if (mode == Gesture.UNDECIDED) onTap(down.position)
                if (mode == Gesture.EXPOSURE) onExposureDragEnd()
                break
            }
            if (pressed > 1 && mode != Gesture.ZOOM) {
                if (mode == Gesture.EXPOSURE) onExposureDragEnd()
                mode = Gesture.ZOOM
            }
            when (mode) {
                Gesture.ZOOM -> {
                    val z = event.calculateZoom()
                    if (z != 1f) onZoom(z)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
                Gesture.EXPOSURE -> {
                    val c = event.changes.firstOrNull { it.id == down.id && it.pressed } ?: continue
                    val dy = c.positionChange().y
                    if (dy != 0f) onExposureDrag(-dy / size.height)
                    c.consume()
                }
                Gesture.UNDECIDED -> {
                    val c = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if (c.isConsumed) {
                        // something on top (a panel, a slider) took it
                        mode = Gesture.IGNORED
                        continue
                    }
                    val d = c.position - down.position
                    if (d.getDistance() > slop) {
                        mode = if (canDragExposure() && abs(d.y) > abs(d.x)) Gesture.EXPOSURE else Gesture.IGNORED
                        if (mode == Gesture.EXPOSURE) c.consume()
                    }
                }
                Gesture.HELD, Gesture.IGNORED -> Unit
            }
        }
    }
}

// ── status strip ─────────────────────────────────────────────────────────

/**
 * The info line across the top of the picture, as on an early-2000s compact's LCD: size and
 * quality, then only what differs from normal (exposure, white balance, timer, burst, lock),
 * and on the right how many more photos fit on the phone.
 */
@Composable
fun LcdStatusStrip(s: AppSettings, locked: Boolean, shotsLeft: Int?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.32f), Color.Transparent)))
            .padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LcdText("${s.resolution.label}·${qualityLetter(s.jpeg)}")
        if (abs(s.ev) > 0.01f) LcdText(String.format(Locale.US, "%+.1f", s.ev), Accent)
        wbStripIcon(s.wb)?.let { LcdIcon(it) }
        if (s.timer > 0) LcdIcon(Icons.Outlined.Timer, "${s.timer}s")
        if (s.burst > 1) LcdIcon(Icons.Outlined.BurstMode, "×${s.burst}")
        if (locked) LcdText("AE-L", Accent)
        Spacer(Modifier.weight(1f))
        if (shotsLeft != null) LcdText("[ ${shotsLeft.coerceAtMost(9999)} ]")
    }
}

@Composable
private fun LcdText(text: String, color: Color = TextPrimary) {
    Text(text, style = Lcd.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color), maxLines = 1, softWrap = false)
}

@Composable
private fun LcdIcon(icon: ImageVector, label: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextPrimary, modifier = Modifier.size(15.dp))
        if (label != null) {
            Spacer(Modifier.width(2.dp))
            LcdText(label)
        }
    }
}

/** Canon's letters for JPEG quality: Superfine, Fine, Normal. */
private fun qualityLetter(q: JpegQuality) = when (q) {
    JpegQuality.HIGH -> "S"
    JpegQuality.NORMAL -> "F"
    JpegQuality.OLD -> "N"
}

private fun wbStripIcon(wb: WhiteBalance): ImageVector? = when (wb) {
    WhiteBalance.AUTO -> null
    WhiteBalance.DAYLIGHT -> Icons.Outlined.WbSunny
    WhiteBalance.CLOUDY -> Icons.Outlined.WbCloudy
    WhiteBalance.TUNGSTEN -> Icons.Outlined.WbIncandescent
    WhiteBalance.FLUORESCENT -> Icons.Outlined.WbIridescent
}

/** Rough photo-count estimate for the status strip. */
object ShotEstimate {

    /**
     * About how many photos fit in [freeBytes], each [longSide] px on its long side, cropped to
     * [ratio] from the camera's 4:3 frame and saved at [quality]. The look's grain makes JPEGs
     * bigger than a phone camera's, hence the generous bytes per pixel. A small reserve is kept,
     * as the phone needs some room of its own.
     */
    fun shotsLeft(freeBytes: Long, longSide: Int, ratio: AspectRatio, quality: JpegQuality): Int {
        val usable = freeBytes - RESERVE_BYTES
        if (usable <= 0) return 0
        val (w, h) = pixels(longSide, ratio)
        val perShot = w.toDouble() * h * bytesPerPixel(quality)
        return (usable / perShot).toInt().coerceAtLeast(0)
    }

    /** Width and height of the saved photo (see PhotoDeveloper.prepare: the crop of a 4:3 frame). */
    fun pixels(longSide: Int, ratio: AspectRatio): Pair<Int, Int> {
        val frameShort = longSide * 3 / 4
        val target = ratio.long.toFloat() / ratio.short
        return if (target >= 4f / 3f) longSide to (longSide / target).roundToInt()
        else (frameShort * target).roundToInt() to frameShort
    }

    private fun bytesPerPixel(q: JpegQuality) = when (q) {
        JpegQuality.HIGH -> 0.55
        JpegQuality.NORMAL -> 0.32
        JpegQuality.OLD -> 0.13
    }

    private const val RESERVE_BYTES = 200L * 1024 * 1024
}
