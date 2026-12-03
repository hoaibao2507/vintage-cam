package com.vintagecam.filter

/**
 * One "film stock" of the camera. All values are applied in gamma (display) space,
 * the same way an early-2000s CCD camera baked its look straight into the JPEG.
 */
class Preset(
    val id: String,
    val name: String,
    /** Overall gain before the tone curve. */
    val exposure: Float = 1f,
    /** White balance multipliers (R, G, B). */
    val wb: FloatArray = floatArrayOf(1f, 1f, 1f),
    /** 3x3 channel mixer, row-major: out = M * in. Emulates the CCD colour filter response. */
    val mixer: FloatArray = IDENTITY,
    /** Strength of the S-curve, 0 = linear. */
    val contrast: Float = 0f,
    /** Mid-tone gamma applied before the S-curve (>1 darker, <1 brighter). */
    val gamma: Float = 1f,
    /** Input level that maps to pure white. Below 1 = early highlight clipping like a small CCD. */
    val whitePoint: Float = 1f,
    /** Output black level (faded / lifted blacks). */
    val blackLift: Float = 0f,
    /** Output white level. */
    val whiteLevel: Float = 1f,
    val saturation: Float = 1f,
    /** Added colour in the shadows (R, G, B). */
    val shadowTint: FloatArray = ZERO,
    /** Added colour in the highlights (R, G, B). */
    val highlightTint: FloatArray = ZERO,
    /** Corner darkening, 0..1. */
    val vignette: Float = 0f,
    /** Luma noise amplitude. */
    val grain: Float = 0f,
    /** Colour noise amplitude in the shadows (typical CCD blotches). */
    val chromaNoise: Float = 0f,
    /** Highlight glow (bloom / blooming CCD wells). */
    val bloom: Float = 0f,
    val bloomThreshold: Float = 0.75f,
    /** Colour of the glow (R, G, B multipliers). Warm = halation, the red-orange halo of old film around lights. */
    val bloomTint: FloatArray = ONE,
    /**
     * This look's own base sharpness (see [Look.effectiveSoftness]): lower = crisper edges, higher =
     * softer optics. The user's slider is added to it as an offset.
     */
    val softness: Float = Look.DEFAULT_SOFTNESS,
    /** Local contrast: 1 = untouched, below 1 flattens mid-size detail (faded, low-micro-contrast film). */
    val microContrast: Float = 1f,
    val monochrome: Boolean = false,
    /** When set, colour comes from this imported 3D LUT instead of the parameters above. */
    val lut: Lut3D? = null,
) {
    /** Tone curve sampled at [CURVE_SIZE] points over 0..1 (also uploaded to the GPU). */
    val curve: FloatArray = buildCurve()

    val isUserLut: Boolean get() = lut != null

    private fun buildCurve(): FloatArray {
        val out = FloatArray(CURVE_SIZE)
        for (i in 0 until CURVE_SIZE) {
            var x = i / (CURVE_SIZE - 1f)
            x = (x / whitePoint).coerceAtMost(1f)
            x = Math.pow(x.toDouble(), gamma.toDouble()).toFloat()
            val s = x * x * (3f - 2f * x)
            x += contrast * (s - x)
            out[i] = blackLift + x * (whiteLevel - blackLift)
        }
        return out
    }

    companion object {
        const val CURVE_SIZE = 1024
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val ZERO = floatArrayOf(0f, 0f, 0f)
        val ONE = floatArrayOf(1f, 1f, 1f)
    }
}

object Presets {
    /** Canon IXUS / IXY in daylight: warm golden cast, olive greens, cyan-leaning skies, hot highlights. */
    val IXUS = Preset(
        id = "ixus", name = "IXUS",
        exposure = 1.04f,
        wb = floatArrayOf(1.06f, 1.0f, 0.90f),
        mixer = floatArrayOf(
            1.08f, -0.05f, -0.03f,
            0.03f, 0.99f, -0.02f,
            -0.05f, 0.12f, 0.93f,
        ),
        contrast = 0.36f,
        gamma = 0.96f,
        whitePoint = 0.95f,
        blackLift = 0.025f,
        saturation = 1.10f,
        shadowTint = floatArrayOf(-0.010f, 0.012f, 0.028f),
        highlightTint = floatArrayOf(0.022f, 0.012f, -0.012f),
        vignette = 0.22f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.26f,
        bloomThreshold = 0.70f,
    )

    /** Night party with the built-in flash: punchy, crushed blacks, fast fall-off into dark corners. */
    val FLASH = Preset(
        id = "flash", name = "FLASH",
        exposure = 1.10f,
        wb = floatArrayOf(1.02f, 1.0f, 0.97f),
        mixer = floatArrayOf(
            1.14f, -0.09f, -0.05f,
            -0.02f, 1.03f, -0.01f,
            -0.02f, 0.03f, 0.99f,
        ),
        contrast = 0.60f,
        gamma = 1.12f,
        whitePoint = 0.86f,
        blackLift = 0.0f,
        saturation = 1.20f,
        shadowTint = floatArrayOf(0.0f, 0.004f, 0.022f),
        highlightTint = floatArrayOf(0.020f, 0.012f, 0.0f),
        vignette = 0.62f,
        grain = 0.055f,
        chromaNoise = 0.060f,
        bloom = 0.42f,
        bloomThreshold = 0.70f,
    )

    /** Indoor shot that never got white-balanced: amber, faded, noisy — the "found on an old SD card" feel. */
    val MEMORY = Preset(
        id = "memory", name = "MEMORY",
        exposure = 1.02f,
        wb = floatArrayOf(1.12f, 1.0f, 0.76f),
        mixer = floatArrayOf(
            1.04f, -0.02f, -0.02f,
            0.02f, 0.98f, 0.0f,
            0.0f, 0.06f, 0.94f,
        ),
        contrast = 0.20f,
        gamma = 0.94f,
        whitePoint = 0.96f,
        blackLift = 0.090f,
        whiteLevel = 0.97f,
        saturation = 0.86f,
        shadowTint = floatArrayOf(0.034f, 0.016f, -0.006f),
        highlightTint = floatArrayOf(0.040f, 0.020f, -0.030f),
        vignette = 0.35f,
        grain = 0.070f,
        chromaNoise = 0.050f,
        bloom = 0.40f,
        bloomThreshold = 0.62f,
        bloomTint = floatArrayOf(1.0f, 0.55f, 0.30f),
        // soft old optics and flat local contrast
        softness = 0.80f,
        microContrast = 0.70f,
    )

    /** Cool, slightly green fluorescent look of Sony Cyber-shot style CCDs. */
    val CYBER = Preset(
        id = "cyber", name = "CYBER",
        exposure = 1.03f,
        wb = floatArrayOf(0.93f, 1.03f, 1.06f),
        mixer = floatArrayOf(
            1.06f, -0.04f, -0.02f,
            -0.03f, 1.07f, -0.02f,
            -0.04f, 0.10f, 0.94f,
        ),
        contrast = 0.38f,
        gamma = 1.0f,
        whitePoint = 0.92f,
        blackLift = 0.03f,
        saturation = 1.05f,
        shadowTint = floatArrayOf(-0.020f, 0.020f, 0.032f),
        highlightTint = floatArrayOf(-0.004f, 0.016f, 0.016f),
        vignette = 0.25f,
        grain = 0.045f,
        chromaNoise = 0.035f,
        bloom = 0.25f,
        bloomThreshold = 0.72f,
        // Zeiss-style crisp edges: sharper than the default
        softness = 0.32f,
    )

    /** Black & white mode of the same camera. */
    val MONO = Preset(
        id = "mono", name = "B&W",
        exposure = 1.04f,
        mixer = floatArrayOf(
            0.50f, 0.42f, 0.08f,
            0.50f, 0.42f, 0.08f,
            0.50f, 0.42f, 0.08f,
        ),
        contrast = 0.55f,
        gamma = 1.02f,
        whitePoint = 0.94f,
        blackLift = 0.030f,
        highlightTint = floatArrayOf(0.012f, 0.006f, -0.010f),
        vignette = 0.32f,
        grain = 0.075f,
        bloom = 0.22f,
        bloomThreshold = 0.72f,
        monochrome = true,
    )

    /** Fujifilm FinePix: the famous Fuji greens and teals, cool-neutral, punchy sky. */
    val FINEPIX = Preset(
        id = "finepix", name = "FINEPIX",
        exposure = 1.03f,
        wb = floatArrayOf(0.98f, 1.0f, 1.03f),
        mixer = floatArrayOf(
            1.08f, -0.06f, -0.02f,
            -0.07f, 1.12f, -0.05f,
            -0.04f, 0.10f, 0.94f,
        ),
        contrast = 0.40f,
        gamma = 1.0f,
        whitePoint = 0.97f,
        blackLift = 0.02f,
        saturation = 1.20f,
        shadowTint = floatArrayOf(-0.012f, 0.018f, 0.020f),
        highlightTint = floatArrayOf(0.012f, 0.004f, 0.006f),
        vignette = 0.20f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.20f,
        bloomThreshold = 0.72f,
    )

    /** Nikon Coolpix: neutral-to-cool, crisp contrast, restrained colour. */
    val COOLPIX = Preset(
        id = "coolpix", name = "COOLPIX",
        exposure = 1.02f,
        wb = floatArrayOf(0.99f, 1.0f, 1.03f),
        mixer = floatArrayOf(
            1.02f, -0.01f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.02f, 0.99f,
        ),
        contrast = 0.42f,
        gamma = 1.0f,
        whitePoint = 0.92f,
        blackLift = 0.022f,
        saturation = 0.95f,
        shadowTint = floatArrayOf(0.0f, 0.006f, 0.022f),
        highlightTint = floatArrayOf(0.006f, 0.006f, 0.0f),
        vignette = 0.20f,
        grain = 0.045f,
        chromaNoise = 0.030f,
        bloom = 0.20f,
        bloomThreshold = 0.75f,
    )

    /** Kodak EasyShare: warm, vivid reds and yellows, friendly bright mid-tones. */
    val EASYSHARE = Preset(
        id = "easyshare", name = "EASYSHARE",
        exposure = 1.05f,
        wb = floatArrayOf(1.08f, 1.01f, 0.88f),
        mixer = floatArrayOf(
            1.16f, -0.11f, -0.05f,
            0.02f, 1.02f, -0.04f,
            -0.04f, 0.0f, 1.06f,
        ),
        contrast = 0.42f,
        gamma = 0.96f,
        whitePoint = 0.95f,
        blackLift = 0.03f,
        saturation = 1.30f,
        shadowTint = floatArrayOf(0.010f, 0.0f, 0.016f),
        highlightTint = floatArrayOf(0.028f, 0.018f, -0.018f),
        vignette = 0.24f,
        grain = 0.045f,
        chromaNoise = 0.035f,
        bloom = 0.25f,
        bloomThreshold = 0.72f,
    )

    val ALL = listOf(IXUS, FLASH, MEMORY, CYBER, FINEPIX, COOLPIX, EASYSHARE, MONO)

    fun byId(id: String?): Preset = ALL.firstOrNull { it.id == id } ?: IXUS

    /** Wraps an imported .cube LUT as a selectable look with mild digicam texture. */
    fun fromLut(id: String, name: String, lut: Lut3D) = Preset(
        id = id, name = name,
        vignette = 0.20f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.20f,
        bloomThreshold = 0.74f,
        lut = lut,
    )
}
