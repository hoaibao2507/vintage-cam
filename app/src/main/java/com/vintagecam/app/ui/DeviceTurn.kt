package com.vintagecam.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.abs

/**
 * The screen is locked to portrait, as on a camera; when the phone is held sideways the
 * controls stay where they are and only their icons and numbers turn to read upright.
 */
object DeviceTurn {

    /**
     * The phone's turn (0, 90, 180 or 270° clockwise from upright) for a raw sensor [orientation]
     * in degrees, given the [current] one. It only changes once the phone is well past the 45°
     * line (by [HYSTERESIS]), so holding it near the diagonal doesn't make the icons flicker.
     */
    fun next(current: Int, orientation: Int): Int {
        val o = ((orientation % 360) + 360) % 360
        val nearest = ((o + 45) / 90 % 4) * 90
        if (nearest == current) return current
        val off = abs(((o - nearest + 540) % 360) - 180)
        return if (off <= 45 - HYSTERESIS) nearest else current
    }

    /**
     * The icon angle (degrees, clockwise as Compose draws it) for a phone turned [turn]° clockwise,
     * continuing from [from] the short way round, so 270° → 0° turns a quarter, not three.
     */
    fun iconAngle(from: Float, turn: Int): Float {
        val target = -turn.toFloat()
        val delta = (((target - from) % 360f) + 540f) % 360f - 180f
        return from + delta
    }

    /** Degrees past the 45° line before the icons turn. */
    const val HYSTERESIS = 15
}

/** The animated icon angle, read in the draw phase only. */
val LocalIconTurn = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** Animates the icon angle for the phone's [turn] (from [DeviceTurn.next]). */
@Composable
fun rememberIconTurn(turn: Int): State<Float> {
    val angle = remember { floatArrayOf(-turn.toFloat()) }
    val target = remember(turn) { DeviceTurn.iconAngle(angle[0], turn).also { angle[0] = it } }
    return animateFloatAsState(target, tween(320), label = "iconTurn")
}

/** Turns this element (an icon, a number, a thumbnail) with the phone so it reads upright. */
fun Modifier.turnWithDevice(): Modifier = composed {
    val angle = LocalIconTurn.current
    graphicsLayer { rotationZ = angle.value }
}
