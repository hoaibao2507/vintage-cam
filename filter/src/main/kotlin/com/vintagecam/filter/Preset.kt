package com.vintagecam.filter

import kotlin.math.max
import kotlin.math.min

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
    /**
     * Per-hue tune after the mixer: the colour rendering of each hue range (skin, foliage, sky…)
     * on its own, which a 3x3 matrix can't do. In B&W it acts like a lens colour filter.
     */
    val hues: HueTune = HueTune.NONE,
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
    /**
     * Size of a grain clump in pixels of a 5 MP photo ([VintageEngine.REFERENCE_SIZE]). 1 = per-pixel
     * sensor noise; 2–3 = film grain you can see when the photo fills the phone screen.
     */
    val grainSize: Float = 1f,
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
    /**
     * How much softer the corners are than the centre, in the same units as [softness]: a cheap
     * compact lens is sharp in the middle and falls off toward the edges. 0 = even sharpness.
     */
    val edgeSoftness: Float = 0f,
    /**
     * Lateral chromatic aberration: red and blue are imaged slightly larger than green, so contrasty
     * edges toward the corners get a purple fringe. Relative scale of the blue image (red gets
     * half); 0.0015 ≈ 2–3 px at the corners of a 5 MP photo.
     */
    val aberration: Float = 0f,
    /** Local contrast: 1 = untouched, below 1 flattens mid-size detail (faded, low-micro-contrast film). */
    val microContrast: Float = 1f,
    val monochrome: Boolean = false,
    /**
     * Simulated on-camera flash, 0..1 (see [Scene]): the subject lit and lifted, the background
     * falling off behind it, a soft hot spot. 0 = no flash light. Skipped when the real flash fired.
     */
    val flash: Float = 0f,
    /** When set, colour comes from this imported 3D LUT instead of the parameters above. */
    val lut: Lut3D? = null,
) {
    val isUserLut: Boolean get() = lut != null

    /**
     * The whole colour pipeline as one 3D LUT (see [ColorGrade]); an imported LUT is used as is.
     * Baked on first use, which takes a few tens of ms: warm it up off the UI thread.
     */
    val grade: Lut3D by lazy { lut ?: ColorGrade.bake(this) }

    /**
     * The input level (of the brightest channel, 0..1) from which this look stops showing any
     * difference: its clipping point. Exposure above 1, a white point below 1 and a warm balance
     * pull it down. Taken as the earlier of a grey and a skin-coloured ramp, since faces are what
     * the [Scene] shoulder protects first. Read off [grade], so it works for imported LUTs too.
     */
    val clipLevel: Float by lazy { min(clipAlong(1f, 1f, 1f), clipAlong(1f, 0.78f, 0.65f)) }

    /** Lowest scale v of the colour (r, g, b)·v whose graded brightest channel is already at its top. */
    private fun clipAlong(r: Float, g: Float, b: Float): Float {
        val out = FloatArray(3)
        grade.sample(r, g, b, out)
        val top = max(out[0], max(out[1], out[2])) - 0.5f / 255f
        var level = 1f
        for (i in 255 downTo 0) {
            val v = i / 255f
            grade.sample(r * v, g * v, b * v, out)
            if (max(out[0], max(out[1], out[2])) < top) break
            level = v
        }
        return level
    }

    /** Tone curve: white point → mid-tone gamma → S-curve → output black/white levels. */
    fun tone(v: Float): Float {
        var x = (v / whitePoint).coerceIn(0f, 1f)
        if (gamma != 1f) x = Math.pow(x.toDouble(), gamma.toDouble()).toFloat()
        val s = x * x * (3f - 2f * x)
        x += contrast * (s - x)
        return blackLift + x * (whiteLevel - blackLift)
    }

    companion object {
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val ZERO = floatArrayOf(0f, 0f, 0f)
        val ONE = floatArrayOf(1f, 1f, 1f)
    }
}

object Presets {
    /**
     * Canon IXUS / IXY (early DIGIC) in daylight: a light warm balance, vivid reds, oranges and
     * yellows that don't go blotchy, a deep clear blue sky, highlights that roll off gently.
     */
    val IXUS = Preset(
        id = "ixus", name = "IXUS",
        exposure = 1.03f,
        wb = floatArrayOf(1.04f, 1.0f, 0.94f),
        mixer = floatArrayOf(
            1.05f, -0.03f, -0.02f,
            0.02f, 0.99f, -0.01f,
            -0.03f, 0.04f, 0.99f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.14f),
            orange = HueBand(sat = 0.05f, lum = 0.02f),
            yellow = HueBand(hue = -4f, sat = 0.16f),
            green = HueBand(hue = -4f, sat = -0.04f),
            aqua = HueBand(hue = 6f),
            blue = HueBand(hue = 6f, sat = 0.22f, lum = -0.14f),
        ),
        contrast = 0.38f,
        gamma = 0.96f,
        whitePoint = 0.97f,
        blackLift = 0.025f,
        saturation = 1.04f,
        shadowTint = floatArrayOf(-0.006f, 0.006f, 0.020f),
        highlightTint = floatArrayOf(0.010f, 0.006f, -0.004f),
        vignette = 0.22f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.24f,
        bloomThreshold = 0.72f,
        // natural sharpness that softens toward the edges, a light purple fringe on contrasty edges
        edgeSoftness = 0.25f,
        aberration = 0.0016f,
    )

    /**
     * Point-and-shoot with the Xenon flash straight on, at a party: a cool-neutral (~5300 K)
     * subject, bright pale skin, hard contrast, a background that falls into dark teal.
     */
    val FLASH = Preset(
        id = "flash", name = "FLASH",
        exposure = 1.06f,
        wb = floatArrayOf(0.98f, 1.0f, 1.03f),
        mixer = floatArrayOf(
            1.10f, -0.07f, -0.03f,
            -0.02f, 1.03f, -0.01f,
            -0.02f, 0.03f, 0.99f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.10f),
            orange = HueBand(sat = -0.04f, lum = 0.03f),
            yellow = HueBand(sat = -0.06f),
            blue = HueBand(sat = 0.08f),
            magenta = HueBand(sat = 0.10f),
        ),
        contrast = 0.60f,
        gamma = 1.12f,
        whitePoint = 0.90f,
        blackLift = 0.0f,
        saturation = 1.14f,
        shadowTint = floatArrayOf(-0.006f, 0.010f, 0.026f),
        highlightTint = floatArrayOf(0.004f, 0.006f, 0.010f),
        // lighter than before the flash light: its fall-off darkens the background already
        vignette = 0.26f,
        grain = 0.055f,
        chromaNoise = 0.060f,
        bloom = 0.42f,
        bloomThreshold = 0.70f,
        // crisper in the middle where the flash lands, soft corners
        softness = 0.45f,
        edgeSoftness = 0.30f,
        aberration = 0.0008f,
        // the flash itself: subject lit, background falling off behind it
        flash = 1f,
    )

    /**
     * Expired film / a family camera of the 90s under tungsten: amber and warm brown over
     * everything, faded olive shadows, low contrast and soft highlights, blues and greens that
     * have aged toward teal-grey and olive.
     */
    val MEMORY = Preset(
        id = "memory", name = "MEMORY",
        exposure = 1.02f,
        wb = floatArrayOf(1.15f, 0.98f, 0.76f),
        mixer = floatArrayOf(
            1.04f, -0.02f, -0.02f,
            0.02f, 0.98f, 0.0f,
            0.0f, 0.06f, 0.94f,
        ),
        hues = HueTune(
            red = HueBand(hue = 4f, sat = -0.06f),
            orange = HueBand(lum = 0.03f),
            yellow = HueBand(hue = -5f, sat = 0.04f),
            green = HueBand(hue = -12f, sat = -0.22f),
            aqua = HueBand(sat = -0.28f),
            blue = HueBand(hue = -10f, sat = -0.35f),
            purple = HueBand(sat = -0.30f),
            magenta = HueBand(sat = -0.25f),
        ),
        contrast = 0.16f,
        gamma = 0.94f,
        whitePoint = 0.97f,
        blackLift = 0.090f,
        whiteLevel = 0.94f,
        saturation = 0.88f,
        shadowTint = floatArrayOf(0.012f, 0.020f, -0.006f),
        highlightTint = floatArrayOf(0.045f, 0.014f, -0.026f),
        vignette = 0.35f,
        grain = 0.055f,
        // medium film grain, visible when the photo fills the screen
        grainSize = 2.4f,
        chromaNoise = 0.050f,
        bloom = 0.40f,
        bloomThreshold = 0.62f,
        bloomTint = floatArrayOf(1.0f, 0.55f, 0.30f),
        // soft old optics and flat local contrast
        softness = 0.80f,
        microContrast = 0.70f,
        edgeSoftness = 0.15f,
        aberration = 0.0008f,
    )

    /**
     * Sony Cyber-shot (Super HAD CCD): cool teal/cyan, saturated fluorescent greens and neon
     * violet/pink, the pale cool skin of old Sony sensors, crisp contrast and deep cold shadows.
     */
    val CYBER = Preset(
        id = "cyber", name = "CYBER",
        exposure = 1.03f,
        wb = floatArrayOf(0.93f, 1.03f, 1.06f),
        mixer = floatArrayOf(
            1.06f, -0.04f, -0.02f,
            -0.03f, 1.07f, -0.02f,
            -0.04f, 0.10f, 0.94f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.05f),
            orange = HueBand(hue = -3f, sat = -0.12f, lum = 0.02f),
            yellow = HueBand(hue = 6f, sat = -0.08f),
            green = HueBand(hue = 6f, sat = 0.20f),
            aqua = HueBand(sat = 0.25f),
            blue = HueBand(hue = -8f, sat = 0.10f),
            purple = HueBand(sat = 0.25f),
            magenta = HueBand(sat = 0.25f),
        ),
        contrast = 0.44f,
        gamma = 1.0f,
        whitePoint = 0.92f,
        blackLift = 0.015f,
        saturation = 1.05f,
        shadowTint = floatArrayOf(-0.020f, 0.012f, 0.034f),
        highlightTint = floatArrayOf(-0.004f, 0.016f, 0.016f),
        vignette = 0.25f,
        grain = 0.045f,
        chromaNoise = 0.035f,
        bloom = 0.25f,
        bloomThreshold = 0.72f,
        // Zeiss-style crisp edges: sharper than the default
        softness = 0.32f,
        edgeSoftness = 0.10f,
        aberration = 0.0012f,
    )

    /**
     * Black & white through an orange filter: brighter skin, darker blue sky, more bite in clouds
     * and buildings; rich blacks with smooth mid-greys.
     */
    val MONO = Preset(
        id = "mono", name = "B&W",
        exposure = 1.0f,
        mixer = floatArrayOf(
            0.50f, 0.42f, 0.08f,
            0.50f, 0.42f, 0.08f,
            0.50f, 0.42f, 0.08f,
        ),
        // the filter: lightness by hue before the colour is dropped
        hues = HueTune(
            red = HueBand(lum = 0.08f),
            orange = HueBand(lum = 0.06f),
            yellow = HueBand(lum = 0.08f),
            green = HueBand(lum = -0.05f),
            aqua = HueBand(lum = -0.20f),
            blue = HueBand(lum = -0.30f),
            purple = HueBand(lum = -0.15f),
        ),
        contrast = 0.55f,
        gamma = 1.02f,
        whitePoint = 0.97f,
        blackLift = 0.012f,
        highlightTint = floatArrayOf(0.012f, 0.006f, -0.010f),
        vignette = 0.32f,
        grain = 0.075f,
        bloom = 0.22f,
        bloomThreshold = 0.72f,
        monochrome = true,
    )

    /**
     * Fujifilm FinePix (Super CCD): neutral with a hint of green, foliage kept in many separate
     * shades, a cyan-leaning blue sky, gentle contrast and a wide highlight range for clouds.
     */
    val FINEPIX = Preset(
        id = "finepix", name = "FINEPIX",
        exposure = 1.03f,
        wb = floatArrayOf(0.98f, 1.01f, 1.0f),
        mixer = floatArrayOf(
            1.06f, -0.04f, -0.02f,
            -0.05f, 1.08f, -0.03f,
            -0.03f, 0.06f, 0.97f,
        ),
        hues = HueTune(
            orange = HueBand(sat = -0.04f, lum = 0.03f),
            // yellow-greens lean yellow, deep greens lean blue: the foliage spreads into shades
            yellow = HueBand(hue = -3f, sat = 0.05f, lum = 0.02f),
            green = HueBand(hue = 5f, sat = 0.10f, lum = -0.04f),
            aqua = HueBand(sat = 0.12f),
            blue = HueBand(hue = -14f, sat = 0.08f, lum = -0.04f),
        ),
        contrast = 0.30f,
        gamma = 1.0f,
        whitePoint = 1.0f,
        blackLift = 0.02f,
        saturation = 1.10f,
        shadowTint = floatArrayOf(-0.010f, 0.014f, 0.016f),
        highlightTint = floatArrayOf(0.010f, 0.004f, 0.004f),
        vignette = 0.20f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.20f,
        bloomThreshold = 0.72f,
        edgeSoftness = 0.15f,
        aberration = 0.0006f,
    )

    /**
     * Nikon Coolpix: accurate daylight balance with a touch of neutral yellow, natural lightly
     * rosy skin, true-to-life saturation, medium contrast with clear mid-tones.
     */
    val COOLPIX = Preset(
        id = "coolpix", name = "COOLPIX",
        exposure = 1.02f,
        wb = floatArrayOf(1.0f, 1.0f, 0.98f),
        mixer = floatArrayOf(
            1.02f, -0.01f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.02f, 0.99f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.02f),
            orange = HueBand(hue = -2f, sat = 0.02f),
        ),
        contrast = 0.36f,
        gamma = 1.0f,
        whitePoint = 0.94f,
        blackLift = 0.022f,
        saturation = 1.0f,
        shadowTint = floatArrayOf(0.0f, 0.002f, 0.010f),
        highlightTint = floatArrayOf(0.006f, 0.006f, 0.0f),
        vignette = 0.20f,
        grain = 0.045f,
        chromaNoise = 0.030f,
        bloom = 0.20f,
        bloomThreshold = 0.75f,
        // Nikkor: sharp almost to the corners
        edgeSoftness = 0.08f,
        aberration = 0.0005f,
    )

    /**
     * Kodak EasyShare: warm, vivid "Kodak colour": strong reds, yellows and hot pinks, a bright
     * blue, punchy contrast, dense colour in the highlights and a warm glow on whites and yellows.
     */
    val EASYSHARE = Preset(
        id = "easyshare", name = "EASYSHARE",
        exposure = 1.05f,
        wb = floatArrayOf(1.07f, 1.01f, 0.90f),
        mixer = floatArrayOf(
            1.10f, -0.07f, -0.03f,
            0.02f, 1.02f, -0.04f,
            -0.04f, 0.0f, 1.06f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.20f),
            orange = HueBand(sat = 0.06f, lum = 0.03f),
            yellow = HueBand(sat = 0.20f, lum = 0.03f),
            green = HueBand(sat = 0.05f),
            blue = HueBand(hue = -3f, sat = 0.25f, lum = -0.06f),
            magenta = HueBand(sat = 0.22f),
        ),
        contrast = 0.45f,
        gamma = 0.96f,
        whitePoint = 0.97f,
        blackLift = 0.03f,
        saturation = 1.12f,
        shadowTint = floatArrayOf(0.010f, 0.0f, 0.016f),
        highlightTint = floatArrayOf(0.016f, 0.010f, -0.008f),
        vignette = 0.24f,
        grain = 0.045f,
        chromaNoise = 0.035f,
        bloom = 0.25f,
        bloomThreshold = 0.72f,
        bloomTint = floatArrayOf(1.0f, 0.90f, 0.70f),
        edgeSoftness = 0.18f,
        aberration = 0.0008f,
    )

    /**
     * Bright, flattering portrait look for cafés, meals and travel: clean luminous skin with a
     * warm-neutral balance, lips and cheeks lifted to a soft pink instead of sinking dark, open
     * shadows (no hollow eye sockets), a sky that keeps its blue and detail, clear aqua sea and
     * fresh lime greens. Low contrast and soft local contrast flatter skin; the cool cast and
     * heavy vignette of the other looks are left out on purpose.
     */
    val FRESH = Preset(
        id = "fresh", name = "FRESH",
        exposure = 1.04f,
        wb = floatArrayOf(1.02f, 1.0f, 0.98f),
        mixer = floatArrayOf(
            1.03f, -0.02f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.02f, 0.02f, 1.0f,
        ),
        hues = HueTune(
            // lips and cheeks: lighter but still lively, so the blush survives
            red = HueBand(hue = 3f, sat = 0.06f, lum = 0.05f),
            // skin: brighter and cleaner, never muddy or grey
            orange = HueBand(sat = 0.03f, lum = 0.04f),
            yellow = HueBand(hue = -2f, sat = 0.02f, lum = 0.02f),
            // fresh lime foliage
            green = HueBand(hue = -5f, sat = 0.06f, lum = 0.02f),
            // clear sea water
            aqua = HueBand(sat = 0.15f, lum = 0.03f),
            // sky: a touch deeper so it holds its blue next to bright skin
            blue = HueBand(hue = 2f, sat = 0.12f, lum = -0.05f),
            magenta = HueBand(sat = 0.04f, lum = 0.03f),
        ),
        contrast = 0.18f,
        // < 1 lifts the mid-tones and the shadows together, which opens the eye area
        gamma = 0.92f,
        whitePoint = 1.0f,
        blackLift = 0.022f,
        // a hair under full white so skin and cloud highlights roll off instead of clipping
        whiteLevel = 0.97f,
        saturation = 1.10f,
        shadowTint = floatArrayOf(0.012f, 0.006f, 0.0f),
        highlightTint = floatArrayOf(0.004f, 0.003f, 0.0f),
        vignette = 0.08f,
        grain = 0.030f,
        chromaNoise = 0.020f,
        // glow only from real light sources (lamps, sun through leaves, water sparkle), not from
        // whole areas of sky, sand or a white shirt
        bloom = 0.22f,
        bloomThreshold = 0.82f,
        bloomTint = floatArrayOf(1.0f, 0.88f, 0.74f),
        // soft enough for skin, still crisp enough for wide scenes
        softness = 0.48f,
        microContrast = 0.85f,
        edgeSoftness = 0.15f,
        aberration = 0.0005f,
    )

    val ALL = listOf(IXUS, FLASH, MEMORY, CYBER, FINEPIX, COOLPIX, EASYSHARE, FRESH, MONO)

    fun byId(id: String?): Preset = ALL.firstOrNull { it.id == id } ?: IXUS

    /** Bakes every built-in look's [Preset.grade] on a background thread. Safe to call more than once. */
    fun warmUp() {
        Thread({ ALL.forEach { it.grade } }, "look-bake").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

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
