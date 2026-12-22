package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [Look] helpers used by the app. */
class LookTest {

    @Test
    fun originalLeavesThePictureAlone() {
        for (preset in Presets.ALL) {
            // whatever the user's sharpness slider says
            for (softness in floatArrayOf(0f, Look.DEFAULT_SOFTNESS, 1f)) {
                val o = Look(preset, intensity = 0.8f, softness = softness).original()
                assertEquals(preset.id, 0f, o.softK, 1e-4f)
                assertEquals(preset.id, 0f, o.softKEdge, 1e-4f)
                assertEquals(0f, o.microK, 0f)
                assertEquals(0f, o.aberration, 0f)
                assertEquals(0f, o.flashAmount, 0f)
                assertEquals(0f, o.relightAmount, 0f)
                assertEquals(0f, o.vignetteAmount(), 0f)
                assertEquals(0f, o.glowAmount(), 0f)
                assertEquals(0f, o.grainAmount(1440), 0f)
                assertEquals(0f, o.chromaAmount(1440), 0f)
            }
        }
    }

    @Test
    fun originalKeepsPixelsOnTheCpu() {
        val w = 16
        val h = 12
        val px = IntArray(w * h) { i -> (0xff shl 24) or ((i * 7 % 256) shl 16) or ((i * 13 % 256) shl 8) or (i * 29 % 256) }
        val before = px.copyOf()
        VintageEngine.process(px, w, h, Look(Presets.MEMORY).original(), seed = 1, parallel = false)
        // a box blur and LUT round trip may move a level or so; nothing more
        val maxDiff = px.indices.maxOf { i ->
            maxOf(
                kotlin.math.abs((px[i] shr 16 and 0xff) - (before[i] shr 16 and 0xff)),
                kotlin.math.abs((px[i] shr 8 and 0xff) - (before[i] shr 8 and 0xff)),
                kotlin.math.abs((px[i] and 0xff) - (before[i] and 0xff)),
            )
        }
        assertTrue("original() changed pixels by $maxDiff levels", maxDiff <= 2)
    }

    @Test
    fun keepOriginalSharpnessRemovesDegradationAcrossAllPresets() {
        for (preset in Presets.ALL) {
            for (softness in floatArrayOf(0f, Look.DEFAULT_SOFTNESS, 1f)) {
                val sharp = Look(preset, intensity = 0.85f, softness = softness).keepOriginalSharpness()
                assertEquals(preset.id, 0f, sharp.softK, 1e-4f)
                assertEquals(preset.id, 0f, sharp.softKEdge, 1e-4f)
                assertEquals(0f, sharp.microK, 0f)
                assertEquals(0f, sharp.aberration, 0f)
                assertEquals(0f, sharp.glowAmount(), 0f)
                assertEquals(0f, sharp.grainAmount(4000), 0f)
                assertEquals(0f, sharp.chromaAmount(4000), 0f)
                assertEquals(preset.flash * 0.85f, sharp.flashAmount, 1e-6f)
                assertEquals(preset.flashRelight * 0.85f, sharp.relightAmount, 1e-6f)
            }
        }
    }

    @Test
    fun isoNoiseScalesAround400() {
        val noisy = Preset(id = "noisy", name = "NOISY", grain = 0.04f, chromaNoise = 0.03f)
        val base = Look(noisy)
        assertEquals(1f, base.isoGrainScale(), 1e-5f)
        assertEquals(1f, base.isoChromaScale(), 1e-5f)
        assertEquals(1f, base.copy(iso = 400).isoGrainScale(), 1e-4f)
        assertEquals(1f, base.copy(iso = 400).isoChromaScale(), 1e-4f)
        val lo = base.copy(iso = 100)
        val hi = base.copy(iso = 1600)
        assertTrue(lo.isoGrainScale() < 0.7f)
        assertTrue(lo.isoChromaScale() < 0.55f)
        assertTrue(hi.isoGrainScale() > 1.7f)
        assertTrue(hi.isoChromaScale() > 2.0f)
        assertTrue(hi.grainAmount(2592) > base.grainAmount(2592))
        assertTrue(lo.chromaAmount(2592) < base.chromaAmount(2592))
    }
}
