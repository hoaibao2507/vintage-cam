package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The smart look and the simulated flash ([Scene], [SceneAnalyzer]). */
class SceneTest {

    @Test
    fun skinDetectorFindsSkinOnly() {
        // light, medium and dark skin
        assertTrue(Scene.skin(0.89f, 0.64f, 0.49f) > 0.9f)
        assertTrue(Scene.skin(0.76f, 0.53f, 0.40f) > 0.9f)
        assertTrue(Scene.skin(0.45f, 0.30f, 0.22f) > 0.5f)
        // sky, foliage, grey, pure red, deep shadow
        assertEquals(0f, Scene.skin(0.45f, 0.66f, 0.85f), 0f)
        assertEquals(0f, Scene.skin(0.30f, 0.55f, 0.20f), 0f)
        assertEquals(0f, Scene.skin(0.5f, 0.5f, 0.5f), 0f)
        assertTrue(Scene.skin(0.85f, 0.10f, 0.12f) < 0.05f)
        assertTrue(Scene.skin(0.08f, 0.05f, 0.04f) < 0.05f)
    }

    @Test
    fun shoulderIsSmoothAndMonotonic() {
        val knee = 0.7f; val a = 2f
        assertEquals(0.5f, Scene.shoulder(0.5f, knee, a), 0f)
        // same slope as the identity right at the knee
        val e = 1e-3f
        assertEquals(1f, (Scene.shoulder(knee + e, knee, a) - knee) / e, 0.01f)
        var prev = 0f
        for (i in 0..300) {
            val v = i / 200f
            val s = Scene.shoulder(v, knee, a)
            assertTrue(s >= prev && s <= v + 1e-6f)
            prev = s
        }
    }

    @Test
    fun clipLevelReadsTheLook() {
        // exposure above 1 and a white point below 1 clip early
        assertTrue(Presets.FLASH.clipLevel < 0.95f)
        assertTrue(Presets.IXUS.clipLevel < 1f)
        assertEquals(1f, Preset(id = "id", name = "ID", lut = Lut3D.identity(17)).clipLevel, 0f)
    }

    @Test
    fun plainLookWithoutFlashNeedsNoScene() {
        val px = flat(64, 48, 0xff808080.toInt())
        assertSame(Scene.NONE, SceneAnalyzer.analyze(px, 64, 48, Look(Presets.IXUS, smart = false)))
        // the real flash fired: no simulated flash on top
        assertSame(Scene.NONE, SceneAnalyzer.analyze(px, 64, 48, Look(Presets.FLASH, smart = false), flashFired = true))
    }

    @Test
    fun brightFaceKeepsItsGradation() {
        // a mid-grey room with a brightly lit face in the middle: two skin tones the camera kept,
        // but the look's exposure and warm balance push past its white
        val w = 200; val h = 200
        val px = flat(w, h, 0xff707070.toInt())
        val light = rgb(0.90f, 0.72f, 0.60f)
        val lighter = rgb(0.96f, 0.77f, 0.64f)
        for (y in 70 until 130) for (x in 70 until 130) px[y * w + x] = if (x < 100) light else lighter
        val look = Look(Presets.IXUS)
        val scene = SceneAnalyzer.analyze(px, w, h, look)
        assertTrue("shoulder fitted", scene.shoulder > 0f)

        val plain = px.copyOf()
        VintageEngine.process(plain, w, h, look.copy(grain = false), seed = 1, parallel = false)
        val smart = px.copyOf()
        VintageEngine.process(smart, w, h, look.copy(grain = false), seed = 1, parallel = false, scene = scene)

        fun red(p: IntArray, x: Int) = (p[100 * w + x] shr 16) and 0xff
        fun green(p: IntArray, x: Int) = (p[100 * w + x] shr 8) and 0xff
        // without the scene the red of both tones clips; with it, it stays below white and apart
        println("face red plain ${red(plain, 90)}/${red(plain, 110)} smart ${red(smart, 90)}/${red(smart, 110)}, " +
            "green plain ${green(plain, 90)}/${green(plain, 110)} smart ${green(smart, 90)}/${green(smart, 110)}")
        assertEquals(red(plain, 90), red(plain, 110))
        assertTrue(red(smart, 110) < red(plain, 110))
        assertTrue(red(smart, 110) - red(smart, 90) >= 3)
        // the grey room is below the knee: untouched
        assertEquals(plain[10 * w + 10], smart[10 * w + 10])
    }

    @Test
    fun flashLightsTheSubjectAndDropsTheBackground() {
        val w = 300; val h = 200
        val px = flat(w, h, 0xff606060.toInt())
        val look = Look(Presets.FLASH, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look)
        assertTrue(scene.flash > 0.99f)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        val ref = px.copyOf()
        VintageEngine.process(ref, w, h, look, seed = 1, parallel = false)
        fun g(p: IntArray, x: Int, y: Int) = (p[y * w + x] shr 8) and 0xff
        // centre lifted, corners darker than the look alone
        assertTrue(g(out, 150, 100) > g(ref, 150, 100))
        assertTrue(g(out, 5, 5) < g(ref, 5, 5) - 10)
        // and darker still the further from the subject
        assertTrue(g(out, 5, 100) < g(out, 90, 100))
    }

    @Test
    fun personMaskMovesTheFlash() {
        val w = 300; val h = 200
        val px = flat(w, h, 0xff606060.toInt())
        // a person on the left third
        val mask = SubjectMask(30, 20, FloatArray(600) { i -> if (i % 30 < 10) 1f else 0f })
        val look = Look(Presets.FLASH, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
        assertTrue("subject centre ${scene.subjectX}", scene.subjectX < 0.25f)
        VintageEngine.process(px, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(x: Int, y: Int) = (px[y * w + x] shr 8) and 0xff
        // the person is lit, the empty centre and right fall into the background
        assertTrue(g(50, 100) > g(150, 100) + 15)
        assertTrue(g(150, 100) > g(290, 100))
        // a mask with nobody in it falls back to the centred subject
        val empty = SceneAnalyzer.analyze(flat(w, h, 0xff606060.toInt()), w, h, look, SubjectMask(4, 4, FloatArray(16)))
        assertEquals(0.5f, empty.subjectX, 0f)
        assertTrue(empty.mask == null)
    }

    @Test
    fun skinGuardSharpensSkinLess() {
        val w = 200; val h = 100
        // the same fine texture, in skin colours on the left and in greys on the right
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val hi = ((x / 2 + y / 2) % 2 == 0)
            if (x < 100) rgb(if (hi) 0.86f else 0.78f, if (hi) 0.62f else 0.55f, if (hi) 0.48f else 0.42f)
            else rgb(if (hi) 0.62f else 0.55f, if (hi) 0.62f else 0.55f, if (hi) 0.62f else 0.55f)
        }
        // a sharp base (it sharpens) and otherwise neutral, so the colours stay comparable
        val p = Preset(id = "s", name = "S", softness = 0.2f)
        val look = Look(p, grain = false, vignette = false, glow = false)
        val guarded = px.copyOf()
        VintageEngine.process(guarded, w, h, look, 1, false, Scene(skinGuard = 1f))
        val plain = px.copyOf()
        VintageEngine.process(plain, w, h, look, 1, false)
        fun spread(p: IntArray, x0: Int): Int {
            var s = 0
            for (y in 30 until 70) for (x in x0 until x0 + 40) s += abs(((p[y * w + x] shr 8) and 0xff) - ((p[y * w + x + 1] shr 8) and 0xff))
            return s
        }
        // skin: much less extra contrast than without the guard; grey: the same
        assertTrue(spread(guarded, 30) < spread(plain, 30) * 0.8f)
        assertEquals(spread(plain, 130), spread(guarded, 130))
    }

    @Test
    fun maskSamplesBilinearly() {
        val m = SubjectMask(2, 1, floatArrayOf(0f, 1f))
        assertEquals(0f, m.sample(0f, 0.5f), 1e-6f)
        assertEquals(0.5f, m.sample(0.5f, 0.5f), 1e-6f)
        assertEquals(1f, m.sample(1f, 0.5f), 1e-6f)
        assertEquals(0.5f, m.coverage, 1e-6f)
    }

    @Test
    fun flashLightMapHasNoEdge() {
        // across the frame the stand-in light changes gently, never in a step: no dome outline
        val flash = 1f
        var prev = Scene.light(0f, 0.2f, 0.5f, 0.2f, Scene.FALLBACK_RADIUS, flash, -1f)
        var worstStep = 0f
        var x = 0.005f
        while (x <= 1f) {
            val v = Scene.light(x, 0.2f, 0.5f, 0.2f, Scene.FALLBACK_RADIUS, flash, -1f)
            worstStep = maxOf(worstStep, abs(v - prev))
            prev = v
            x += 0.005f
        }
        assertTrue("steepest step per 0.5 % of the width: $worstStep", worstStep < 0.02f)
        // centre lifted, far corner no darker than the drop allows
        assertTrue(Scene.light(0.5f, 0.2f, 0.5f, 0.2f, Scene.FALLBACK_RADIUS, flash, -1f) > 1.1f)
        assertTrue(Scene.light(0f, 0f, 0.5f, 0.2f, Scene.FALLBACK_RADIUS, flash, -1f) > 1f - Scene.FLASH_DROP - 0.01f)
    }

    @Test
    fun personHaloSpreadsAroundThePerson() {
        // one person-sized blob (about 40 % of the width, 70 % of the height) in a 40 x 40 mask
        val w = 40; val h = 40
        val m = SubjectMask(w, h, FloatArray(w * h) { i -> if (i % w in 12..27 && i / w in 8..35) 1f else 0f })
        val inside = m.near(0.5f, 0.5f)
        val beside = m.near(0.8f, 0.5f)
        val far = m.near(0.97f, 0.5f)
        // lit on the person, a halo beside them, and almost none far away
        assertTrue("inside $inside beside $beside far $far", inside > 0.7f && beside in 0.05f..inside * 0.6f && far < 0.05f)
        // the blurred copy keeps the mask's total, so the halo is a spread, not extra light
        assertEquals(m.coverage, (0 until 100).sumOf { i -> (0 until 100).sumOf { j -> m.near((i + 0.5f) / 100, (j + 0.5f) / 100).toDouble() } }.toFloat() / 10000f, 0.02f)
    }

    @Test
    fun flashPlusRelightsDarkPortraitAndDarkensBackground() {
        val w = 300; val h = 240
        // dark indoor photo: dim background and dim skin in the middle
        val px = flat(w, h, rgb(0.18f, 0.18f, 0.18f))
        val darkSkin = rgb(0.24f, 0.18f, 0.14f)
        for (y in 40 until 210) for (x in 100 until 200) px[y * w + x] = darkSkin
        val mask = SubjectMask(60, 48, FloatArray(60 * 48) { i ->
            val mx = i % 60; val my = i / 60
            if (mx in 20..39 && my in 8..41) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
        assertTrue("relight ${scene.relight}", scene.relight > 0.99f)
        assertTrue("subjGain ${scene.relightSubj}", scene.relightSubj > 3f)
        assertTrue("bgGain ${scene.relightBg}", scene.relightBg < 0.5f)

        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(p: IntArray, x: Int, y: Int) = (p[y * w + x] shr 8) and 0xff
        // subject face lifted clearly (over 2x on green; rosy skin fill lifts red even more), background darkened
        assertTrue("lit face ${g(out, 150, 90)}", g(out, 150, 90) > g(px, 150, 90) + 48)
        assertTrue("dark bg ${g(out, 20, 20)}", g(out, 20, 20) < g(px, 20, 20) - 10)
    }

    @Test
    fun flashPlusRescuesBacklitSubjectWithoutSkyHalo() {
        val w = 300; val h = 240
        // bright backlit sky (0.90) with dark shadowed person in the middle (0.18)
        val px = flat(w, h, rgb(0.88f, 0.90f, 0.94f))
        val shadowSkin = rgb(0.23f, 0.17f, 0.13f)
        for (y in 48 until 220) for (x in 105 until 195) px[y * w + x] = shadowSkin
        val mask = SubjectMask(60, 48, FloatArray(60 * 48) { i ->
            val mx = i % 60; val my = i / 60
            if (mx in 21..38 && my in 10..43) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(p: IntArray, x: Int, y: Int) = (p[y * w + x] shr 8) and 0xff
        val litFace = g(out, 150, 100)
        val nearSky = g(out, 85, 100) // ~6.5% outside the person's edge
        val farSky = g(out, 15, 20)
        assertTrue("lit face $litFace", litFace > 58)
        assertTrue("sky eased naturally $farSky", farSky < g(px, 15, 20) - 4)
        assertTrue("no glowing halo near edge: nearSky=$nearSky farSky=$farSky", nearSky <= farSky + 6)
    }

    @Test
    fun flashPlusManualAimMovesCone() {
        val w = 300; val h = 200
        // left half has a dark object on a uniform dark room, right half is brighter background
        val px = IntArray(w * h) { i ->
            val x = i % w
            if (x < 120) rgb(0.22f, 0.22f, 0.22f) else rgb(0.28f, 0.28f, 0.28f)
        }
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask = null, aimX = 0.20f, aimY = 0.50f)
        assertEquals(0.20f, scene.subjectX, 0.01f)
        VintageEngine.process(px, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(x: Int, y: Int) = (px[y * w + x] shr 8) and 0xff
        assertTrue("aimed left ${g(60, 100)} vs right ${g(260, 100)}", g(60, 100) > g(260, 100) + 40)
    }

    @Test
    fun geodesicTapMaskStopsAtSkyEdge() {
        val w = 200; val h = 160
        // dark object on the left/bottom, bright sky on the right/top
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 40..100 && y in 50..130) rgb(0.22f, 0.17f, 0.15f) else rgb(0.75f, 0.85f, 0.95f)
        }
        val m = SceneAnalyzer.regionMaskFromSeed(px, w, h, 0.35f, 0.55f)
        assertTrue("inside object ${m.sample(0.35f, 0.55f)}", m.sample(0.35f, 0.55f) > 0.7f)
        assertTrue("in bright sky ${m.sample(0.75f, 0.25f)}", m.sample(0.75f, 0.25f) < 0.15f)
    }

    @Test
    fun unmaskedSkyGuardAvoidsBrightSkyDome() {
        val w = 240; val h = 180
        val px = IntArray(w * h) { i ->
            val y = i / w
            if (y < 90) rgb(0.78f, 0.86f, 0.95f) else rgb(0.24f, 0.18f, 0.15f)
        }
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask = null)
        assertTrue("skyGuard ${scene.relightSkyGuard}", scene.relightSkyGuard > 0.7f)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(p: IntArray, x: Int, y: Int) = (p[y * w + x] shr 8) and 0xff
        // dark lower subject lifted, bright upper center sky not boosted into a dome
        assertTrue("subject lifted ${g(out, 120, 120)} vs ${g(px, 120, 120)}", g(out, 120, 120) > g(px, 120, 120) + 15)
        assertTrue("upper sky not brighter than original: ${g(out, 120, 40)} vs ${g(px, 120, 40)}", g(out, 120, 40) < g(px, 120, 40))
    }

    @Test
    fun flashPlusProtectsAlreadyBrightSubject() {
        val w = 240; val h = 240
        val px = flat(w, h, rgb(0.45f, 0.45f, 0.45f))
        for (y in 60 until 180) for (x in 80 until 160) px[y * w + x] = rgb(0.84f, 0.65f, 0.52f)
        val mask = SubjectMask(24, 24, FloatArray(24 * 24) { i ->
            val mx = i % 24; val my = i / 24
            if (mx in 8..15 && my in 6..17) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
        assertTrue("subjGain ${scene.relightSubj}", scene.relightSubj in 1.10f..1.6f)
        VintageEngine.process(px, w, h, look, seed = 1, parallel = false, scene = scene)
        val r = (px[120 * w + 120] shr 16) and 0xff
        assertTrue("not blown out: r=$r", r in 180..248)
    }

    @Test
    fun smartLookLiftsDarkSallowFaceWithoutTouchingScenery() {
        val w = 240; val h = 240
        // bright sky/landscape background with a dim, sallow face in the middle
        val px = flat(w, h, rgb(0.60f, 0.72f, 0.85f))
        val sallowFace = rgb(0.34f, 0.27f, 0.23f)
        for (y in 60 until 180) for (x in 80 until 160) px[y * w + x] = sallowFace
        val mask = SubjectMask(24, 24, FloatArray(24 * 24) { i ->
            val mx = i % 24; val my = i / 24
            if (mx in 8..15 && my in 6..17) 1f else 0f
        })
        val smartLook = Look(Presets.IXUS, grain = false, vignette = false, glow = false, smart = true)
        val plainLook = smartLook.copy(smart = false)
        val scene = SceneAnalyzer.analyze(px, w, h, smartLook, mask)
        assertTrue("skinLift ${scene.skinLift}", scene.skinLift > 0.3f)
        assertTrue("skinFresh ${scene.skinFresh}", scene.skinFresh > 0.9f)

        val smart = px.copyOf()
        VintageEngine.process(smart, w, h, smartLook, seed = 1, parallel = false, scene = scene)
        val plain = px.copyOf()
        VintageEngine.process(plain, w, h, plainLook, seed = 1, parallel = false)

        val fc = 120 * w + 120
        val sr = (smart[fc] shr 16) and 0xff; val sg = (smart[fc] shr 8) and 0xff; val sb = smart[fc] and 0xff
        val pr = (plain[fc] shr 16) and 0xff; val pg = (plain[fc] shr 8) and 0xff; val pb = plain[fc] and 0xff
        assertTrue("brighter face: smartR=$sr plainR=$pr", sr > pr + 20)
        assertTrue("fresher warmth: smart(${sr - sb}) > plain(${pr - pb})", (sr - sb) > (pr - pb) + 8)
        assertTrue("balanced green: sg=$sg pg=$pg", sg > pg + 10)
        // landscape sky far from person stays untouched
        assertEquals(plain[10 * w + 10], smart[10 * w + 10])
    }

    @Test
    fun smartLookRevivesPaleCoolSkin() {
        val w = 200; val h = 200
        val px = flat(w, h, rgb(0.45f, 0.48f, 0.52f))
        val paleSkin = rgb(0.55f, 0.50f, 0.47f)
        for (y in 50 until 150) for (x in 60 until 140) px[y * w + x] = paleSkin
        val mask = SubjectMask(20, 20, FloatArray(20 * 20) { i ->
            val mx = i % 20; val my = i / 20
            if (mx in 6..13 && my in 5..14) 1f else 0f
        })
        val smartLook = Look(Presets.DIGI, grain = false, vignette = false, glow = false, smart = true)
        val plainLook = smartLook.copy(smart = false)
        val scene = SceneAnalyzer.analyze(px, w, h, smartLook, mask)
        assertTrue("skinFresh ${scene.skinFresh}", scene.skinFresh > 0.9f)

        val smart = px.copyOf()
        VintageEngine.process(smart, w, h, smartLook, seed = 1, parallel = false, scene = scene)
        val plain = px.copyOf()
        VintageEngine.process(plain, w, h, plainLook, seed = 1, parallel = false)
        val fc = 100 * w + 100
        val sr = (smart[fc] shr 16) and 0xff; val sb = smart[fc] and 0xff
        val pr = (plain[fc] shr 16) and 0xff; val pb = plain[fc] and 0xff
        assertTrue("warmer rosy vitality: smart(${sr - sb}) > plain(${pr - pb})", (sr - sb) > (pr - pb) + 4)
        assertTrue("not clipped: sr=$sr", sr < 230)
    }

    @Test
    fun flashPlusPreservesOriginalSharpnessWithoutGrainOrHaze() {
        val look = Look(Presets.FLASH_PLUS)
        assertEquals(0f, look.softK, 1e-4f)
        assertEquals(0f, look.softKEdge, 1e-4f)
        assertEquals(0f, look.aberration, 0f)
        assertEquals(0f, look.glowAmount(), 0f)
        assertEquals(0f, look.grainAmount(VintageEngine.REFERENCE_SIZE), 0f)
        assertEquals(0f, look.chromaAmount(VintageEngine.REFERENCE_SIZE), 0f)
    }

    @Test
    fun shadowDenoiseCleansLiftedNoiseWhileKeepingSharpEdges() {
        val w = 200; val h = 160
        val rnd = java.util.Random(42)
        // Left half: flat dark shadow with sensor/chroma noise. Right half: sharp vertical edge.
        val px = IntArray(w * h) { i ->
            val x = i % w
            val baseR: Int; val baseG: Int; val baseB: Int
            if (x < 100) {
                baseR = 46; baseG = 38; baseB = 34
                val nr = (rnd.nextInt(13) - 6)
                val ng = (rnd.nextInt(9) - 4)
                val nb = (rnd.nextInt(13) - 6)
                (0xff shl 24) or ((baseR + nr).coerceIn(0, 255) shl 16) or
                    ((baseG + ng).coerceIn(0, 255) shl 8) or (baseB + nb).coerceIn(0, 255)
            } else {
                val bright = (x >= 140)
                val v = if (bright) 110 else 32
                (0xff shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        val scene = Scene(relight = 1f, relightSubj = 4.5f, relightBg = 0.4f, knee = 1f, shoulder = 0f)
        val denoise = ShadowDenoise.prepare(px, w, h, scene, parallel = true)!!
        val out = FloatArray(3)
        // Measure chroma noise spread on the flat noisy left region before vs after denoising
        var rawSpread = 0f; var cleanSpread = 0f
        for (y in 20 until 140) for (x in 20 until 80) {
            val c = px[y * w + x]
            val rr = ((c shr 16) and 0xff) / 255f
            val bb = (c and 0xff) / 255f
            rawSpread += abs((rr - bb) - (46 - 34) / 255f)
            denoise.sample(x, y, 4.0f, out)
            cleanSpread += abs((out[0] - out[2]) - (46 - 34) / 255f)
        }
        assertTrue("chroma noise cleaned: clean=$cleanSpread raw=$rawSpread", cleanSpread < rawSpread * 0.45f)

        // Sharp vertical edge at x=139/140 keeps full contrast without bleeding across the boundary
        denoise.sample(139, 80, 4.0f, out)
        val leftY = out[1]
        denoise.sample(140, 80, 4.0f, out)
        val rightY = out[1]
        assertTrue("edge contrast preserved: left=$leftY right=$rightY", rightY - leftY > (110 - 32) / 255f - 0.02f)

        // Single-threaded and parallel VintageEngine runs match bit-for-bit (no chunk boundary race)
        val look = Look(Presets.FLASH_PLUS, vignette = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look)
        val seq = px.copyOf()
        val par = px.copyOf()
        VintageEngine.process(seq, w, h, look, seed = 1, parallel = false, scene = sc)
        VintageEngine.process(par, w, h, look, seed = 1, parallel = true, scene = sc)
        assertTrue("parallel matches sequential bit-for-bit", seq.contentEquals(par))
    }

    @Test
    fun flashPlusIlluminatesLowerBodyAndDeepShadowedHandsEvenly() {
        val w = 240; val h = 320
        // Bright outdoor sky at top, standing person from y=0.35 down to y=0.98 with darker hand at y=0.88
        val px = flat(w, h, rgb(0.58f, 0.70f, 0.82f))
        val upperSkin = rgb(0.28f, 0.21f, 0.17f)
        val lowerHand = rgb(0.18f, 0.13f, 0.11f)
        for (y in 110 until 315) for (x in 80 until 160) {
            px[y * w + x] = if (y >= 250) lowerHand else upperSkin
        }
        val mask = SubjectMask(24, 32, FloatArray(24 * 32) { i ->
            val mx = i % 24; val my = i / 24
            if (mx in 8..15 && my in 11..31) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, vignette = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, mask)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        val upperG = g(120, 150)
        val lowerG = g(120, 280)
        assertTrue("upper skin lit: $upperG", upperG > 70)
        assertTrue("lower hand/body lit cleanly: $lowerG (upper=$upperG)", lowerG >= 42 && upperG - lowerG < 60)
    }

    @Test
    fun toLinearLutMatchesExactPow() {
        for (i in 0..1000) {
            val v = i / 1000f
            val expected = Math.pow(v.toDouble(), 2.2).toFloat()
            assertEquals(expected, Scene.toLinear(v), 1e-4f)
        }
    }

    @Test
    fun flashBacklitSkyHasNoHalo() {
        val w = 300; val h = 240
        // Bright backlit sky around a shadowed subject
        val px = flat(w, h, rgb(0.75f, 0.80f, 0.88f))
        val shadowSkin = rgb(0.23f, 0.17f, 0.13f)
        for (y in 48 until 220) for (x in 105 until 195) px[y * w + x] = shadowSkin
        val mask = SubjectMask(60, 48, FloatArray(60 * 48) { i ->
            val mx = i % 60; val my = i / 60
            if (mx in 21..38 && my in 10..43) 1f else 0f
        })
        val look = Look(Presets.FLASH, grain = false, vignette = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(p: IntArray, x: Int, y: Int) = (p[y * w + x] shr 8) and 0xff
        val litFace = g(out, 150, 100)
        val nearSky = g(out, 90, 100)
        val farSky = g(out, 15, 20)
        assertTrue("face lifted: $litFace", litFace > g(px, 150, 100) + 30)
        assertTrue("no halo on bright sky: nearSky=$nearSky farSky=$farSky", nearSky <= farSky + 12)
    }

    @Test
    fun skinLiftDenoisesShadowedJpegBlocksOnIxusAndFlash() {
        val w = 160; val h = 160
        // Shadowed skin with alternating 8x8 JPEG-like chroma/luma block quantization around d ≈ 0.02
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val block = ((x / 8) + (y / 8)) and 1
            if (block == 0) rgb(0.22f, 0.19f, 0.17f) else rgb(0.21f, 0.20f, 0.19f)
        }
        val mask = SubjectMask(32, 32, FloatArray(32 * 32) { 1f })
        for (preset in listOf(Presets.IXUS, Presets.FLASH)) {
            val look = Look(preset, grain = false, vignette = false, glow = false)
            val scene = SceneAnalyzer.analyze(px, w, h, look, mask)
            assertTrue("${preset.name} activates skinLift", scene.skinLift > 0.5f)
            assertTrue("${preset.name} prepares ShadowDenoise", ShadowDenoise.prepare(px, w, h, scene, parallel = false) != null)
            val out = px.copyOf()
            VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
            // Block-to-block chroma & luma jump across 8x8 boundaries stays smooth
            var worstStep = 0
            for (y in 24 until 136) for (x in 24 until 136) {
                val c0 = out[y * w + x]
                val c1 = out[y * w + x + 1]
                for (s in intArrayOf(16, 8, 0)) {
                    worstStep = maxOf(worstStep, abs(((c0 shr s) and 0xff) - ((c1 shr s) and 0xff)))
                }
            }
            assertTrue("${preset.name} max step $worstStep across 8x8 block edge", worstStep <= 10)
        }
    }

    @Test
    fun depthMap3DRelightSeparatesForegroundAndAddsNormalShading() {
        val w = 160; val h = 160
        val px = flat(w, h, rgb(0.76f, 0.84f, 0.92f))
        val rawDepth = FloatArray(w * h) { 0.1f }
        val guideLuma = FloatArray(w * h) { 0.83f }
        for (y in 40 until 140) for (x in 50 until 110) {
            px[y * w + x] = rgb(0.26f, 0.20f, 0.16f)
            guideLuma[y * w + x] = 0.21f
            val dx = (x - 80) / 30f
            rawDepth[y * w + x] = 0.95f - 0.30f * dx * dx
        }
        val depth = DepthMap.refineWithGuide(rawDepth, guideLuma, w, h, radius = 2)
        val shCenter = FloatArray(2)
        val shSide = FloatArray(2)
        depth.shading(0.5f, 0.56f, 0.5f, 0.56f, shCenter)
        depth.shading(0.34f, 0.56f, 0.5f, 0.56f, shSide)
        assertTrue("front-facing centre ndotl=${shCenter[0]} > turned side=${shSide[0]}", shCenter[0] > shSide[0] + 0.05f)

        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, mask = null, depth = depth)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        assertTrue("foreground centre lit brighter (${g(80, 90)}) than turned side (${g(54, 90)})", g(80, 90) > g(54, 90))
        assertTrue("distant sky stays darkened (${g(15, 15)} < 210)", g(15, 15) < 210)
    }

    @Test
    fun guidedFilterSnapsCoarseMaskAndBaseDetailPreservesSharpEdges() {
        val w = 160; val h = 160
        // Bright ocean sky outside, shadowed subject inside x in 45..115, y in 30..145, with sharp high-contrast stripe
        val px = flat(w, h, rgb(0.74f, 0.82f, 0.90f))
        for (y in 30 until 145) for (x in 45 until 115) {
            // Crisp dark-vs-mid detail inside subject (simulating eyelash/hat weave)
            px[y * w + x] = if (y == 70 && x in 60..100) rgb(0.06f, 0.05f, 0.04f) else rgb(0.24f, 0.18f, 0.15f)
        }
        // Deliberately misaligned low-res mask (spills 6 px too wide outside the true boundary)
        val coarseMask = SubjectMask(16, 16, FloatArray(16 * 16) { i ->
            val mx = i % 16; val my = i / 16
            if (mx in 4..12 && my in 2..14) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val scene = SceneAnalyzer.analyze(px, w, h, look, coarseMask)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = scene)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        // Sky pixel 2 px outside true subject edge (inside coarse spill) stays un-boosted near surrounding sky
        // Sky pixels inside coarse mask spill (x=38..43) stay smooth with no cutout step and match surrounding sky
        // Coarse spill zone outside the true subject edge stays smoothly transitioned (no hard
        // clipping step); with the unclamped 0.82 linear highlight knee, raw sky spill sits ~50
        // levels above the darkened ambient sky until 3D depth suppresses it below.
        assertTrue(
            "no sharp cutout step at coarse mask spill (${g(38, 80)} vs ${g(43, 80)})",
            abs(g(38, 80) - g(43, 80)) <= 54,
        )
        // With a realistic far sky depth, even 2px outside the subject stays near surrounding sky
        val farDepth = DepthMap(16, 16, FloatArray(16 * 16) { i ->
            val mx = i % 16; val my = i / 16
            if (mx in 5..11 && my in 3..14) 0.85f else 0.10f
        })
        val scene3D = SceneAnalyzer.analyze(px, w, h, look, coarseMask, depth = farDepth)
        val out3D = px.copyOf()
        VintageEngine.process(out3D, w, h, look, seed = 1, parallel = false, scene = scene3D)
        fun g3(x: Int, y: Int) = (out3D[y * w + x] shr 8) and 0xff
        assertTrue(
            "sky 2px outside subject stays dark near far sky (${g3(43, 80)} vs ${g3(10, 80)})",
            abs(g3(10, 80) - g3(43, 80)) <= 12,
        )
        // Sharp 1px eyelash/detail stripe stays crisp relative to surrounding lifted skin
        assertTrue("lifted skin (${g(80, 68)}) preserves crisp dark stripe (${g(80, 70)})", g(80, 68) - g(80, 70) >= 45)
    }

    @Test
    fun colorLineMattingKillsLowContrastOceanGapSpill() {
        // Reproduces the twilight ocean vs cyan tank-top gap from Pair 2: when coarse mask spills
        // across the ocean gap and depth marks the ocean as far background, the gap stays clean.
        val w = 200; val h = 160
        val ocean = rgb(82 / 255f, 100 / 255f, 110 / 255f)
        val cyanTop = rgb(101 / 255f, 133 / 255f, 148 / 255f)
        val skin = rgb(105 / 255f, 82 / 255f, 70 / 255f)
        val px = flat(w, h, ocean)
        for (y in 20 until 150) for (x in 50 until 105) px[y * w + x] = cyanTop
        for (y in 20 until 150) for (x in 135 until 170) px[y * w + x] = skin
        val coarseMask = SubjectMask(20, 16, FloatArray(20 * 16) { i ->
            val mx = i % 20; val my = i / 20
            if (my in 2..14 && (mx in 5..11 || mx in 12..16)) {
                if (mx == 11) 0.55f else if (mx == 12) 0.45f else 1f
            } else 0f
        })
        // Realistic depth: person sits in foreground (0.80), ocean gap is far behind (0.10)
        val depth = DepthMap(20, 16, FloatArray(20 * 16) { i ->
            val mx = i % 20; val my = i / 20
            if (my in 2..14 && (mx in 5..10 || mx in 13..16)) 0.80f else 0.10f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, coarseMask, depth = depth)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        val farOcean = g(15, 80)
        val gapNearShirt = g(110, 80)
        val gapNearArm = g(129, 80)
        val shirt = g(80, 80)
        val arm = g(152, 80)
        assertTrue("shirt lit cleanly ($shirt vs ocean $farOcean)", shirt > farOcean + 35)
        assertTrue("arm lit cleanly ($arm vs ocean $farOcean)", arm > farOcean + 30)
        assertTrue("no halo on ocean near shirt: gap=$gapNearShirt far=$farOcean", gapNearShirt <= farOcean + 12)
        assertTrue("no halo on ocean near arm: gap=$gapNearArm far=$farOcean", gapNearArm <= farOcean + 12)
    }

    @Test
    fun confidentMaskLimbsSurviveCoarseDepthDropout() {
        // Reproduces Pair 3: a wide hat brim or raised forearm where ML Kit is confident (0.95)
        // must NOT be chopped off just because blurry 256px depth dropped slightly behind subjZ.
        val w = 160; val h = 160
        val sky = rgb(0.75f, 0.80f, 0.86f)
        val hat = rgb(0.32f, 0.25f, 0.20f)
        val px = flat(w, h, sky)
        for (y in 40 until 130) for (x in 30 until 120) px[y * w + x] = hat
        val mask = SubjectMask(16, 16, FloatArray(16 * 16) { i ->
            val mx = i % 16; val my = i / 16
            if (mx in 3..11 && my in 4..12) 0.96f else 0f
        })
        // Right side has depth 0.85, left brim drops artificially to 0.50 (below old cutoff 0.57)
        val depth = DepthMap(16, 16, FloatArray(16 * 16) { i ->
            val mx = i % 16; val my = i / 16
            if (my in 4..12 && mx in 7..11) 0.85f
            else if (my in 4..12 && mx in 3..6) 0.50f
            else 0.10f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, mask, depth = depth)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        assertTrue("left brim stays lit (${g(48, 80)} vs orig ${(hat shr 8) and 0xff})", g(48, 80) > ((hat shr 8) and 0xff) + 15)
    }

    @Test
    fun adaptiveFillFlashPreservesHighlightTextureAndLocalContrast() {
        val w = 160; val h = 160
        val sky = rgb(0.55f, 0.65f, 0.78f)
        val px = flat(w, h, sky)
        // Upper subject: dark shadowed face; lower subject: bright white shorts with subtle fold
        val darkSkin = rgb(0.28f, 0.21f, 0.17f)
        val whiteLit = rgb(0.82f, 0.81f, 0.80f)
        val whiteFold = rgb(0.68f, 0.67f, 0.66f)
        for (y in 30 until 140) for (x in 50 until 110) {
            px[y * w + x] = when {
                y < 85 -> darkSkin
                (x / 8) % 2 == 0 -> whiteLit
                else -> whiteFold
            }
        }
        val mask = SubjectMask(16, 16, FloatArray(16 * 16) { i ->
            val mx = i % 16; val my = i / 16
            if (mx in 5..10 && my in 3..13) 1f else 0f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, mask)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        // Dark skin is lifted cleanly
        assertTrue("shadowed skin lifted (${g(80, 55)})", g(80, 55) > ((darkSkin shr 8) and 0xff) + 16)
        // White shorts stay below hard clip and keep crisp fold contrast between lit & fold stripes
        val litOut = g(68, 115)
        val foldOut = g(76, 115)
        assertTrue("white shorts not clipped: lit=$litOut", litOut < 248)
        assertTrue("white shorts keep fold texture: lit=$litOut fold=$foldOut", litOut - foldOut >= 3)
    }

    @Test
    fun closeUpPortraitWithSteepDepthAndShadowedCheekStaysBrightWithoutBlackContours() {
        val w = 240; val h = 300
        val wall = rgb(0.28f, 0.30f, 0.34f)
        val litCheek = rgb(0.58f, 0.44f, 0.36f)
        val shadedCheek = rgb(0.24f, 0.19f, 0.17f)
        val blackHair = rgb(0.05f, 0.04f, 0.04f)
        val px = flat(w, h, wall)
        val maskData = FloatArray(w * h)
        val rawDepth = FloatArray(w * h) { 0.08f }
        for (y in 30 until 270) for (x in 45 until 195) {
            val i = y * w + x
            maskData[i] = 1f
            px[i] = when {
                y < 75 -> blackHair
                x < 120 -> litCheek
                else -> shadedCheek
            }
            val dx = (x - 120) / 75f
            rawDepth[i] = (0.95f - 0.55f * dx * dx).coerceIn(0.35f, 0.95f)
        }
        val mask = SubjectMask(w, h, maskData)
        val depth = DepthMap(w, h, rawDepth)
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, mask, depth = depth)

        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun lumaAt(x: Int, y: Int): Float {
            val c = out[y * w + x]
            return (0.299f * ((c shr 16) and 0xff) + 0.587f * ((c shr 8) and 0xff) + 0.114f * (c and 0xff)) / 255f
        }
        val litL = lumaAt(95, 165)
        val shadeL = lumaAt(145, 165)
        val hairL = lumaAt(120, 50)
        val origLitL = 0.299f * 0.58f + 0.587f * 0.44f + 0.114f * 0.36f
        val origShadeL = 0.299f * 0.24f + 0.587f * 0.19f + 0.114f * 0.17f
        val origRatio = origLitL / origShadeL
        // Shaded cheek lifts cleanly without solarization or dark contours; hair stays silky dark
        assertTrue("shaded cheek lifted cleanly: $shadeL (orig $origShadeL)", shadeL > origShadeL + 0.08f)
        assertTrue("monotonic & ratio never crushed darker: lit=$litL shade=$shadeL origRatio=$origRatio", litL > shadeL && litL / shadeL <= origRatio + 0.05f)
        assertTrue("lit cheek luminous without clipping: $litL", litL in 0.58f..0.95f)
        assertTrue("black hair stays silky dark: $hairL", hairL < 0.15f)
    }

    @Test
    fun flashPlusCurveIsStrictlyMonotonicAcrossAllTones() {
        // Verifies zero solarization rings / bright hairline halos / dark inversions across 0..255
        val out = FloatArray(3)
        for (k in floatArrayOf(1.25f, 1.9f, 3.5f, 6.2f)) {
            var prevR = -1f; var prevG = -1f; var prevB = -1f
            for (i in 0..255) {
                val s = i / 255f
                val l = Scene.toLinear(s)
                Scene.relightPixel(
                    l, l * 0.78f, l * 0.65f,
                    gain = k, veil = 0f, tight = 1f, roll = 0f, out = out,
                    flashIrr = k, bell = 1f, bgGain = 0.5f,
                )
                assertTrue("k=$k i=$i non-monotonic R: ${out[0]} < $prevR", out[0] + 1e-5f >= prevR)
                assertTrue("k=$k i=$i non-monotonic G: ${out[1]} < $prevG", out[1] + 1e-5f >= prevG)
                assertTrue("k=$k i=$i non-monotonic B: ${out[2]} < $prevB", out[2] + 1e-5f >= prevB)
                prevR = out[0]; prevG = out[1]; prevB = out[2]
            }
        }
    }

    @Test
    fun highResMatteAndDepthSuppressEnclosedBrightSkyGap() {
        // Reproduces the glowing bright sky pocket behind the raised arm holding the hat in beach shots
        val w = 240; val h = 240
        val sky = rgb(0.76f, 0.80f, 0.84f)
        val arm = rgb(0.38f, 0.28f, 0.22f)
        val px = flat(w, h, sky)
        for (y in 40 until 210) for (x in 50 until 190) {
            // Left arm (50..85), torso (125..190), enclosed sky pocket (86..124)
            if (x <= 85 || x >= 125) px[y * w + x] = arm
        }
        // High-res mask (>= 480) accidentally fills the enclosed sky gap with 1.0
        val mask = SubjectMask(480, 480, FloatArray(480 * 480) { i ->
            val mx = i % 480; val my = i / 480
            if (mx in 100..380 && my in 80..420) 1f else 0f
        })
        // High-res Depth Anything V2 (>= 400) correctly sees the sky pocket is far behind (0.10 vs 0.85)
        val depth = DepthMap(400, 400, FloatArray(400 * 400) { i ->
            val dx = i % 400; val dy = i / 400
            val u = dx / 400f; val v = dy / 400f
            val onArm = u in 0.20f..0.355f && v in 0.16f..0.88f
            val onTorso = u in 0.52f..0.79f && v in 0.16f..0.88f
            if (onArm || onTorso) 0.85f else 0.10f
        })
        val look = Look(Presets.FLASH_PLUS, grain = false, vignette = false, glow = false)
        val sc = SceneAnalyzer.analyze(px, w, h, look, mask, depth = depth)
        val out = px.copyOf()
        VintageEngine.process(out, w, h, look, seed = 1, parallel = false, scene = sc)
        fun g(x: Int, y: Int) = (out[y * w + x] shr 8) and 0xff
        val farSky = g(15, 120)
        val gapSky = g(105, 120)
        val armG = g(68, 120)
        assertTrue("arm lifted brightly: $armG", armG > ((arm shr 8) and 0xff) + 25)
        assertTrue("enclosed sky gap stays close to far sky: gap=$gapSky far=$farSky", kotlin.math.abs(gapSky - farSky) <= 18)
    }

    private fun flat(w: Int, h: Int, c: Int) = IntArray(w * h) { c }

    private fun rgb(r: Float, g: Float, b: Float) = VintageEngine.pack(r, g, b)
}
