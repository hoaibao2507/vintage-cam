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
    /**
     * How evenly the grain covers the tones, 0..1. 0 = mostly in the shadows (a CCD's noise floor:
     * strongest in the dark, faint in bright areas); 1 = the same everywhere, the visible texture
     * of an unprocessed (RAW-like) file even on skies and walls.
     */
    val grainEven: Float = 0f,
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
    /**
     * Strong flash relighting for dark or backlit photos, 0..1 (see [Scene]): meters flash
     * power to the subject in linear light, drops the surroundings deeply, and feathers tightly
     * to the person mask so bright skies don't form a halo. 0 = off.
     */
    val flashRelight: Float = 0f,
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
     * Canon IXUS / IXY (DIGIC, DIGIC II) in daylight: a light warm balance, vivid reds and lively
     * greens, yellows kept clean rather than loud, natural skin, a deep clear blue sky (cyans
     * pulled toward blue, blues dark with a faint violet), high contrast with little highlight
     * room, a lens that is crisp in the middle and very soft in the corners, almost no fringing.
     *
     * Measured on the IXUS 50 / SD400 (Imaging Resource): reds and greens a bit oversaturated,
     * yellows a bit undersaturated, cyans shifted toward blue for nicer skies, blues dark and
     * purplish, high contrast with lost highlight detail, very soft corners, very low CA.
     * dpreview (same camera): vivid but natural colour with highly saturated reds, a default
     * contrast lower than most rivals, an auto white balance left deliberately warm under
     * tungsten (red +11 %, blue −21 %), some edge softness at wide angle.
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
            yellow = HueBand(hue = -2f, sat = -0.04f),
            green = HueBand(hue = -2f, sat = 0.10f),
            aqua = HueBand(hue = 12f, sat = 0.04f),
            blue = HueBand(hue = 8f, sat = 0.16f, lum = -0.16f),
            purple = HueBand(sat = 0.06f),
        ),
        contrast = 0.42f,
        gamma = 0.96f,
        whitePoint = 0.95f,
        blackLift = 0.025f,
        saturation = 1.04f,
        shadowTint = floatArrayOf(-0.006f, 0.006f, 0.020f),
        highlightTint = floatArrayOf(0.010f, 0.006f, -0.004f),
        vignette = 0.22f,
        grain = 0.040f,
        chromaNoise = 0.030f,
        bloom = 0.24f,
        bloomThreshold = 0.72f,
        // natural sharpness in the middle, corners that go very soft; barely any colour fringe
        edgeSoftness = 0.38f,
        aberration = 0.0006f,
    )

    /**
     * Point-and-shoot with the Xenon flash straight on, at a party: clean, near-neutral daylight
     * on the subject (the flash tube is ~5500 K, the camera balances for it), so skin comes out a
     * little pale and even rather than red, with a bright sheen where the light lands; hard but
     * not crushed contrast; the background, out of the flash's reach, falls into darkness while
     * keeping its own colour. Greys stay grey: no teal or green cast over walls and ceilings.
     */
    val FLASH = Preset(
        id = "flash", name = "FLASH",
        exposure = 1.02f,
        // a hint cool and a hint magenta: the flash overpowers the room's (often green
        // fluorescent) light near the subject
        wb = floatArrayOf(0.99f, 0.985f, 1.015f),
        mixer = floatArrayOf(
            1.04f, -0.03f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.02f, 0.99f,
        ),
        hues = HueTune(
            // flash-lit skin reads paler and more even, not flushed
            red = HueBand(sat = -0.02f),
            orange = HueBand(sat = -0.10f, lum = 0.02f),
            yellow = HueBand(sat = -0.04f),
            aqua = HueBand(hue = 6f, sat = -0.04f),
            blue = HueBand(sat = 0.06f, lum = -0.05f),
        ),
        contrast = 0.40f,
        gamma = 1.04f,
        whitePoint = 0.94f,
        blackLift = 0.012f,
        // the S-curve already adds colour; more would make faces flush
        saturation = 1.0f,
        shadowTint = floatArrayOf(-0.002f, 0.0f, 0.008f),
        highlightTint = floatArrayOf(0.0f, 0.0f, 0.002f),
        // lighter than before the flash light: its fall-off darkens the background already; the
        // rest is the small flash tube's uneven cover at wide angle (darker corners)
        vignette = 0.26f,
        grain = 0.045f,
        chromaNoise = 0.040f,
        bloom = 0.26f,
        bloomThreshold = 0.76f,
        // crisper in the middle where the flash lands, soft corners
        softness = 0.38f,
        edgeSoftness = 0.30f,
        aberration = 0.0008f,
        // the flash itself: subject lit, background falling off behind it
        flash = 1f,
    )

    /**
     * Direct Xenon flash relighting for dark or backlit photos: turns an underexposed or
     * silhouette shot into a camera-flash frame, bringing the subject up to clean daylight flash
     * exposure while pushing the ambient background into deep falloff. Keeps original sharpness
     * and cleanliness edge-to-edge (no artificial grain, bloom haze, corner blur or fringing).
     */
    val FLASH_PLUS = Preset(
        id = "flash_plus", name = "FLASH+",
        exposure = 1.02f,
        // clean Xenon daylight (~5500 K): neutral whites, slightly cool to counter ambient casts
        wb = floatArrayOf(0.99f, 0.99f, 1.015f),
        mixer = floatArrayOf(
            1.03f, -0.02f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.02f, 0.99f,
        ),
        hues = HueTune(
            red = HueBand(sat = -0.02f),
            // flash-lit skin reads clean and even, slightly lifted rather than flushed
            orange = HueBand(sat = -0.08f, lum = 0.02f),
            yellow = HueBand(sat = -0.04f),
            aqua = HueBand(hue = 6f, sat = -0.02f),
            blue = HueBand(sat = 0.06f, lum = -0.06f),
        ),
        // restrained S-curve and full whitePoint keep bright textures (hat weave, sunlit clothes)
        // crisp without banding or amplified shadow noise
        contrast = 0.28f,
        gamma = 1.01f,
        whitePoint = 0.98f,
        blackLift = 0.005f,
        whiteLevel = 0.985f,
        saturation = 0.97f,
        shadowTint = floatArrayOf(-0.002f, 0.0f, 0.008f),
        highlightTint = floatArrayOf(0.0f, 0.0f, 0.002f),
        // gentle wide-angle flash tube falloff at the corners
        vignette = 0.16f,
        // no artificial grain, chroma noise, hazy bloom, corner blur or fringing so lifted
        // photos keep the sharpness and cleanliness of the input image
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0f,
        bloomThreshold = 0.78f,
        softness = Look.NEUTRAL_SOFTNESS,
        edgeSoftness = 0f,
        aberration = 0f,
        flashRelight = 1f,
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
     *
     * Measured on the DSC-W7 (Imaging Resource): high contrast with darkish mid-tones, bright reds
     * and greens oversaturated, blues turning purple, moderately strong colour fringing at wide
     * angle. The cool cast is this look's own taste (the W7's auto white balance ran warm).
     * dpreview (same camera): vibrant colour, highlights clipped sharply (a Cyber-shot trait),
     * harsh noise reduction that smooths foliage even at ISO 100, "a bit soft and slightly
     * over-sharpened", only a small colour fringe.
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
            red = HueBand(sat = 0.12f),
            orange = HueBand(hue = -3f, sat = -0.12f, lum = 0.02f),
            yellow = HueBand(hue = 6f, sat = -0.08f),
            green = HueBand(hue = 6f, sat = 0.20f),
            aqua = HueBand(sat = 0.25f),
            blue = HueBand(hue = -8f, sat = 0.10f, lum = -0.05f),
            purple = HueBand(sat = 0.25f),
            magenta = HueBand(sat = 0.25f),
        ),
        contrast = 0.48f,
        gamma = 1.04f,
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
        // crisp, over-sharpened edges over noise-reduced, smoothed mid-size detail
        softness = 0.32f,
        microContrast = 0.90f,
        edgeSoftness = 0.14f,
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
     * Fujifilm FinePix (Super CCD): near neutral with a hint of green and a slight warmth, foliage
     * kept in many separate shades, natural reds that lean a little orange, a clear sky (cyan
     * pulled toward blue), restrained saturation, flat calm mid-tones between hard-clipped
     * shadows and highlights, clean low-noise texture with crisp, slightly haloed edges, no
     * vignette, corners that soften at wide angle with a light colour fringe.
     *
     * Measured on the FinePix F30 (Imaging Resource): fairly high contrast in sun, strong reds and
     * blues slightly oversaturated, reds shifted toward orange, cyan toward blue, often a slight
     * warm cast, visible sharpening halos, low noise, 5–6 px of fringing in the worst corner.
     * dpreview (same camera): natural, accurate colour a little less saturated than most
     * consumer cameras; a steep tone curve with fairly flat mid-tones but hard-clipped shadows and
     * highlights; no visible vignetting; class-leading low noise.
     */
    val FINEPIX = Preset(
        id = "finepix", name = "FINEPIX",
        exposure = 1.03f,
        wb = floatArrayOf(1.0f, 1.01f, 0.98f),
        mixer = floatArrayOf(
            1.06f, -0.04f, -0.02f,
            -0.05f, 1.08f, -0.03f,
            -0.03f, 0.06f, 0.97f,
        ),
        hues = HueTune(
            red = HueBand(hue = 4f, sat = 0.08f),
            orange = HueBand(sat = -0.04f, lum = 0.03f),
            // yellow-greens lean yellow, deep greens lean blue: the foliage spreads into shades
            yellow = HueBand(hue = -3f, sat = 0.05f, lum = 0.02f),
            green = HueBand(hue = 5f, sat = 0.10f, lum = -0.04f),
            aqua = HueBand(hue = 8f, sat = 0.10f),
            blue = HueBand(hue = -4f, sat = 0.12f, lum = -0.06f),
        ),
        // flat mid-tones, hard ends: a gentle S with an early white point and clipped deep shadows
        contrast = 0.24f,
        gamma = 1.0f,
        whitePoint = 0.95f,
        blackLift = -0.012f,
        saturation = 1.04f,
        shadowTint = floatArrayOf(-0.010f, 0.014f, 0.016f),
        highlightTint = floatArrayOf(0.010f, 0.004f, 0.004f),
        vignette = 0.08f,
        // the cleanest sensor of its day
        grain = 0.030f,
        chromaNoise = 0.020f,
        bloom = 0.20f,
        bloomThreshold = 0.72f,
        // crisp edges with the in-camera sharpening's halo, softer corners at wide angle
        softness = 0.36f,
        edgeSoftness = 0.28f,
        aberration = 0.0014f,
    )

    /**
     * Nikon Coolpix: a daylight balance that leans a little warm and red, lightly rosy skin,
     * natural, bright colour with a little extra in reds and blues (a sky pulled from cyan toward
     * blue), clear mid-tones with medium-high contrast and more highlight room than the others,
     * very fine grain, soft, barely processed detail and a lens that stays sharp almost to the
     * corners.
     *
     * Measured on the Coolpix 7900 (Imaging Resource): auto white balance warm with a red lean,
     * reds and blues oversaturated quite a bit, cyan shifted toward blue, skin pink-orange at the
     * default saturation, high contrast, very fine-grained noise, corners better than average,
     * moderate fringing at wide angle.
     * dpreview (same camera): natural, bright colour without exaggeration, far less processed
     * than rivals, soft-looking images, blown highlights rare, edge-to-edge consistency, very
     * little fringing, a little more (finer) noise at low ISO from lighter noise reduction.
     */
    val COOLPIX = Preset(
        id = "coolpix", name = "COOLPIX",
        exposure = 1.02f,
        wb = floatArrayOf(1.02f, 1.0f, 0.96f),
        mixer = floatArrayOf(
            1.02f, -0.01f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.02f, 0.99f,
        ),
        hues = HueTune(
            red = HueBand(sat = 0.07f),
            // rosy skin, held back from going orange
            orange = HueBand(hue = -3f, sat = 0.04f),
            aqua = HueBand(hue = 10f, sat = 0.04f),
            blue = HueBand(hue = 5f, sat = 0.10f, lum = -0.06f),
        ),
        contrast = 0.38f,
        gamma = 1.0f,
        // more highlight room than the other brand looks
        whitePoint = 0.97f,
        blackLift = 0.022f,
        saturation = 1.02f,
        shadowTint = floatArrayOf(0.0f, 0.002f, 0.010f),
        highlightTint = floatArrayOf(0.008f, 0.005f, -0.002f),
        vignette = 0.20f,
        // very fine grain, a touch more of it (lighter noise reduction)
        grain = 0.040f,
        chromaNoise = 0.025f,
        bloom = 0.20f,
        bloomThreshold = 0.75f,
        // soft, barely processed detail; Nikkor even to the corners with very little fringing
        softness = 0.66f,
        edgeSoftness = 0.08f,
        aberration = 0.0006f,
    )

    /**
     * Kodak EasyShare: warm, vivid "Kodak colour": strong reds, yellows and hot pinks, a bright
     * blue, lush greens, rich pinkish skin, punchy contrast, dense colour in the highlights and a
     * warm glow on whites and yellows. Soft-ish detail without sharpening halos, very soft
     * corners, a visible colour fringe and the most noise of the brand looks.
     *
     * Measured on the EasyShare V570 (Imaging Resource): bright, snappy pictures, very high
     * contrast in harsh light, reds, blues and greens oversaturated quite a bit, skin oversaturated
     * and pinkish, often a warm-red cast, slightly soft with no strong edge enhancement, very soft
     * corners, moderately high fringing, moderate-to-high noise with smearing noise reduction.
     * dpreview (EasyShare Z740): rich, saturated, vibrant yet natural "Kodak colour", a fairly
     * steep contrast curve, slightly soft images, strong fringing in wide-angle corners, heavy
     * noise reduction with chroma noise from ISO 200 up.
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
            // dense, slightly pink skin
            orange = HueBand(hue = -3f, sat = 0.10f, lum = 0.03f),
            yellow = HueBand(sat = 0.20f, lum = 0.03f),
            green = HueBand(sat = 0.14f),
            blue = HueBand(hue = -3f, sat = 0.25f, lum = -0.06f),
            magenta = HueBand(sat = 0.22f),
        ),
        contrast = 0.50f,
        gamma = 0.96f,
        whitePoint = 0.97f,
        blackLift = 0.03f,
        saturation = 1.12f,
        shadowTint = floatArrayOf(0.010f, 0.0f, 0.016f),
        highlightTint = floatArrayOf(0.016f, 0.010f, -0.008f),
        vignette = 0.24f,
        // the noisiest of the brand looks, with noise reduction smoothing the finest texture
        grain = 0.055f,
        chromaNoise = 0.048f,
        bloom = 0.25f,
        bloomThreshold = 0.72f,
        bloomTint = floatArrayOf(1.0f, 0.90f, 0.70f),
        // slightly soft, no halos; very soft corners and a visible fringe on the wide end
        softness = 0.64f,
        microContrast = 0.94f,
        edgeSoftness = 0.32f,
        aberration = 0.0016f,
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
        // crisp enough for eyes and hair while skinGuard keeps skin smooth
        softness = 0.38f,
        microContrast = 0.90f,
        edgeSoftness = 0.15f,
        aberration = 0.0005f,
    )

    /**
     * A bright everyday digicam file straight off the card: high-key exposure, low contrast with
     * blacks lifted into a murky cool teal, slightly cool clean whites, restrained colour with
     * natural, light peach skin, crisp in-camera sharpening (a fine halo on hair) and a fine
     * noise that covers every tone, bright walls included, like an unprocessed file.
     */
    val DIGI = Preset(
        id = "digi", name = "DIGI",
        exposure = 1.08f,
        wb = floatArrayOf(0.98f, 1.0f, 1.02f),
        mixer = floatArrayOf(
            1.02f, -0.01f, -0.01f,
            -0.01f, 1.02f, -0.01f,
            -0.01f, 0.03f, 0.98f,
        ),
        hues = HueTune(
            red = HueBand(sat = -0.04f),
            // light, even skin: no flush, no orange
            orange = HueBand(sat = -0.03f, lum = 0.02f),
            yellow = HueBand(sat = -0.08f),
            green = HueBand(hue = 4f, sat = -0.06f),
            aqua = HueBand(sat = 0.06f),
            blue = HueBand(hue = -3f, sat = 0.02f, lum = -0.03f),
        ),
        contrast = 0.14f,
        // < 1 lifts the mid-tones: the bright, airy exposure
        gamma = 0.90f,
        whitePoint = 0.97f,
        blackLift = 0.06f,
        saturation = 0.94f,
        // murky teal in the lifted blacks, a cool clean white
        shadowTint = floatArrayOf(-0.014f, 0.010f, 0.010f),
        highlightTint = floatArrayOf(-0.004f, 0.002f, 0.006f),
        vignette = 0.06f,
        grain = 0.050f,
        grainEven = 0.70f,
        chromaNoise = 0.030f,
        bloom = 0.16f,
        bloomThreshold = 0.80f,
        // crisp, visibly sharpened detail with a little extra bite
        softness = 0.26f,
        microContrast = 1.05f,
        edgeSoftness = 0.10f,
        aberration = 0.0007f,
    )

    val ALL = listOf(IXUS, FLASH, FLASH_PLUS, MEMORY, CYBER, FINEPIX, COOLPIX, EASYSHARE, FRESH, DIGI, MONO)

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
