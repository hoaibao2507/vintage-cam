package com.vintagecam.filter

import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class StampFormat {
    /** `'26 12 02` — classic compact-camera imprint. */
    SHORT,
    /** `2026/12/02` */
    ISO,
    /** `02.12.2026` */
    DOTS,
    /** `12 02 '26` — American order. */
    US;

    fun format(d: LocalDate): String = when (this) {
        SHORT -> String.format(Locale.US, "'%02d %02d %02d", d.year % 100, d.monthValue, d.dayOfMonth)
        ISO -> String.format(Locale.US, "%04d/%02d/%02d", d.year, d.monthValue, d.dayOfMonth)
        DOTS -> String.format(Locale.US, "%02d.%02d.%04d", d.dayOfMonth, d.monthValue, d.year)
        US -> String.format(Locale.US, "%02d %02d '%02d", d.monthValue, d.dayOfMonth, d.year % 100)
    }
}

enum class StampColor(
    val coreR: Float, val coreG: Float, val coreB: Float,
    val glowR: Float, val glowG: Float, val glowB: Float,
) {
    ORANGE(1.0f, 0.60f, 0.20f, 1.0f, 0.42f, 0.08f),
    YELLOW(1.0f, 0.86f, 0.32f, 1.0f, 0.70f, 0.10f),
    RED(1.0f, 0.30f, 0.18f, 1.0f, 0.12f, 0.06f),
    /** Warm ivory digits with an amber halo. */
    IVORY(1.0f, 0.96f, 0.88f, 1.0f, 0.74f, 0.42f);

    /** sRGB colour of the digits as 0xRRGGBB, for UI swatches. */
    val rgb: Int get() = (VintageEngine.clamp255(coreR) shl 16) or (VintageEngine.clamp255(coreG) shl 8) or VintageEngine.clamp255(coreB)
}

/**
 * Seven-segment date imprint, like the ones burnt into the corner of old compact-camera
 * photos. Drawn straight into ARGB pixels with a soft glow.
 */
object DateStamp {

    // Segment bits: a=1 b=2 c=4 d=8 e=16 f=32 g=64
    private val DIGITS = intArrayOf(
        0b0111111, 0b0000110, 0b1011011, 0b1001111, 0b1100110,
        0b1101101, 0b1111101, 0b0000111, 0b1111111, 0b1101111,
    )

    private const val SHEAR = 0.16f

    /** Rasterised glyph coverage + glow for one (size, text); independent of colour and image. */
    private class Layer(
        val w: Int, val h: Int, val text: String,
        val x0: Int, val y0: Int, val bw: Int, val bh: Int,
        val mask: FloatArray, val glow: FloatArray,
    )

    /** Single-entry cache: the live viewfinder redraws the same stamp every frame. */
    @Volatile private var cached: Layer? = null

    fun draw(px: IntArray, w: Int, h: Int, text: String, color: StampColor = StampColor.ORANGE) {
        val c = cached
        val layer = if (c != null && c.w == w && c.h == h && c.text == text) c
        else (buildLayer(w, h, text) ?: return).also { cached = it }
        composite(px, w, layer, color)
    }

    private fun composite(px: IntArray, w: Int, l: Layer, color: StampColor) {
        for (y in 0 until l.bh) {
            for (x in 0 until l.bw) {
                val m = l.mask[y * l.bw + x]
                val gl = min(1f, l.glow[y * l.bw + x] * 1.6f) * 0.75f
                if (m <= 0f && gl <= 0.002f) continue
                val i = (l.y0 + y) * w + (l.x0 + x)
                val c = px[i]
                var cr = ((c shr 16) and 0xff) / 255f
                var cg = ((c shr 8) and 0xff) / 255f
                var cb = (c and 0xff) / 255f
                cr = 1f - (1f - cr) * (1f - color.glowR * gl)
                cg = 1f - (1f - cg) * (1f - color.glowG * gl)
                cb = 1f - (1f - cb) * (1f - color.glowB * gl)
                val a = m * 0.95f
                cr += (color.coreR - cr) * a
                cg += (color.coreG - cg) * a
                cb += (color.coreB - cb) * a
                px[i] = VintageEngine.pack(cr, cg, cb)
            }
        }
    }

    private fun buildLayer(w: Int, h: Int, text: String): Layer? {
        val digitH = max(10f, min(w, h) * 0.048f)
        val digitW = digitH * 0.54f
        val gap = digitH * 0.20f
        val thick = digitH * 0.13f

        val glyphX = FloatArray(text.length)
        var total = 0f
        text.forEachIndexed { i, ch ->
            glyphX[i] = total
            total += when (ch) {
                ' ' -> digitH * 0.42f
                '\'' -> thick + gap
                '.' -> thick * 1.2f + gap
                '/' -> digitW * 0.75f + gap
                else -> digitW + gap
            }
        }
        total -= gap

        val margin = min(w, h) * 0.05f
        val ox = w - margin - total
        val oy = h - margin - digitH
        val pad = (digitH * 0.45f).roundToInt()

        val bx0 = max(0, (ox - SHEAR * digitH).toInt() - pad)
        val by0 = max(0, oy.toInt() - pad)
        val bx1 = min(w, (ox + total).toInt() + pad + 1)
        val by1 = min(h, (oy + digitH).toInt() + pad + 1)
        val bw = bx1 - bx0
        val bh = by1 - by0
        if (bw <= 0 || bh <= 0) return null

        // 1. Rasterise the glyphs into a coverage mask with 3x3 supersampling.
        val mask = FloatArray(bw * bh)
        val sub = floatArrayOf(1f / 6f, 0.5f, 5f / 6f)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                var hit = 0
                for (sy in sub) for (sx in sub) {
                    val ly = (by0 + y + sy) - oy
                    if (ly < 0f || ly > digitH) continue
                    // Italic slant: top of the glyph leans right.
                    val lx = (bx0 + x + sx) - ox - SHEAR * (digitH - ly)
                    if (covered(text, glyphX, lx, ly, digitW, digitH, thick)) hit++
                }
                mask[y * bw + x] = hit / 9f
            }
        }

        // 2. Glow = blurred mask.
        val glow = mask.copyOf()
        val r = max(1, (digitH * 0.12f).roundToInt())
        repeat(3) { blur(glow, bw, bh, r) }

        return Layer(w, h, text, bx0, by0, bw, bh, mask, glow)
    }

    private fun covered(text: String, glyphX: FloatArray, lx: Float, ly: Float, dw: Float, dh: Float, t: Float): Boolean {
        for (i in text.indices) {
            val gx = lx - glyphX[i]
            when (val ch = text[i]) {
                '\'' -> if (gx in 0f..t && ly <= dh * 0.32f) return true
                '.' -> if (gx in 0f..t * 1.2f && ly >= dh - t * 1.2f) return true
                '/' -> {
                    val sw = dw * 0.75f
                    if (gx < -t || gx > sw + t) continue
                    // distance to the segment from (0, dh) to (sw, 0)
                    val ax = 0f; val ay = dh; val vx = sw; val vy = -dh
                    val len2 = vx * vx + vy * vy
                    val tt = (((gx - ax) * vx + (ly - ay) * vy) / len2).coerceIn(0f, 1f)
                    val dx = gx - (ax + vx * tt); val dy = ly - (ay + vy * tt)
                    if (sqrt(dx * dx + dy * dy) <= t * 0.55f) return true
                }
                in '0'..'9' -> {
                    if (gx < 0f || gx > dw) continue
                    val bits = DIGITS[ch - '0']
                    val g = t * 0.18f
                    val mid = dh * 0.5f
                    val inH = gx >= t * 0.5f + g && gx <= dw - t * 0.5f - g
                    if (bits and 1 != 0 && inH && ly <= t) return true
                    if (bits and 64 != 0 && inH && ly >= mid - t * 0.5f && ly <= mid + t * 0.5f) return true
                    if (bits and 8 != 0 && inH && ly >= dh - t) return true
                    val left = gx <= t
                    val right = gx >= dw - t
                    val upper = ly >= g && ly <= mid - g
                    val lower = ly >= mid + g && ly <= dh - g
                    if (bits and 32 != 0 && left && upper) return true
                    if (bits and 2 != 0 && right && upper) return true
                    if (bits and 16 != 0 && left && lower) return true
                    if (bits and 4 != 0 && right && lower) return true
                }
                else -> Unit
            }
        }
        return false
    }

    private fun blur(d: FloatArray, w: Int, h: Int, r: Int) {
        val tmp = FloatArray(max(w, h))
        val div = 1f / (2 * r + 1)
        for (y in 0 until h) {
            var acc = 0f
            for (k in -r..r) acc += d[y * w + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[x] = acc * div
                acc += d[y * w + (x + r + 1).coerceAtMost(w - 1)] - d[y * w + (x - r).coerceAtLeast(0)]
            }
            System.arraycopy(tmp, 0, d, y * w, w)
        }
        for (x in 0 until w) {
            var acc = 0f
            for (k in -r..r) acc += d[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                tmp[y] = acc * div
                acc += d[(y + r + 1).coerceAtMost(h - 1) * w + x] - d[(y - r).coerceAtLeast(0) * w + x]
            }
            for (y in 0 until h) d[y * w + x] = tmp[y]
        }
    }
}
