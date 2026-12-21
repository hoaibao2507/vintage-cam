package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.vintagecam.filter.DepthMap

/**
 * Estimates a 3D relative inverse-depth map (`1` = closest, `0` = farthest) using the bundled
 * MiDaS v2.1 small fp16 LiteRT model (`midas_small_256_fp16.tflite`) on **LiteRT 2.5.0
 * `CompiledModel`** (GPU FP16 with automatic XNNPACK CPU fallback + caching) and refines its edges
 * against the input image luminance via [DepthMap.refineWithGuide].
 */
class DepthFinder(context: Context) {

    private val appContext = context.applicationContext
    private var runner: LiteRtRunner? = null
    private var closed = false
    private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
    private val luma = FloatArray(INPUT_SIZE * INPUT_SIZE)
    private val inputFloats = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
    private val raw = FloatArray(INPUT_SIZE * INPUT_SIZE)

    @Synchronized
    private fun engine(): LiteRtRunner {
        runner?.let { return it }
        check(!closed) { "DepthFinder is closed" }
        return LiteRtRunner.create(appContext, MODEL_ASSET, TAG, numThreads = 4).also { runner = it }
    }

    /**
     * Computes a refined [DepthMap] for [bitmap] (not consumed), or null if depth inference fails.
     */
    @Synchronized
    fun find(bitmap: Bitmap): DepthMap? = runCatching {
        if (closed) return@runCatching null
        val small = if (bitmap.width == INPUT_SIZE && bitmap.height == INPUT_SIZE) bitmap
        else Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        try {
            small.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        } finally {
            if (small !== bitmap) small.recycle()
        }

        var o = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = ((c shr 16) and 0xff) * INV255
            val g = ((c shr 8) and 0xff) * INV255
            val b = (c and 0xff) * INV255
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            inputFloats[o++] = (r - MEAN_R) / STD_R
            inputFloats[o++] = (g - MEAN_G) / STD_G
            inputFloats[o++] = (b - MEAN_B) / STD_B
        }
        val eng = engine()
        eng.run(inputFloats, raw)

        val norm = DepthMap.normalizeRobust(raw)
        DepthMap.refineWithGuide(norm, luma, INPUT_SIZE, INPUT_SIZE)
    }.onFailure { Log.w(TAG, "depth estimation failed", it) }.getOrNull()

    /** Frees the compiled model and buffers; [find] returns null afterwards. */
    @Synchronized
    fun close() {
        closed = true
        runner?.close()
        runner = null
    }

    companion object {
        private const val TAG = "DepthFinder"
        private const val MODEL_ASSET = "midas_small_256_fp16.tflite"
        private const val INPUT_SIZE = 256
        private const val INV255 = 1f / 255f
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val STD_R = 0.229f
        private const val STD_G = 0.224f
        private const val STD_B = 0.225f
    }
}
