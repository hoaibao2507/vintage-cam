package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** The lens accessories ([Lens]): fisheye and edge blur. */
class LensTest {

    @Test
    fun fisheyeKeepsCentreAndCornersAndSwellsTheMiddle() {
        assertEquals(1f, Lens.fisheyeScale(1f), 1e-5f) // a corner reads the source's corner
        // the middle is read from closer in: it is enlarged
        assertTrue(Lens.fisheyeScale(0f) < 0.65f)
        assertTrue(Lens.fisheyeScale(0.5f) < 1f)
        // the source radius grows with the output radius: no folds
        var prev = 0f
        for (i in 1..100) {
            val rho = i / 100f
            val rs = rho * Lens.fisheyeScale(rho)
            assertTrue(rs > prev)
            prev = rs
        }
    }

    @Test
    fun fisheyeForwardInvertsTheRemap() {
        val w = 400; val h = 300
        val halfDiag = 0.5f * sqrt(w.toFloat() * w + h.toFloat() * h)
        val out = FloatArray(2)
        for ((u, v) in listOf(0.5f to 0.5f, 0.2f to 0.7f, 0.9f to 0.1f, 0.05f to 0.5f)) {
            Lens.fisheyeForward(u, v, w, h, out)
            // read the fisheye picture at the forward point: it must come from (u, v)
            val dx = (out[0] - 0.5f) * w
            val dy = (out[1] - 0.5f) * h
            val s = Lens.fisheyeScale(sqrt(dx * dx + dy * dy) / halfDiag)
            assertEquals(u, 0.5f + (out[0] - 0.5f) * s, 1e-4f)
            assertEquals(v, 0.5f + (out[1] - 0.5f) * s, 1e-4f)
        }
    }

    @Test
    fun fisheyeLeavesAFlatPictureAlone() {
        val w = 64; val h = 48
        val px = IntArray(w * h) { 0xff7a5c40.toInt() }
        Lens.fisheye(px, w, h, parallel = false)
        assertTrue(px.all { it == 0xff7a5c40.toInt() })
    }

    @Test
    fun fisheyeSceneFollowsThePerson() {
        val w = 400; val h = 300
        // a person on the left third
        val mask = SubjectMask(40, 30, FloatArray(1200) { i -> if (i % 40 in 6..12) 1f else 0f })
        val scene = Scene(flash = 1f, subjectX = 0.24f, subjectY = 0.5f, subjectR = 0.15f, mask = mask)
        val bent = Lens.fisheyeScene(scene, w, h)
        // the middle swells, so a subject off to the side moves outward and grows
        assertTrue(bent.subjectX < 0.24f)
        assertEquals(0.5f, bent.subjectY, 1e-4f)
        assertTrue(bent.subjectR > 0.15f)
        // the bent mask is still the person, now further out
        val m = bent.mask!!
        assertTrue(m.sample(0.20f, 0.5f) > 0.5f)
        assertTrue(m.sample(0.5f, 0.5f) < 0.5f)
        assertTrue(Lens.fisheyeScene(Scene.NONE, w, h) === Scene.NONE)
    }

    @Test
    fun edgeBlurSoftensTheCornersOnly() {
        val w = 160; val h = 120
        // fine checkerboard: blurring turns it grey
        val src = IntArray(w * h) { i -> if (((i % w) + (i / w)) % 2 == 0) 0xffffffff.toInt() else 0xff000000.toInt() }
        val plain = Look(Presets.FRESH, intensity = 0f, grain = false, vignette = false, glow = false, smart = false)
        val withBlur = plain.copy(edgeBlur = true)
        val a = src.copyOf()
        val b = src.copyOf()
        VintageEngine.process(a, w, h, plain, seed = 1, parallel = false)
        VintageEngine.process(b, w, h, withBlur, seed = 1, parallel = false)
        fun red(px: IntArray, x: Int, y: Int) = (px[y * w + x] shr 16) and 0xff
        // the middle is untouched
        assertEquals(red(a, w / 2, h / 2), red(b, w / 2, h / 2))
        // a corner pixel has gone to grey
        assertTrue(abs(red(b, 1, 1) - 128) < 30)
        assertEquals(0f, Lens.edgeWeight(0f), 0f)
        assertEquals(1f, Lens.edgeWeight(1f), 0f)
    }

    @Test
    fun accessoriesAreOffInTheOriginal() {
        val look = Look(Presets.IXUS, fisheye = true, edgeBlur = true).original()
        assertFalse(look.fisheye)
        assertFalse(look.edgeBlur)
    }
}
