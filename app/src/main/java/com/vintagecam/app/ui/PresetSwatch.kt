package com.vintagecam.app.ui

import androidx.compose.ui.graphics.Color
import com.vintagecam.filter.Look
import com.vintagecam.filter.Preset
import com.vintagecam.filter.VintageEngine

/**
 * A preset's character in three colours: skin, sky and foliage run through its colour pipeline.
 * Used for the swatch dots in the look picker and the ambient glow behind the viewfinder.
 */
object PresetSwatch {
    private val SAMPLES = intArrayOf(0xFFE2A27C.toInt(), 0xFF74A9DA.toInt(), 0xFF5E8E4C.toInt())
    private val cache = HashMap<String, List<Color>>()

    fun of(p: Preset): List<Color> = synchronized(cache) {
        cache.getOrPut(p.id + "@" + System.identityHashCode(p)) {
            val px = SAMPLES.copyOf()
            runCatching {
                // Neutral softness (no blur, whatever the preset's own base) and no grain/vignette/glow: colour only.
                VintageEngine.process(px, px.size, 1, Look(p, 1f, grain = false, vignette = false, glow = false, softness = Look.DEFAULT_SOFTNESS + 0.44f - p.softness), 0, parallel = false)
            }
            px.map { Color(it or 0xFF000000.toInt()) }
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
