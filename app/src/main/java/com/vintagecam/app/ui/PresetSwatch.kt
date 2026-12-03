package com.vintagecam.app.ui

import androidx.compose.ui.graphics.Color
import com.vintagecam.filter.ColorGrade
import com.vintagecam.filter.Preset

/**
 * A preset's character in three colours: skin, sky and foliage run through its colour pipeline.
 * Used for the swatch dots in the look picker and the ambient glow behind the viewfinder.
 */
object PresetSwatch {
    private val SAMPLES = intArrayOf(0xFFE2A27C.toInt(), 0xFF74A9DA.toInt(), 0xFF5E8E4C.toInt())
    private val cache = HashMap<String, List<Color>>()

    fun of(p: Preset): List<Color> = synchronized(cache) {
        cache.getOrPut(p.id + "@" + System.identityHashCode(p)) {
            // Colour only, straight through the pipeline: no LUT bake on the UI thread.
            val out = FloatArray(3)
            val tmp = FloatArray(3)
            SAMPLES.map { c ->
                val r = ((c shr 16) and 0xff) / 255f
                val g = ((c shr 8) and 0xff) / 255f
                val b = (c and 0xff) / 255f
                val lut = p.lut
                if (lut != null) lut.sample(r, g, b, out) else ColorGrade.apply(p, r, g, b, out, tmp)
                Color(out[0].coerceIn(0f, 1f), out[1].coerceIn(0f, 1f), out[2].coerceIn(0f, 1f))
            }
        }
    }

    /** One colour for the ambient backdrop. */
    fun ambient(p: Preset): Color {
        val c = of(p)
        val a = c[0]
        val b = c[1]
        return Color((a.red + b.red) / 2f, (a.green + b.green) / 2f, (a.blue + b.blue) / 2f)
    }
}
