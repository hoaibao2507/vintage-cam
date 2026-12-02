package com.vintagecam.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Renders every preset over the photos in `samples/` and writes a contact sheet to
 * `samples/out/`, so the look can be judged on the desktop before building the APK.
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
    fun renderContactSheet() {
        val photos = samplesDir.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            ?.sortedBy { it.name }.orEmpty()
        if (photos.isEmpty()) return
        val outDir = File(samplesDir, "out").apply { mkdirs() }

        val cell = 420
        val presets = Presets.ALL
        val cols = presets.size + 1
        val sheet = BufferedImage(cols * cell, photos.size * cell + 30, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(20, 20, 20); g.fillRect(0, 0, sheet.width, sheet.height)
        g.color = Color.WHITE; g.font = Font(Font.MONOSPACED, Font.BOLD, 18)
        g.drawString("ORIGINAL", 10, 21)
        presets.forEachIndexed { i, p -> g.drawString(p.name, (i + 1) * cell + 10, 21) }

        photos.forEachIndexed { row, file ->
            val src = scaleToLongSide(ImageIO.read(file), VintageEngine.REFERENCE_SIZE)
            val w = src.width; val h = src.height
            val base = src.getRGB(0, 0, w, h, null, 0, w)
            drawCell(g, src, 0, row, cell)
            presets.forEachIndexed { col, p ->
                val px = base.copyOf()
                val t0 = System.nanoTime()
                VintageEngine.process(px, w, h, p, seed = 7, parallel = true)
                DateStamp.draw(px, w, h, "'26 12 02")
                val ms = (System.nanoTime() - t0) / 1_000_000
                println("${file.name} ${w}x$h ${p.name}: $ms ms")
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                img.setRGB(0, 0, w, h, px, 0, w)
                if (row == 0 || file.name.startsWith("street")) {
                    ImageIO.write(img, "jpg", File(outDir, "${file.nameWithoutExtension}_${p.id}.jpg"))
                }
                drawCell(g, img, col + 1, row, cell)
            }
        }
        g.dispose()
        ImageIO.write(sheet, "jpg", File(outDir, "contact_sheet.jpg"))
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
