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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── colour tokens (UI spec v2.0 "Fresh Analog") ──────────────────────────
/** bg.canvas — warm charcoal instead of pure black. */
val CanvasColor = Color(0xFF121110)
/** bg.surface — floating clusters and secondary bars. */
val Surface = Color(0xFF1E1C1A)
/** bg.surface.translucent — unselected pills. */
val SurfaceGlass = Color.White.copy(alpha = 0.08f)
/** border.subtle */
val BorderSubtle = Color.White.copy(alpha = 0.14f)
/** accent.primary — the one colour for "on / selected". */
val Accent = Color(0xFFFF7A2F)
/** accent.secondary — warm highlight for the date stamp and special indicators. */
val AccentWarm = Color(0xFFFFD166)
/** text.primary — warm ivory. */
val TextPrimary = Color(0xFFFAF7F2)
/** text.secondary */
val TextSecondary = Color(0xFFA8A29E)
/** text.on.accent */
val OnAccent = Color(0xFF121110)

// Names used across the app.
val Ink = CanvasColor
val Body = CanvasColor
val Amber = Accent
val Orange = Accent
val AmberDeep = Color(0xFFF2631A)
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

// ── glass surfaces ───────────────────────────────────────────────────────
/**
 * How a glass surface is tinted.
 * CLEAR: translucent pill · DARK: floating charcoal cluster · ACCENT: accent-tinted glass ·
 * SOLID: filled accent (selected) · LIGHT: ivory (selected segment).
 */
enum class GlassTone { CLEAR, DARK, ACCENT, SOLID, LIGHT }

private val ClearFill = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.06f)))
private val DarkFill = Brush.verticalGradient(listOf(Color(0xE6252320), Color(0xE01B1917)))
private val AccentFill = Brush.verticalGradient(listOf(Accent.copy(alpha = 0.22f), Accent.copy(alpha = 0.12f)))
private val SolidFill = Brush.verticalGradient(listOf(Color(0xFFFF8C4A), Accent))
private val LightFill = Brush.verticalGradient(listOf(TextPrimary, Color(0xFFEDE8E0)))
private val Rim = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.26f),
    0.45f to Color.White.copy(alpha = 0.08f),
    1f to Color.White.copy(alpha = 0.16f),
)

/**
 * Translucent "liquid glass" surface: tinted fill, a faint specular sheen on the upper half and
 * a thin rim that catches light at the top. No real-time blur, so it costs nothing per frame.
 */
fun Modifier.glass(shape: Shape = RoundedCornerShape(50), tone: GlassTone = GlassTone.CLEAR): Modifier = this
    .clip(shape)
    .background(
        when (tone) {
            GlassTone.CLEAR -> ClearFill
            GlassTone.DARK -> DarkFill
            GlassTone.ACCENT -> AccentFill
            GlassTone.SOLID -> SolidFill
            GlassTone.LIGHT -> LightFill
        }
    )
    .drawWithContent {
        drawContent()
        if (tone != GlassTone.LIGHT) {
            drawRect(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (tone == GlassTone.SOLID) 0.16f else 0.06f),
                    0.5f to Color.Transparent,
                )
            )
        }
    }
    .border(
        1.dp,
        when (tone) {
            GlassTone.ACCENT -> Brush.linearGradient(listOf(Accent.copy(alpha = 0.7f), Accent.copy(alpha = 0.3f)))
            GlassTone.SOLID -> Brush.linearGradient(listOf(Color.White.copy(alpha = 0.45f), Accent))
            GlassTone.LIGHT -> Brush.linearGradient(listOf(Color.White, Color.White.copy(alpha = 0.6f)))
            else -> Rim
        },
        shape,
    )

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
private fun pressScale(interaction: MutableInteractionSource, pressed: Float = 0.92f): Float {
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
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Accent else TextPrimary, uiTween(), label = "tint")
    Box(
        modifier
            .size(size)
            .scale(pressScale(interaction))
            .glass(CircleShape, tone)
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.45f))
        if (badge != null) {
            Text(
                badge,
                style = Spec.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = size * 0.14f, bottom = size * 0.1f),
            )
        }
    }
}

/** Bare icon button for use inside a [GlassGroup] capsule. Active = accent icon, no fill. */
@Composable
fun GroupIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    badge: String? = null,
    size: Dp = 42.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Accent else TextPrimary, uiTween(), label = "tint")
    Box(
        Modifier
            .size(size)
            .scale(pressScale(interaction, 0.86f))
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(21.dp))
        if (badge != null) {
            Text(
                badge,
                style = Spec.copy(fontSize = 8.sp, fontWeight = FontWeight.Black, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 5.dp, bottom = 5.dp),
            )
        }
    }
}

/** A charcoal glass capsule holding several [GroupIconButton]s. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Compact tool pill: icon, plus a short value when there is one. Being on/open turns the
 * icon and value accent-coloured instead of filling the whole pill.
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
    val fg by animateColorAsState(if (active || open) Accent else TextPrimary, uiTween(), label = "tool")
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .height(38.dp)
            .scale(pressScale(interaction, 0.9f))
            .glass(shape, if (open) GlassTone.ACCENT else GlassTone.CLEAR)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (value != null) 12.dp else 9.dp),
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

/** Call-to-action pill: filled accent, or translucent when [accent] is false. */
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

/** Segmented control on a translucent track; the selected segment is an ivory pill. */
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
            .clip(RoundedCornerShape(50))
            .background(SurfaceGlass)
            .border(1.dp, BorderSubtle, RoundedCornerShape(50))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val isSel = o == selected
            val bg by animateColorAsState(if (isSel) TextPrimary else Color.Transparent, uiTween(), label = "seg")
            val fg by animateColorAsState(if (isSel) OnAccent else TextSecondary, uiTween(), label = "segfg")
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .clickable { if (!isSel) { haptic(false); onSelect(o) } },
                contentAlignment = Alignment.Center,
            ) {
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
                checkedThumbColor = TextPrimary,
                checkedTrackColor = Accent,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SurfaceGlass,
                uncheckedBorderColor = BorderSubtle,
            ),
        )
    }
}

/**
 * Shutter: a thin ivory ring around a bright core, pressed down to 92 %. While busy the core
 * shrinks into an accent rounded square; during a self-timer it shows the seconds left.
 */
@Composable
fun ShutterButton(enabled: Boolean, countdown: Int = 0, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberHaptic()
    val scale = pressScale(interaction, 0.92f)
    val busy = !enabled
    val core by animateColorAsState(if (busy) Accent else TextPrimary, uiTween(), label = "core")
    val coreSize by animateDpAsState(if (busy) 36.dp else 62.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "coreSize")
    val corner by animateDpAsState(if (busy) 11.dp else 31.dp, uiTween(), label = "corner")
    Box(
        Modifier
            .size(76.dp)
            .scale(scale)
            .drawWithContent {
                drawCircle(TextPrimary, radius = size.minDimension / 2f - 1.25.dp.toPx(), style = Stroke(2.5.dp.toPx()))
                drawContent()
            }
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
                Text("$countdown", style = Spec.copy(fontSize = 17.sp, fontWeight = FontWeight.Black, color = OnAccent))
            }
        }
    }
}
