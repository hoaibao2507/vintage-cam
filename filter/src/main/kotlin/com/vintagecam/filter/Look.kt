package com.vintagecam.filter

import kotlin.math.sqrt

/**
 * Everything the engine needs to render one image: the preset plus the user's tweaks.
 * The GPU viewfinder derives its uniforms from the same object, so both stay in sync.
 */
data class Look(
    val preset: Preset,
    /** 0 = untouched camera colours, 1 = full preset. Also scales grain, vignette and glow. */
    val intensity: Float = 1f,
    val grain: Boolean = true,
    val vignette: Boolean = true,
    val glow: Boolean = true,
    /** 0 = crisp phone-like sharpening, ~0.44 = neutral, 1 = very soft old-CCD optics. */
    val softness: Float = DEFAULT_SOFTNESS,
) {
    /** Unsharp-mask amount: positive sharpens, negative blends toward the blurred image. */
    val softK: Float get() = (0.8f - 1.8f * softness).coerceIn(-1f, 0.8f)

    /** Blur radius in pixels for an image whose long side is [longSide]. */
    fun softRadius(longSide: Int): Float = longSide * (0.0005f + 0.0013f * softness)

    fun vignetteAmount(): Float = if (vignette) preset.vignette * intensity else 0f
    fun glowAmount(): Float = if (glow) preset.bloom * intensity else 0f
    fun grainAmount(longSide: Int): Float = if (grain) preset.grain * grainScale(longSide) * intensity else 0f
    fun chromaAmount(longSide: Int): Float = if (grain) preset.chromaNoise * grainScale(longSide) * intensity else 0f

    companion object {
        const val DEFAULT_SOFTNESS = 0.55f

        /**
         * Grain is per-pixel; scale it so it reads the same in a small preview and a big photo
         * (photo pixels get averaged when viewed fit-to-screen).
         */
        fun grainScale(longSide: Int): Float =
            sqrt(longSide.toFloat() / VintageEngine.REFERENCE_SIZE).coerceIn(0.35f, 1.6f)
    }
}
