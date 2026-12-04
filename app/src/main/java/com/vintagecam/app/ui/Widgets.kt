package com.vintagecam.app.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

// ── colour tokens (UI v4 "Frost") ────────────────────────────────────────
/** bg.canvas — near-black with a cool cast, so frosted panels read clean. */
val CanvasColor = Color(0xFF07080A)
/** bg.surface — dialogs and sheets. */
val Surface = Color(0xFF14161A)
/** bg.surface.translucent */
val SurfaceGlass = Color.White.copy(alpha = 0.07f)
/** border.subtle — the hairline on glass. */
val BorderSubtle = Color.White.copy(alpha = 0.13f)
/** accent.primary — "date-stamp amber": the colour of the digits burnt into old CCD photos. */
val Accent = Color(0xFFFFB866)
val AccentBright = Color(0xFFFFDBA6)
val AccentDeep = Color(0xFFE88A2E)
/** accent.secondary — warm highlight for special indicators. */
val AccentWarm = Color(0xFFFFD166)
/** text.primary */
val TextPrimary = Color(0xFFF6F7F9)
/** text.secondary */
val TextSecondary = Color(0xFFA2A7B0)
/** text.on.accent — deep brown, readable on amber. */
val OnAccent = Color(0xFF2B1800)
/** Destructive actions (delete). */
val Danger = Color(0xFFFF7B7B)

// Names used across the app.
val Ink = CanvasColor
val Body = CanvasColor
val Amber = Accent
val Orange = Accent
val AmberDeep = AccentDeep
val Silver = TextPrimary
val SilverDark = TextSecondary
val Panel = Surface
val OnLight = OnAccent

/** Standard UI motion: 180 ms ease-out. */
fun <T> uiTween() = tween<T>(180, easing = FastOutSlowInEasing)

// ── type ─────────────────────────────────────────────────────────────────
val UiLabel = TextStyle(
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    letterSpacing = 0.2.sp,
    color = TextPrimary,
)

val UiCaption = TextStyle(
    fontWeight = FontWeight.Medium,
    fontSize = 11.sp,
    letterSpacing = 0.3.sp,
    color = TextSecondary,
)

/** Numbers and camera specs (4:3, 1×, ±0): tabular figures so values don't jump. */
val Spec = TextStyle(
    fontWeight = FontWeight.SemiBold,
    fontSize = 12.sp,
    letterSpacing = 0.3.sp,
    fontFeatureSettings = "tnum",
    color = TextPrimary,
)

/** Info drawn straight over the photo: needs a soft shadow to stay readable. */
val Lcd = Spec.copy(
    fontSize = 11.sp,
    shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 1f), 4f),
)

/** Large retro numerals (self-timer countdown). */
val LcdBig = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Light,
    fontSize = 120.sp,
    color = Accent,
    shadow = Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 2f), 12f),
)

// ── frosted glass ────────────────────────────────────────────────────────
/**
 * How a glass surface is tinted.
 * CLEAR: milky frost · DARK: smoked glass · ACCENT: amber-tinted glass ·
 * SOLID: filled amber (selected, primary action) · LIGHT: white (selected segment).
 */
enum class GlassTone { CLEAR, DARK, ACCENT, SOLID, LIGHT }

/** A glass recipe: layers painted bottom to top, then a hairline whose top edge catches the light. */
private class GlassStyle(
    val fill: List<Brush>,
    val rimTop: Color,
    val rimBottom: Color,
)

private val Smoke = SolidColor(Color(0x40080A0D))

private val DarkGlass = GlassStyle(
    fill = listOf(
        Smoke,
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.02f))),
    ),
    rimTop = Color.White.copy(alpha = 0.34f), rimBottom = Color.White.copy(alpha = 0.05f),
)
private val ClearGlass = GlassStyle(
    fill = listOf(
        SolidColor(Color(0x2E080A0D)),
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f), Color.White.copy(alpha = 0.06f))),
    ),
    rimTop = Color.White.copy(alpha = 0.46f), rimBottom = Color.White.copy(alpha = 0.07f),
)
private val AccentGlass = GlassStyle(
    fill = listOf(
        Smoke,
        Brush.verticalGradient(listOf(Accent.copy(alpha = 0.36f), Accent.copy(alpha = 0.14f))),
    ),
    rimTop = AccentBright.copy(alpha = 0.85f), rimBottom = Accent.copy(alpha = 0.22f),
)
private val SolidGlass = GlassStyle(
    fill = listOf(Brush.verticalGradient(listOf(AccentBright, Accent))),
    rimTop = Color.White.copy(alpha = 0.75f), rimBottom = Color.White.copy(alpha = 0.18f),
)
private val LightGlass = GlassStyle(
    fill = listOf(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.96f), Color(0xFFE4E7EC).copy(alpha = 0.92f)))),
    rimTop = Color.White, rimBottom = Color.White.copy(alpha = 0.4f),
)

private fun styleOf(tone: GlassTone) = when (tone) {
    GlassTone.CLEAR -> ClearGlass
    GlassTone.DARK -> DarkGlass
    GlassTone.ACCENT -> AccentGlass
    GlassTone.SOLID -> SolidGlass
    GlassTone.LIGHT -> LightGlass
}

/**
 * Flat frosted glass: a translucent tint, a faint light-to-dark gradient and a one-pixel hairline
 * brighter on top. No shadows and no bevels (a shadow would show through the translucent body).
 * Over the GPU viewfinder, pair it with [frosted] and the picture behind it is really blurred.
 * [elevation] is accepted for older call sites and ignored. Drawn from cached brushes.
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(50),
    tone: GlassTone = GlassTone.CLEAR,
    elevation: Dp = 0.dp,
): Modifier {
    val st = styleOf(tone)
    return this
        .drawWithCache {
            val w = size.width
            val h = size.height
            val rimW = 1.dp.toPx()
            val outline = shape.createOutline(size, layoutDirection, this)
            val rimOutline = shape.createOutline(Size(max(0f, w - rimW), max(0f, h - rimW)), layoutDirection, this)
            val rim = Brush.verticalGradient(
                0f to st.rimTop,
                0.55f to st.rimTop.copy(alpha = st.rimTop.alpha * 0.2f),
                1f to st.rimBottom,
                startY = 0f, endY = h,
            )
            onDrawWithContent {
                st.fill.forEach { drawOutline(outline, it) }
                drawContent()
                translate(rimW / 2f, rimW / 2f) { drawOutline(rimOutline, rim, style = Stroke(rimW)) }
            }
        }
        .clip(shape)
}

// ── real frost over the camera picture ───────────────────────────────────
/** One glass panel that sits over the GPU viewfinder, in window pixels. */
data class FrostRect(val rect: Rect, val radius: Float)

/**
 * The panels the GPU viewfinder should frost: it blurs the picture behind each of them, so the
 * glass is not just tinted but really frosted. Panels register through [frosted].
 */
class FrostRegistry {
    private val items = mutableStateMapOf<Any, FrostRect>()

    fun put(id: Any, value: FrostRect) {
        if (items[id] != value) items[id] = value
    }

    fun remove(id: Any) {
        items.remove(id)
    }

    /** x0, y0, x1, y1, radius for each panel, relative to [origin] (the viewfinder's corner). */
    fun toArray(origin: Offset): FloatArray {
        val list = items.values.toList().take(MAX_PANELS)
        val out = FloatArray(list.size * 5)
        list.forEachIndexed { i, f ->
            out[i * 5] = f.rect.left - origin.x
            out[i * 5 + 1] = f.rect.top - origin.y
            out[i * 5 + 2] = f.rect.right - origin.x
            out[i * 5 + 3] = f.rect.bottom - origin.y
            out[i * 5 + 4] = f.radius
        }
        return out
    }

    companion object {
        /** Same limit as the shader. */
        const val MAX_PANELS = 4
    }
}

val LocalFrost = staticCompositionLocalOf<FrostRegistry?> { null }

/**
 * Marks this element as a frosted pane over the viewfinder. Put it first in the modifier chain,
 * before [glass]. A null [corner] means a capsule.
 */
fun Modifier.frosted(id: Any, corner: Dp? = null): Modifier = composed {
    val registry = LocalFrost.current
    val density = LocalDensity.current
    DisposableEffect(registry, id) { onDispose { registry?.remove(id) } }
    this.onGloballyPositioned { c ->
        if (registry != null) {
            val pos = c.positionInRoot()
            val rect = Rect(pos, Size(c.size.width.toFloat(), c.size.height.toFloat()))
            val r = corner?.let { with(density) { it.toPx() } } ?: (min(rect.width, rect.height) / 2f)
            registry.put(id, FrostRect(rect, min(r, min(rect.width, rect.height) / 2f)))
        }
    }
}

// ── feedback ─────────────────────────────────────────────────────────────
/** Light tick for toggles; [strong] for the shutter. Uses the view, so no permission needed. */
@Composable
fun rememberHaptic(): (strong: Boolean) -> Unit {
    val view = LocalView.current
    return remember<(Boolean) -> Unit>(view) {
        { strong: Boolean ->
            view.performHapticFeedback(
                if (strong) HapticFeedbackConstants.VIRTUAL_KEY else HapticFeedbackConstants.KEYBOARD_TAP
            )
            Unit
        }
    }
}

/** Springy press feedback shared by every glass control. */
@Composable
fun pressScale(interaction: MutableInteractionSource, pressed: Float = 0.92f): Float {
    val isPressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    return s
}

// ── controls ─────────────────────────────────────────────────────────────
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = 44.dp,
    badge: String? = null,
    tone: GlassTone = GlassTone.DARK,
    /** Turns only the icon, so the glass keeps its light from the top. */
    iconRotation: Float = 0f,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Accent else TextPrimary, uiTween(), label = "tint")
    Box(
        modifier
            .size(size)
            .scale(pressScale(interaction))
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glass(CircleShape, tone)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.45f).turnWithDevice().rotate(iconRotation))
        if (badge != null) {
            Text(
                badge,
                style = Spec.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = size * 0.14f, bottom = size * 0.1f),
            )
        }
    }
}

/**
 * Icon button for use inside a [GlassGroup] capsule. When active, the icon turns amber and a
 * faint amber disc glows behind it.
 */
@Composable
fun GroupIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    badge: String? = null,
    size: Dp = 40.dp,
    enabled: Boolean = true,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(tint ?: if (active) Accent else TextPrimary, uiTween(), label = "tint")
    val bead by animateFloatAsState(if (active) 1f else 0f, uiTween(), label = "bead")
    Box(
        Modifier
            .size(size)
            .scale(pressScale(interaction, 0.86f))
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            // round, so the whole button (badge included) can turn with the phone
            .turnWithDevice()
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bead > 0.01f) {
            Box(
                Modifier
                    .size(size - 4.dp)
                    .graphicsLayer { alpha = bead; scaleX = 0.7f + 0.3f * bead; scaleY = 0.7f + 0.3f * bead }
                    .background(Accent.copy(alpha = 0.20f), CircleShape),
            )
        }
        Icon(icon, contentDescription, tint = fg, modifier = Modifier.size(20.dp))
        if (badge != null) {
            Text(
                badge,
                style = Spec.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold, color = fg),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 5.dp, bottom = 5.dp),
            )
        }
    }
}

/** A smoked-glass capsule holding several [GroupIconButton]s. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .glass(RoundedCornerShape(50), GlassTone.DARK)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * A square control for the tune panel: an icon over a one-word caption. Being on turns it amber;
 * being open (its slider showing) fills it with amber glass.
 */
@Composable
fun TuneTile(
    icon: ImageVector,
    caption: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    open: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(if (active || open) Accent else TextPrimary, uiTween(), label = "tile")
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .height(58.dp)
            .scale(pressScale(interaction, 0.93f))
            .glass(shape, if (open) GlassTone.ACCENT else GlassTone.CLEAR)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // the tile keeps its light from the top; only what is on it turns with the phone
        Column(Modifier.turnWithDevice(), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription, tint = fg, modifier = Modifier.size(20.dp))
            Text(
                caption,
                style = Spec.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = if (active || open) fg else TextSecondary),
                maxLines = 1,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassChip(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    icon: ImageVector? = null,
    swatch: Color? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(if (active) OnAccent else TextPrimary, uiTween(), label = "chip")
    Row(
        modifier
            .scale(pressScale(interaction, 0.95f))
            .glass(RoundedCornerShape(50), if (active) GlassTone.SOLID else GlassTone.CLEAR)
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
        if (swatch != null) Box(Modifier.size(12.dp).clip(CircleShape).background(swatch))
        Text(text, style = UiLabel.copy(color = fg, fontFeatureSettings = "tnum"), maxLines = 1)
    }
}

/** Call-to-action pill: filled amber, or frosted glass when [accent] is false. */
@Composable
fun GlassButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, accent: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val fg = if (accent) OnAccent else TextPrimary
    Row(
        modifier
            .scale(pressScale(interaction, 0.95f))
            .glass(RoundedCornerShape(50), if (accent) GlassTone.SOLID else GlassTone.CLEAR)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Text(text, style = UiLabel.copy(color = fg, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

/** Rounded card used for grouped controls (on the settings sheet). */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // flat and quiet on the dark sheet: a faint white wash and a hairline, no gradient
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.055f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) { content() }
}

/** Segmented control on a smoked-glass track; the selected segment is a white glass bead. */
@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    val haptic = rememberHaptic()
    val track = RoundedCornerShape(50)
    Row(
        modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.30f), track)
            .border(1.dp, Color.White.copy(alpha = 0.06f), track)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val isSel = o == selected
            val on by animateFloatAsState(if (isSel) 1f else 0f, uiTween(), label = "seg")
            val fg by animateColorAsState(if (isSel) Color(0xFF14161A) else TextSecondary, uiTween(), label = "segfg")
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable { if (!isSel) { haptic(false); onSelect(o) } },
                contentAlignment = Alignment.Center,
            ) {
                if (on > 0.01f) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .graphicsLayer { alpha = on }
                            .glass(RoundedCornerShape(50), GlassTone.LIGHT),
                    )
                }
                Text(
                    label(o),
                    style = UiLabel.copy(
                        fontSize = 12.sp,
                        color = fg,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A labelled row with a switch, for on/off settings. */
@Composable
fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    val haptic = rememberHaptic()
    val toggle = { v: Boolean -> haptic(false); onChange(v) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { toggle(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = UiLabel.copy(fontSize = 14.sp))
            if (subtitle != null) Text(subtitle, style = UiCaption)
        }
        Switch(
            checked = checked,
            onCheckedChange = toggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Accent,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** A thin amber track with a white bead: no Material chrome. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
) {
    // Material3 1.5 takes custom thumb/track only on the SliderState overload: keep a state in step with the caller's value.
    val state = rememberSliderState(value, steps, valueRange)
    SideEffect { if (state.value != value) state.value = value }
    Slider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        thumb = {
            Box(
                Modifier
                    .size(20.dp)
                    .background(Color.White, CircleShape)
                    .border(3.dp, Accent.copy(alpha = 0.55f), CircleShape),
            )
        },
        track = { st ->
            val f = st.coercedValueAsFraction
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.20f)),
            ) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Accent))
            }
        },
    )
}

/**
 * Shutter: a thin white ring around a white core, like the one on a real compact. Pressed it
 * dips; while busy the core shrinks into an amber rounded square; during a self-timer it shows
 * the seconds left.
 */
@Composable
fun ShutterButton(enabled: Boolean, countdown: Int = 0, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberHaptic()
    val scale = pressScale(interaction, 0.92f)
    val busy = !enabled
    val core by animateColorAsState(if (busy) Accent else Color.White, uiTween(), label = "core")
    val coreSize by animateDpAsState(if (busy) 34.dp else 62.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "coreSize")
    val corner by animateDpAsState(if (busy) 11.dp else 31.dp, uiTween(), label = "corner")
    Box(
        Modifier
            .size(80.dp)
            .scale(scale)
            .border(3.dp, Color.White.copy(alpha = 0.92f), CircleShape)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                haptic(true)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(coreSize)
                .clip(RoundedCornerShape(corner))
                .background(core),
            contentAlignment = Alignment.Center,
        ) {
            if (countdown > 0) {
                Text("$countdown", style = Spec.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = OnAccent))
            }
        }
    }
}
