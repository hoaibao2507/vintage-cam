package com.vintagecam.filter

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin image pipeline working on ARGB_8888 pixels (IntArray). It renders the saved
 * photo, the "LCD" viewfinder and the desktop tests. The GPU viewfinder shader mirrors
 * these steps one for one (see GlViewfinder in the app module):
 *
 * 1. optics: sharpen / soften
 * 2. colour: white balance + exposure → channel mixer → tone curve → saturation → split toning
 *    (or an imported 3D LUT), blended with the original by `intensity`
 * 3. glow (bloom) → vignette → grain
 */
object VintageEngine {

    /** Reference long side of a 5 MP photo; grain is tuned for this size. */
    const val REFERENCE_SIZE = 2592

    private const val INV255 = 1f / 255f
    private const val BLOOM_SMALL_SIDE = 160

    /**
     * Applies [look] to [px] in place.
     *
     * @param seed changes the grain pattern (use a frame counter for live preview).
     * @param parallel split the work over all cores.
     */
    fun process(px: IntArray, w: Int, h: Int, look: Look, seed: Int, parallel: Boolean) {
        val longSide = max(w, h)
        val k = look.softK
        if (abs(k) > 0.02f) {
            val radius = max(1, look.softRadius(longSide).roundToInt())
            Softness.apply(px, w, h, k, radius, parallel)
        }
        // wider mask on top: flattens (or boosts) mid-size detail, the micro-contrast of the optics
        val microK = look.microK
        // (not on tiny strips such as the look swatches: there is no mid-size detail to flatten)
        if (abs(microK) > 0.02f && min(w, h) >= 16) {
            val radius = max(1, look.microRadius(longSide).roundToInt())
            Softness.apply(px, w, h, microK, radius, parallel)
        }
        forRows(h, parallel) { y0, y1 -> colorPass(px, w, y0, y1, look) }
        val glowAmount = look.glowAmount()
        val glow = if (glowAmount > 0f) Bloom.build(px, w, h, look.preset.bloomThreshold, parallel) else null
        val fin = Finish(
            vignette = look.vignetteAmount(),
            bloom = glowAmount,
            bloomTint = look.preset.bloomTint,
            grain = look.grainAmount(longSide),
            chroma = look.chromaAmount(longSide),
        )
        forRows(h, parallel) { y0, y1 -> finishPass(px, w, h, y0, y1, fin, glow, seed) }
    }

    private class Finish(
        val vignette: Float, val bloom: Float, val bloomTint: FloatArray, val grain: Float, val chroma: Float,
    )

    internal inline fun forRows(n: Int, parallel: Boolean, crossinline block: (Int, Int) -> Unit) {
        if (!parallel || n < 64) {
            block(0, n)
            return
        }
        val chunks = min(n, Runtime.getRuntime().availableProcessors() * 4)
        IntStream.range(0, chunks).parallel().forEach { c ->
            block(n * c / chunks, n * (c + 1) / chunks)
        }
    }

    private fun colorPass(px: IntArray, w: Int, y0: Int, y1: Int, look: Look) {
        val p = look.preset
        val t = look.intensity
        val lut = p.lut
        val tmp = FloatArray(3)
        val curve = p.curve
        val cMax = Preset.CURVE_SIZE - 1
        val m = p.mixer
        val ex = p.exposure
        val wr = p.wb[0] * ex
        val wg = p.wb[1] * ex
        val wb = p.wb[2] * ex
        val sat = p.saturation
        val st = p.shadowTint
        val ht = p.highlightTint
        val mono = p.monochrome

        for (i in y0 * w until y1 * w) {
            val c = px[i]
            val ri = ((c shr 16) and 0xff) * INV255
            val gi = ((c shr 8) and 0xff) * INV255
            val bi = (c and 0xff) * INV255

            var r: Float
            var g: Float
            var b: Float
            if (lut != null) {
                lut.sample(ri, gi, bi, tmp)
                r = tmp[0]; g = tmp[1]; b = tmp[2]
            } else {
                val r0 = ri * wr
                val g0 = gi * wg
                val b0 = bi * wb
                r = m[0] * r0 + m[1] * g0 + m[2] * b0
                g = m[3] * r0 + m[4] * g0 + m[5] * b0
                b = m[6] * r0 + m[7] * g0 + m[8] * b0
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
            }
            if (t < 1f) {
                r = ri + (r - ri) * t
                g = gi + (g - gi) * t
                b = bi + (b - bi) * t
            }
            px[i] = pack(r, g, b)
        }
    }

    private fun finishPass(
        px: IntArray, w: Int, h: Int, y0: Int, y1: Int,
        f: Finish, glow: Bloom.Map?, seed: Int,
    ) {
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val invCx = 1f / max(cx, 1f)
        val invCy = 1f / max(cy, 1f)
        val vig = f.vignette
        val bloom = f.bloom
        val bloomR = bloom * f.bloomTint[0]
        val bloomG = bloom * f.bloomTint[1]
        val bloomB = bloom * f.bloomTint[2]
        val grain = f.grain
        val chroma = f.chroma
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
                    r = 1f - (1f - r) * (1f - gs[0] * bloomR)
                    g = 1f - (1f - g) * (1f - gs[1] * bloomG)
                    b = 1f - (1f - b) * (1f - gs[2] * bloomB)
                }

                if (vig > 0f) {
                    val nx = (x - cx) * invCx
                    val d2 = (nx * nx + ny2) * 0.5f
                    val fv = 1f - vig * d2 * (0.4f + 0.6f * d2)
                    r *= fv; g *= fv; b *= fv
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
    internal inline fun clamp255(v: Float): Int {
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

    /** Unsharp mask (k > 0) or soft-focus blend (k < 0) using a separable box blur. */
    internal object Softness {
        /** Reused per thread for preview-sized frames, so the live viewfinder doesn't churn the GC. */
        private val scratch = ThreadLocal<IntArray>()
        private const val SCRATCH_MAX = 1_000_000

        fun apply(px: IntArray, w: Int, h: Int, k: Float, radius: Int, parallel: Boolean) {
            val n = w * h
            val tmp = if (n <= SCRATCH_MAX) {
                scratch.get()?.takeIf { it.size >= n } ?: IntArray(n).also { scratch.set(it) }
            } else {
                IntArray(n)
            }
            forRows(h, parallel) { y0, y1 -> blurRows(px, tmp, w, radius, y0, y1) }
            forRows(w, parallel) { x0, x1 -> blurColsAndMix(tmp, px, w, h, radius, k, x0, x1) }
        }

        private fun blurRows(src: IntArray, dst: IntArray, w: Int, r: Int, y0: Int, y1: Int) {
            val div = 2 * r + 1
            for (y in y0 until y1) {
                val row = y * w
                var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val c = src[row + k.coerceIn(0, w - 1)]
                    sr += (c shr 16) and 0xff; sg += (c shr 8) and 0xff; sb += c and 0xff
                }
                for (x in 0 until w) {
                    dst[row + x] = (0xff shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val cin = src[row + min(x + r + 1, w - 1)]
                    val cout = src[row + max(x - r, 0)]
                    sr += ((cin shr 16) and 0xff) - ((cout shr 16) and 0xff)
                    sg += ((cin shr 8) and 0xff) - ((cout shr 8) and 0xff)
                    sb += (cin and 0xff) - (cout and 0xff)
                }
            }
        }

        /** Vertical blur of [blur] fused with the final mix into [px] (no extra buffer). */
        private fun blurColsAndMix(blur: IntArray, px: IntArray, w: Int, h: Int, r: Int, k: Float, x0: Int, x1: Int) {
            val inv = 1f / (2 * r + 1)
            for (x in x0 until x1) {
                var sr = 0; var sg = 0; var sb = 0
                for (kk in -r..r) {
                    val c = blur[kk.coerceIn(0, h - 1) * w + x]
                    sr += (c shr 16) and 0xff; sg += (c shr 8) and 0xff; sb += c and 0xff
                }
                for (y in 0 until h) {
                    val i = y * w + x
                    val o = px[i]
                    val oRed = (o shr 16) and 0xff
                    val oGreen = (o shr 8) and 0xff
                    val oBlue = o and 0xff
                    val nr = oRed + k * (oRed - sr * inv)
                    val ng = oGreen + k * (oGreen - sg * inv)
                    val nb = oBlue + k * (oBlue - sb * inv)
                    px[i] = (0xff shl 24) or (clampByte(nr) shl 16) or (clampByte(ng) shl 8) or clampByte(nb)
                    val cin = blur[min(y + r + 1, h - 1) * w + x]
                    val cout = blur[max(y - r, 0) * w + x]
                    sr += ((cin shr 16) and 0xff) - ((cout shr 16) and 0xff)
                    sg += ((cin shr 8) and 0xff) - ((cout shr 8) and 0xff)
                    sb += (cin and 0xff) - (cout and 0xff)
                }
            }
        }

        @Suppress("NOTHING_TO_INLINE")
        private inline fun clampByte(v: Float): Int {
            val i = (v + 0.5f).toInt()
            return if (i < 0) 0 else if (i > 255) 255 else i
        }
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

        /** [parallel] splits the downsampling (one read of every pixel) over all cores. */
        fun build(px: IntArray, w: Int, h: Int, threshold: Float, parallel: Boolean = false): Map {
            val ds = max(1, min(w, h) / BLOOM_SMALL_SIDE)
            val sw = max(1, w / ds)
            val sh = max(1, h / ds)
            val data = FloatArray(sw * sh * 3)
            val norm = 1f / (ds * ds * 255f)
            val invRange = 1f / (1f - threshold)
            // Each band of output rows reads its own input rows and writes its own data: no sharing.
            forRows(sh, parallel) { sy0, sy1 ->
                for (sy in sy0 until sy1) {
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
            }
            val radius = max(2, min(sw, sh) / 24)
            repeat(3) { boxBlur(data, sw, sh, radius) }
            return Map(sw, sh, sw.toFloat() / w, sh.toFloat() / h, data)
        }

        private fun boxBlur(d: FloatArray, w: Int, h: Int, r: Int) {
            val tmp = FloatArray(max(w, h) * 3)
            val div = 1f / (2 * r + 1)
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
