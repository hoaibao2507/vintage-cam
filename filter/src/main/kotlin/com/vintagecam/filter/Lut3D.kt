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

    /**
     * Tetrahedral lookup of an RGB value (0..1); writes the result to out[0..2].
     * Reads 4 cube corners instead of 8 (faster and cleaner diagonal gradients on skin/sky).
     */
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
        val sg = size * 3
        val sb = size * size * 3
        val i000 = (b0 * size + g0) * sg + r0 * 3
        sampleTetra(i000, sg, sb, tr, tg, tb, out)
    }

    /**
     * Same result as [sample] for an input that is an 8-bit level (level / 255), using precomputed
     * axis offsets and fractional coordinates (hot path of the CPU engine).
     */
    fun sample8(r: Int, g: Int, b: Int, out: FloatArray) {
        val ax = axes
        val ar = ax[0]; val ag = ax[1]; val ab = ax[2]
        val i000 = ar.off[r] + ag.off[g] + ab.off[b]
        val sg = size * 3
        val sb = size * size * 3
        sampleTetra(i000, sg, sb, ar.frac[r], ag.frac[g], ab.frac[b], out)
    }

    /** Standard 6-simplex tetrahedral interpolation inside one unit LUT cell. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun sampleTetra(
        i000: Int, sg: Int, sb: Int,
        tr: Float, tg: Float, tb: Float,
        out: FloatArray,
    ) {
        val d = data
        val i111 = i000 + 3 + sg + sb
        val w0: Float; val w1: Float; val w2: Float; val w3: Float
        val p1: Int; val p2: Int
        when {
            tr > tg -> when {
                tg > tb -> {
                    p1 = i000 + 3; p2 = i000 + 3 + sg
                    w0 = 1f - tr; w1 = tr - tg; w2 = tg - tb; w3 = tb
                }
                tr > tb -> {
                    p1 = i000 + 3; p2 = i000 + 3 + sb
                    w0 = 1f - tr; w1 = tr - tb; w2 = tb - tg; w3 = tg
                }
                else -> {
                    p1 = i000 + sb; p2 = i000 + 3 + sb
                    w0 = 1f - tb; w1 = tb - tr; w2 = tr - tg; w3 = tg
                }
            }
            tb > tg -> {
                p1 = i000 + sb; p2 = i000 + sg + sb
                w0 = 1f - tb; w1 = tb - tg; w2 = tg - tr; w3 = tr
            }
            tb > tr -> {
                p1 = i000 + sg; p2 = i000 + sg + sb
                w0 = 1f - tg; w1 = tg - tb; w2 = tb - tr; w3 = tr
            }
            else -> {
                p1 = i000 + sg; p2 = i000 + 3 + sg
                w0 = 1f - tg; w1 = tg - tr; w2 = tr - tb; w3 = tb
            }
        }
        out[0] = d[i000] * w0 + d[p1] * w1 + d[p2] * w2 + d[i111] * w3
        out[1] = d[i000 + 1] * w0 + d[p1 + 1] * w1 + d[p2 + 1] * w2 + d[i111 + 1] * w3
        out[2] = d[i000 + 2] * w0 + d[p1 + 2] * w1 + d[p2 + 2] * w2 + d[i111 + 2] * w3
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

        /** Parses a compact binary LUT (`1-byte size` followed by `size³ × 3` uint8 RGB values). */
        fun parseBinary(bytes: ByteArray): Lut3D {
            require(bytes.isNotEmpty()) { "Empty binary LUT" }
            val size = bytes[0].toInt() and 0xff
            require(size in 2..MAX_SIZE) { "LUT size $size not supported" }
            val expected = 1 + size * size * size * 3
            require(bytes.size == expected) { "Binary LUT has ${bytes.size} bytes, expected $expected" }
            val inv = 1f / 255f
            val data = FloatArray(size * size * size * 3) { i -> (bytes[1 + i].toInt() and 0xff) * inv }
            return Lut3D(size, data)
        }

        /** Loads a compact binary LUT bundled on the JVM/Android classpath (e.g. `luts/grd_r.bin`). */
        fun loadResource(path: String): Lut3D {
            val stream = Lut3D::class.java.classLoader?.getResourceAsStream(path)
                ?: throw IllegalArgumentException("Missing LUT resource: $path")
            return stream.use { parseBinary(it.readBytes()) }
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
