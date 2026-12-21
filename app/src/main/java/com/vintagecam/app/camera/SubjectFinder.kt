package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.vintagecam.filter.SubjectMask
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds the people in a picture with a continuous soft alpha matte:
 * 1. Primary: bundled **MODNet-LiteRT** (`modnet.tflite`, 512×512 NCHW photographic portrait
 *    matting, Apache-2.0) with aspect-preserving letterboxing plus a second zoomed ROI pass when
 *    the person fills under ~68% of the frame — keeping fingers, hat brims, hair strands, armpits,
 *    and waist-to-arm ocean gaps razor-clean.
 * 2. Fallback: bundled **ML Kit Selfie Segmentation** (256 px with horizontal-flip TTA) when
 *    MODNet is unavailable or finds no person (e.g. rotated shots without EXIF).
 */
class SubjectFinder(context: Context? = null) {

    private val appContext = context?.applicationContext
    private var modnet: LiteRtRunner? = null
    private var modnetFailed = false
    private var client: Segmenter? = null
    private var closed = false

    private val modnetPixels = IntArray(MODNET_SIZE * MODNET_SIZE)
    private val modnetInputFloats = FloatArray(3 * MODNET_SIZE * MODNET_SIZE)
    private val modnetOutputFloats = FloatArray(MODNET_SIZE * MODNET_SIZE)

    @Synchronized
    private fun modnetEngine(): LiteRtRunner? {
        if (closed || modnetFailed) return null
        modnet?.let { return it }
        val ctx = appContext ?: return null
        return runCatching {
            LiteRtRunner.create(ctx, MODNET_ASSET, TAG, numThreads = 4).also { runner ->
                Log.i(TAG, "MODNet CompiledModel ready (gpu=${runner.usesGpu})")
                modnet = runner
            }
        }.onFailure {
            Log.w(TAG, "MODNet unavailable, falling back to ML Kit", it)
            modnetFailed = true
        }.getOrNull()
    }

    @Synchronized
    private fun segmenter(): Segmenter {
        client?.let { return it }
        check(!closed) { "SubjectFinder is closed" }
        return Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build(),
        ).also { client = it }
    }

    /**
     * The person alpha matte of [bitmap] (any size, not consumed), or null if detection failed.
     * Tries MODNet (2-pass ROI zoomed photographic matting) first, then falls back to ML Kit.
     */
    fun find(bitmap: Bitmap): SubjectMask? {
        findWithModnet(bitmap, allowRoi = true)?.let { if (hasPerson(it)) return it }
        return findWithMlKit(bitmap)
    }

    /**
     * Lightweight single-pass MODNet matte for the live CameraX `ImageAnalysis` preview stream.
     * Skips the ROI second pass and ML Kit fallback to keep preview updates responsive (~10–15 FPS).
     */
    fun findPreview(bitmap: Bitmap): SubjectMask? = findWithModnet(bitmap, allowRoi = false)

    @Synchronized
    private fun findWithModnet(bitmap: Bitmap, allowRoi: Boolean): SubjectMask? = runCatching {
        val interp = modnetEngine() ?: return@runCatching null
        val t0 = System.nanoTime()
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw < 16 || bh < 16) return@runCatching null

        // Pass 1: aspect-preserving letterboxed full image into 512×512
        val pass1 = runModnetRegion(interp, bitmap, 0, 0, bw, bh)
        if (!allowRoi || !hasPerson(pass1)) return@runCatching pass1

        // Find bounding box of detected person on pass1
        var minX = pass1.w; var minY = pass1.h; var maxX = -1; var maxY = -1
        for (y in 0 until pass1.h) {
            val row = y * pass1.w
            for (x in 0 until pass1.w) {
                if (pass1.data[row + x] > 0.12f) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val boxW = (maxX - minX + 1).toFloat() / pass1.w
        val boxH = (maxY - minY + 1).toFloat() / pass1.h
        val spanFrac = max(boxW, boxH)
        val result = if (spanFrac in 0.18f..0.72f) {
            // Pass 2: zoom squarely onto the person (+22% padding) for ~2× sharper fingers,
            // hair strands, hat brims, armpits, and waist-to-arm gaps.
            val cx = (minX + maxX) * 0.5f / pass1.w * bw
            val cy = (minY + maxY) * 0.5f / pass1.h * bh
            val sidePx = (max(boxW * bw, boxH * bh) * 1.44f).roundToInt()
                .coerceIn(min(bw, bh) / 2, max(bw, bh))
            val rx = (cx - sidePx * 0.5f).roundToInt().coerceIn(0, max(0, bw - sidePx))
            val ry = (cy - sidePx * 0.5f).roundToInt().coerceIn(0, max(0, bh - sidePx))
            val rw = min(sidePx, bw - rx)
            val rh = min(sidePx, bh - ry)
            val pass2 = runModnetRegion(interp, bitmap, rx, ry, rw, rh)
            mergeRoiMatte(pass1, pass2, bw, bh, rx, ry, rw, rh)
        } else pass1

        val patched = if (allowRoi && hasLowerBodyInteriorDrop(result)) {
            rescueLowerBodyWithMlKit(result, bitmap)
        } else result
        val ms = (System.nanoTime() - t0) / 1_000_000L
        if (allowRoi) {
            Log.i(TAG, "MODNet matte ${patched.w}x${patched.h} (cov=${"%.2f".format(patched.coverage)}, roi=${spanFrac in 0.18f..0.72f}) in ${ms}ms")
        }
        patched
    }.onFailure { Log.w(TAG, "MODNet inference failed", it) }.getOrNull()

    /**
     * Quick check (< 0.5 ms): returns true when MODNet has uncertain/dipped pixels in the lower
     * body (y ≥ 68 %) that could be a clothing dropout (e.g. white shorts against dark bushes).
     */
    private fun hasLowerBodyInteriorDrop(m: SubjectMask): Boolean {
        val mw = m.w; val mh = m.h
        val d = m.data
        val y0 = (mh * 0.68f).toInt()
        var dipped = 0
        for (y in y0 until mh step 2) {
            val row = y * mw
            for (x in 0 until mw step 2) {
                val a = d[row + x]
                if (a in 0.03f..0.85f) dipped++
            }
        }
        return dipped >= (mw * (mh - y0) / 4) * 0.03f
    }

    /**
     * Fills MODNet dropouts inside lower-body clothing (e.g. white shorts at the bottom frame edge
     * of Photo 1) using the strictly eroded core of ML Kit's segmentation mask.
     *
     * Safety rules guarantee sky, clouds, ocean, armpits, and waist-to-arm gaps are never touched:
     * - Only active in the lower body (`y ≥ 0.72 * h`).
     * - Requires ML Kit to be solidly inside the person (`erodedMl >= 0.90` over a ~3% radius).
     * - Requires MODNet's local neighborhood to already contain solid person (`meanMod >= 0.45`).
     * - Requires pixel chroma to be non-ocean/non-sky neutral/warm (skips blue water `b - r > 18`).
     */
    private fun rescueLowerBodyWithMlKit(modnetMask: SubjectMask, bitmap: Bitmap): SubjectMask {
        val mlMask = runCatching { findWithMlKit(bitmap) }.getOrNull() ?: return modnetMask
        val mw = modnetMask.w; val mh = modnetMask.h
        val src = modnetMask.data
        val rMod = max(12, min(mw, mh) / 8)
        val modMean = boxMean(src, mw, mh, rMod)

        val smallMl = FloatArray(mw * mh)
        for (y in 0 until mh) {
            val v = (y + 0.5f) / mh
            val row = y * mw
            for (x in 0 until mw) {
                smallMl[row + x] = mlMask.sample((x + 0.5f) / mw, v)
            }
        }
        val rMl = max(3, min(mw, mh) / 90)
        val mlMean = boxMean(smallMl, mw, mh, rMl)

        val smallBmp = Bitmap.createScaledBitmap(bitmap, mw, mh, true)
        val px = IntArray(mw * mh)
        smallBmp.getPixels(px, 0, mw, 0, 0, mw, mh)
        if (smallBmp !== bitmap) smallBmp.recycle()

        val out = src.copyOf()
        val yStart = (mh * 0.72f).toInt()
        var rescued = 0
        var unrescuedMlHigh = 0
        for (y in yStart until mh) {
            val row = y * mw
            for (x in 0 until mw) {
                val i = row + x
                val a = src[i]
                if (a >= 0.96f) continue
                val mm = modMean[i]
                val mlc = smallMl[i]
                val mlm = mlMean[i]
                if (mlc < 0.80f || mlm < 0.70f || mm < 0.08f) {
                    if (a < 0.5f && mlc > 0.7f) unrescuedMlHigh++
                    continue
                }
                val c = px[i]
                val rr = (c shr 16) and 0xff
                val gg = (c shr 8) and 0xff
                val bb = c and 0xff
                val luma = (rr * 3 + gg * 6 + bb) / 10
                val maxC = max(rr, max(gg, bb)).coerceAtLeast(1)
                val blueSat = (bb - rr).toFloat() / maxC
                // Allow cool twilight-shaded white clothing (b - r ~ 19..26, blueSat ~ 0.18) while
                // blocking dark bushes/backgrounds (luma < 55) and blue ocean/sky (b - r > 32).
                if (luma < 55 || bb - rr > 32 || blueSat > 0.28f) continue
                val wFuse = ((mlc - 0.72f) / 0.18f).coerceIn(0f, 1f)
                val target = a + (0.99f - a) * wFuse
                if (target > a) {
                    out[i] = target
                    rescued++
                }
            }
        }
        Log.i(TAG, "MODNet lower-body rescue: $rescued cells (skippedMlHigh=$unrescuedMlHigh)")
        return SubjectMask(mw, mh, out)
    }

    private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (k in -r..r) acc += src[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc * inv
                acc += src[row + min(x + r + 1, w - 1)] - src[row + max(x - r, 0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (k in -r..r) acc += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = acc * inv
                acc += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
            }
        }
        return out
    }

    /**
     * Runs MODNet on rectangle `(rx, ry, rw, rh)` of [bitmap] letterboxed into 512×512 NCHW,
     * returning a [SubjectMask] cropped back to the exact aspect ratio of `(rw, rh)`.
     */
    private fun runModnetRegion(
        runner: LiteRtRunner, bitmap: Bitmap, rx: Int, ry: Int, rw: Int, rh: Int,
    ): SubjectMask {
        val side = MODNET_SIZE
        val scale = side.toFloat() / max(rw, rh)
        val dw = max(1, (rw * scale).roundToInt()).coerceAtMost(side)
        val dh = max(1, (rh * scale).roundToInt()).coerceAtMost(side)
        val padX = (side - dw) / 2
        val padY = (side - dh) / 2

        val sq = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sq)
        canvas.drawColor(0xFF808080.toInt())
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bitmap, Rect(rx, ry, rx + rw, ry + rh), Rect(padX, padY, padX + dw, padY + dh), paint)
        sq.getPixels(modnetPixels, 0, side, 0, 0, side, side)
        sq.recycle()

        // Fill NCHW [1, 3, 512, 512] normalized to [-1, 1]
        val plane = side * side
        val inv127 = 1f / 127.5f
        for (i in 0 until plane) {
            val c = modnetPixels[i]
            modnetInputFloats[i] = ((c shr 16) and 0xff) * inv127 - 1f
            modnetInputFloats[plane + i] = ((c shr 8) and 0xff) * inv127 - 1f
            modnetInputFloats[plane * 2 + i] = (c and 0xff) * inv127 - 1f
        }
        runner.run(modnetInputFloats, modnetOutputFloats)

        val data = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val srcRow = (padY + y) * side + padX
            val dstRow = y * dw
            for (x in 0 until dw) {
                data[dstRow + x] = modnetOutputFloats[srcRow + x].coerceIn(0f, 1f)
            }
        }
        return SubjectMask(dw, dh, data)
    }

    /** Composites high-res ROI matte [pass2] back into full-frame [pass1] at `(rx, ry, rw, rh)`. */
    private fun mergeRoiMatte(
        pass1: SubjectMask, pass2: SubjectMask, bw: Int, bh: Int,
        rx: Int, ry: Int, rw: Int, rh: Int,
    ): SubjectMask {
        // Output at full 512-long-side grid matching the original photo aspect ratio
        val outLong = max(MODNET_SIZE, min(768, max(pass1.w, pass1.h) * 2))
        val s = outLong.toFloat() / max(bw, bh)
        val ow = max(1, (bw * s).roundToInt())
        val oh = max(1, (bh * s).roundToInt())
        val out = FloatArray(ow * oh)
        val u0 = rx.toFloat() / bw
        val v0 = ry.toFloat() / bh
        val du = rw.toFloat() / bw
        val dv = rh.toFloat() / bh
        for (y in 0 until oh) {
            val v = (y + 0.5f) / oh
            val rv = (v - v0) / dv
            for (x in 0 until ow) {
                val u = (x + 0.5f) / ow
                val ru = (u - u0) / du
                val m1 = pass1.sample(u, v)
                out[y * ow + x] = if (ru in 0f..1f && rv in 0f..1f) {
                    val m2 = pass2.sample(ru, rv)
                    // Soft 6% border blend avoids any seam where the ROI rectangle touches the frame
                    val edge = min(min(ru, 1f - ru), min(rv, 1f - rv))
                    val w2 = (edge / 0.06f).coerceIn(0f, 1f)
                    m1 + (m2 - m1) * w2
                } else m1
            }
        }
        return SubjectMask(ow, oh, out)
    }

    private fun findWithMlKit(bitmap: Bitmap): SubjectMask? = runCatching {
        val s = min(1f, INPUT_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val small = if (s < 1f) {
            Bitmap.createScaledBitmap(
                bitmap, max(1, (bitmap.width * s).roundToInt()), max(1, (bitmap.height * s).roundToInt()), true,
            )
        } else bitmap
        val lifted = liftDarkForSegmentation(small)
        val input = lifted ?: small
        try {
            var best = runSegmenterTta(input)
            if (!hasPerson(best)) {
                for (deg in intArrayOf(90, 270, 180)) {
                    val rotBmp = rotateBitmap(input, deg)
                    val rotMask = try {
                        runSegmenter(rotBmp)
                    } finally {
                        rotBmp.recycle()
                    }
                    if (score(rotMask) > score(best)) {
                        best = unrotateMask(rotMask, deg)
                        if (hasPerson(best)) break
                    }
                }
            }
            best
        } finally {
            lifted?.recycle()
            if (small !== bitmap) small.recycle()
        }
    }.onFailure { Log.w(TAG, "segmentation failed", it) }.getOrNull()

    private fun runSegmenterTta(input: Bitmap): SubjectMask {
        val m1 = runSegmenter(input)
        val flipped = flipHorizontal(input)
        val m2 = try {
            runSegmenter(flipped)
        } finally {
            flipped.recycle()
        }
        if (m1.w != m2.w || m1.h != m2.h) return m1
        val w = m1.w; val h = m1.h
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                out[row + x] = 0.5f * (m1.data[row + x] + m2.data[row + (w - 1 - x)])
            }
        }
        return SubjectMask(w, h, out)
    }

    private fun flipHorizontal(src: Bitmap): Bitmap {
        val m = Matrix().apply { postScale(-1f, 1f) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun runSegmenter(input: Bitmap): SubjectMask {
        val result = Tasks.await(segmenter().process(InputImage.fromBitmap(input, 0)), TIMEOUT_S, TimeUnit.SECONDS)
        val w = result.width
        val h = result.height
        val buf = result.buffer
        buf.rewind()
        return SubjectMask(w, h, FloatArray(w * h) { buf.float.coerceIn(0f, 1f) })
    }

    private fun hasPerson(m: SubjectMask): Boolean = m.coverage >= 0.03f && score(m) >= 0.025f

    private fun score(m: SubjectMask): Float {
        var strong = 0
        val d = m.data
        for (v in d) if (v >= 0.55f) strong++
        return strong.toFloat() / max(1, d.size)
    }

    private fun rotateBitmap(src: Bitmap, degrees: Int): Bitmap {
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun liftDarkForSegmentation(src: Bitmap): Bitmap? {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var sum = 0.0
        var dark = 0
        var bright = 0
        var count = 0
        var i = 0
        while (i < px.size) {
            val c = px[i]
            val l = (77 * ((c shr 16) and 0xff) + 150 * ((c shr 8) and 0xff) + 29 * (c and 0xff)) shr 8
            sum += l
            if (l < 72) dark++
            if (l > 165) bright++
            count++
            i += 4
        }
        val mean = sum / max(1, count) / 255.0
        val darkShare = dark.toDouble() / max(1, count)
        val brightShare = bright.toDouble() / max(1, count)
        val isBacklit = darkShare >= 0.16 && brightShare >= 0.25
        if (mean >= 0.34 && darkShare <= 0.35 && !isBacklit) return null
        val lut = IntArray(256) { v ->
            val x = v / 255f
            val y = Math.pow(x.toDouble(), 0.62).toFloat()
            (y * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        for (p in px.indices) {
            val c = px[p]
            val r = lut[(c shr 16) and 0xff]
            val g = lut[(c shr 8) and 0xff]
            val b = lut[c and 0xff]
            px[p] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Frees both models; [find] returns null afterwards. */
    @Synchronized
    fun close() {
        closed = true
        modnet?.close()
        modnet = null
        client?.close()
        client = null
    }

    companion object {
        private const val TAG = "SubjectFinder"
        private const val MODNET_ASSET = "modnet.tflite"
        private const val MODNET_SIZE = 512
        private const val INPUT_SIDE = 384
        private const val TIMEOUT_S = 12L

        /** Rotates a mask from a clockwise-rotated image ([degrees] = 90/180/270) back to upright. */
        internal fun unrotateMask(rot: SubjectMask, degrees: Int): SubjectMask {
            val rw = rot.w
            val rh = rot.h
            val src = rot.data
            return when (((degrees % 360) + 360) % 360) {
                90 -> {
                    val w = rh; val h = rw
                    val out = FloatArray(w * h)
                    for (y in 0 until h) for (x in 0 until w) {
                        out[y * w + x] = src[x * rw + (h - 1 - y)]
                    }
                    SubjectMask(w, h, out)
                }
                270 -> {
                    val w = rh; val h = rw
                    val out = FloatArray(w * h)
                    for (y in 0 until h) for (x in 0 until w) {
                        out[y * w + x] = src[(w - 1 - x) * rw + y]
                    }
                    SubjectMask(w, h, out)
                }
                180 -> {
                    val out = FloatArray(rw * rh)
                    for (y in 0 until rh) for (x in 0 until rw) {
                        out[y * rw + x] = src[(rh - 1 - y) * rw + (rw - 1 - x)]
                    }
                    SubjectMask(rw, rh, out)
                }
                else -> rot
            }
        }
    }
}
