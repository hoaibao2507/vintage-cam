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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

// ── colour tokens (UI spec v3.0 "Aqua Glass") ────────────────────────────
/** bg.canvas — deep cool graphite, so the aqua accent reads clean. */
val CanvasColor = Color(0xFF0C0F10)
/** bg.surface — dialogs and sheets. */
val Surface = Color(0xFF171B1D)
/** bg.surface.translucent */
val SurfaceGlass = Color.White.copy(alpha = 0.08f)
/** border.subtle */
val BorderSubtle = Color.White.copy(alpha = 0.14f)
/** accent.primary — Aqua Splash (Pantone 14-4812): the one colour for "on / selected". */
val Accent = Color(0xFF85CED1)
/** Lighter and deeper steps of the accent, for the gradients of filled glass. */
val AccentBright = Color(0xFFBDEDEF)
val AccentDeep = Color(0xFF4AA3A8)
/** accent.secondary — warm highlight for special indicators. */
val AccentWarm = Color(0xFFFFD166)
/** text.primary — cool white. */
val TextPrimary = Color(0xFFF2F8F8)
/** text.secondary */
val TextSecondary = Color(0xFF98A4A6)
/** text.on.accent — deep teal, readable on Aqua Splash. */
val OnAccent = Color(0xFF05282A)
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
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    letterSpacing = 0.2.sp,
    color = TextPrimary,
)

val UiCaption = TextStyle(
    fontWeight = FontWeight.Medium,
    fontSize = 11.sp,
    letterSpacing = 0.2.sp,
    color = TextSecondary,
)

/** Numbers and camera specs (12M · 4:3, 1×, ±0): tabular figures so values don't jump. */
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
    fontWeight = FontWeight.Black,
    fontSize = 110.sp,
    color = Accent,
    shadow = Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 2f), 10f),
)

// ── liquid glass ─────────────────────────────────────────────────────────
/**
 * How a glass surface is tinted.
 * CLEAR: frosted pill · DARK: floating graphite cluster · ACCENT: aqua-tinted glass ·
 * SOLID: filled aqua (selected) · LIGHT: white (selected segment).
 */
enum class GlassTone { CLEAR, DARK, ACCENT, SOLID, LIGHT }

/** One recipe of thick glass: body fill, light falling through it, and the lit edges. */
private class GlassStyle(
    /** Painted bottom to top; later brushes tint the earlier ones. */
    val fill: List<Brush>,
    /** White highlight across the upper half (light entering the glass). */
    val sheen: Float,
    /** Darkening toward the bottom edge (the glass's own thickness). */
    val shade: Float,
    /** Soft light gathering inside the bottom edge, like a lens. */
    val caustic: Float,
    /** Specular rim: bright on top, a second, softer catch on the bottom edge. */
    val rimTop: Color,
    val rimBottom: Color,
    val shadow: Color,
)

private val DarkBody = Brush.verticalGradient(listOf(Color(0xF22C3235), Color(0xF5151A1C)))

private val DarkGlass = GlassStyle(
    fill = listOf(DarkBody),
    sheen = 0.13f, shade = 0.30f, caustic = 0.07f,
    rimTop = Color.White.copy(alpha = 0.48f), rimBottom = Color.White.copy(alpha = 0.16f),
    shadow = Color.Black,
)
private val ClearGlass = GlassStyle(
    fill = listOf(Brush.verticalGradient(listOf(Color(0xE83B4447), Color(0xEB1F2527)))),
    sheen = 0.17f, shade = 0.26f, caustic = 0.09f,
    rimTop = Color.White.copy(alpha = 0.55f), rimBottom = Color.White.copy(alpha = 0.18f),
    shadow = Color.Black,
)
private val AccentGlass = GlassStyle(
    fill = listOf(DarkBody, Brush.verticalGradient(listOf(Accent.copy(alpha = 0.36f), Accent.copy(alpha = 0.14f)))),
    sheen = 0.15f, shade = 0.22f, caustic = 0.12f,
    rimTop = AccentBright.copy(alpha = 0.92f), rimBottom = Accent.copy(alpha = 0.40f),
    shadow = Color.Black,
)
private val SolidGlass = GlassStyle(
    fill = listOf(Brush.verticalGradient(listOf(AccentBright, Accent, AccentDeep))),
    sheen = 0.40f, shade = 0.16f, caustic = 0.26f,
    rimTop = Color.White.copy(alpha = 0.90f), rimBottom = Color.White.copy(alpha = 0.40f),
    shadow = AccentDeep,
)
private val LightGlass = GlassStyle(
    fill = listOf(Brush.verticalGradient(listOf(Color.White, Color(0xFFD9E4E5)))),
    sheen = 0f, shade = 0.06f, caustic = 0f,
    rimTop = Color.White, rimBottom = Color.White.copy(alpha = 0.55f),
    shadow = Color.Black,
)

private fun styleOf(tone: GlassTone) = when (tone) {
    GlassTone.CLEAR -> ClearGlass
    GlassTone.DARK -> DarkGlass
    GlassTone.ACCENT -> AccentGlass
    GlassTone.SOLID -> SolidGlass
    GlassTone.LIGHT -> LightGlass
}

/**
 * Thick "liquid glass": a dense body, light falling in from the top, a lens-like glow inside the
 * bottom edge and a double rim (a bright specular edge plus a faint inner bevel) that gives the
 * material visible thickness. [elevation] lifts it off the page with a soft shadow.
 * Drawn from cached brushes, so it costs nothing per frame.
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(50),
    tone: GlassTone = GlassTone.CLEAR,
    elevation: Dp = 0.dp,
): Modifier {
    val st = styleOf(tone)
    val lifted = if (elevation > 0.dp) {
        this.shadow(elevation, shape, clip = false, ambientColor = st.shadow, spotColor = st.shadow)
    } else this
    return lifted
        .drawWithCache {
            val w = size.width
            val h = size.height
            val rimW = 1.3.dp.toPx()
            val bevelInset = rimW * 2.2f
            val outline = shape.createOutline(size, layoutDirection, this)
            val rimOutline = shape.createOutline(Size(max(0f, w - rimW), max(0f, h - rimW)), layoutDirection, this)
            val bevelSize = Size(w - 2 * bevelInset, h - 2 * bevelInset)
            val bevelOutline = if (bevelSize.width > 0f && bevelSize.height > 0f) {
                shape.createOutline(bevelSize, layoutDirection, this)
            } else null

            val sheen = Brush.verticalGradient(
                0f to Color.White.copy(alpha = st.sheen),
                0.5f to Color.Transparent,
                startY = 0f, endY = h,
            )
            val shade = Brush.verticalGradient(
                0.45f to Color.Transparent,
                1f to Color.Black.copy(alpha = st.shade),
                startY = 0f, endY = h,
            )
            val caustic = Brush.radialGradient(
                listOf(Color.White.copy(alpha = st.caustic), Color.Transparent),
                center = Offset(w / 2f, h * 1.08f),
                radius = max(w * 0.55f, h * 0.9f),
            )
            // Mostly vertical, tilted a little so the top-left edge catches the most light.
            val cx = w / 2f
            val rim = Brush.linearGradient(
                0f to st.rimTop,
                0.38f to st.rimTop.copy(alpha = st.rimTop.alpha * 0.22f),
                0.66f to st.rimBottom.copy(alpha = st.rimBottom.alpha * 0.25f),
                1f to st.rimBottom,
                start = Offset(cx - h * 0.3f, 0f),
                end = Offset(cx + h * 0.3f, h),
            )
            val bevel = Brush.verticalGradient(
                0f to Color.White.copy(alpha = st.sheen * 0.9f),
                0.4f to Color.Transparent,
                startY = 0f, endY = h,
            )
            onDrawWithContent {
                st.fill.forEach { drawOutline(outline, it) }
                if (st.shade > 0f) drawOutline(outline, shade)
                if (st.caustic > 0f) drawOutline(outline, caustic)
                if (st.sheen > 0f) drawOutline(outline, sheen)
                drawContent()
                translate(rimW / 2f, rimW / 2f) { drawOutline(rimOutline, rim, style = Stroke(rimW)) }
                if (bevelOutline != null && st.sheen > 0f) {
                    translate(bevelInset, bevelInset) { drawOutline(bevelOutline, bevel, style = Stroke(rimW * 0.8f)) }
                }
            }
        }
        .clip(shape)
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
            .glass(CircleShape, tone, elevation = 8.dp)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.45f).rotate(iconRotation))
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
 * Icon button for use inside a [GlassGroup] capsule. When active, an aqua glass bead
 * rises behind the icon.
 */
@Composable
fun GroupIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    badge: String? = null,
    size: Dp = 42.dp,
    enabled: Boolean = true,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(tint ?: if (active) AccentBright else TextPrimary, uiTween(), label = "tint")
    val bead by animateFloatAsState(if (active) 1f else 0f, uiTween(), label = "bead")
    Box(
        Modifier
            .size(size)
            .scale(pressScale(interaction, 0.86f))
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bead > 0.01f) {
            Box(
                Modifier
                    .padding(3.dp)
                    .size(size - 6.dp)
                    .graphicsLayer { alpha = bead; scaleX = 0.7f + 0.3f * bead; scaleY = 0.7f + 0.3f * bead }
                    .glass(CircleShape, GlassTone.ACCENT),
            )
        }
        Icon(icon, contentDescription, tint = fg, modifier = Modifier.size(21.dp))
        if (badge != null) {
            Text(
                badge,
                style = Spec.copy(fontSize = 8.sp, fontWeight = FontWeight.Black, color = fg),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 6.dp),
            )
        }
    }
}

/** A graphite glass capsule holding several [GroupIconButton]s. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .glass(RoundedCornerShape(50), GlassTone.DARK, elevation = 10.dp)
            .padding(horizontal = 5.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Compact tool pill: icon, plus a short value when there is one. Being on turns the icon and
 * value aqua; being open fills the pill with aqua-tinted glass.
 */
@Composable
fun ToolPill(
    icon: ImageVector,
    contentDescription: String,
    value: String? = null,
    active: Boolean = false,
    open: Boolean = false,
    badge: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(if (active || open) AccentBright else TextPrimary, uiTween(), label = "tool")
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .height(40.dp)
            .scale(pressScale(interaction, 0.9f))
            .glass(shape, if (open) GlassTone.ACCENT else GlassTone.CLEAR, elevation = 6.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (value != null) 13.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription, tint = fg, modifier = Modifier.size(18.dp))
        if (value != null) Text(value, style = Spec.copy(color = fg), maxLines = 1)
        if (badge != null) Text(badge, style = Spec.copy(fontSize = 11.sp, color = fg, fontWeight = FontWeight.Bold), maxLines = 1)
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
            .glass(RoundedCornerShape(50), if (active) GlassTone.SOLID else GlassTone.CLEAR, elevation = 4.dp)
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

/** Call-to-action pill: filled aqua glass, or frosted glass when [accent] is false. */
@Composable
fun GlassButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, accent: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val fg = if (accent) OnAccent else TextPrimary
    Row(
        modifier
            .scale(pressScale(interaction, 0.95f))
            .glass(RoundedCornerShape(50), if (accent) GlassTone.SOLID else GlassTone.CLEAR, elevation = 6.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Text(text, style = UiLabel.copy(color = fg, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

/** Rounded card used for grouped controls (on the settings sheet). */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(22.dp), GlassTone.CLEAR)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) { content() }
}

/** Segmented control on a graphite glass track; the selected segment is a white glass bead. */
@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    val haptic = rememberHaptic()
    Row(
        modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(50), GlassTone.DARK)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val isSel = o == selected
            val on by animateFloatAsState(if (isSel) 1f else 0f, uiTween(), label = "seg")
            val fg by animateColorAsState(if (isSel) OnAccent else TextSecondary, uiTween(), label = "segfg")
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
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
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
            Text(title, style = UiLabel.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium))
            if (subtitle != null) Text(subtitle, style = UiCaption)
        }
        Switch(
            checked = checked,
            onCheckedChange = toggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = AccentDeep,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SurfaceGlass,
                uncheckedBorderColor = BorderSubtle,
            ),
        )
    }
}

/**
 * Shutter: a thick glass ring around a bright white core, pressed down to 92 %. While busy the
 * core shrinks into an aqua rounded square; during a self-timer it shows the seconds left.
 */
@Composable
fun ShutterButton(enabled: Boolean, countdown: Int = 0, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberHaptic()
    val scale = pressScale(interaction, 0.92f)
    val busy = !enabled
    val top by animateColorAsState(if (busy) AccentBright else Color.White, uiTween(), label = "coreTop")
    val bottom by animateColorAsState(if (busy) AccentDeep else Color(0xFFD3DFE0), uiTween(), label = "coreBottom")
    val coreSize by animateDpAsState(if (busy) 36.dp else 62.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "coreSize")
    val corner by animateDpAsState(if (busy) 11.dp else 31.dp, uiTween(), label = "corner")
    Box(
        Modifier
            .size(80.dp)
            .scale(scale)
            .glass(CircleShape, GlassTone.CLEAR, elevation = 14.dp)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                haptic(true)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        val coreShape = RoundedCornerShape(corner)
        Box(
            Modifier
                .size(coreSize)
                .shadow(6.dp, coreShape, clip = false)
                .clip(coreShape)
                .background(Brush.verticalGradient(listOf(top, bottom)))
                .drawWithCache {
                    val sheen = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.55f),
                        0.45f to Color.Transparent,
                        startY = 0f, endY = size.height,
                    )
                    onDrawWithContent {
                        drawRect(sheen)
                        drawContent()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (countdown > 0) {
                Text("$countdown", style = Spec.copy(fontSize = 17.sp, fontWeight = FontWeight.Black, color = OnAccent))
            }
        }
    }
}
