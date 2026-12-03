package com.vintagecam.filter

import kotlin.math.min

/**
 * A 3D colour lookup table as found in Adobe/Resolve `.cube` files.
 * [data] holds RGB triplets with red changing fastest, then green, then blue.
 */
class Lut3D(
    val size: Int,
    val data: FloatArray,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
) {
    init {
        require(size in 2..MAX_SIZE) { "LUT size $size not supported" }
        require(data.size == size * size * size * 3) { "LUT data has wrong length" }
    }

    /** Trilinear lookup of an RGB value (0..1); writes the result to out[0..2]. */
    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val n1 = size - 1
        val fr = norm(r, 0) * n1
        val fg = norm(g, 1) * n1
        val fb = norm(b, 2) * n1
        val r0 = min(fr.toInt(), n1 - 1)
        val g0 = min(fg.toInt(), n1 - 1)
        val b0 = min(fb.toInt(), n1 - 1)
        val tr = fr - r0
        val tg = fg - g0
        val tb = fb - b0
        for (c in 0 until 3) {
            val c000 = at(r0, g0, b0, c); val c100 = at(r0 + 1, g0, b0, c)
            val c010 = at(r0, g0 + 1, b0, c); val c110 = at(r0 + 1, g0 + 1, b0, c)
            val c001 = at(r0, g0, b0 + 1, c); val c101 = at(r0 + 1, g0, b0 + 1, c)
            val c011 = at(r0, g0 + 1, b0 + 1, c); val c111 = at(r0 + 1, g0 + 1, b0 + 1, c)
            val x00 = c000 + (c100 - c000) * tr
            val x10 = c010 + (c110 - c010) * tr
            val x01 = c001 + (c101 - c001) * tr
            val x11 = c011 + (c111 - c011) * tr
            val y0 = x00 + (x10 - x00) * tg
            val y1 = x01 + (x11 - x01) * tg
            out[c] = y0 + (y1 - y0) * tb
        }
    }

    /**
     * Same result as [sample] for an input that is an 8-bit level (level / 255), but the grid cell
     * and the fraction of every level are looked up in tables instead of recomputed per pixel. A
     * photo is millions of 8-bit samples, so this is the hot path of the CPU engine.
     */
    fun sample8(r: Int, g: Int, b: Int, out: FloatArray) {
        val ax = axes
        val ar = ax[0]; val ag = ax[1]; val ab = ax[2]
        val tr = ar.frac[r]; val tg = ag.frac[g]; val tb = ab.frac[b]
        val d = data
        val i000 = ar.off[r] + ag.off[g] + ab.off[b]
        val sg = size * 3
        val sb = size * size * 3
        val i100 = i000 + 3
        val i010 = i000 + sg
        val i110 = i010 + 3
        val i001 = i000 + sb
        val i101 = i001 + 3
        val i011 = i001 + sg
        val i111 = i011 + 3
        for (c in 0 until 3) {
            val c000 = d[i000 + c]; val c100 = d[i100 + c]
            val c010 = d[i010 + c]; val c110 = d[i110 + c]
            val c001 = d[i001 + c]; val c101 = d[i101 + c]
            val c011 = d[i011 + c]; val c111 = d[i111 + c]
            val x00 = c000 + (c100 - c000) * tr
            val x10 = c010 + (c110 - c010) * tr
            val x01 = c001 + (c101 - c001) * tr
            val x11 = c011 + (c111 - c011) * tr
            val y0 = x00 + (x10 - x00) * tg
            val y1 = x01 + (x11 - x01) * tg
            out[c] = y0 + (y1 - y0) * tb
        }
    }

    /** For one colour channel: the data offset of the lower grid cell and the position inside it, per 8-bit level. */
    private class Axis(val off: IntArray, val frac: FloatArray)

    private val axes: Array<Axis> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val n1 = size - 1
        Array(3) { c ->
            val stride = when (c) { 0 -> 3; 1 -> size * 3; else -> size * size * 3 }
            val off = IntArray(256)
            val frac = FloatArray(256)
            for (v in 0 until 256) {
                val f = norm(v * (1f / 255f), c) * n1
                val i0 = min(f.toInt(), n1 - 1)
                off[v] = i0 * stride
                frac[v] = f - i0
            }
            Axis(off, frac)
        }
    }

    private fun norm(v: Float, c: Int): Float =
        ((v - domainMin[c]) / (domainMax[c] - domainMin[c])).coerceIn(0f, 1f)

    @Suppress("NOTHING_TO_INLINE")
    private inline fun at(r: Int, g: Int, b: Int, c: Int): Float = data[((b * size + g) * size + r) * 3 + c]

    companion object {
        const val MAX_SIZE = 65

        /** Parses the text of a `.cube` file. Throws [IllegalArgumentException] on bad input. */
        fun parseCube(text: String): Lut3D {
            var size = 0
            var data: FloatArray? = null
            var n = 0
            val dMin = floatArrayOf(0f, 0f, 0f)
            val dMax = floatArrayOf(1f, 1f, 1f)
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(Regex("\\s+"))
                val key = parts[0].uppercase()
                when {
                    key == "TITLE" -> Unit
                    key == "LUT_1D_SIZE" -> throw IllegalArgumentException("1D LUT không được hỗ trợ, cần LUT 3D")
                    key == "LUT_3D_SIZE" -> {
                        size = parts.getOrNull(1)?.toIntOrNull()
                            ?: throw IllegalArgumentException("LUT_3D_SIZE không hợp lệ")
                        require(size in 2..MAX_SIZE) { "LUT_3D_SIZE $size quá lớn (tối đa $MAX_SIZE)" }
                        data = FloatArray(size * size * size * 3)
                    }
                    key == "DOMAIN_MIN" -> readTriple(parts, dMin)
                    key == "DOMAIN_MAX" -> readTriple(parts, dMax)
                    key == "LUT_3D_INPUT_RANGE" -> {
                        val lo = parts[1].toFloat(); val hi = parts[2].toFloat()
                        dMin.fill(lo); dMax.fill(hi)
                    }
                    key[0].isDigit() || key[0] == '-' || key[0] == '.' -> {
                        val d = data ?: throw IllegalArgumentException("Thiếu LUT_3D_SIZE trước dữ liệu")
                        require(parts.size >= 3) { "Dòng dữ liệu không đủ 3 giá trị: $line" }
                        require(n + 3 <= d.size) { "File có nhiều dữ liệu hơn LUT_3D_SIZE" }
                        d[n++] = parts[0].toFloat(); d[n++] = parts[1].toFloat(); d[n++] = parts[2].toFloat()
                    }
                    else -> Unit // unknown keyword: ignore, like most readers do
                }
            }
            val d = data ?: throw IllegalArgumentException("Không phải file .cube 3D")
            require(n == d.size) { "File thiếu dữ liệu: có ${n / 3}, cần ${d.size / 3} dòng" }
            return Lut3D(size, d, dMin, dMax)
        }

        private fun readTriple(parts: List<String>, into: FloatArray) {
            require(parts.size >= 4) { "Thiếu giá trị cho ${parts[0]}" }
            for (i in 0 until 3) into[i] = parts[i + 1].toFloat()
        }

        /** An identity LUT, handy for tests. */
        fun identity(size: Int): Lut3D {
            val d = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                d[i++] = r / (size - 1f); d[i++] = g / (size - 1f); d[i++] = b / (size - 1f)
            }
            return Lut3D(size, d)
        }
    }
}
