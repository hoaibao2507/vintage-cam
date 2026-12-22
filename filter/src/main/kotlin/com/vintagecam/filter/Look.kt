package com.vintagecam.filter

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
    /**
     * The user's sharpness setting, 0..1 with [DEFAULT_SOFTNESS] in the middle. It is not the final
     * value: it is added, as an offset from the default, to the preset's own base ([Preset.softness]).
     */
    val softness: Float = DEFAULT_SOFTNESS,
    /**
     * Smart look: adapts to each picture (see [Scene]): highlights fitted so faces don't blow out,
     * less sharpening on skin, and a person mask on saved photos.
     */
    val smart: Boolean = true,
    /**
     * Captured/EXIF sensor ISO (0 = unknown, keeps the preset's baseline noise level). When > 0,
     * smoothly scales luma grain and CCD chroma blotches around ISO 400 (daylight ISO 100 clean,
     * indoor/night ISO 800–1600+ authentically noisier).
     */
    val iso: Int = 0,
) {
    /**
     * Preset base + user offset, kept in 0..1: 0 = crisp phone-like sharpening, ~0.44 = neutral,
     * 1 = very soft old-CCD optics. CYBER's base is sharper, MEMORY's softer; the user's slider
     * moves every look the same distance from its own base.
     */
    val effectiveSoftness: Float get() = (preset.softness + (softness - DEFAULT_SOFTNESS)).coerceIn(0f, 1f)

    /** Unsharp-mask amount at the centre: positive sharpens, negative blends toward the blurred image. */
    val softK: Float get() = kFor(effectiveSoftness)

    /**
     * Unsharp-mask amount at the corners: the centre plus the lens's edge fall-off
     * ([Preset.edgeSoftness], scaled by [intensity]). Between the two it follows the squared radius.
     */
    val softKEdge: Float get() = kFor((effectiveSoftness + preset.edgeSoftness * intensity).coerceIn(0f, 1f))

    private fun kFor(s: Float): Float = (0.8f - 1.8f * s).coerceIn(-1f, 0.8f)

    /** Lateral chromatic aberration (relative scale of the blue image), scaled by [intensity]. */
    val aberration: Float get() = preset.aberration * intensity

    /** Grain clump size in pixels for an image whose long side is [longSide]. */
    fun grainCell(longSide: Int): Float = preset.grainSize * longSide / VintageEngine.REFERENCE_SIZE

    /** Blur radius in pixels for an image whose long side is [longSide]. */
    fun softRadius(longSide: Int): Float = longSide * (0.0005f + 0.0013f * effectiveSoftness)

    /**
     * Local-contrast amount of the preset (a second, wider unsharp mask): negative flattens the
     * mid-size detail that makes a picture look crisp, positive adds bite. Scales with [intensity].
     */
    val microK: Float get() = (preset.microContrast - 1f) * intensity

    /** Radius of the micro-contrast mask for an image whose long side is [longSide]. */
    fun microRadius(longSide: Int): Float = longSide * MICRO_RADIUS

    /** Strength of the preset's simulated flash ([Preset.flash]), scaled by [intensity]. */
    val flashAmount: Float get() = preset.flash * intensity

    /** Strength of the preset's relight flash ([Preset.flashRelight]), scaled by [intensity]. */
    val relightAmount: Float get() = preset.flashRelight * intensity

    /**
     * Size of a colour-noise blotch in pixels for an image whose long side is [longSide]: CCD
     * colour noise comes in soft blotches a few pixels wide, coarser than the luma grain.
     */
    fun chromaCell(longSide: Int): Float = CHROMA_SIZE * longSide / VintageEngine.REFERENCE_SIZE

    fun vignetteAmount(): Float = if (vignette) preset.vignette * intensity else 0f
    fun glowAmount(): Float = if (glow) preset.bloom * intensity else 0f

    /** Smooth log₂ gain for luma grain around ISO 400 (1.0× when [iso] <= 0). */
    fun isoGrainScale(): Float {
        if (iso <= 0) return 1f
        val stops = kotlin.math.ln(iso.coerceIn(50, 3200) / 400f) / LN2
        return Math.pow(1.36, stops.toDouble()).toFloat().coerceIn(0.55f, 1.85f)
    }

    /** Smooth log₂ gain for CCD chroma blotches around ISO 400 (rises faster than luma noise). */
    fun isoChromaScale(): Float {
        if (iso <= 0) return 1f
        val stops = kotlin.math.ln(iso.coerceIn(50, 3200) / 400f) / LN2
        return Math.pow(1.52, stops.toDouble()).toFloat().coerceIn(0.40f, 2.20f)
    }

    fun grainAmount(longSide: Int): Float =
        if (grain) preset.grain * cellScale(grainCell(longSide)) * isoGrainScale() * intensity else 0f
    fun chromaAmount(longSide: Int): Float =
        if (grain) preset.chromaNoise * cellScale(chromaCell(longSide)) * isoChromaScale() * intensity else 0f

    /**
     * Keeps the input photo's native sharpness and cleanliness while keeping its colour grade,
     * intensity, smart face/skin handling, vignette and flash: removes grain, bloom haze, lens
     * softness/sharpening, micro-contrast smoothing, corner blur and chromatic aberration.
     */
    fun keepOriginalSharpness(): Look {
        val clean = preset.sharpCopy
        return copy(
            preset = clean,
            grain = false,
            glow = false,
            softness = NEUTRAL_SOFTNESS - clean.softness + DEFAULT_SOFTNESS,
        )
    }

    /**
     * The same picture without the look, for a before/after comparison: no colour (intensity 0),
     * no grain, vignette, glow, lens effects or scene step, and softness set to the neutral point
     * where the unsharp mask does nothing.
     */
    fun original(): Look = copy(
        intensity = 0f,
        grain = false,
        vignette = false,
        glow = false,
        smart = false,
        softness = NEUTRAL_SOFTNESS - preset.softness + DEFAULT_SOFTNESS,
    )

    companion object {
        const val DEFAULT_SOFTNESS = 0.40f
        private const val LN2 = 0.6931472f

        /** Effective softness at which [softK] is zero: neither sharpened nor softened. */
        const val NEUTRAL_SOFTNESS = 0.8f / 1.8f

        /** Micro-contrast mask radius, as a fraction of the long side (about 9 px on a 5 MP photo). */
        const val MICRO_RADIUS = 0.0035f

        /** Colour-noise blotch size in pixels of a 5 MP photo ([VintageEngine.REFERENCE_SIZE]). */
        const val CHROMA_SIZE = 2.5f

        /**
         * Noise is drawn as a pattern of a fixed size relative to the picture (a cell of
         * `size × longSide / REFERENCE_SIZE` pixels), so the same pattern lands on a 1440 px
         * viewfinder and on a 4000 px photo. A cell smaller than a pixel can't be drawn, so the
         * per-pixel noise is turned down by the share of the cell in the pixel: the amount that
         * averaging (1/cell)² cells would leave. That is exactly what a big photo goes through when
         * it is shown fit-to-screen, so the viewfinder and the saved photo, seen at the same size,
         * carry the same grain. (The old √size scaling left the viewfinder ~1.7× grainier than
         * the photo on screen.)
         */
        fun cellScale(cell: Float): Float = cell.coerceIn(0.05f, 1f)
    }
}
