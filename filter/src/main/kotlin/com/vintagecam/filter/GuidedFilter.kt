package com.vintagecam.filter

import kotlin.math.max
import kotlin.math.min

/**
 * Full 3-channel RGB Fast Guided Image Filter (He, Sun & Tang 2013, O(N) sliding box filter).
 *
 * Unlike a 2-channel `(luma, R−B)` filter, full symmetric 3×3 RGB covariance cleanly separates
 * warm skin, tan straw hats, cyan shirts, green foliage, and blue ocean/sky at full resolution,
 * with smooth, blotch-free edges even on slim arms and curved silhouettes.
 */
internal object GuidedFilter {
    private const val INV255 = 1f / 255f

    /**
     * Refines [sampleMask] using full RGB colour of [px] (`w × h`) as guidance, returning
     * quantized `0..255` coverage in a compact `ByteArray(w * h)`.
     */
    fun refineToBytes(
        px: IntArray,
        w: Int,
        h: Int,
        parallel: Boolean = true,
        radius: Int = max(6, min(w, h) / 64),
        eps: Float = 0.0018f,
        lo: Float = 0.10f,
        hi: Float = 0.85f,
        sampleMask: (u: Float, v: Float) -> Float,
    ): ByteArray {
        val out = ByteArray(w * h)
        if (w < 2 || h < 2) return out

        val shortSide = min(w, h)
        val s = when {
            shortSide >= 1800 -> 3
            shortSide >= 640 -> 2
            else -> 1
        }
        val sw = max(2, (w + s - 1) / s)
        val sh = max(2, (h + s - 1) / s)
        val r = max(3, radius / s)
        val nSub = sw * sh

        val rSub = FloatArray(nSub)
        val gSub = FloatArray(nSub)
        val bSub = FloatArray(nSub)
        val pSub = FloatArray(nSub)
        val rrSub = FloatArray(nSub)
        val rgSub = FloatArray(nSub)
        val rbSub = FloatArray(nSub)
        val ggSub = FloatArray(nSub)
        val gbSub = FloatArray(nSub)
        val bbSub = FloatArray(nSub)
        val rpSub = FloatArray(nSub)
        val gpSub = FloatArray(nSub)
        val bpSub = FloatArray(nSub)

        val invW = 1f / w
        val invH = 1f / h
        for (sy in 0 until sh) {
            val iy = min(h - 1, sy * s + s / 2)
            val rowSrc = iy * w
            val rowSub = sy * sw
            val v = (iy + 0.5f) * invH
            for (sx in 0 until sw) {
                val ix = min(w - 1, sx * s + s / 2)
                val px0 = px[rowSrc + ix]
                val rf = ((px0 shr 16) and 0xff) * INV255
                val gf = ((px0 shr 8) and 0xff) * INV255
                val bf = (px0 and 0xff) * INV255
                val p = sampleMask((ix + 0.5f) * invW, v)
                val k = rowSub + sx
                rSub[k] = rf
                gSub[k] = gf
                bSub[k] = bf
                pSub[k] = p
                rrSub[k] = rf * rf
                rgSub[k] = rf * gf
                rbSub[k] = rf * bf
                ggSub[k] = gf * gf
                gbSub[k] = gf * bf
                bbSub[k] = bf * bf
                rpSub[k] = rf * p
                gpSub[k] = gf * p
                bpSub[k] = bf * p
            }
        }

        val scratch = FloatArray(nSub)
        val mR = boxMean(rSub, sw, sh, r, scratch)
        val mG = boxMean(gSub, sw, sh, r, scratch)
        val mB = boxMean(bSub, sw, sh, r, scratch)
        val mP = boxMean(pSub, sw, sh, r, scratch)
        val mRR = boxMean(rrSub, sw, sh, r, scratch)
        val mRG = boxMean(rgSub, sw, sh, r, scratch)
        val mRB = boxMean(rbSub, sw, sh, r, scratch)
        val mGG = boxMean(ggSub, sw, sh, r, scratch)
        val mGB = boxMean(gbSub, sw, sh, r, scratch)
        val mBB = boxMean(bbSub, sw, sh, r, scratch)
        val mRP = boxMean(rpSub, sw, sh, r, scratch)
        val mGP = boxMean(gpSub, sw, sh, r, scratch)
        val mBP = boxMean(bpSub, sw, sh, r, scratch)

        // Reuse covariance buffers for linear coefficients (aR, aG, aB, b0) to minimize allocation.
        val aR = rrSub
        val aG = rgSub
        val aB = rbSub
        val b0 = ggSub
        for (i in 0 until nSub) {
            val mr = mR[i]
            val mg = mG[i]
            val mb = mB[i]
            val mp = mP[i]
            val s00 = max(0f, mRR[i] - mr * mr) + eps
            val s01 = mRG[i] - mr * mg
            val s02 = mRB[i] - mr * mb
            val s11 = max(0f, mGG[i] - mg * mg) + eps
            val s12 = mGB[i] - mg * mb
            val s22 = max(0f, mBB[i] - mb * mb) + eps

            // Symmetric 3×3 cofactors of (Σ + εI)
            val c00 = s11 * s22 - s12 * s12
            val c01 = s02 * s12 - s01 * s22
            val c02 = s01 * s12 - s02 * s11
            val c11 = s00 * s22 - s02 * s02
            val c12 = s01 * s02 - s00 * s12
            val c22 = s00 * s11 - s01 * s01
            val det = s00 * c00 + s01 * c01 + s02 * c02
            val invDet = if (det > 1e-12f) 1f / det else 0f

            val covR = mRP[i] - mr * mp
            val covG = mGP[i] - mg * mp
            val covB = mBP[i] - mb * mp

            val ar = (c00 * covR + c01 * covG + c02 * covB) * invDet
            val ag = (c01 * covR + c11 * covG + c12 * covB) * invDet
            val ab = (c02 * covR + c12 * covG + c22 * covB) * invDet
            aR[i] = ar
            aG[i] = ag
            aB[i] = ab
            b0[i] = mp - ar * mr - ag * mg - ab * mb
        }

        val meanAR = boxMean(aR, sw, sh, r, scratch)
        val meanAG = boxMean(aG, sw, sh, r, scratch)
        val meanAB = boxMean(aB, sw, sh, r, scratch)
        val meanB = boxMean(b0, sw, sh, r, scratch)

        val invS = 1f / s
        VintageEngine.forRows(h, parallel) { y0, y1 ->
            for (y in y0 until y1) {
                val fy = ((y + 0.5f) * invS - 0.5f).coerceIn(0f, sh - 1f)
                val sy0 = fy.toInt()
                val sy1 = min(sy0 + 1, sh - 1)
                val ty = fy - sy0
                val row0 = sy0 * sw
                val row1 = sy1 * sw
                val pRow = y * w
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) * invS - 0.5f).coerceIn(0f, sw - 1f)
                    val sx0 = fx.toInt()
                    val sx1 = min(sx0 + 1, sw - 1)
                    val tx = fx - sx0

                    val i00 = row0 + sx0; val i10 = row0 + sx1
                    val i01 = row1 + sx0; val i11 = row1 + sx1
                    val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty)
                    val w01 = (1f - tx) * ty; val w11 = tx * ty

                    val mar = meanAR[i00] * w00 + meanAR[i10] * w10 + meanAR[i01] * w01 + meanAR[i11] * w11
                    val mag = meanAG[i00] * w00 + meanAG[i10] * w10 + meanAG[i01] * w01 + meanAG[i11] * w11
                    val mab = meanAB[i00] * w00 + meanAB[i10] * w10 + meanAB[i01] * w01 + meanAB[i11] * w11
                    val mb0 = meanB[i00] * w00 + meanB[i10] * w10 + meanB[i01] * w01 + meanB[i11] * w11

                    val px0 = px[pRow + x]
                    val rf = ((px0 shr 16) and 0xff) * INV255
                    val gf = ((px0 shr 8) and 0xff) * INV255
                    val bf = (px0 and 0xff) * INV255
                    val rawQ = (mar * rf + mag * gf + mab * bf + mb0).coerceIn(0f, 1f)
                    // Gentle feather preserves natural 1–2 px optical anti-aliasing along arms
                    // and hat brims (avoiding a dark pen outline) while keeping background clean.
                    val q = Scene.smoothstep(lo, hi, rawQ)
                    out[pRow + x] = (q * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }

    /** Exact separable sliding-window box filter with edge clamping. */
    private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int, tmp: FloatArray): FloatArray {
        val out = FloatArray(w * h)
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val base = y * w
            var acc = 0f
            for (k in -r..r) acc += src[base + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[base + x] = acc * inv
                acc += src[base + min(x + r + 1, w - 1)] - src[base + max(x - r, 0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (k in -r..r) acc += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = acc * inv
                acc += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
            }
        }
        return out
    }
}
