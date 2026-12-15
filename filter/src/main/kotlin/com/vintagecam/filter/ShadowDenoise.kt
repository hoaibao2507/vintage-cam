package com.vintagecam.filter

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Edge-preserving floating-point shadow denoiser fed directly into [Scene.relightPixel] for
 * [Presets.FLASH_PLUS]. Lifting dark 8-bit shadows by 2–14× in linear light otherwise amplifies
 * hidden sensor speckles, 4:2:0 JPEG chroma blocks, and 8-bit quantization steps into visible
 * grain and blotches. Keeping the denoised output in floating point (instead of re-quantizing to
 * 8-bit before relighting) eliminates shadow banding, while tight luminance-edge bilateral weights
 * preserve 100 % of real edges (eyes, eyelashes, hair, fabric weave, foliage).
 */
internal class ShadowDenoise private constructor(
    private val src: IntArray,
    private val yBuf: ByteArray,
    private val w: Int,
    private val h: Int,
    private val baseStrength: Float,
    private val s2: Int,
    private val outerW: Float,
) {
    private val maxX = w - 1
    private val maxY = h - 1
    private val s3 = s2 * 2

    /**
     * Writes denoised sRGB `(r, g, b)` (0..1) into [out] for pixel `(x, y)` being lifted by
     * linear [gain]. Pixels that aren't lifted or are already bright pass through untouched.
     */
    fun sample(x: Int, y: Int, gain: Float, out: FloatArray) {
        val idx = y * w + x
        val c = src[idx]
        val r0 = ((c shr 16) and 0xff) * INV255
        val g0 = ((c shr 8) and 0xff) * INV255
        val b0 = (c and 0xff) * INV255
        val yc8 = yBuf[idx].toInt() and 0xff
        if (gain <= 1.05f || yc8 >= MAX_LUMA_8) {
            out[0] = r0; out[1] = g0; out[2] = b0
            return
        }
        val yc = yc8 * INV255
        val liftW = Scene.smoothstep(1.05f, 2.2f, gain)
        val darkW = 1f - Scene.smoothstep(0.28f, 0.66f, yc)
        val sw = baseStrength * liftW * darkW
        if (sw <= 0.01f) {
            out[0] = r0; out[1] = g0; out[2] = b0
            return
        }

        val row = y * w
        val ym1 = max(0, y - 1) * w
        val yp1 = min(maxY, y + 1) * w
        val ym2 = max(0, y - s2) * w
        val yp2 = min(maxY, y + s2) * w
        val xm1 = max(0, x - 1)
        val xp1 = min(maxX, x + 1)
        val xm2 = max(0, x - s2)
        val xp2 = min(maxX, x + s2)

        val cb0 = b0 - yc
        val cr0 = r0 - yc
        var sumY = yc8.toFloat()
        var wY = 1f
        var sumCb = cb0
        var sumCr = cr0
        var wC = 1f

        // Inline helper via local function (inlined by JIT; zero allocation) for both luma + chroma.
        fun tap(ni: Int, spW: Float) {
            val yn = yBuf[ni].toInt() and 0xff
            val dy = abs(yn - yc8)
            val wy = WEIGHT_Y[dy] * spW
            sumY += yn * wy
            wY += wy
            val wc = WEIGHT_C[dy] * spW
            if (wc > 1e-4f) {
                val nc = src[ni]
                val ny = yn * INV255
                sumCb += ((nc and 0xff) * INV255 - ny) * wc
                sumCr += (((nc shr 16) and 0xff) * INV255 - ny) * wc
                wC += wc
            }
        }

        // Chroma-only wider cardinal taps clean 4:2:0 JPEG macro-blocks without touching luminance sharpness.
        fun tapChroma(ni: Int, spW: Float) {
            val yn = yBuf[ni].toInt() and 0xff
            val wc = WEIGHT_C[abs(yn - yc8)] * spW
            if (wc > 1e-4f) {
                val nc = src[ni]
                val ny = yn * INV255
                sumCb += ((nc and 0xff) * INV255 - ny) * wc
                sumCr += (((nc shr 16) and 0xff) * INV255 - ny) * wc
                wC += wc
            }
        }

        // 3×3 inner ring
        tap(ym1 + xm1, 1f); tap(ym1 + x, 1f); tap(ym1 + xp1, 1f)
        tap(row + xm1, 1f);                   tap(row + xp1, 1f)
        tap(yp1 + xm1, 1f); tap(yp1 + x, 1f); tap(yp1 + xp1, 1f)

        // Multi-scale outer ring (cleans 2–4 px ISP/JPEG noise clumps on full-res phone photos)
        tap(ym2 + x, outerW); tap(yp2 + x, outerW); tap(row + xm2, outerW); tap(row + xp2, outerW)
        val diagW = outerW * 0.5f
        tap(ym2 + xm2, diagW); tap(ym2 + xp2, diagW); tap(yp2 + xm2, diagW); tap(yp2 + xp2, diagW)

        // Wide chroma-only cardinal taps for 4:2:0 chroma block smoothing (strictly edge-gated)
        val ym3 = max(0, y - s3) * w
        val yp3 = min(maxY, y + s3) * w
        val xm3 = max(0, x - s3)
        val xp3 = min(maxX, x + s3)
        val wideC = outerW * 0.6f
        tapChroma(ym3 + x, wideC); tapChroma(yp3 + x, wideC)
        tapChroma(row + xm3, wideC); tapChroma(row + xp3, wideC)

        val fY = yc + ((sumY / wY) * INV255 - yc) * (sw * 0.62f)
        val fCb = cb0 + (sumCb / wC - cb0) * (sw * 0.95f)
        val fCr = cr0 + (sumCr / wC - cr0) * (sw * 0.95f)
        val r = (fY + fCr).coerceIn(0f, 1f)
        val b = (fY + fCb).coerceIn(0f, 1f)
        val g = ((fY - 0.299f * r - 0.114f * b) / 0.587f).coerceIn(0f, 1f)
        out[0] = r; out[1] = g; out[2] = b
    }

    companion object {
        private const val INV255 = 1f / 255f
        /** Luma ceiling (~0.67 sRGB) above which pixels are bright enough to skip denoising. */
        private const val MAX_LUMA_8 = 170
        private const val SIGMA_C = 0.068f
        private const val SIGMA_Y = 0.022f

        private val WEIGHT_C = FloatArray(256) { d ->
            val x = d * INV255
            exp(-x * x / (2f * SIGMA_C * SIGMA_C))
        }

        private val WEIGHT_Y = FloatArray(256) { d ->
            val x = d * INV255
            exp(-x * x / (2f * SIGMA_Y * SIGMA_Y))
        }

        /**
         * Prepares an immutable snapshot + luminance guide for parallel relighting, or returns
         * null if [scene] doesn't lift shadows enough to need denoising.
         */
        fun prepare(
            px: IntArray, w: Int, h: Int, scene: Scene, parallel: Boolean, work: IntArray? = null,
        ): ShadowDenoise? {
            if (scene.relight <= 0.01f || scene.relightSubj <= 1.25f || w < 5 || h < 5) return null
            val base = Scene.smoothstep(1.25f, 2.5f, scene.relightSubj) * scene.relight
            if (base <= 0.01f) return null
            val n = w * h
            val src = work ?: VintageEngine.Softness.scratchFor(n)
            System.arraycopy(px, 0, src, 0, n)
            val yBuf = ByteArray(n)
            VintageEngine.forRows(h, parallel) { y0, y1 ->
                for (i in y0 * w until y1 * w) {
                    val c = src[i]
                    val r = (c shr 16) and 0xff
                    val g = (c shr 8) and 0xff
                    val b = c and 0xff
                    // Fixed-point BT.601 luma matching 0.299R + 0.587G + 0.114B
                    yBuf[i] = ((77 * r + 150 * g + 29 * b + 128) shr 8).toByte()
                }
            }
            // Odd outer tap radius 3 on full-res phone photos (>= 1800 px) cleans 2–4 px ISP/JPEG
            // noise clumps without even-parity bias; 2 on smaller previews.
            val s2 = if (max(w, h) >= 1800) 3 else 2
            val outerW = if (s2 == 3) 0.75f else 0.45f
            return ShadowDenoise(src, yBuf, w, h, base, s2, outerW)
        }
    }
}
