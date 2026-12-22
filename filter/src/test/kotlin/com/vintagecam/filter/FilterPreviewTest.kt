package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.time.LocalDate
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Unit checks for the engine, plus a contact sheet: every preset rendered over the photos
 * in `samples/` (not committed), written to `samples/out/`, to judge the look on a desktop.
 */
class FilterPreviewTest {

    private val samplesDir = File(System.getProperty("samples.dir") ?: "samples")

    @Test
    fun rotateRoundTrip() {
        val w = 3; val h = 2
        val src = IntArray(w * h) { it }
        val a = IntArray(6); val b = IntArray(6)
        val w1 = VintageEngine.rotate(src, w, h, 90, false, a)
        assertEquals(2, w1)
        val w2 = VintageEngine.rotate(a, w1, 6 / w1, 270, false, b)
        assertEquals(3, w2)
        assertTrue(src.contentEquals(b))
    }

    @Test
    fun zeroIntensityWithNeutralOpticsKeepsPixels() {
        val px = gradient(64, 48)
        val out = px.copyOf()
        // the user's slider set so that FLASH's own base sharpness comes out neutral
        val look = Look(Presets.FLASH, intensity = 0f, softness = 0.8f / 1.8f - (Presets.FLASH.softness - Look.DEFAULT_SOFTNESS))
        VintageEngine.process(out, 64, 48, look, seed = 1, parallel = false)
        assertMaxDiff(px, out, 1)
    }

    @Test
    fun identityLutKeepsPixels() {
        val px = gradient(64, 48)
        val out = px.copyOf()
        val preset = Preset(id = "id", name = "ID", lut = Lut3D.identity(17))
        val look = Look(preset, grain = false, vignette = false, glow = false, softness = 0.8f / 1.8f)
        VintageEngine.process(out, 64, 48, look, seed = 1, parallel = false)
        assertMaxDiff(px, out, 1)
    }

    @Test
    fun bakedLutMatchesThePipeline() {
        val exact = FloatArray(3); val baked = FloatArray(3)
        for (p in Presets.ALL) {
            if (p.lut != null) continue
            val rnd = java.util.Random(5)
            val n = 4000
            val d = FloatArray(3 * n)
            for (i in 0 until n) {
                val r = rnd.nextFloat(); val g = rnd.nextFloat(); val b = rnd.nextFloat()
                ColorGrade.apply(p, r, g, b, exact)
                p.grade.sample(r, g, b, baked)
                for (c in 0 until 3) d[i * 3 + c] = abs(exact[c].coerceIn(0f, 1f) - baked[c]) * 255f
            }
            d.sort()
            val p99 = d[(d.size * 0.99).toInt()]
            println("${p.name}: LUT vs exact, p99 ${"%.2f".format(p99)}, max ${"%.1f".format(d.last())} levels")
            // invisible almost everywhere; the few larger errors sit on clipped corners of the cube
            assertTrue("${p.name} p99 $p99", p99 < 2f)
            assertTrue("${p.name} max ${d.last()}", d.last() < 16f)
        }
    }

    @Test
    fun neutralHueTuneRoundTrips() {
        val rnd = java.util.Random(9)
        val c = FloatArray(3); val tmp = FloatArray(3)
        repeat(2000) {
            val r = rnd.nextFloat() * 1.2f - 0.05f; val g = rnd.nextFloat(); val b = rnd.nextFloat()
            c[0] = r; c[1] = g; c[2] = b
            ColorGrade.tune(HueTune.NONE, c, tmp)
            assertEquals(r, c[0], 1e-3f); assertEquals(g, c[1], 1e-3f); assertEquals(b, c[2], 1e-3f)
        }
    }

    @Test
    fun hueBandOnlyMovesItsOwnColours() {
        val tune = HueTune(green = HueBand(hue = 20f, sat = -0.5f, lum = -0.2f))
        val tmp = FloatArray(3)
        fun run(r: Float, g: Float, b: Float) = floatArrayOf(r, g, b).also { ColorGrade.tune(tune, it, tmp) }
        fun moved(a: FloatArray, r: Float, g: Float, b: Float) = max(abs(a[0] - r), max(abs(a[1] - g), abs(a[2] - b)))
        // foliage changes a lot
        assertTrue(moved(run(0.30f, 0.55f, 0.20f), 0.30f, 0.55f, 0.20f) > 0.05f)
        // skin, sky, red and grey stay put
        assertTrue(moved(run(0.89f, 0.64f, 0.49f), 0.89f, 0.64f, 0.49f) < 0.004f)
        assertTrue(moved(run(0.45f, 0.66f, 0.85f), 0.45f, 0.66f, 0.85f) < 0.004f)
        assertTrue(moved(run(0.85f, 0.10f, 0.12f), 0.85f, 0.10f, 0.12f) < 0.004f)
        assertTrue(moved(run(0.50f, 0.50f, 0.50f), 0.50f, 0.50f, 0.50f) < 1e-4f)
    }

    @Test
    fun moreChromaStaysInGamut() {
        val tune = HueTune(red = HueBand(sat = 0.8f), orange = HueBand(sat = 0.8f))
        val c = floatArrayOf(0.95f, 0.25f, 0.15f)
        ColorGrade.tune(tune, c, FloatArray(3))
        for (v in c) assertTrue("channel $v", v in -0.002f..1.002f)
        // ...and keeps the hue: red stays the strongest channel, blue the weakest
        assertTrue(c[0] > c[1] && c[1] >= c[2] - 0.01f)
    }

    @Test
    fun aberrationFringesOnlyTowardTheCorners() {
        val w = 401; val h = 301
        // a grid of white lines on black: contrasty edges everywhere
        fun grid() = IntArray(w * h) { i -> if ((i % w) % 40 < 3 || (i / w) % 40 < 3) -1 else 0xff000000.toInt() }
        val px = grid()
        VintageEngine.Aberration.apply(px, w, h, 0.01f, parallel = false)
        val src = grid()
        fun diff(x0: Int, y0: Int, r: Int): Int {
            var d = 0
            for (y in y0 - r..y0 + r) for (x in x0 - r..x0 + r) {
                val i = y * w + x
                d += abs(((px[i] shr 16) and 0xff) - ((src[i] shr 16) and 0xff)) + abs((px[i] and 0xff) - (src[i] and 0xff))
                // green is never touched
                assertEquals((src[i] shr 8) and 0xff, (px[i] shr 8) and 0xff)
            }
            return d
        }
        // the shift grows with the distance from the centre: nothing to speak of there, wide in the corner
        val centre = diff(200, 150, 15)
        val corner = diff(380, 280, 15)
        assertTrue("centre $centre corner $corner", corner > 10 * centre && corner > 2000)
    }

    @Test
    fun edgeSoftnessBlursTheCornersMoreThanTheCentre() {
        val w = 400; val h = 400
        fun texture() = IntArray(w * h) { i ->
            val v = if (((i % w) / 2 + (i / w) / 2) % 2 == 0) 60 else 200
            (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        val p = Preset(id = "e", name = "E", edgeSoftness = 0.5f)
        val px = texture()
        VintageEngine.process(px, w, h, Look(p, grain = false, vignette = false, glow = false, softness = 0.8f / 1.8f), 1, parallel = false)
        fun spread(x0: Int, y0: Int): Int {
            var s = 0
            for (y in y0 until y0 + 20) for (x in x0 until x0 + 20) s += abs((px[y * w + x] and 0xff) - (px[y * w + x + 1] and 0xff))
            return s
        }
        // the centre keeps its contrast, the corner loses much of it
        assertTrue(spread(190, 190) > 2 * spread(5, 5))
    }

    @Test
    fun clumpedGrainIsSmoothBetweenNeighbours() {
        // per-pixel noise changes from one pixel to the next; clumps of ~3 px barely do
        var step = 0f; var spread = 0f
        for (x in 0 until 2000) {
            val a = VintageEngine.valueNoise(x / 3f, 7.5f, 11)
            val b = VintageEngine.valueNoise((x + 1) / 3f, 7.5f, 11)
            step += abs(a - b); spread += abs(a)
        }
        assertTrue("step $step vs spread $spread", step < spread * 0.6f)
        assertTrue(spread / 2000 > 0.1f)
    }

    @Test
    fun parseCubeFile() {
        val text = buildString {
            appendLine("# test")
            appendLine("TITLE \"Swap\"")
            appendLine("LUT_3D_SIZE 2")
            appendLine("DOMAIN_MIN 0 0 0")
            appendLine("DOMAIN_MAX 1 1 1")
            // red/blue swap: output = (b, g, r)
            for (b in 0..1) for (g in 0..1) for (r in 0..1) appendLine("$b $g $r")
        }
        val lut = Lut3D.parseCube(text)
        val out = FloatArray(3)
        lut.sample(0.8f, 0.3f, 0.1f, out)
        assertEquals(0.1f, out[0], 1e-4f)
        assertEquals(0.3f, out[1], 1e-4f)
        assertEquals(0.8f, out[2], 1e-4f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedCube() {
        Lut3D.parseCube("LUT_3D_SIZE 2\n0 0 0\n1 1 1\n")
    }

    @Test
    fun userSharpnessIsAnOffsetFromThePresetBase() {
        val d = Look.DEFAULT_SOFTNESS
        // untouched slider: the preset's own base
        assertEquals(Presets.CYBER.softness, Look(Presets.CYBER).effectiveSoftness, 1e-6f)
        assertEquals(Presets.MEMORY.softness, Look(Presets.MEMORY).effectiveSoftness, 1e-6f)
        assertEquals(d, Look(Presets.IXUS).effectiveSoftness, 1e-6f)
        // the slider moves every look the same distance from its own base
        assertEquals(Presets.CYBER.softness + 0.1f, Look(Presets.CYBER, softness = d + 0.1f).effectiveSoftness, 1e-6f)
        assertEquals(Presets.MEMORY.softness - 0.1f, Look(Presets.MEMORY, softness = d - 0.1f).effectiveSoftness, 1e-6f)
        // ...and the sum stays inside 0..1
        assertEquals(1f, Look(Presets.MEMORY, softness = 1f).effectiveSoftness, 1e-6f)
        assertEquals(0f, Look(Presets.CYBER, softness = 0f).effectiveSoftness, 1e-6f)
        // IXUS and CYBER sharpen at the default setting, MEMORY blurs
        assertTrue(Look(Presets.IXUS).softK > 0f)
        assertTrue(Look(Presets.CYBER).softK > 0f)
        assertTrue(Look(Presets.MEMORY).softK < 0f)
    }

    @Test
    fun microContrastOnlyForLooksThatSetIt() {
        assertTrue(Look(Presets.MEMORY).microK < -0.02f)
        assertEquals(0f, Look(Presets.IXUS).microK, 0f)
        assertEquals(0f, Look(Presets.MEMORY, intensity = 0f).microK, 0f)
        // flattening mid-size detail lowers the local contrast of a textured image
        val w = 400; val h = 400
        fun texture() = IntArray(w * h) { i ->
            val v = if (((i % w) / 6 + (i / w) / 6) % 2 == 0) 90 else 170
            (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        // total variation: how much neighbouring pixels differ, i.e. the local contrast
        fun spread(px: IntArray): Long = (0 until px.size - 1).sumOf { i -> Math.abs((px[i] and 0xff) - (px[i + 1] and 0xff)).toLong() }
        // two otherwise identical neutral looks: only the micro-contrast differs
        val neutral = Preset(id = "n", name = "N")
        val flatter = Preset(id = "f", name = "F", microContrast = 0.7f)
        val plain = texture(); val flat = texture()
        fun look(p: Preset) = Look(p, grain = false, vignette = false, glow = false, softness = 0.8f / 1.8f)
        VintageEngine.process(plain, w, h, look(neutral), seed = 1, parallel = false)
        VintageEngine.process(flat, w, h, look(flatter), seed = 1, parallel = false)
        assertTrue("flattened ${spread(flat)} vs plain ${spread(plain)}", spread(flat) < spread(plain))
    }

    @Test
    fun softnessExtremesStayInRange() {
        for (s in floatArrayOf(0f, 1f)) {
            val px = gradient(300, 200)
            VintageEngine.process(px, 300, 200, Look(Presets.IXUS, softness = s), seed = 3, parallel = true)
            assertTrue(px.all { (it ushr 24) == 0xff })
        }
    }

    @Test
    fun toneMatchOfSameFrameIsIdentity() {
        val px = gradient(256, 256)
        val h = IntArray(768).also { ToneMatch.accumulate(px, px.size, 1, it) }
        val curves = ToneMatch.build(h, h)!!
        for (v in 0 until 768) assertTrue("level $v -> ${curves[v]}", abs(curves[v] - v % 256) <= 1)
    }

    @Test
    fun toneMatchUndoesStillPipelineShift() {
        val preview = gradient(256, 256)
        // a "still" with a darker red curve, weaker green and a blue cast
        val still = IntArray(preview.size) { i ->
            val c = preview[i]
            val r = (255 * Math.pow(((c shr 16) and 0xff) / 255.0, 1.2)).roundToInt()
            val g = (((c shr 8) and 0xff) * 0.9).roundToInt()
            val b = minOf(255, (c and 0xff) + 15)
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        val hs = IntArray(768).also { ToneMatch.accumulate(still, still.size, 1, it) }
        val hp = IntArray(768).also { ToneMatch.accumulate(preview, preview.size, 1, it) }
        val fixed = still.copyOf()
        ToneMatch.apply(fixed, ToneMatch.build(hs, hp)!!)
        var worst = 0
        for (i in preview.indices) {
            if ((preview[i] and 0xff) > 235) continue // blue clipped in the still: not recoverable
            for (s in intArrayOf(16, 8, 0)) {
                worst = max(worst, abs(((preview[i] shr s) and 0xff) - ((fixed[i] shr s) and 0xff)))
            }
        }
        assertTrue("max channel diff after matching $worst", worst <= 8)
    }

    @Test
    fun toneMatchRejectsDifferentScenes() {
        val dark = IntArray(256 * 256) { 0xff101010.toInt() + (it % 16) * 0x010101 }
        val bright = IntArray(256 * 256) { 0xffe0e0e0.toInt() + (it % 16) * 0x010101 }
        val hd = IntArray(768).also { ToneMatch.accumulate(dark, dark.size, 1, it) }
        val hb = IntArray(768).also { ToneMatch.accumulate(bright, bright.size, 1, it) }
        assertTrue(ToneMatch.build(hd, hb) == null)
    }

    @Test
    fun stampFormats() {
        val d = LocalDate.of(2004, 8, 5)
        assertEquals("'04 08 05", StampFormat.SHORT.format(d))
        assertEquals("2004/08/05", StampFormat.ISO.format(d))
        assertEquals("05.08.2004", StampFormat.DOTS.format(d))
        assertEquals("08 05 '04", StampFormat.US.format(d))
    }

    @Test
    fun renderContactSheet() {
        val photos = samplesDir.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            ?.sortedBy { it.name }.orEmpty()
        if (photos.isEmpty()) return
        val outDir = File(samplesDir, "out").apply { mkdirs() }

        val cell = 320
        val presets = Presets.ALL
        val cols = presets.size + 1
        val sheet = BufferedImage(cols * cell, photos.size * cell + 30, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(20, 20, 20); g.fillRect(0, 0, sheet.width, sheet.height)
        g.color = Color.WHITE; g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
        g.drawString("ORIGINAL", 8, 21)
        presets.forEachIndexed { i, p -> g.drawString(p.name, (i + 1) * cell + 8, 21) }

        val stamps = StampFormat.entries.zip(StampColor.entries + StampColor.ORANGE)
        photos.forEachIndexed { row, file ->
            val src = scaleToLongSide(ImageIO.read(file), VintageEngine.REFERENCE_SIZE)
            val w = src.width; val h = src.height
            val base = src.getRGB(0, 0, w, h, null, 0, w)
            drawCell(g, src, 0, row, cell)
            presets.forEachIndexed { col, p ->
                val px = base.copyOf()
                val t0 = System.nanoTime()
                // as the app does it, minus the person mask (no segmentation model on a desktop)
                val look = Look(p)
                val scene = SceneAnalyzer.analyze(px, w, h, look)
                VintageEngine.process(px, w, h, look, seed = 7, parallel = true, scene = scene)
                val (fmt, color) = stamps[(row + col) % stamps.size]
                DateStamp.draw(px, w, h, fmt.format(LocalDate.of(2026, 12, 2)), color)
                val ms = (System.nanoTime() - t0) / 1_000_000
                println("${file.name} ${w}x$h ${p.name}: $ms ms")
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                img.setRGB(0, 0, w, h, px, 0, w)
                if (file.name.startsWith("street")) {
                    ImageIO.write(img, "jpg", File(outDir, "${file.nameWithoutExtension}_${p.id}.jpg"))
                }
                drawCell(g, img, col + 1, row, cell)
            }
        }
        g.dispose()
        ImageIO.write(sheet, "jpg", File(outDir, "contact_sheet.jpg"))
    }

    /**
     * Before/after of the smart look and the simulated flash: per photo, FRESH and FLASH plain,
     * then adapted to the picture. Written to `samples/out/smart_compare.jpg`.
     */
    @Test
    fun renderSmartComparison() {
        val photos = samplesDir.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            ?.sortedBy { it.name }.orEmpty()
        if (photos.isEmpty()) return
        val outDir = File(samplesDir, "out").apply { mkdirs() }
        val cell = 420
        val columns = listOf(
            "DIGI" to (Look(Presets.DIGI, smart = false) to false),
            "DIGI smart" to (Look(Presets.DIGI) to true),
            "FLASH no light" to (Look(Presets.FLASH, smart = false) to false),
            "FLASH smart" to (Look(Presets.FLASH) to true),
        )
        val sheet = BufferedImage(columns.size * cell, photos.size * cell + 30, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(20, 20, 20); g.fillRect(0, 0, sheet.width, sheet.height)
        g.color = Color.WHITE; g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
        columns.forEachIndexed { i, (name, _) -> g.drawString(name, i * cell + 8, 21) }
        photos.forEachIndexed { row, file ->
            val src = scaleToLongSide(ImageIO.read(file), 1600)
            val w = src.width; val h = src.height
            val base = src.getRGB(0, 0, w, h, null, 0, w)
            columns.forEachIndexed { col, (_, spec) ->
                val (look, adapt) = spec
                val px = base.copyOf()
                val scene = if (adapt) SceneAnalyzer.analyze(px, w, h, look) else Scene.NONE
                VintageEngine.process(px, w, h, look, seed = 7, parallel = true, scene = scene)
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                img.setRGB(0, 0, w, h, px, 0, w)
                drawCell(g, img, col, row, cell)
            }
        }
        g.dispose()
        ImageIO.write(sheet, "jpg", File(outDir, "smart_compare.jpg"))
    }

    /**
     * Visual test for FLASH+ vs FLASH on normal, underexposed dark, and backlit photos.
     * Written to `samples/out/flash_plus_compare.jpg`.
     */
    @Test
    fun renderFlashPlusComparison() {
        val photos = samplesDir.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            ?.sortedBy { it.name }.orEmpty()
        if (photos.isEmpty()) return
        val outDir = File(samplesDir, "out").apply { mkdirs() }

        val rows = mutableListOf<Triple<String, BufferedImage, SubjectMask?>>()
        photos.forEach { file ->
            val src = scaleToLongSide(ImageIO.read(file), 1000)
            rows += Triple(file.nameWithoutExtension, src, null)
            if (file.name.startsWith("portrait")) {
                // Dark underexposed version (-2.7 stops in linear light)
                rows += Triple("${file.nameWithoutExtension} DARK", darkenLinear(src, 0.15f), centerPersonMask(src.width, src.height))
                // Backlit version: bright background + shadowed center subject
                rows += Triple("${file.nameWithoutExtension} BACKLIT", makeBacklit(src), centerPersonMask(src.width, src.height))
            }
        }

        val cell = 380
        val columns = listOf("ORIGINAL", "FLASH (old)", "FLASH+ (new)")
        val sheet = BufferedImage(columns.size * cell, rows.size * cell + 30, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(20, 20, 20); g.fillRect(0, 0, sheet.width, sheet.height)
        g.color = Color.WHITE; g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
        columns.forEachIndexed { i, name -> g.drawString(name, i * cell + 8, 21) }

        rows.forEachIndexed { row, (_, src, mask) ->
            val w = src.width; val h = src.height
            val base = src.getRGB(0, 0, w, h, null, 0, w)
            drawCell(g, src, 0, row, cell)
            listOf(Presets.FLASH, Presets.FLASH_PLUS).forEachIndexed { idx, preset ->
                val px = base.copyOf()
                val look = Look(preset)
                val scene = SceneAnalyzer.analyze(px, w, h, look, mask = mask)
                VintageEngine.process(px, w, h, look, seed = 7, parallel = true, scene = scene)
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                img.setRGB(0, 0, w, h, px, 0, w)
                drawCell(g, img, idx + 1, row, cell)
            }
        }
        g.dispose()
        ImageIO.write(sheet, "jpg", File(outDir, "flash_plus_compare.jpg"))
    }

    private fun darkenLinear(src: BufferedImage, factor: Float): BufferedImage {
        val w = src.width; val h = src.height
        val px = src.getRGB(0, 0, w, h, null, 0, w)
        for (i in px.indices) {
            val c = px[i]
            val r = Scene.toSrgb(Scene.toLinear8((c shr 16) and 0xff) * factor)
            val g = Scene.toSrgb(Scene.toLinear8((c shr 8) and 0xff) * factor)
            val b = Scene.toSrgb(Scene.toLinear8(c and 0xff) * factor)
            px[i] = VintageEngine.pack(r, g, b)
        }
        return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, w, h, px, 0, w) }
    }

    private fun makeBacklit(src: BufferedImage): BufferedImage {
        val w = src.width; val h = src.height
        val px = src.getRGB(0, 0, w, h, null, 0, w)
        val m = centerPersonMask(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val c = px[i]
            val wSubj = m.tight((x + 0.5f) / w, (y + 0.5f) / h)
            val factor = 1.0f + (0.14f - 1.0f) * wSubj
            val r = Scene.toSrgb(Scene.toLinear8((c shr 16) and 0xff) * factor + 0.002f * wSubj)
            val g = Scene.toSrgb(Scene.toLinear8((c shr 8) and 0xff) * factor + 0.002f * wSubj)
            val b = Scene.toSrgb(Scene.toLinear8(c and 0xff) * factor + 0.003f * wSubj)
            px[i] = VintageEngine.pack(r, g, b)
        }
        return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, w, h, px, 0, w) }
    }

    private fun centerPersonMask(w: Int, h: Int): SubjectMask {
        val mw = 80; val mh = 80
        return SubjectMask(mw, mh, FloatArray(mw * mh) { i ->
            val u = (i % mw + 0.5f) / mw
            val v = (i / mw + 0.5f) / mh
            val dx = (u - 0.5f) / 0.22f
            val dy = (v - 0.62f) / 0.42f
            if (dx * dx + dy * dy <= 1f) 1f else 0f
        })
    }

    private fun gradient(w: Int, h: Int) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        (0xff shl 24) or ((x * 255 / (w - 1)) shl 16) or ((y * 255 / (h - 1)) shl 8) or ((x + y) % 256)
    }

    private fun assertMaxDiff(a: IntArray, b: IntArray, tol: Int) {
        var worst = 0
        for (i in a.indices) for (s in intArrayOf(16, 8, 0)) {
            worst = max(worst, abs(((a[i] shr s) and 0xff) - ((b[i] shr s) and 0xff)))
        }
        assertTrue("max channel diff $worst > $tol", worst <= tol)
    }

    private fun drawCell(g: java.awt.Graphics2D, img: BufferedImage, col: Int, row: Int, cell: Int) {
        val s = minOf((cell - 8).toFloat() / img.width, (cell - 8).toFloat() / img.height)
        val dw = (img.width * s).roundToInt(); val dh = (img.height * s).roundToInt()
        g.drawImage(img, col * cell + (cell - dw) / 2, 30 + row * cell + (cell - dh) / 2, dw, dh, null)
    }

    private fun scaleToLongSide(src: BufferedImage, target: Int): BufferedImage {
        val s = target.toFloat() / max(src.width, src.height)
        val w = (src.width * s).roundToInt(); val h = (src.height * s).roundToInt()
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }
}
