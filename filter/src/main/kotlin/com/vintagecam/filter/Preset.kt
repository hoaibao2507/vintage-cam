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
    /** When set, colour comes from this 3D LUT instead of the parameters above. */
    val lut: Lut3D? = null,
    /** Optional adaptive LUT used automatically for dim indoor / low-light scenes. */
    val indoorLut: Lut3D? = null,
    /** Optional adaptive LUT used automatically when the real camera flash fired. */
    val flashLut: Lut3D? = null,
    /** True only for user-imported `.cube` LUTs (shows badge in the preset carousel). */
    val isUserLut: Boolean = false,
) {
    /** Copy of this preset keeping its baked colour grade, flash and vignette with zero grain, glow or lens blur. */
    val sharpCopy: Preset by lazy {
        if (grain == 0f && chromaNoise == 0f && bloom == 0f && softness == Look.NEUTRAL_SOFTNESS &&
            edgeSoftness == 0f && aberration == 0f && microContrast == 1f
        ) this
        else Preset(
            id = id, name = name,
            vignette = vignette,
            softness = Look.NEUTRAL_SOFTNESS,
            monochrome = monochrome,
            flash = flash,
            flashRelight = flashRelight,
            lut = grade,
            indoorLut = indoorLut,
            flashLut = flashLut,
            isUserLut = isUserLut,
        )
    }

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
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.14f,
        bloomThreshold = 0.80f,
        edgeSoftness = 0f,
        aberration = 0f,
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
        vignette = 0.22f,
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.12f,
        bloomThreshold = 0.82f,
        softness = Look.NEUTRAL_SOFTNESS,
        edgeSoftness = 0f,
        aberration = 0f,
        // the flash itself: subject lit, background falling off behind it
        flash = 1f,
    )

    /**
     * Reflectance-safe direct Xenon flash: uses edge-preserving smooth illumination ([BaseLuma])
     * to illuminate faces and subjects cleanly at ~5600 K neutral daylight while dropping the
     * background for realistic depth, keeping dark fabrics silky-black (zero lifted blotches),
     * white fabrics luminous with full fold detail, and 100 % of the input photo's native sharpness.
     */
    val FLASH_PLUS = Preset(
        id = "flash_plus", name = "FLASH+",
        exposure = 1.0f,
        // Clean neutral-crisp Xenon ~5600 K base: avoids flushed orange/red skin casts.
        wb = floatArrayOf(1.0f, 1.0f, 1.005f),
        mixer = floatArrayOf(
            1.0f, 0.0f, 0.0f,
            0.0f, 1.0f, 0.0f,
            0.0f, 0.0f, 1.0f,
        ),
        hues = HueTune(
            // Real Xenon direct flash renders skin slightly cleaner, brighter, and less red-flushed,
            // while keeping skies and oceans deep and moody.
            red = HueBand(sat = -0.02f),
            orange = HueBand(sat = -0.04f, lum = 0.03f),
            yellow = HueBand(sat = -0.04f),
            aqua = HueBand(sat = 0.0f),
            blue = HueBand(sat = 0.05f, lum = -0.04f),
        ),
        // Crisp rich blacks & moody background drop while additive skin fill keeps faces bright white.
        contrast = 0.20f,
        gamma = 0.95f,
        whitePoint = 1.0f,
        blackLift = 0.002f,
        whiteLevel = 0.994f,
        saturation = 1.00f,
        shadowTint = floatArrayOf(-0.001f, 0.0f, 0.003f),
        highlightTint = floatArrayOf(0.0f, 0.0f, 0.001f),
        vignette = 0.14f,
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
        vignette = 0.30f,
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.18f,
        bloomThreshold = 0.74f,
        bloomTint = floatArrayOf(1.0f, 0.55f, 0.30f),
        // gentle warmth without smearing fine detail
        softness = 0.48f,
        microContrast = 0.94f,
        edgeSoftness = 0f,
        aberration = 0f,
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
        vignette = 0.22f,
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.14f,
        bloomThreshold = 0.80f,
        softness = 0.40f,
        microContrast = 1f,
        edgeSoftness = 0f,
        aberration = 0f,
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
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.10f,
        bloomThreshold = 0.84f,
        softness = Look.NEUTRAL_SOFTNESS,
        microContrast = 1f,
        edgeSoftness = 0f,
        aberration = 0f,
    )

    /**
     * Ricoh GRD-inspired street look: crisp punchy contrast, deep clean blacks, restrained rich
     * tones, and zero grain or softness so every edge stays razor-sharp.
     */
    val GRD = Preset(
        id = "grd", name = "GRD",
        vignette = 0.16f,
        softness = Look.NEUTRAL_SOFTNESS,
        lut = Lut3D.loadResource("luts/grd_r.bin"),
    )

    /**
     * Fujifilm Classic Negative-inspired film stock: nostalgic muted greens, warm crisp reds,
     * and clean cool highlights without artificial noise or haze.
     */
    val FXN_R = Preset(
        id = "fxn_r", name = "FXN-R",
        vignette = 0.12f,
        softness = Look.NEUTRAL_SOFTNESS,
        lut = Lut3D.loadResource("luts/fxnr_33.bin"),
    )

    /**
     * Kodak Gold 200-inspired warm daylight look: lively golden midtones and glowing skin,
     * keeping the input photo's native sharpness and cleanliness.
     */
    val GOLD = Preset(
        id = "gold", name = "GOLD",
        vignette = 0.10f,
        softness = Look.NEUTRAL_SOFTNESS,
        lut = Lut3D.loadResource("luts/kodak_gold.bin"),
    )

    /**
     * Fujifilm Superia 400 with **scene-adaptive LUT switching**: automatically picks daylight
     * (`natural`), dim warm indoor (`indoor`), or real-flash (`flash`) colour grading so one
     * look works cleanly across every lighting condition.
     */
    val SUPERIA = Preset(
        id = "superia", name = "SUPERIA",
        vignette = 0.10f,
        softness = Look.NEUTRAL_SOFTNESS,
        lut = Lut3D.loadResource("luts/superia_natural.bin"),
        indoorLut = Lut3D.loadResource("luts/superia_indoor.bin"),
        flashLut = Lut3D.loadResource("luts/superia_flash.bin"),
    )

    val ALL = listOf(IXUS, FLASH, FLASH_PLUS, GRD, FXN_R, GOLD, SUPERIA, MEMORY, CYBER, DIGI)

    fun byId(id: String?): Preset = ALL.firstOrNull { it.id == id } ?: IXUS

    /** Bakes every built-in look's [Preset.grade] on a background thread. Safe to call more than once. */
    fun warmUp() {
        Thread({
            ALL.forEach {
                it.grade
                it.indoorLut
                it.flashLut
            }
        }, "look-bake").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    /** Wraps an imported .cube LUT as a selectable look with mild digicam texture. */
    fun fromLut(id: String, name: String, lut: Lut3D) = Preset(
        id = id, name = name,
        vignette = 0.20f,
        grain = 0f,
        chromaNoise = 0f,
        bloom = 0.12f,
        bloomThreshold = 0.80f,
        softness = Look.NEUTRAL_SOFTNESS,
        lut = lut,
        isUserLut = true,
    )
}
