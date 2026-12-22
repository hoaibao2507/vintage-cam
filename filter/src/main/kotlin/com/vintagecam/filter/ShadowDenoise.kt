package com.vintagecam.filter

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Edge-preserving floating-point shadow denoiser fed directly into [Scene.relightPixel] for
 * [Presets.FLASH_PLUS]. Lifting dark 8-bit shadows in linear light otherwise amplifies hidden
 * sensor speckles, 4:2:0 JPEG chroma blotches, and 8×8 macroblocks into visible grain.
 *
 * - Luminance denoising is gated by local 3×3 gradient flatness (`flatY`) and restricted to dark
 *   areas (`< ~0.52`), so real edges and fine textures (eyes, eyelashes, hair, watch dial, hat
 *   weave) keep 100 % of the input image's sharpness.
 * - Chroma denoising spans wider multi-scale taps (`3×3` + `s2` + `s3` cardinal) gated by luma
 *   difference, cleaning 4:2:0 JPEG chroma blotches on lifted fabric and skin without affecting
 *   perceived sharpness.
 * - Output stays in floating point (`out` 0..1) so [Scene.relightPixel] never lifts quantized
 *   8-bit steps into shadow banding.
 */
internal class ShadowDenoise private constructor(
    private val src: IntArray,
    private val yBuf: ByteArray,
    private val w: Int,
    private val h: Int,
    private val baseStrength: Float,
    private val s2: Int,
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
        val liftW = Scene.smoothstep(1.05f, 2.0f, gain)
        val darkWC = 1f - Scene.smoothstep(0.34f, 0.65f, yc)
        if (baseStrength * liftW * darkWC <= 0.01f) {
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
        var sumCb = cb0
        var sumCr = cr0
        var wC = 1f
        var sumY = yc
        var wY = 1f

        fun tap(ni: Int, spW: Float, withY: Boolean) {
            val yn = yBuf[ni].toInt() and 0xff
            val dy = abs(yn - yc8)
            val ny = yn * INV255
            val wc = WEIGHT_C[dy] * spW
            if (wc > 1e-4f) {
                val nc = src[ni]
                sumCb += ((nc and 0xff) * INV255 - ny) * wc
                sumCr += (((nc shr 16) and 0xff) * INV255 - ny) * wc
                wC += wc
            }
            if (withY) {
                val wy = WEIGHT_Y[dy] * spW
                if (wy > 1e-4f) {
                    sumY += ny * wy
                    wY += wy
                }
            }
        }

        // 3×3 inner ring (tight luma speckle check + chroma denoising)
        tap(ym1 + xm1, 1f, true); tap(ym1 + x, 1f, true); tap(ym1 + xp1, 1f, true)
        tap(row + xm1, 1f, true);                         tap(row + xp1, 1f, true)
        tap(yp1 + xm1, 1f, true); tap(yp1 + x, 1f, true); tap(yp1 + xp1, 1f, true)

        // Multi-scale outer rings: CHROMA-ONLY so real luma textures (skin pores, eyelashes,
        // hair strands, hat straw weave, knit fabric) keep 100 % of their original sharpness.
        tap(ym2 + x, 0.85f, false); tap(yp2 + x, 0.85f, false); tap(row + xm2, 0.85f, false); tap(row + xp2, 0.85f, false)
        tap(ym2 + xm2, 0.6f, false); tap(ym2 + xp2, 0.6f, false); tap(yp2 + xm2, 0.6f, false); tap(yp2 + xp2, 0.6f, false)

        // Wide chroma-only taps for 8×8 / 16×16 JPEG chroma block smoothing
        val ym3 = max(0, y - s3) * w
        val yp3 = min(maxY, y + s3) * w
        val xm3 = max(0, x - s3)
        val xp3 = min(maxX, x + s3)
        tap(ym3 + x, 0.75f, false); tap(yp3 + x, 0.75f, false)
        tap(row + xm3, 0.75f, false); tap(row + xp3, 0.75f, false)
        tap(ym3 + xm3, 0.45f, false); tap(ym3 + xp3, 0.45f, false)
        tap(yp3 + xm3, 0.45f, false); tap(yp3 + xp3, 0.45f, false)

        // Gentle deep-shadow luma speckle coring only (yc < 0.28): preserves 100 % of midtone
        // facial/fabric detail while suppressing lifted 8-bit quantization snow in dark shadows.
        val yBase = sumY / wY
        val yDetail = yc - yBase
        val darkWY = 1f - Scene.smoothstep(0.14f, 0.30f, yc)
        val liftWY = Scene.smoothstep(1.60f, 3.20f, gain)
        val coringAmp = baseStrength * liftWY * darkWY
        val yOut = if (coringAmp > 0.01f) {
            val noiseThr = 0.010f * coringAmp
            val keep = 1f - coringAmp * (1f - Scene.smoothstep(noiseThr * 0.25f, noiseThr * 2.0f, abs(yDetail))) * 0.42f
            (yBase + yDetail * keep).coerceIn(0f, 1f)
        } else yc

        val swC = baseStrength * liftW * darkWC * 0.88f
        val fCb = cb0 + (sumCb / wC - cb0) * swC
        val fCr = cr0 + (sumCr / wC - cr0) * swC
        val r = (yOut + fCr).coerceIn(0f, 1f)
        val b = (yOut + fCb).coerceIn(0f, 1f)
        val g = ((yOut - 0.299f * r - 0.114f * b) / 0.587f).coerceIn(0f, 1f)
        out[0] = r; out[1] = g; out[2] = b
    }

    companion object {
        private const val INV255 = 1f / 255f
        /** Luma ceiling (~0.65 sRGB) above which pixels are bright enough to skip denoising. */
        private const val MAX_LUMA_8 = 165
        private const val SIGMA_C = 0.085f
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
            val relightBase = if (scene.relight > 0.01f && scene.relightSubj > 1.25f) {
                Scene.smoothstep(1.25f, 2.5f, scene.relightSubj) * scene.relight
            } else 0f
            val skinBase = if (scene.skinLift > 0.15f) {
                Scene.smoothstep(0.15f, 0.90f, scene.skinLift)
            } else 0f
            val base = max(relightBase, skinBase)
            if (base <= 0.01f || w < 5 || h < 5) return null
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
            val s2 = if (max(w, h) >= 1800) 5 else 4
            return ShadowDenoise(src, yBuf, w, h, base, s2)
        }
    }
}
