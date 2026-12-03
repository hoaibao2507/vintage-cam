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
        try {
            val result = Tasks.await(segmenter().process(InputImage.fromBitmap(small, 0)), TIMEOUT_S, TimeUnit.SECONDS)
            val w = result.width
            val h = result.height
            val buf = result.buffer
            buf.rewind()
            SubjectMask(w, h, FloatArray(w * h) { buf.float.coerceIn(0f, 1f) })
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }.onFailure { Log.w(TAG, "segmentation failed", it) }.getOrNull()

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
