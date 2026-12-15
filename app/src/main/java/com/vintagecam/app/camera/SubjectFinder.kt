package com.vintagecam.app.camera

import android.graphics.Bitmap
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

    /** The person mask of [bitmap] (any size, not consumed), or null if segmentation failed. */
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
        val lifted = liftDarkForSegmentation(small)
        val input = lifted ?: small
        try {
            val result = Tasks.await(segmenter().process(InputImage.fromBitmap(input, 0)), TIMEOUT_S, TimeUnit.SECONDS)
            val w = result.width
            val h = result.height
            val buf = result.buffer
            buf.rewind()
            SubjectMask(w, h, FloatArray(w * h) { buf.float.coerceIn(0f, 1f) })
        } finally {
            lifted?.recycle()
            if (small !== bitmap) small.recycle()
        }
    }.onFailure { Log.w(TAG, "segmentation failed", it) }.getOrNull()

    /**
     * If [src] is dark overall or has many dark shadow pixels (typical of backlit portraits),
     * returns a shadow-lifted copy so ML Kit can see the person clearly; otherwise null.
     */
    private fun liftDarkForSegmentation(src: Bitmap): Bitmap? {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var sum = 0.0
        var dark = 0
        var count = 0
        var i = 0
        while (i < px.size) {
            val c = px[i]
            val l = (77 * ((c shr 16) and 0xff) + 150 * ((c shr 8) and 0xff) + 29 * (c and 0xff)) shr 8
            sum += l
            if (l < 64) dark++
            count++
            i += 4
        }
        val mean = sum / max(1, count) / 255.0
        val darkShare = dark.toDouble() / max(1, count)
        if (mean >= 0.34 && darkShare <= 0.35) return null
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

    private companion object {
        const val TAG = "SubjectFinder"
        const val INPUT_SIDE = 384
        const val TIMEOUT_S = 3L
    }
}
