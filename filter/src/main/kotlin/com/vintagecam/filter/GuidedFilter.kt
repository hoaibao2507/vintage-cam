package com.vintagecam.filter

import kotlin.math.max
import kotlin.math.min

/**
 * 2-channel Fast Guided Image Filter (luminance + warm-cool `R−B` chroma, O(N) sliding box
 * filter). Aligns a coarse [SubjectMask] (`384×384`) onto full-resolution optical boundaries even
 * where shadowed skin matches dark ocean/foliage in brightness, preventing armpit/shoulder halos.
 */
internal object GuidedFilter {
    private const val INV255 = 1f / 255f

    /**
     * Refines [sampleMask] using luminance and `(R − B)` chroma of [px] (`w × h`) as guidance,
     * returning quantized `0..255` coverage in a compact `ByteArray(w * h)`.
     */
    fun refineToBytes(
        px: IntArray,
        w: Int,
        h: Int,
        parallel: Boolean = true,
        radius: Int = max(9, min(w, h) / 72),
        eps: Float = 0.0022f,
        sampleMask: (u: Float, v: Float) -> Float,
    ): ByteArray {
        val out = ByteArray(w * h)
        if (w < 2 || h < 2) return out

        val s = if (min(w, h) >= 640) 2 else 1
        val sw = max(2, (w + s - 1) / s)
        val sh = max(2, (h + s - 1) / s)
        val r = max(2, radius / s)
        val nSub = sw * sh

        val lSub = FloatArray(nSub)
        val cSub = FloatArray(nSub)
        val pSub = FloatArray(nSub)
        val llSub = FloatArray(nSub)
        val ccSub = FloatArray(nSub)
        val lcSub = FloatArray(nSub)
        val lpSub = FloatArray(nSub)
        val cpSub = FloatArray(nSub)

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
                val r8 = (px0 shr 16) and 0xff
                val g8 = (px0 shr 8) and 0xff
                val b8 = px0 and 0xff
                val lum = (0.299f * r8 + 0.587f * g8 + 0.114f * b8) * INV255
                val chr = 0.5f + 0.5f * (r8 - b8) * INV255
                val p = sampleMask((ix + 0.5f) * invW, v)
                val k = rowSub + sx
                lSub[k] = lum
                cSub[k] = chr
                pSub[k] = p
                llSub[k] = lum * lum
                ccSub[k] = chr * chr
                lcSub[k] = lum * chr
                lpSub[k] = lum * p
                cpSub[k] = chr * p
            }
        }

        val scratch = FloatArray(nSub)
        val mL = boxMean(lSub, sw, sh, r, scratch)
        val mC = boxMean(cSub, sw, sh, r, scratch)
        val mP = boxMean(pSub, sw, sh, r, scratch)
        val mLL = boxMean(llSub, sw, sh, r, scratch)
        val mCC = boxMean(ccSub, sw, sh, r, scratch)
        val mLC = boxMean(lcSub, sw, sh, r, scratch)
        val mLP = boxMean(lpSub, sw, sh, r, scratch)
        val mCP = boxMean(cpSub, sw, sh, r, scratch)

        val aL = FloatArray(nSub)
        val aC = FloatArray(nSub)
        val b = FloatArray(nSub)
        for (i in 0 until nSub) {
            val l0 = mL[i]
            val c0 = mC[i]
            val p0 = mP[i]
            val varL = max(0f, mLL[i] - l0 * l0) + eps
            val varC = max(0f, mCC[i] - c0 * c0) + eps
            val covLC = mLC[i] - l0 * c0
            val covLP = mLP[i] - l0 * p0
            val covCP = mCP[i] - c0 * p0
            val det = max(eps * eps, varL * varC - covLC * covLC)
            val al = (varC * covLP - covLC * covCP) / det
            val ac = (varL * covCP - covLC * covLP) / det
            aL[i] = al
            aC[i] = ac
            b[i] = p0 - al * l0 - ac * c0
        }

        val meanAL = boxMean(aL, sw, sh, r, scratch)
        val meanAC = boxMean(aC, sw, sh, r, scratch)
        val meanB = boxMean(b, sw, sh, r, scratch)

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

                    val alTop = meanAL[row0 + sx0] + (meanAL[row0 + sx1] - meanAL[row0 + sx0]) * tx
                    val alBot = meanAL[row1 + sx0] + (meanAL[row1 + sx1] - meanAL[row1 + sx0]) * tx
                    val mal = alTop + (alBot - alTop) * ty

                    val acTop = meanAC[row0 + sx0] + (meanAC[row0 + sx1] - meanAC[row0 + sx0]) * tx
                    val acBot = meanAC[row1 + sx0] + (meanAC[row1 + sx1] - meanAC[row1 + sx0]) * tx
                    val mac = acTop + (acBot - acTop) * ty

                    val bTop = meanB[row0 + sx0] + (meanB[row0 + sx1] - meanB[row0 + sx0]) * tx
                    val bBot = meanB[row1 + sx0] + (meanB[row1 + sx1] - meanB[row1 + sx0]) * tx
                    val mb = bTop + (bBot - bTop) * ty

                    val px0 = px[pRow + x]
                    val r8 = (px0 shr 16) and 0xff
                    val g8 = (px0 shr 8) and 0xff
                    val b8 = px0 and 0xff
                    val lum = (0.299f * r8 + 0.587f * g8 + 0.114f * b8) * INV255
                    val chr = 0.5f + 0.5f * (r8 - b8) * INV255
                    val rawQ = (mal * lum + mac * chr + mb).coerceIn(0f, 1f)
                    val q = Scene.smoothstep(0.14f, 0.90f, rawQ)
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
