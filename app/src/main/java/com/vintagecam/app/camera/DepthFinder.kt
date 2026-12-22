package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.vintagecam.filter.DepthMap

/**
 * Estimates a high-resolution 3D relative inverse-depth map (`1` = closest, `0` = farthest)
 * using **Depth Anything V2 Small** (`depth_anything_v2_small_wi8_afp32.tflite`, Apache-2.0,
 * fixed NCHW `[1, 3, 518, 686]` → `[1, 518, 686]`, dynamic INT8 weights / FP32 interface) on
 * **LiteRT 2.5.0 `CompiledModel`** (`preferFp32Gpu = true` as recommended by `litert-community`
 * to prevent FP16 depth corruption, with automatic XNNPACK CPU fallback).
 *
 * Falls back to bundled MiDaS small (`midas_small_256_fp16.tflite`) only if Depth Anything V2
 * fails to initialize.
 */
class DepthFinder(context: Context) {

    private val appContext = context.applicationContext
    private var runner: LiteRtRunner? = null
    private var useLegacyMidas = false
    private var closed = false

    private val daPixels = IntArray(DA_W * DA_H)
    private val daLuma = FloatArray(DA_W * DA_H)
    private val daInput = FloatArray(3 * DA_W * DA_H)
    private val daOutput = FloatArray(DA_W * DA_H)

    private val midasPixels = IntArray(MIDAS_SIZE * MIDAS_SIZE)
    private val midasLuma = FloatArray(MIDAS_SIZE * MIDAS_SIZE)
    private val midasInput = FloatArray(3 * MIDAS_SIZE * MIDAS_SIZE)
    private val midasOutput = FloatArray(MIDAS_SIZE * MIDAS_SIZE)

    @Synchronized
    private fun engine(): LiteRtRunner {
        runner?.let { return it }
        check(!closed) { "DepthFinder is closed" }
        val da = runCatching {
            LiteRtRunner.create(appContext, DA_ASSET, TAG, numThreads = 4, preferFp32Gpu = true).also {
                Log.i(TAG, "Depth Anything V2 Small ready (gpu=${it.usesGpu}, ${DA_W}x$DA_H)")
            }
        }.onFailure {
            Log.w(TAG, "Depth Anything V2 Small unavailable, falling back to MiDaS 256", it)
        }.getOrNull()
        if (da != null) {
            useLegacyMidas = false
            runner = da
            return da
        }
        useLegacyMidas = true
        return LiteRtRunner.create(appContext, MIDAS_ASSET, TAG, numThreads = 4).also {
            Log.i(TAG, "MiDaS fallback ready (gpu=${it.usesGpu}, ${MIDAS_SIZE}x$MIDAS_SIZE)")
            runner = it
        }
    }

    /**
     * Computes a refined [DepthMap] for [bitmap] (not consumed), or null if depth inference fails.
     */
    @Synchronized
    fun find(bitmap: Bitmap): DepthMap? = runCatching {
        if (closed) return@runCatching null
        val t0 = System.nanoTime()
        val eng = engine()
        val map = if (!useLegacyMidas) runDepthAnything(eng, bitmap) else runMidas(eng, bitmap)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        Log.i(TAG, "Depth ${map.w}x${map.h} (${if (useLegacyMidas) "MiDaS" else "DepthAnythingV2"}) in ${ms}ms")
        map
    }.onFailure { Log.w(TAG, "depth estimation failed", it) }.getOrNull()

    private fun runDepthAnything(eng: LiteRtRunner, bitmap: Bitmap): DepthMap {
        val scaled = if (bitmap.width == DA_W && bitmap.height == DA_H) bitmap
        else Bitmap.createScaledBitmap(bitmap, DA_W, DA_H, true)
        try {
            scaled.getPixels(daPixels, 0, DA_W, 0, 0, DA_W, DA_H)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        val plane = DA_W * DA_H
        for (i in 0 until plane) {
            val c = daPixels[i]
            val r = ((c shr 16) and 0xff) * INV255
            val g = ((c shr 8) and 0xff) * INV255
            val b = (c and 0xff) * INV255
            daLuma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            // NCHW layout [1, 3, 518, 686]
            daInput[i] = (r - MEAN_R) / STD_R
            daInput[plane + i] = (g - MEAN_G) / STD_G
            daInput[2 * plane + i] = (b - MEAN_B) / STD_B
        }
        eng.run(daInput, daOutput)
        val norm = DepthMap.normalizeRobust(daOutput)
        // Depth Anything V2 edges are already crisp; use a tight joint bilateral pass to snap to luma.
        return DepthMap.refineWithGuide(norm, daLuma, DA_W, DA_H, radius = 2, sigmaS = 1.6f, sigmaR = 0.065f)
    }

    private fun runMidas(eng: LiteRtRunner, bitmap: Bitmap): DepthMap {
        val small = if (bitmap.width == MIDAS_SIZE && bitmap.height == MIDAS_SIZE) bitmap
        else Bitmap.createScaledBitmap(bitmap, MIDAS_SIZE, MIDAS_SIZE, true)
        try {
            small.getPixels(midasPixels, 0, MIDAS_SIZE, 0, 0, MIDAS_SIZE, MIDAS_SIZE)
        } finally {
            if (small !== bitmap) small.recycle()
        }
        var o = 0
        for (i in midasPixels.indices) {
            val c = midasPixels[i]
            val r = ((c shr 16) and 0xff) * INV255
            val g = ((c shr 8) and 0xff) * INV255
            val b = (c and 0xff) * INV255
            midasLuma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            midasInput[o++] = (r - MEAN_R) / STD_R
            midasInput[o++] = (g - MEAN_G) / STD_G
            midasInput[o++] = (b - MEAN_B) / STD_B
        }
        eng.run(midasInput, midasOutput)
        val norm = DepthMap.normalizeRobust(midasOutput)
        return DepthMap.refineWithGuide(norm, midasLuma, MIDAS_SIZE, MIDAS_SIZE)
    }

    /** Frees the compiled model and buffers; [find] returns null afterwards. */
    @Synchronized
    fun close() {
        closed = true
        runner?.close()
        runner = null
    }

    companion object {
        private const val TAG = "DepthFinder"
        private const val DA_ASSET = "depth_anything_v2_small_wi8_afp32.tflite"
        private const val DA_W = 686
        private const val DA_H = 518
        private const val MIDAS_ASSET = "midas_small_256_fp16.tflite"
        private const val MIDAS_SIZE = 256
        private const val INV255 = 1f / 255f
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val STD_R = 0.229f
        private const val STD_G = 0.224f
        private const val STD_B = 0.225f
    }
}
