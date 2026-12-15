package com.vintagecam.filter

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Edge-preserving shadow denoiser run right before strong [FLASH_PLUS] shadow lifting.
 * Lifting dark 8-bit shadows by 2–6× linear gain otherwise amplifies hidden sensor speckles and
 * 4:2:0 JPEG chroma blocks into visible grain. This pass smooths chroma noise across a 5×5
 * stride-2 neighbourhood and gentle flat-area luma speckles across 3×3 strictly on dark pixels,
 * using luminance-difference bilateral weights so real edges (eyes, eyelashes, hair, fabric weave)
 * keep 100 % of the original photo's sharpness.
 */
internal object ShadowDenoise {

    private const val SIGMA_C = 0.065f
    private const val SIGMA_Y = 0.028f

    private val WEIGHT_C = FloatArray(256) { d ->
        val x = d / 255f
        exp(-x * x / (2f * SIGMA_C * SIGMA_C))
    }

    private val WEIGHT_Y = FloatArray(256) { d ->
        val x = d / 255f
        exp(-x * x / (2f * SIGMA_Y * SIGMA_Y))
    }

    fun apply(px: IntArray, w: Int, h: Int, strength: Float, parallel: Boolean) {
        if (strength <= 0.01f || w < 5 || h < 5) return
        val n = w * h
        val yBuf = ByteArray(n)
        val cbBuf = FloatArray(n)
        val crBuf = FloatArray(n)
        val inv = 1f / 255f
        // Use odd outer tap radius 3 on full-res phone photos (>= 1800 px) to clean 2–4 px ISP/JPEG
        // noise clumps cleanly without even-parity checkerboard bias; 2 on smaller previews.
        val s2 = if (max(w, h) >= 1800) 3 else 2
        val outerW = if (s2 == 3) 0.70f else 0.35f

        VintageEngine.forRows(h, parallel) { y0, y1 ->
            for (i in y0 * w until y1 * w) {
                val c = px[i]
                val r = ((c shr 16) and 0xff) * inv
                val g = ((c shr 8) and 0xff) * inv
                val b = (c and 0xff) * inv
                val y = 0.299f * r + 0.587f * g + 0.114f * b
                yBuf[i] = (y * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                cbBuf[i] = b - y
                crBuf[i] = r - y
            }
        }

        VintageEngine.forRows(h, parallel) { y0, y1 ->
            val maxX = w - 1
            val maxY = h - 1
            for (y in y0 until y1) {
                val row = y * w
                val ym1 = max(0, y - 1) * w
                val yp1 = min(maxY, y + 1) * w
                val ym2 = max(0, y - s2) * w
                val yp2 = min(maxY, y + s2) * w
                for (x in 0 until w) {
                    val idx = row + x
                    val yc8 = yBuf[idx].toInt() and 0xff
                    // Bright areas (> ~0.48 luma) are not heavily lifted and stay completely untouched.
                    if (yc8 >= 124) continue
                    val yc = yc8 * inv
                    val sw = (1f - Scene.smoothstep(0.16f, 0.48f, yc)) * strength
                    if (sw <= 0.01f) continue

                    val xm1 = max(0, x - 1)
                    val xp1 = min(maxX, x + 1)
                    val xm2 = max(0, x - s2)
                    val xp2 = min(maxX, x + s2)

                    // Multi-scale edge-preserving luma filter: cleans both 1 px sensor speckles and
                    // resolution-scaled phone noise clumps while preserving crisp edges.
                    var sumY = yc8.toFloat()
                    var wY = 1f
                    fun addY(ni: Int, spatialW: Float = 1f) {
                        val yn = yBuf[ni].toInt() and 0xff
                        val wy = WEIGHT_Y[abs(yn - yc8)] * spatialW
                        sumY += yn * wy
                        wY += wy
                    }
                    addY(ym1 + xm1); addY(ym1 + x); addY(ym1 + xp1)
                    addY(row + xm1);                addY(row + xp1)
                    addY(yp1 + xm1); addY(yp1 + x); addY(yp1 + xp1)
                    addY(ym2 + x, outerW); addY(yp2 + x, outerW); addY(row + xm2, outerW); addY(row + xp2, outerW)

                    // Multi-scale edge-preserving chroma filter (cleans both 1 px sensor chroma
                    // speckles and larger 4:2:0 JPEG chroma blocks without bleeding across edges).
                    var sumCb = cbBuf[idx]
                    var sumCr = crBuf[idx]
                    var wC = 1f
                    fun addC(ni: Int, spatialW: Float = 1f) {
                        val yn = yBuf[ni].toInt() and 0xff
                        val wc = WEIGHT_C[abs(yn - yc8)] * spatialW
                        sumCb += cbBuf[ni] * wc
                        sumCr += crBuf[ni] * wc
                        wC += wc
                    }
                    addC(ym1 + xm1); addC(ym1 + x); addC(ym1 + xp1)
                    addC(row + xm1);                addC(row + xp1)
                    addC(yp1 + xm1); addC(yp1 + x); addC(yp1 + xp1)
                    addC(ym2 + x, outerW); addC(yp2 + x, outerW); addC(row + xm2, outerW); addC(row + xp2, outerW)

                    val fY = yc + ((sumY / wY) * inv - yc) * (sw * 0.65f)
                    val fCb = cbBuf[idx] + (sumCb / wC - cbBuf[idx]) * (sw * 0.94f)
                    val fCr = crBuf[idx] + (sumCr / wC - crBuf[idx]) * (sw * 0.94f)
                    val r = (fY + fCr).coerceIn(0f, 1f)
                    val b = (fY + fCb).coerceIn(0f, 1f)
                    val g = ((fY - 0.299f * r - 0.114f * b) / 0.587f).coerceIn(0f, 1f)
                    px[idx] = (0xff shl 24) or
                        ((r * 255f).roundToInt() shl 16) or
                        ((g * 255f).roundToInt() shl 8) or
                        (b * 255f).roundToInt()
                }
            }
        }
    }
}
