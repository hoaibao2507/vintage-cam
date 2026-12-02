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
        val look = Look(Presets.FLASH, intensity = 0f, softness = 0.8f / 1.8f)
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
                VintageEngine.process(px, w, h, Look(p), seed = 7, parallel = true)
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
