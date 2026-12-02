package com.vintagecam.app.ui

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── palette ──────────────────────────────────────────────────────────────
val Ink = Color(0xFF070709)
val Body = Ink
val Amber = Color(0xFFFFB35C)
val Orange = Amber
val AmberDeep = Color(0xFFFF8A3D)
val Silver = Color(0xFFF2F2F5)
val SilverDark = Color(0xFF8E9098)
val Panel = Color(0xFF16161A)
/** Dark text on light/amber glass. */
val OnLight = Color(0xFF141416)

// ── type ─────────────────────────────────────────────────────────────────
/** LCD-style info text drawn over the photo. */
val Lcd = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 11.sp,
    letterSpacing = 0.5.sp,
    color = Color.White,
    shadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 1f), 4f),
)

val UiLabel = TextStyle(
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    letterSpacing = 0.2.sp,
    color = Silver,
)

val UiCaption = TextStyle(
    fontWeight = FontWeight.Medium,
    fontSize = 10.sp,
    letterSpacing = 0.3.sp,
    color = Silver.copy(alpha = 0.7f),
)

// ── liquid glass ─────────────────────────────────────────────────────────
/** How a glass surface is tinted. */
enum class GlassTone { CLEAR, DARK, ACCENT, LIGHT }

private val ClearFill = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.15f), Color.White.copy(alpha = 0.05f)))
private val DarkFill = Brush.verticalGradient(listOf(Color(0x8C26262B), Color(0xA6111114)))
private val AccentFill = Brush.verticalGradient(listOf(Amber.copy(alpha = 0.34f), AmberDeep.copy(alpha = 0.18f)))
private val LightFill = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.96f), Color(0xFFE4E4EA)))
private val ClearEdge = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.55f),
    0.4f to Color.White.copy(alpha = 0.06f),
    1f to Color.White.copy(alpha = 0.22f),
)
private val AccentEdge = Brush.linearGradient(
    0f to Color(0xFFFFE2BF),
    0.5f to Amber.copy(alpha = 0.35f),
    1f to Amber.copy(alpha = 0.7f),
)
private val LightEdge = Brush.linearGradient(listOf(Color.White, Color.White.copy(alpha = 0.6f)))

/**
 * Translucent "liquid glass" surface: tinted fill, a specular sheen on the upper half and a rim
 * that catches light at the top-left. No real-time blur, so it costs nothing per frame.
 */
fun Modifier.glass(shape: Shape = RoundedCornerShape(50), tone: GlassTone = GlassTone.CLEAR): Modifier = this
    .clip(shape)
    .background(
        when (tone) {
            GlassTone.CLEAR -> ClearFill
            GlassTone.DARK -> DarkFill
            GlassTone.ACCENT -> AccentFill
            GlassTone.LIGHT -> LightFill
        }
    )
    .drawWithContent {
        drawContent()
        drawRect(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (tone == GlassTone.LIGHT) 0.0f else 0.09f),
                0.45f to Color.Transparent,
            )
        )
    }
    .border(
        0.8.dp,
        when (tone) {
            GlassTone.ACCENT -> AccentEdge
            GlassTone.LIGHT -> LightEdge
            else -> ClearEdge
        },
        shape,
    )

/** Springy press feedback shared by every glass control. */
@Composable
private fun pressScale(interaction: MutableInteractionSource, pressed: Float = 0.9f): Float {
    val isPressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    return s
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = 44.dp,
    badge: String? = null,
    tone: GlassTone = GlassTone.CLEAR,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Amber else Color.White, label = "tint")
    Box(
        modifier
            .size(size)
            .scale(pressScale(interaction))
            .glass(CircleShape, if (active) GlassTone.ACCENT else tone)
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.46f))
        if (badge != null) {
            Text(
                badge,
                style = UiLabel.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = size * 0.14f, bottom = size * 0.1f),
            )
        }
    }
}

/** Bare icon button for use inside a [GlassGroup] capsule. */
@Composable
fun GroupIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    badge: String? = null,
    size: Dp = 40.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Amber else Color.White, label = "tint")
    val bg by animateColorAsState(if (active) Amber.copy(alpha = 0.16f) else Color.Transparent, label = "bg")
    Box(
        Modifier
            .size(size)
            .scale(pressScale(interaction, 0.86f))
            .clip(CircleShape)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(20.dp))
        if (badge != null) {
            Text(
                badge,
                style = UiLabel.copy(fontSize = 8.sp, fontWeight = FontWeight.Black, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 5.dp),
            )
        }
    }
}

/** A capsule of glass holding several [GroupIconButton]s. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.glass(RoundedCornerShape(50), GlassTone.DARK).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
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
    val fg = if (active) OnLight else Color.White
    Row(
        modifier
            .scale(pressScale(interaction, 0.94f))
            .glass(RoundedCornerShape(50), if (active) GlassTone.LIGHT else GlassTone.CLEAR)
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
        if (swatch != null) Box(Modifier.size(12.dp).clip(CircleShape).background(swatch))
        Text(text, style = UiLabel.copy(color = fg), maxLines = 1)
    }
}

/** Primary call-to-action: a bright pill. */
@Composable
fun GlassButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, accent: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val fg = if (accent) OnLight else Color.White
    Row(
        modifier
            .scale(pressScale(interaction, 0.95f))
            .clip(RoundedCornerShape(50))
            .then(
                if (accent) Modifier.background(Brush.verticalGradient(listOf(Color(0xFFFFC27A), AmberDeep)))
                else Modifier.glass(RoundedCornerShape(50), GlassTone.CLEAR)
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Text(text, style = UiLabel.copy(color = fg, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

/** Rounded glass card used for grouped controls. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(26.dp), GlassTone.DARK)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) { content() }
}

/**
 * iOS-style segmented control on a glass track. The selected segment is a bright glass pill
 * that cross-fades between options.
 */
@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.8.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val isSel = o == selected
            val bg by animateColorAsState(if (isSel) Color.White.copy(alpha = 0.95f) else Color.Transparent, tween(180), label = "seg")
            val fg by animateColorAsState(if (isSel) OnLight else Silver.copy(alpha = 0.8f), tween(180), label = "segfg")
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .clickable { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o),
                    style = UiLabel.copy(fontSize = 12.sp, color = fg, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium),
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
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = UiLabel.copy(fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Medium))
            if (subtitle != null) Text(subtitle, style = UiCaption.copy(fontSize = 11.sp, color = SilverDark))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Amber,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * Glass shutter: a white ring around a glossy core. While busy the core shrinks into an amber
 * rounded square; during a self-timer countdown it shows the seconds left.
 */
@Composable
fun ShutterButton(enabled: Boolean, countdown: Int = 0, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction, 0.88f)
    val busy = !enabled
    val core by animateColorAsState(if (busy) Amber else Color.White, label = "core")
    val coreSize by animateDpAsState(if (busy) 40.dp else 64.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "coreSize")
    val corner by animateDpAsState(if (busy) 12.dp else 32.dp, label = "corner")
    Box(
        Modifier
            .size(84.dp)
            .scale(scale)
            .glass(CircleShape, GlassTone.CLEAR)
            .drawWithContent {
                drawContent()
                drawCircle(Color.White.copy(alpha = 0.9f), radius = size.minDimension / 2f - 2.5.dp.toPx(), style = Stroke(3.dp.toPx()))
            }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(coreSize)
                .clip(RoundedCornerShape(corner))
                .background(Brush.verticalGradient(listOf(core, core.copy(red = core.red * 0.9f, green = core.green * 0.9f, blue = core.blue * 0.92f)))),
            contentAlignment = Alignment.Center,
        ) {
            if (countdown > 0) {
                Text("$countdown", style = UiLabel.copy(fontSize = 18.sp, fontWeight = FontWeight.Black, color = OnLight))
            }
        }
    }
}
