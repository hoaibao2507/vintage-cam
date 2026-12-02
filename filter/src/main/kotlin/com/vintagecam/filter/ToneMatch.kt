package com.vintagecam.filter

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Makes a still photo's tones match the live preview.
 *
 * Phones run the preview stream and the still-capture stream through different ISP tuning
 * (tone curve, saturation, white balance), so the same look applied to both gives different
 * colours. Matching each channel's histogram of the still to a preview frame taken at the
 * same moment removes that difference before the look is applied.
 */
object ToneMatch {

    const val BINS = 256

    /** Adds the RGB of [px] (every [step]th pixel) to a 768-entry histogram (R, G, B). */
    fun accumulate(px: IntArray, count: Int, step: Int, into: IntArray) {
        var i = 0
        while (i < count) {
            val c = px[i]
            into[(c shr 16) and 0xff]++
            into[BINS + ((c shr 8) and 0xff)]++
            into[2 * BINS + (c and 0xff)]++
            i += step
        }
    }

    /**
     * Per-channel curves (768 entries, 0..255) mapping [still]'s distribution onto [preview]'s.
     * Returns null when there is too little data or the frames look like different scenes.
     */
    fun build(still: IntArray, preview: IntArray, maxShift: Int = 56): IntArray? {
        val out = IntArray(3 * BINS)
        var totalShift = 0f
        for (ch in 0 until 3) {
            val o = ch * BINS
            val cs = cdf(still, o) ?: return null
            val cr = cdf(preview, o) ?: return null
            val map = FloatArray(BINS)
            for (v in 0 until BINS) {
                // middle of this level's step in the still's CDF, so empty levels interpolate
                val target = if (v == 0) cs[0] * 0.5f else (cs[v - 1] + cs[v]) * 0.5f
                // keep the shift, not the level: smoothing the shift leaves an identity map intact
                map[v] = inverse(cr, target) - v
            }
            smooth(map, 6)
            for (v in 0 until BINS) totalShift += abs(map[v])
            var prev = 0f
            for (v in 0 until BINS) {
                val m = max(prev, (v + map[v].coerceIn(-maxShift.toFloat(), maxShift.toFloat())))
                prev = m
                out[o + v] = m.roundToInt().coerceIn(0, 255)
            }
        }
        // A large average shift means the preview frame is not the same picture (camera moved,
        // flash fired): leave the photo alone rather than guess. Real preview/still differences
        // are a few levels to ~20.
        return if (totalShift / (3 * BINS) > maxShift * 0.6f) null else out
    }

    /** Applies [curves] from [build] to [px] in place. */
    fun apply(px: IntArray, curves: IntArray) {
        for (i in px.indices) {
            val c = px[i]
            val r = curves[(c shr 16) and 0xff]
            val g = curves[BINS + ((c shr 8) and 0xff)]
            val b = curves[2 * BINS + (c and 0xff)]
            px[i] = (c and -0x1000000) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun cdf(h: IntArray, o: Int): FloatArray? {
        var total = 0L
        for (v in 0 until BINS) total += h[o + v]
        if (total < 1000) return null
        val out = FloatArray(BINS)
        var acc = 0L
        for (v in 0 until BINS) {
            acc += h[o + v]
            out[v] = acc.toFloat() / total
        }
        return out
    }

    /** Level at which [cdf] reaches [t]; level v spans [v - 0.5, v + 0.5]. */
    private fun inverse(cdf: FloatArray, t: Float): Float {
        if (t <= cdf[0]) return if (cdf[0] > 1e-6f) max(0f, t / cdf[0] - 0.5f) else 0f
        var lo = 0
        var hi = BINS - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cdf[mid] < t) lo = mid + 1 else hi = mid
        }
        val below = cdf[lo - 1]
        val span = cdf[lo] - below
        val f = if (span > 1e-6f) (t - below) / span else 1f
        return lo - 0.5f + f
    }

    private fun smooth(a: FloatArray, r: Int) {
        val src = a.copyOf()
        for (v in a.indices) {
            var s = 0f
            var n = 0
            for (k in max(0, v - r)..min(a.size - 1, v + r)) {
                s += src[k]; n++
            }
            a[v] = s / n
        }
    }
}
