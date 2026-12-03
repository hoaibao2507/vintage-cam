package com.vintagecam.filter

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A soft person mask from a segmentation model: [data] holds 0..1 per cell, row-major. It is
 * stretched over the whole picture whatever its size, so one mask serves both the quick preview
 * and the full photo.
 */
class SubjectMask(val w: Int, val h: Int, val data: FloatArray) {
    init {
        require(w > 0 && h > 0 && data.size >= w * h) { "mask ${w}x$h has ${data.size} values" }
    }

    /** Bilinear value at (u, v), each 0..1 across the picture. */
    fun sample(u: Float, v: Float): Float = bilinear(data, u, v)

    /** The mask blurred over about a sixth of the picture: the glow of light around the subject. */
    private val soft: FloatArray by lazy {
        var a = data.copyOf(w * h)
        val r = max(2, min(w, h) / 6)
        // three box blurs of the whole mask ≈ a gaussian; no tight edge, so no visible outline
        repeat(3) { a = boxBlur(boxBlur(a, w, h, r, horizontal = true), w, h, r, horizontal = false) }
        a
    }

    /**
     * How much the flash reaches this point, 0..1: the person themselves plus a wide soft halo
     * around them (things next to someone are nearly as close to the camera as they are, and the
     * light fades gradually, not along their outline). This is what the flash's light map follows,
     * instead of the round disc of the viewfinder's stand-in subject.
     */
    fun near(u: Float, v: Float): Float = NEAR_SHARP * sample(u, v) + (1f - NEAR_SHARP) * bilinear(soft, u, v)

    private fun bilinear(src: FloatArray, u: Float, v: Float): Float {
        val fx = (u * w - 0.5f).coerceIn(0f, w - 1f)
        val fy = (v * h - 0.5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = fx - x0; val ty = fy - y0
        val a = src[y0 * w + x0]; val b = src[y0 * w + x1]
        val c = src[y1 * w + x0]; val d = src[y1 * w + x1]
        val top = a + (b - a) * tx
        return top + (c + (d - c) * tx - top) * ty
    }

    /** Share of the picture covered by the subject (mean of the mask). */
    val coverage: Float by lazy { (0 until w * h).sumOf { data[it].toDouble() }.toFloat() / (w * h) }

    private companion object {
        /** Share of [near] taken from the mask itself; the rest from its blurred copy. */
        const val NEAR_SHARP = 0.6f

        /** Box blur of radius [r] along one axis, edges clamped (running sum). */
        fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int, horizontal: Boolean): FloatArray {
            val out = FloatArray(w * h)
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            val step = if (horizontal) 1 else w
            val inv = 1f / (2 * r + 1)
            for (line in 0 until lines) {
                val base = if (horizontal) line * w else line
                var acc = 0f
                for (k in -r..r) acc += src[base + k.coerceIn(0, len - 1) * step]
                for (i in 0 until len) {
                    out[base + i * step] = acc * inv
                    acc += src[base + min(i + r + 1, len - 1) * step] - src[base + max(i - r, 0) * step]
                }
            }
            return out
        }
    }
}

/**
 * What the engine adapts to in one picture, worked out by [SceneAnalyzer]. Applied right before the
 * colour LUT, the same way on the CPU ([VintageEngine]) and the GPU (GlViewfinder):
 *
 * 1. light: the simulated on-camera flash ([Preset.flash]), multiplying the picture by a light map:
 *    the subject lifted, the background falling off with its distance from the subject, a soft hot
 *    spot where the flash lands;
 * 2. a highlight shoulder on the brightest channel, fitted to this picture so faces and lit subjects
 *    roll off below the look's clipping point instead of blowing out.
 *
 * And during the optics step, [skinGuard] takes sharpening off skin.
 *
 * The person [mask] only exists for saved photos (a segmentation model runs on the capture). The
 * viewfinder and pictures without a person use a centred subject instead; the formulas are the same.
 */
class Scene(
    /** Start of the highlight shoulder, as a level of the brightest channel; 1 = no shoulder. */
    val knee: Float = 1f,
    /** Strength `a` of the shoulder `knee + d / (1 + a·d)`, d = level − knee; 0 = none. */
    val shoulder: Float = 0f,
    /** Share of the sharpening taken off skin, 0..1. */
    val skinGuard: Float = 0f,
    /** Flash light strength actually used, 0..1 (0 when the real flash fired). */
    val flash: Float = 0f,
    /** Subject centre, 0..1 across the picture's width and height. */
    val subjectX: Float = 0.5f,
    val subjectY: Float = 0.5f,
    /** Subject radius, in units of the picture's long side. */
    val subjectR: Float = FALLBACK_RADIUS,
    /** Person mask; null = the centred subject (viewfinder, no person found). */
    val mask: SubjectMask? = null,
    /**
     * The bright level the shoulder was fitted to (brightest channel after the light, 0..~1.5).
     * Kept so the viewfinder can ease it from frame to frame instead of jumping.
     */
    val top: Float = 0f,
) {
    /** Whether the colour step needs the per-pixel light and shoulder at all. */
    val adaptsColour: Boolean get() = flash > 0f || shoulder > 0f

    companion object {
        val NONE = Scene()

        /** Radius of the centred stand-in subject, in long-side units. */
        const val FALLBACK_RADIUS = 0.26f

        /** How much brighter the flash makes the subject, at full strength. */
        const val FLASH_LIFT = 0.12f

        /** How much darker the background gets, at full strength and far from the subject. */
        const val FLASH_DROP = 0.38f

        /** Extra light in the middle of the subject, where the flash is aimed. */
        const val FLASH_HOT = 0.05f

        /**
         * Width of the bell the light follows around the subject's centre, in subject radii (the
         * gaussian's sigma). Wide on purpose: a plateau with an edge reads as a spotlight dome.
         */
        const val REACH = 1.5f

        /**
         * Light map of the flash at a point (px, py, in long-side units) for a subject at (sx, sy)
         * with radius [r]. [near] is how much the point belongs to the subject (0..1, from
         * [SubjectMask.near]), or a negative value for the centred stand-in, which follows the same
         * wide bell as the hot spot: lit in the middle, falling off smoothly, with no edge.
         * GlViewfinder.FRAGMENT_SHADER `lightAt` computes the same.
         */
        fun light(px: Float, py: Float, sx: Float, sy: Float, r: Float, flash: Float, near: Float): Float {
            val dx = px - sx
            val dy = py - sy
            val d = sqrt(dx * dx + dy * dy) / (r * REACH)
            val bell = exp(-0.5f * d * d)
            val n = if (near < 0f) bell else near
            val bg = 1f - FLASH_DROP * flash
            val subject = 1f + FLASH_LIFT * flash
            val hot = 1f + FLASH_HOT * flash * bell
            return (bg + (subject - bg) * n) * hot
        }

        /**
         * The highlight shoulder on a level of the brightest channel: unchanged up to [knee], then
         * bent smoothly (same slope at the knee) so it approaches its ceiling gradually.
         */
        fun shoulder(v: Float, knee: Float, a: Float): Float {
            if (v <= knee || a <= 0f) return v
            val d = v - knee
            return knee + d / (1f + a * d)
        }

        /**
         * How much an RGB colour (0..1) looks like skin, 0..1: red the strongest and blue the
         * weakest channel, a hue between red-orange and yellow-orange, moderate saturation, not
         * too dark. Catches sand and light wood as well; the person mask removes those in photos.
         * GlViewfinder.FRAGMENT_SHADER `skinW` computes the same.
         */
        fun skin(r: Float, g: Float, b: Float): Float {
            val d = r - b
            if (d <= 0.02f || g > r) return 0f
            // 0 = pure red, 1 = yellow (with red the strongest channel)
            val hue = (g - b) / d
            val sat = d / r
            return band(hue, 0.10f, 0.22f, 0.70f, 0.85f) * band(sat, 0.10f, 0.20f, 0.62f, 0.78f) *
                smoothstep(0.12f, 0.28f, r)
        }

        private fun band(x: Float, a: Float, b: Float, c: Float, d: Float): Float =
            smoothstep(a, b, x) * (1f - smoothstep(c, d, x))

        /** GLSL's smoothstep. */
        fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}

/**
 * Works out a [Scene] from a picture (any size; it is sampled on a sparse grid) and the look.
 * The viewfinder calls it a few times a second on small preview frames, a photo once.
 */
object SceneAnalyzer {

    /** Roughly how many pixels are sampled. */
    private const val SAMPLES = 24_000

    /** A subject mask covering less than this share of the picture is treated as "no person". */
    private const val MIN_COVERAGE = 0.02f

    /**
     * The shoulder is fitted to skin only: the brightest 1 % of it may clip (a shine on the nose),
     * the rest keeps its gradation. White walls, sky and lamps are left to clip as the look does:
     * fitting to them made whole pictures greyer.
     */
    private const val TOP_SKIN = 0.99f

    /** Sharpening taken off skin by the smart look. */
    const val SKIN_GUARD = 0.6f

    private const val BINS = 384
    private const val RANGE = 1.5f

    /**
     * @param mask person mask of the picture, if a segmentation model found one.
     * @param flashFired the real flash lit the picture: no simulated flash on top.
     */
    fun analyze(
        px: IntArray, w: Int, h: Int, look: Look,
        mask: SubjectMask? = null,
        flashFired: Boolean = false,
    ): Scene {
        val flash = if (flashFired) 0f else look.flashAmount
        if (!look.smart && flash <= 0f) return Scene.NONE

        val person = mask?.takeIf { it.coverage >= MIN_COVERAGE }
        val (sx, sy, sr) = if (person != null) subjectOf(person, w, h) else Triple(0.5f, 0.5f, Scene.FALLBACK_RADIUS)
        val longSide = max(w, h).toFloat()

        val skin = IntArray(BINS)
        var nAll = 0
        var nSkin = 0
        val step = max(1, sqrt(w.toFloat() * h / SAMPLES).toInt())
        val inv = 1f / 255f
        val scx = sx * w / longSide
        val scy = sy * h / longSide
        var y = step / 2
        while (y < h) {
            val v = (y + 0.5f) / h
            var x = step / 2
            while (x < w) {
                val c = px[y * w + x]
                val r = ((c shr 16) and 0xff) * inv
                val g = ((c shr 8) and 0xff) * inv
                val b = (c and 0xff) * inv
                val u = (x + 0.5f) / w
                val m = person?.sample(u, v)
                val lit = if (flash > 0f) {
                    Scene.light(
                        (x + 0.5f) / longSide, (y + 0.5f) / longSide, scx, scy, sr, flash,
                        person?.near(u, v) ?: -1f,
                    )
                } else 1f
                nAll++
                if (Scene.skin(r, g, b) * (m ?: 1f) > 0.5f) { skin[binOf(max(r, max(g, b)) * lit)]++; nSkin++ }
                x += step
            }
            y += step
        }
        // only a real patch of skin counts, not a few stray pixels
        val top = if (nSkin > 0 && nSkin >= nAll / 200) percentile(skin, nSkin, TOP_SKIN) else 0f
        return fit(look, top, flash, sx, sy, sr, person)
    }

    /**
     * The scene for a given bright level [top], e.g. one the viewfinder has eased over a few
     * frames; the rest is taken from [scene].
     */
    fun withTop(look: Look, scene: Scene, top: Float): Scene =
        if (scene === Scene.NONE) scene
        else fit(look, top, scene.flash, scene.subjectX, scene.subjectY, scene.subjectR, scene.mask)

    private fun fit(look: Look, top: Float, flash: Float, sx: Float, sy: Float, sr: Float, mask: SubjectMask?): Scene {
        // where this look clips; without the look (intensity 0) nothing clips below white
        val clip = 1f + (look.preset.clipLevel - 1f) * look.intensity
        // land the fitted level just under the clip, so it keeps a trace of gradation
        val ceiling = clip * 0.98f
        var knee = 1f
        var a = 0f
        if (top > ceiling) {
            knee = max(0.4f, ceiling - 0.22f)
            a = ((top - knee) / (ceiling - knee) - 1f) / (top - knee)
        }
        return Scene(
            knee = knee, shoulder = a,
            skinGuard = if (look.smart) SKIN_GUARD else 0f,
            flash = flash, subjectX = sx, subjectY = sy, subjectR = sr, mask = mask, top = top,
        )
    }

    /** Centre (0..1) and radius (long-side units) of the subject: its skin if visible, else the whole mask. */
    private fun subjectOf(mask: SubjectMask, w: Int, h: Int): Triple<Float, Float, Float> {
        var sum = 0.0; var sx = 0.0; var sy = 0.0
        for (y in 0 until mask.h) for (x in 0 until mask.w) {
            val m = mask.data[y * mask.w + x]
            sum += m; sx += m * (x + 0.5) / mask.w; sy += m * (y + 0.5) / mask.h
        }
        val cx = (sx / sum).toFloat()
        val cy = (sy / sum).toFloat()
        // radius of a disc with the subject's area, in long-side units
        val area = mask.coverage * w * h
        val r = sqrt(area / Math.PI.toFloat()) / max(w, h)
        // a person's middle is their chest; the flash is aimed a little higher, at the face
        val up = (0.35f * r * max(w, h) / h).coerceAtMost(cy)
        return Triple(cx, cy - up, r.coerceIn(0.10f, 0.50f))
    }

    private fun binOf(v: Float): Int = (v / RANGE * BINS).toInt().coerceIn(0, BINS - 1)

    private fun percentile(hist: IntArray, n: Int, p: Float): Float {
        if (n == 0) return 0f
        val target = (n * p).toLong()
        var acc = 0L
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return (i + 1f) / BINS * RANGE
        }
        return RANGE
    }
}
