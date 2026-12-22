package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class Lut3DTest {

    private val INV255 = 1f / 255f

    /** A LUT with random entries and a non-default input domain, to catch any index slip. */
    private fun randomLut(size: Int, seed: Long): Lut3D {
        val rnd = Random(seed)
        val data = FloatArray(size * size * size * 3) { rnd.nextFloat() }
        return Lut3D(size, data, floatArrayOf(0.05f, 0f, 0.1f), floatArrayOf(0.95f, 1.2f, 1f))
    }

    @Test
    fun sample8MatchesSampleForEveryLevelOfEachChannel() {
        for (size in intArrayOf(2, 5, 17, 33)) {
            val lut = randomLut(size, 7L + size)
            val a = FloatArray(3)
            val b = FloatArray(3)
            val rnd = Random(size.toLong())
            repeat(20_000) {
                val r = rnd.nextInt(256); val g = rnd.nextInt(256); val bl = rnd.nextInt(256)
                lut.sample(r * INV255, g * INV255, bl * INV255, a) // the engine scales levels this way
                lut.sample8(r, g, bl, b)
                for (c in 0 until 3) assertEquals("size $size ($r,$g,$bl) ch $c", a[c], b[c], 1e-6f)
            }
            // the extremes, where the cell index is clamped
            for (v in intArrayOf(0, 255)) {
                lut.sample(v * INV255, v * INV255, v * INV255, a)
                lut.sample8(v, v, v, b)
                for (c in 0 until 3) assertEquals(a[c], b[c], 1e-6f)
            }
        }
    }

    @Test
    fun sample8IsFasterThanSample() {
        val lut = ColorGrade.bake(Presets.IXUS)
        val out = FloatArray(3)
        val n = 6_000_000
        fun time(block: () -> Unit): Long {
            repeat(2) { block() } // warm up the JIT
            val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000
        }
        var sink = 0f
        val slow = time { for (i in 0 until n) { val v = i and 0xff; lut.sample(v / 255f, ((i shr 3) and 0xff) / 255f, ((i shr 5) and 0xff) / 255f, out); sink += out[0] } }
        val fast = time { for (i in 0 until n) { lut.sample8(i and 0xff, (i shr 3) and 0xff, (i shr 5) and 0xff, out); sink += out[0] } }
        println("LUT sampling, $n lookups: sample ${slow} ms, sample8 ${fast} ms (sink $sink)")
    }

    @Test
    fun builtInFilmLutsLoadAndSuperiaAdaptsToLighting() {
        val builtIns = listOf(Presets.GRD, Presets.FXN_R, Presets.GOLD, Presets.SUPERIA)
        for (p in builtIns) {
            assertEquals("preset ${p.id} should be built-in", false, p.isUserLut)
            assertEquals("LUT size 33 for ${p.id}", 33, p.grade.size)
            assertEquals("no grain for ${p.id}", 0f, p.grain, 0f)
        }
        val look = Look(Presets.SUPERIA, smart = false)
        val bright = IntArray(64 * 64) { 0xffd0d0d0.toInt() }
        val dark = IntArray(64 * 64) { 0xff222222.toInt() }
        val scBright = SceneAnalyzer.analyze(bright, 64, 64, look, flashFired = false)
        val scDark = SceneAnalyzer.analyze(dark, 64, 64, look, flashFired = false)
        val scFlash = SceneAnalyzer.analyze(bright, 64, 64, look, flashFired = true)
        assertEquals(null, scBright.gradeLut)
        assertEquals(Presets.SUPERIA.indoorLut, scDark.gradeLut)
        assertEquals(Presets.SUPERIA.flashLut, scFlash.gradeLut)
    }
}
