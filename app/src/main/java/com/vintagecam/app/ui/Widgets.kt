package com.vintagecam.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── palette ──────────────────────────────────────────────────────────────
val Ink = Color(0xFF0B0B0D)
val Body = Ink
val Amber = Color(0xFFFFA24A)
val Orange = Amber
val AmberDeep = Color(0xFFFF7A1F)
val Silver = Color(0xFFE9EAEE)
val SilverDark = Color(0xFF8E9097)
val Panel = Color(0xFF1C1C1E)

// ── type ─────────────────────────────────────────────────────────────────
/** LCD-style info text drawn over the photo. */
val Lcd = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 12.sp,
    color = Color.White,
    shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 4f),
)

val UiLabel = TextStyle(
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    letterSpacing = 0.3.sp,
    color = Silver,
)

// ── liquid glass ─────────────────────────────────────────────────────────
private val GlassFill = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.07f)))
private val GlassFillDark = Brush.verticalGradient(listOf(Color(0x66303034), Color(0x80151517)))
private val GlassEdge = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.65f),
    0.45f to Color.White.copy(alpha = 0.08f),
    1f to Color.White.copy(alpha = 0.30f),
)
private val ActiveFill = Brush.verticalGradient(listOf(Amber, AmberDeep))
private val ActiveEdge = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.85f),
    0.5f to Amber.copy(alpha = 0.3f),
    1f to Color.White.copy(alpha = 0.45f),
)

/**
 * Translucent "liquid glass" surface: a soft white tint, a specular rim brighter at the
 * top-left, and a faint highlight band across the top. No real-time blur, so it costs nothing.
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(50),
    active: Boolean = false,
    dark: Boolean = false,
): Modifier = this
    .clip(shape)
    .background(if (active) ActiveFill else if (dark) GlassFillDark else GlassFill)
    .drawWithContent {
        drawContent()
        // specular sheen on the upper half
        drawRect(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (active) 0.22f else 0.10f),
                0.5f to Color.Transparent,
            )
        )
    }
    .border(1.dp, if (active) ActiveEdge else GlassEdge, shape)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = 44.dp,
    badge: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val tint by animateColorAsState(if (active) Color(0xFF1A1006) else Color.White, label = "tint")
    Box(
        modifier
            .size(size)
            .glass(CircleShape, active = active)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(size * 0.48f))
        if (badge != null) {
            Text(
                badge,
                style = UiLabel.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = tint),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 4.dp),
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
    val fg = if (active) Color(0xFF1A1006) else Color.White
    Row(
        modifier
            .glass(RoundedCornerShape(50), active = active)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
        if (swatch != null) Box(Modifier.size(12.dp).clip(CircleShape).background(swatch))
        Text(text, style = UiLabel.copy(color = fg), maxLines = 1)
    }
}

/** Rounded glass card used for grouped controls. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .glass(RoundedCornerShape(22.dp), dark = true)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) { content() }
}

@Composable
fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "shutter")
    val core by animateColorAsState(if (enabled) Color.White else Amber, label = "core")
    Box(
        Modifier
            .size(82.dp)
            .scale(scale)
            .glass(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(core, core.copy(alpha = 0.92f), Color(0xFFD9DADF)),
                        center = Offset(60f, 50f),
                    )
                ),
        )
    }
}
