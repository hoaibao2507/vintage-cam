package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.vintagecam.filter.DepthMap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Estimates a 3D relative inverse-depth map (`1` = closest, `0` = farthest) using the bundled
 * MiDaS v2.1 small fp16 LiteRT model (`midas_small_256_fp16.tflite`) and refines its edges
 * against the input image luminance via [DepthMap.refineWithGuide].
 */
class DepthFinder(context: Context) {

    private val appContext = context.applicationContext
    private var interpreter: Interpreter? = null
    private var closed = false
    private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
    private val luma = FloatArray(INPUT_SIZE * INPUT_SIZE)
    private val raw = FloatArray(INPUT_SIZE * INPUT_SIZE)
    private val inputBuf: ByteBuffer =
        ByteBuffer.allocateDirect(4 * INPUT_SIZE * INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
    private val outputBuf: ByteBuffer =
        ByteBuffer.allocateDirect(4 * INPUT_SIZE * INPUT_SIZE).order(ByteOrder.nativeOrder())

    @Synchronized
    private fun engine(): Interpreter {
        interpreter?.let { return it }
        check(!closed) { "DepthFinder is closed" }
        val model = loadModelBuffer()
        val opts = Interpreter.Options().apply { setNumThreads(4) }
        return Interpreter(model, opts).also { interpreter = it }
    }

    private fun loadModelBuffer(): MappedByteBuffer {
        appContext.assets.openFd(MODEL_ASSET).use { afd ->
            FileInputStream(afd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
            }
        }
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

        inputBuf.rewind()
        val floats = inputBuf.asFloatBuffer()
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = ((c shr 16) and 0xff) * INV255
            val g = ((c shr 8) and 0xff) * INV255
            val b = (c and 0xff) * INV255
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
            floats.put((r - MEAN_R) / STD_R)
            floats.put((g - MEAN_G) / STD_G)
            floats.put((b - MEAN_B) / STD_B)
        }
        inputBuf.rewind()
        outputBuf.rewind()
        engine().run(inputBuf, outputBuf)
        outputBuf.rewind()
        outputBuf.asFloatBuffer().get(raw)

        val norm = DepthMap.normalizeRobust(raw)
        DepthMap.refineWithGuide(norm, luma, INPUT_SIZE, INPUT_SIZE)
    }.onFailure { Log.w(TAG, "depth estimation failed", it) }.getOrNull()

    /** Frees the interpreter; [find] returns null afterwards. */
    @Synchronized
    fun close() {
        closed = true
        interpreter?.close()
        interpreter = null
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
