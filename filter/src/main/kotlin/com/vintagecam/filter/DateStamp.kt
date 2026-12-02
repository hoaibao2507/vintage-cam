package com.vintagecam.filter

import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Orange seven-segment date imprint, like the ones burnt into the corner of old
 * compact-camera photos. Drawn straight into ARGB pixels with a soft glow.
 */
object DateStamp {

    /** Format used on the photo, e.g. `'26 12 02`. */
    fun text(date: LocalDate = LocalDate.now()): String =
        "'%02d %02d %02d".format(date.year % 100, date.monthValue, date.dayOfMonth)

    // Segment bits: a=1 b=2 c=4 d=8 e=16 f=32 g=64
    private val DIGITS = intArrayOf(
        0b0111111, 0b0000110, 0b1011011, 0b1001111, 0b1100110,
        0b1101101, 0b1111101, 0b0000111, 0b1111111, 0b1101111,
    )

    private const val SHEAR = 0.16f
    private const val CORE_R = 1.0f
    private const val CORE_G = 0.60f
    private const val CORE_B = 0.20f
    private const val GLOW_R = 1.0f
    private const val GLOW_G = 0.42f
    private const val GLOW_B = 0.08f

    fun draw(px: IntArray, w: Int, h: Int, text: String = text()) {
        val digitH = max(10f, min(w, h) * 0.048f)
        val digitW = digitH * 0.54f
        val gap = digitH * 0.20f
        val thick = digitH * 0.13f

        // Layout: x offset of every glyph.
        val glyphX = FloatArray(text.length)
        var total = 0f
        text.forEachIndexed { i, ch ->
            glyphX[i] = total
            total += when (ch) {
                ' ' -> digitH * 0.42f
                '\'' -> thick + gap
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
        if (bw <= 0 || bh <= 0) return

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

        // 3. Composite: screen the glow, then paint the core.
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                val m = mask[y * bw + x]
                val gl = min(1f, glow[y * bw + x] * 1.6f) * 0.75f
                if (m <= 0f && gl <= 0.002f) continue
                val i = (by0 + y) * w + (bx0 + x)
                val c = px[i]
                var cr = ((c shr 16) and 0xff) / 255f
                var cg = ((c shr 8) and 0xff) / 255f
                var cb = (c and 0xff) / 255f
                cr = 1f - (1f - cr) * (1f - GLOW_R * gl)
                cg = 1f - (1f - cg) * (1f - GLOW_G * gl)
                cb = 1f - (1f - cb) * (1f - GLOW_B * gl)
                val a = m * 0.95f
                cr += (CORE_R - cr) * a
                cg += (CORE_G - cg) * a
                cb += (CORE_B - cb) * a
                px[i] = VintageEngine.pack(cr, cg, cb)
            }
        }
    }

    private fun covered(text: String, glyphX: FloatArray, lx: Float, ly: Float, dw: Float, dh: Float, t: Float): Boolean {
        for (i in text.indices) {
            val gx = lx - glyphX[i]
            val ch = text[i]
            if (ch == '\'') {
                if (gx in 0f..t && ly <= dh * 0.32f) return true
                continue
            }
            if (ch !in '0'..'9') continue
            if (gx < 0f || gx > dw) continue
            val bits = DIGITS[ch - '0']
            val g = t * 0.18f
            val mid = dh * 0.5f
            val inH = gx >= t * 0.5f + g && gx <= dw - t * 0.5f - g
            // horizontals
            if (bits and 1 != 0 && inH && ly <= t) return true
            if (bits and 64 != 0 && inH && ly >= mid - t * 0.5f && ly <= mid + t * 0.5f) return true
            if (bits and 8 != 0 && inH && ly >= dh - t) return true
            // verticals
            val left = gx <= t
            val right = gx >= dw - t
            val upper = ly >= g && ly <= mid - g
            val lower = ly >= mid + g && ly <= dh - g
            if (bits and 32 != 0 && left && upper) return true
            if (bits and 2 != 0 && right && upper) return true
            if (bits and 16 != 0 && left && lower) return true
            if (bits and 4 != 0 && right && lower) return true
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
