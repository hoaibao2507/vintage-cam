package com.vintagecam.app.camera

import android.graphics.Bitmap
import android.graphics.Matrix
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
 * Finds the people in a picture with ML Kit's selfie segmentation, whose model ships inside the
 * app (nothing is downloaded). The mask tells the smart look where skin really is (not sand or
 * wood) and the flash light where the subject stands, in saved photos. It runs on a small copy
 * of the picture in roughly 50–150 ms; call it off the main thread.
 */
class SubjectFinder {

    private var client: Segmenter? = null
    private var closed = false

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
     * The person mask of [bitmap] (any size, not consumed), or null if segmentation failed.
     * If the photo is stored sideways/upside-down without EXIF rotation, compares 90°/270°/180°
     * and picks the strongest upright person match, rotating the mask back.
     */
    fun find(bitmap: Bitmap): SubjectMask? = runCatching {
        // the model works at 256 px; a little more keeps the mask's edge where the hair is
        val s = min(1f, INPUT_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val small = if (s < 1f) {
            Bitmap.createScaledBitmap(
                bitmap, max(1, (bitmap.width * s).roundToInt()), max(1, (bitmap.height * s).roundToInt()), true,
            )
        } else bitmap
        // Dark or backlit silhouettes hide the person from the model; lifting shadows on a copy
        // lets segmentation see the outline cleanly without touching the real photo.
        val lifted = liftDarkForSegmentation(small, force = false)
        try {
            var best = bestAcrossOrientations(lifted)
            // If a bright sky hid a dark/hat-shadowed person or limb, retry with forced shadow lift.
            if (score(best) < RETRY_CONFIDENT && lifted === small) {
                val forced = liftDarkForSegmentation(small, force = true)
                try {
                    val alt = bestAcrossOrientations(forced)
                    if (score(alt) > score(best)) best = alt
                } finally {
                    if (forced !== small) forced.recycle()
                }
            }
            best
        } finally {
            if (lifted !== small) lifted.recycle()
            if (small !== bitmap) small.recycle()
        }
    }.onFailure { Log.w(TAG, "segmentation failed", it) }.getOrNull()

    private fun bestAcrossOrientations(input: Bitmap): SubjectMask {
        var best = runSegmenter(input)
        var bestScore = score(best)
        if (bestScore >= CLEAR_UPRIGHT) return best
        // Try both sideways orientations without breaking early on a small false positive.
        for (deg in intArrayOf(90, 270)) {
            val rotBmp = rotateBitmap(input, deg)
            val rotMask = try {
                runSegmenter(rotBmp)
            } finally {
                rotBmp.recycle()
            }
            val sc = score(rotMask)
            if (sc > bestScore) {
                bestScore = sc
                best = unrotateMask(rotMask, deg)
            }
        }
        if (bestScore < MIN_CONFIDENT) {
            val rotBmp = rotateBitmap(input, 180)
            val rotMask = try {
                runSegmenter(rotBmp)
            } finally {
                rotBmp.recycle()
            }
            if (score(rotMask) > bestScore) {
                best = unrotateMask(rotMask, 180)
            }
        }
        return best
    }

    private fun runSegmenter(input: Bitmap): SubjectMask {
        val result = Tasks.await(segmenter().process(InputImage.fromBitmap(input, 0)), TIMEOUT_S, TimeUnit.SECONDS)
        val w = result.width
        val h = result.height
        val buf = result.buffer
        buf.rewind()
        return SubjectMask(w, h, FloatArray(w * h) { buf.float.coerceIn(0f, 1f) })
    }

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

    /**
     * If [src] is dark overall or has many dark shadow pixels (typical of backlit portraits),
     * returns a shadow-lifted copy so ML Kit can see the person clearly; otherwise null unless [force].
     */
    private fun liftDarkForSegmentation(src: Bitmap, force: Boolean): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        if (!force) {
            var sum = 0.0
            var dark = 0
            var count = 0
            var i = 0
            while (i < px.size) {
                val c = px[i]
                val l = (77 * ((c shr 16) and 0xff) + 150 * ((c shr 8) and 0xff) + 29 * (c and 0xff)) shr 8
                sum += l
                if (l < 88) dark++
                count++
                i += 4
            }
            val mean = sum / max(1, count) / 255.0
            val darkShare = dark.toDouble() / max(1, count)
            if (mean >= 0.48 && darkShare <= 0.15) return src
        }
        val lut = IntArray(256) { v ->
            val x = v / 255f
            val y = (4.0f * x) / (1.0f + 3.0f * x)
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

    /** Frees the model; [find] returns null afterwards. */
    @Synchronized
    fun close() {
        closed = true
        client?.close()
        client = null
    }

    companion object {
        private const val TAG = "SubjectFinder"
        private const val INPUT_SIDE = 384
        private const val TIMEOUT_S = 12L
        private const val CLEAR_UPRIGHT = 0.16f
        private const val MIN_CONFIDENT = 0.06f
        private const val RETRY_CONFIDENT = 0.22f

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
