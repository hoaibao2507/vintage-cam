package com.vintagecam.filter

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The adjustment of one hue range, like a column of an HSL panel.
 *
 * @param hue hue shift in degrees on the OkLCh circle (positive turns red → yellow → green → blue).
 * @param sat relative chroma change: -0.2 = 20 % less colourful, +0.15 = 15 % more. -1 removes it.
 * @param lum relative lightness change: -0.1 = 10 % darker (perceptual lightness, not RGB).
 */
class HueBand(val hue: Float = 0f, val sat: Float = 0f, val lum: Float = 0f) {
    val isNeutral: Boolean get() = hue == 0f && sat == 0f && lum == 0f

    companion object {
        val NONE = HueBand()
    }
}

/**
 * Per-hue colour adjustments: eight ranges around the hue circle, each with its own hue shift,
 * saturation and lightness. A pixel's hue picks its two neighbouring ranges and blends their
 * settings smoothly, so an edit to "green" moves leaves without touching skin or sky.
 *
 * It works in OkLCh (Björn Ottosson's OkLab, polar form), where changing hue or chroma keeps the
 * perceived lightness: turning a sky from blue toward cyan doesn't make it glow, and lowering
 * the lightness of a red doesn't muddy it.
 */
class HueTune(
    val red: HueBand = HueBand.NONE,
    val orange: HueBand = HueBand.NONE,
    val yellow: HueBand = HueBand.NONE,
    val green: HueBand = HueBand.NONE,
    val aqua: HueBand = HueBand.NONE,
    val blue: HueBand = HueBand.NONE,
    val purple: HueBand = HueBand.NONE,
    val magenta: HueBand = HueBand.NONE,
) {
    private val bands = arrayOf(red, orange, yellow, green, aqua, blue, purple, magenta)

    val isNeutral: Boolean = bands.all { it.isNeutral }

    /** Writes the blended (hue shift °, sat, lum) for an OkLCh hue [h] in degrees (0..360) into out[0..2]. */
    fun at(h: Float, out: FloatArray) {
        // find the range centre at or below h (wrapping around 360)
        var i = CENTERS.size - 1
        for (k in CENTERS.indices) if (h >= CENTERS[k]) i = k
        val j = (i + 1) % CENTERS.size
        val a = CENTERS[i]
        var span = CENTERS[j] - a
        if (span <= 0f) span += 360f
        var d = h - a
        if (d < 0f) d += 360f
        val t = (d / span).coerceIn(0f, 1f)
        val s = t * t * (3f - 2f * t)
        val p = bands[i]; val q = bands[j]
        out[0] = p.hue + (q.hue - p.hue) * s
        out[1] = p.sat + (q.sat - p.sat) * s
        out[2] = p.lum + (q.lum - p.lum) * s
    }

    companion object {
        val NONE = HueTune()

        /**
         * Centres of the eight ranges in OkLCh hue degrees. They sit on the colours people name:
         * sRGB red ≈ 29°, skin and orange ≈ 50–65°, yellow ≈ 110°, green ≈ 142°, cyan ≈ 195°,
         * sky ≈ 230–260°, violet ≈ 295°, magenta ≈ 328°.
         */
        val CENTERS = floatArrayOf(25f, 60f, 105f, 142f, 195f, 255f, 295f, 335f)
    }
}

/**
 * A preset's colour pipeline, pixel by pixel, and its bake into a 3D LUT.
 *
 * Steps (all in gamma / display space, as an early-2000s camera baked them into the JPEG):
 * white balance + exposure → channel mixer → per-hue tune → (monochrome) → tone curve →
 * saturation → split toning.
 *
 * The CPU engine and the GPU viewfinder both read the baked LUT, so a preset costs one lookup
 * per pixel however many steps it has, and the preview shows exactly the colours of the photo.
 */
object ColorGrade {

    /** Grid points per axis. 33 is the usual size of grading LUTs: smooth enough for any curve here. */
    const val LUT_SIZE = 33

    /** Chroma (OkLab) above which a pixel gets the full hue tune; greys below it are left alone. */
    private const val CHROMA_FULL = 0.07f

    /** Linear level above which added chroma fades out (gone at 1.0). */
    private const val HIGHLIGHT_KNEE = 0.7f

    /** Bakes [p]'s colour steps into a LUT indexed by the camera's RGB. */
    fun bake(p: Preset, size: Int = LUT_SIZE): Lut3D {
        val data = FloatArray(size * size * size * 3)
        val inv = 1f / (size - 1)
        IntStream.range(0, size).parallel().forEach { b ->
            val out = FloatArray(3)
            val tmp = FloatArray(3)
            for (g in 0 until size) for (r in 0 until size) {
                apply(p, r * inv, g * inv, b * inv, out, tmp)
                val o = ((b * size + g) * size + r) * 3
                data[o] = out[0].coerceIn(0f, 1f)
                data[o + 1] = out[1].coerceIn(0f, 1f)
                data[o + 2] = out[2].coerceIn(0f, 1f)
            }
        }
        return Lut3D(size, data)
    }

    /**
     * Runs [p]'s colour steps on one pixel (0..1 RGB) and writes the result to out[0..2]
     * (not clamped). [tmp] is scratch space of 3 floats. This is the reference the LUT is baked from.
     */
    fun apply(p: Preset, ri: Float, gi: Float, bi: Float, out: FloatArray, tmp: FloatArray = FloatArray(3)) {
        val m = p.mixer
        val ex = p.exposure
        val r0 = ri * p.wb[0] * ex
        val g0 = gi * p.wb[1] * ex
        val b0 = bi * p.wb[2] * ex
        var r = m[0] * r0 + m[1] * g0 + m[2] * b0
        var g = m[3] * r0 + m[4] * g0 + m[5] * b0
        var b = m[6] * r0 + m[7] * g0 + m[8] * b0

        if (!p.hues.isNeutral) {
            out[0] = r; out[1] = g; out[2] = b
            tune(p.hues, out, tmp)
            r = out[0]; g = out[1]; b = out[2]
        }
        val mono = p.monochrome
        if (mono) {
            val l = 0.30f * r + 0.59f * g + 0.11f * b
            r = l; g = l; b = l
        }

        r = p.tone(r)
        g = p.tone(g)
        b = p.tone(b)

        // Authentic CCD per-channel highlight clipping & gentle well-bleed: early-2000s compact
        // sensors clip RGB channels slightly unevenly instead of flattening uniformly to grey,
        // giving sunlit shirts, sky edges and lamps a creamy digicam shoulder (baked into the LUT).
        if (!mono && p.whitePoint < 0.999f) {
            val strength = ((1f - p.whitePoint) / 0.14f).coerceIn(0f, 1f)
            val kneeR = 0.84f; val kneeG = 0.87f; val kneeB = 0.90f
            val overR = max(0f, r - kneeR)
            val overG = max(0f, g - kneeG)
            val overB = max(0f, b - kneeB)
            val bleed = (overR + overG + overB) * 0.24f * strength
            if (bleed > 0f) {
                r = (r + bleed * 0.92f).coerceAtMost(1f)
                g = (g + bleed * 0.88f).coerceAtMost(1f)
                b = (b + bleed * 0.78f).coerceAtMost(1f)
            }
            // Soft desaturation only on extreme clipped tips (keeps pastel highlights lively).
            val top = max(r, max(g, b))
            if (top > 0.88f) {
                val tClip = ((top - 0.88f) / 0.12f).coerceIn(0f, 1f)
                val roll = tClip * tClip * 0.28f * strength
                val lm = 0.299f * r + 0.587f * g + 0.114f * b
                r += (lm - r) * roll
                g += (lm - g) * roll
                b += (lm - b) * roll
            }
        }

        val l = 0.299f * r + 0.587f * g + 0.114f * b
        if (!mono) {
            val sat = p.saturation
            r = l + (r - l) * sat
            g = l + (g - l) * sat
            b = l + (b - l) * sat
        }
        val st = p.shadowTint
        val ht = p.highlightTint
        val inv = 1f - l
        val sh = inv * inv
        val hi = l * l
        out[0] = r + st[0] * sh + ht[0] * hi
        out[1] = g + st[1] * sh + ht[1] * hi
        out[2] = b + st[2] * sh + ht[2] * hi
    }

    /** Applies [tune] to the gamma-encoded RGB in [c] in place. */
    internal fun tune(tune: HueTune, c: FloatArray, tmp: FloatArray) {
        val lr = toLinear(c[0]); val lg = toLinear(c[1]); val lb = toLinear(c[2])
        // linear sRGB → OkLab
        val l = cbrt(0.4122214708f * lr + 0.5363325363f * lg + 0.0514459929f * lb)
        val m = cbrt(0.2119034982f * lr + 0.6806995451f * lg + 0.1073969566f * lb)
        val s = cbrt(0.0883024619f * lr + 0.2817188376f * lg + 0.6299787005f * lb)
        val bigL = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
        val a = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
        val bb = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
        val chroma = sqrt(a * a + bb * bb)
        if (chroma < 1e-5f) return

        var h = Math.toDegrees(atan2(bb, a).toDouble()).toFloat()
        if (h < 0f) h += 360f
        tune.at(h, tmp)
        // near-greys have no meaningful hue: fade the edit in with chroma
        val w0 = (chroma / CHROMA_FULL).coerceIn(0f, 1f)
        val w = w0 * w0 * (3f - 2f * w0)
        val h2 = Math.toRadians((h + tmp[0] * w).toDouble())
        val newL = bigL * (1f + tmp[2] * w)
        val newC = chroma * max(0f, 1f + tmp[1] * w)
        val ca = cos(h2).toFloat()
        val sa = sin(h2).toFloat()

        // Added chroma eases into the edge of the 0..1 range instead of running past it, where a
        // channel would clip and twist the hue. The headroom is how much chroma still fits at
        // this hue and lightness; the boost saturates smoothly toward it (and is zero for a
        // colour already out of range, a bright highlight the tone curve clips anyway). Smooth,
        // so neighbouring colours never jump apart.
        var cc = newC
        if (newC > chroma) {
            // largest chroma that fits (the grey axis always does, so the range starts at 0)
            var lo = 0f
            var hi = 0.5f
            repeat(14) {
                val mid = (lo + hi) * 0.5f
                if (toRgb(newL, mid * ca, mid * sa, c)) lo = mid else hi = mid
            }
            val room = lo - chroma
            // Bright colours sit near the narrow top of the gamut, where the room changes fast:
            // ease the boost off in the highlights so they roll off clean instead of going flat.
            val top = max(lr, max(lg, lb))
            val hk = ((top - HIGHLIGHT_KNEE) / (1f - HIGHLIGHT_KNEE)).coerceIn(0f, 1f)
            val want = (newC - chroma) * (1f - hk * hk * (3f - 2f * hk))
            cc = if (room <= 0f) chroma else chroma + room * (1f - exp(-want / room))
        }
        toRgb(newL, cc * ca, cc * sa, c)
        c[0] = toGamma(c[0]); c[1] = toGamma(c[1]); c[2] = toGamma(c[2])
    }

    /** OkLab → linear sRGB into [out]; returns whether it lies within 0..1. */
    private fun toRgb(bigL: Float, a: Float, b: Float, out: FloatArray): Boolean {
        val l0 = bigL + 0.3963377774f * a + 0.2158037573f * b
        val m0 = bigL - 0.1055613458f * a - 0.0638541728f * b
        val s0 = bigL - 0.0894841775f * a - 1.2914855480f * b
        val l = l0 * l0 * l0
        val m = m0 * m0 * m0
        val s = s0 * s0 * s0
        val r = 4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s
        val g = -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s
        val bl = -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s
        out[0] = r; out[1] = g; out[2] = bl
        val eps = 1e-4f
        return r >= -eps && g >= -eps && bl >= -eps && r <= 1f + eps && g <= 1f + eps && bl <= 1f + eps
    }

    /** sRGB transfer, extended to negatives and values above 1 (the mixer can produce both). */
    private fun toLinear(v: Float): Float {
        val a = abs(v)
        val l = if (a <= 0.04045f) a / 12.92f else ((a + 0.055f) / 1.055f).pow(2.4f)
        return if (v < 0f) -l else l
    }

    private fun toGamma(v: Float): Float {
        val a = abs(v)
        val e = if (a <= 0.0031308f) a * 12.92f else 1.055f * a.pow(1f / 2.4f) - 0.055f
        return if (v < 0f) -e else e
    }
}
