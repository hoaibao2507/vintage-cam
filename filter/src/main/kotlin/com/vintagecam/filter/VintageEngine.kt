package com.vintagecam.filter

import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin image pipeline working on ARGB_8888 pixels (IntArray), so the exact same
 * code renders the live viewfinder, the saved photo and the desktop unit test.
 */
object VintageEngine {

    /** Reference long side of a saved photo; grain is tuned for this size. */
    const val REFERENCE_SIZE = 2592

    private const val INV255 = 1f / 255f
    private const val BLOOM_SMALL_SIDE = 160

    /**
     * Applies [p] to [px] in place.
     *
     * @param seed changes the grain pattern (use a frame counter for live preview).
     * @param parallel split the work over all cores (photos), or run on the caller thread (preview).
     */
    fun process(px: IntArray, w: Int, h: Int, p: Preset, seed: Int, parallel: Boolean) {
        forRows(h, parallel) { y0, y1 -> colorPass(px, w, y0, y1, p) }
        val glow = if (p.bloom > 0f) Bloom.build(px, w, h, p.bloomThreshold) else null
        // Grain is per-pixel; scale it so it looks the same in a small preview and a 5 MP photo.
        val grainScale = sqrt(max(w, h).toFloat() / REFERENCE_SIZE).coerceIn(0.35f, 1.6f)
        forRows(h, parallel) { y0, y1 -> finishPass(px, w, h, y0, y1, p, glow, seed, grainScale) }
    }

    private inline fun forRows(h: Int, parallel: Boolean, crossinline block: (Int, Int) -> Unit) {
        if (!parallel) {
            block(0, h)
            return
        }
        val chunks = min(h, Runtime.getRuntime().availableProcessors() * 4)
        IntStream.range(0, chunks).parallel().forEach { c ->
            block(h * c / chunks, h * (c + 1) / chunks)
        }
    }

    private fun colorPass(px: IntArray, w: Int, y0: Int, y1: Int, p: Preset) {
        val curve = p.curve
        val cMax = Preset.CURVE_SIZE - 1
        val m = p.mixer
        val ex = p.exposure
        val wr = p.wb[0] * ex * INV255
        val wg = p.wb[1] * ex * INV255
        val wb = p.wb[2] * ex * INV255
        val sat = p.saturation
        val st = p.shadowTint
        val ht = p.highlightTint
        val mono = p.monochrome

        for (i in y0 * w until y1 * w) {
            val c = px[i]
            val r0 = ((c shr 16) and 0xff) * wr
            val g0 = ((c shr 8) and 0xff) * wg
            val b0 = (c and 0xff) * wb

            var r = m[0] * r0 + m[1] * g0 + m[2] * b0
            var g = m[3] * r0 + m[4] * g0 + m[5] * b0
            var b = m[6] * r0 + m[7] * g0 + m[8] * b0
            if (mono) {
                val l = 0.30f * r + 0.59f * g + 0.11f * b
                r = l; g = l; b = l
            }

            r = curve[idx(r, cMax)]
            g = curve[idx(g, cMax)]
            b = curve[idx(b, cMax)]

            val l = 0.299f * r + 0.587f * g + 0.114f * b
            if (!mono) {
                r = l + (r - l) * sat
                g = l + (g - l) * sat
                b = l + (b - l) * sat
            }
            val inv = 1f - l
            val sh = inv * inv
            val hi = l * l
            r += st[0] * sh + ht[0] * hi
            g += st[1] * sh + ht[1] * hi
            b += st[2] * sh + ht[2] * hi

            px[i] = pack(r, g, b)
        }
    }

    private fun finishPass(
        px: IntArray, w: Int, h: Int, y0: Int, y1: Int,
        p: Preset, glow: Bloom.Map?, seed: Int, grainScale: Float,
    ) {
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val invCx = 1f / max(cx, 1f)
        val invCy = 1f / max(cy, 1f)
        val vig = p.vignette
        val bloom = p.bloom
        val grain = p.grain * grainScale
        val chroma = p.chromaNoise * grainScale
        val gs = FloatArray(3)

        for (y in y0 until y1) {
            var rng = (seed * -0x61c88647) xor ((y + 1) * -0x7a143595) or 1
            val ny = (y - cy) * invCy
            val ny2 = ny * ny
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = px[i]
                var r = ((c shr 16) and 0xff) * INV255
                var g = ((c shr 8) and 0xff) * INV255
                var b = (c and 0xff) * INV255

                if (glow != null) {
                    glow.sample(x, y, gs)
                    r = 1f - (1f - r) * (1f - gs[0] * bloom)
                    g = 1f - (1f - g) * (1f - gs[1] * bloom)
                    b = 1f - (1f - b) * (1f - gs[2] * bloom)
                }

                if (vig > 0f) {
                    val nx = (x - cx) * invCx
                    val d2 = (nx * nx + ny2) * 0.5f
                    val f = 1f - vig * d2 * (0.4f + 0.6f * d2)
                    r *= f; g *= f; b *= f
                }

                if (grain > 0f) {
                    rng = xorshift(rng); val u1 = (rng ushr 8) * INV_2_24
                    rng = xorshift(rng); val u2 = (rng ushr 8) * INV_2_24
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    val shadow = 1f - l
                    val n = (u1 + u2 - 1f) * grain * (0.45f + shadow)
                    r += n; g += n; b += n
                    if (chroma > 0f) {
                        rng = xorshift(rng); val u3 = (rng ushr 8) * INV_2_24 - 0.5f
                        rng = xorshift(rng); val u4 = (rng ushr 8) * INV_2_24 - 0.5f
                        val k = chroma * shadow * shadow
                        r += u3 * k
                        b += u4 * k
                        g -= (u3 + u4) * k * 0.4f
                    }
                }
                px[i] = pack(r, g, b)
            }
        }
    }

    private const val INV_2_24 = 1f / 16777216f

    @Suppress("NOTHING_TO_INLINE")
    private inline fun xorshift(s: Int): Int {
        var x = s
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        return x
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun idx(v: Float, max: Int): Int {
        val i = (v * max + 0.5f).toInt()
        return if (i < 0) 0 else if (i > max) max else i
    }

    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pack(r: Float, g: Float, b: Float): Int {
        val ri = clamp255(r)
        val gi = clamp255(g)
        val bi = clamp255(b)
        return (0xff shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun clamp255(v: Float): Int {
        val i = (v * 255f + 0.5f).toInt()
        return if (i < 0) 0 else if (i > 255) 255 else i
    }

    /**
     * Rotates (clockwise, multiples of 90) and optionally mirrors horizontally after rotation.
     * Returns the new width; the new height is `size / width`.
     */
    fun rotate(src: IntArray, w: Int, h: Int, degrees: Int, mirror: Boolean, dst: IntArray): Int {
        val deg = ((degrees % 360) + 360) % 360
        val dw = if (deg == 90 || deg == 270) h else w
        val dh = if (deg == 90 || deg == 270) w else h
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var dx: Int
                val dy: Int
                when (deg) {
                    90 -> { dx = h - 1 - y; dy = x }
                    180 -> { dx = w - 1 - x; dy = h - 1 - y }
                    270 -> { dx = y; dy = w - 1 - x }
                    else -> { dx = x; dy = y }
                }
                if (mirror) dx = dw - 1 - dx
                dst[dy * dw + dx] = src[row + x]
            }
        }
        return dw
    }

    /** Glow map: thresholded highlights, downscaled and blurred, sampled back with bilinear filtering. */
    internal object Bloom {
        class Map(private val sw: Int, private val sh: Int, private val scaleX: Float, private val scaleY: Float, private val data: FloatArray) {
            /** Writes the glow colour at (x, y) into out[0..2]. Thread-safe: no shared state. */
            fun sample(x: Int, y: Int, out: FloatArray) {
                val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, sw - 1f)
                val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, sh - 1f)
                val x0 = fx.toInt(); val y0 = fy.toInt()
                val x1 = min(x0 + 1, sw - 1); val y1 = min(y0 + 1, sh - 1)
                val tx = fx - x0; val ty = fy - y0
                val i00 = (y0 * sw + x0) * 3; val i10 = (y0 * sw + x1) * 3
                val i01 = (y1 * sw + x0) * 3; val i11 = (y1 * sw + x1) * 3
                val w00 = (1 - tx) * (1 - ty); val w10 = tx * (1 - ty)
                val w01 = (1 - tx) * ty; val w11 = tx * ty
                out[0] = data[i00] * w00 + data[i10] * w10 + data[i01] * w01 + data[i11] * w11
                out[1] = data[i00 + 1] * w00 + data[i10 + 1] * w10 + data[i01 + 1] * w01 + data[i11 + 1] * w11
                out[2] = data[i00 + 2] * w00 + data[i10 + 2] * w10 + data[i01 + 2] * w01 + data[i11 + 2] * w11
            }
        }

        fun build(px: IntArray, w: Int, h: Int, threshold: Float): Map {
            val ds = max(1, min(w, h) / BLOOM_SMALL_SIDE)
            val sw = max(1, w / ds)
            val sh = max(1, h / ds)
            val data = FloatArray(sw * sh * 3)
            val norm = 1f / (ds * ds * 255f)
            val invRange = 1f / (1f - threshold)
            for (sy in 0 until sh) {
                for (sx in 0 until sw) {
                    var ar = 0; var ag = 0; var ab = 0
                    for (yy in sy * ds until sy * ds + ds) {
                        val row = yy * w
                        for (xx in sx * ds until sx * ds + ds) {
                            val c = px[row + xx]
                            ar += (c shr 16) and 0xff; ag += (c shr 8) and 0xff; ab += c and 0xff
                        }
                    }
                    val r = ar * norm; val g = ag * norm; val b = ab * norm
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    val k = ((l - threshold) * invRange).coerceIn(0f, 1f)
                    val o = (sy * sw + sx) * 3
                    data[o] = r * k; data[o + 1] = g * k; data[o + 2] = b * k
                }
            }
            val radius = max(2, min(sw, sh) / 24)
            repeat(3) { boxBlur(data, sw, sh, radius) }
            return Map(sw, sh, sw.toFloat() / w, sh.toFloat() / h, data)
        }

        private fun boxBlur(d: FloatArray, w: Int, h: Int, r: Int) {
            val tmp = FloatArray(max(w, h) * 3)
            val div = 1f / (2 * r + 1)
            // horizontal
            for (y in 0 until h) {
                for (c in 0 until 3) {
                    var acc = 0f
                    for (k in -r..r) acc += d[(y * w + k.coerceIn(0, w - 1)) * 3 + c]
                    for (x in 0 until w) {
                        tmp[x * 3 + c] = acc * div
                        acc += d[(y * w + (x + r + 1).coerceAtMost(w - 1)) * 3 + c] -
                            d[(y * w + (x - r).coerceAtLeast(0)) * 3 + c]
                    }
                }
                System.arraycopy(tmp, 0, d, y * w * 3, w * 3)
            }
            // vertical
            for (x in 0 until w) {
                for (c in 0 until 3) {
                    var acc = 0f
                    for (k in -r..r) acc += d[(k.coerceIn(0, h - 1) * w + x) * 3 + c]
                    for (y in 0 until h) {
                        tmp[y * 3 + c] = acc * div
                        acc += d[((y + r + 1).coerceAtMost(h - 1) * w + x) * 3 + c] -
                            d[((y - r).coerceAtLeast(0) * w + x) * 3 + c]
                    }
                }
                for (y in 0 until h) {
                    val o = (y * w + x) * 3
                    d[o] = tmp[y * 3]; d[o + 1] = tmp[y * 3 + 1]; d[o + 2] = tmp[y * 3 + 2]
                }
            }
        }
    }
}
