package com.vintagecam.app.camera

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Shared **LiteRT 2.5.0** `CompiledModel` loader with:
 * - **Dedicated single-thread affinity**: `Environment`, `CompiledModel`, `TensorBuffer`s, `run()`,
 *   and `close()` all execute on the same worker thread so OpenGL/OpenCL GPU contexts are never
 *   touched across threads.
 * - **Hardware GPU acceleration** (`litert-gpu` ML Drift, FP16, `Backend.AUTOMATIC`) with
 *   persistent program/shader caching in `codeCacheDir` to eliminate cold-start stalls after first
 *   launch on real phones (skips software SwiftShader OpenGL on emulators, which can hang).
 * - **Automatic fallback to multi-threaded XNNPACK CPU** with persistent weight caching whenever
 *   GPU compilation or runtime support is unavailable.
 * - **Pre-allocated reusable [TensorBuffer] pairs** for zero-allocation repeated inference.
 */
internal class LiteRtRunner private constructor(
    private val context: Context,
    private val assetName: String,
    private val tag: String,
    private val numThreads: Int,
    private val preferFp32Gpu: Boolean = false,
) : AutoCloseable {

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "litert-$assetName").apply { isDaemon = true }
    }

    private var env: Environment? = null
    private var model: CompiledModel? = null
    private var inputBuffers: List<TensorBuffer> = emptyList()
    private var outputBuffers: List<TensorBuffer> = emptyList()
    @Volatile var usesGpu: Boolean = false
        private set
    @Volatile private var closed = false

    private fun ensureInitOnWorker() {
        if (model != null) return
        check(!closed) { "LiteRtRunner($assetName) is closed" }
        val appCtx = context.applicationContext
        val cacheDir = File(appCtx.codeCacheDir, "litert").apply { mkdirs() }
        val weightCache = File(cacheDir, "$assetName.xnnpack_cache").absolutePath
        val localEnv = runCatching { Environment.create(appCtx) }.getOrNull()
        env = localEnv
        val avail = localEnv?.runCatching { getAvailableAccelerators() }?.getOrNull()
        val emu = isEmulator()
        Log.i(tag, "LiteRT 2.5.0 env accelerators=$avail emu=$emu for $assetName")

        // 1) On real devices, try GPU (FP16 + persistent shader cache) with CPU auto-fallback.
        if (!emu && (avail == null || Accelerator.GPU in avail)) {
            val gpuOk = runCatching {
                val opts = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
                    gpuOptions = CompiledModel.GpuOptions(
                        precision = if (preferFp32Gpu) CompiledModel.GpuOptions.Precision.FP32
                        else CompiledModel.GpuOptions.Precision.FP16,
                        backend = CompiledModel.GpuOptions.Backend.AUTOMATIC,
                        serializationDir = cacheDir.absolutePath,
                        modelCacheKey = assetName,
                        serializeProgramCache = true,
                    )
                    cpuOptions = CompiledModel.CpuOptions(
                        numThreads = numThreads,
                        xnnPackWeightCachePath = weightCache,
                    )
                }
                val cm = CompiledModel.create(appCtx.assets, assetName, opts, localEnv)
                val isGpu = runCatching { cm.isNonCpuFullyAccelerated() }.getOrDefault(false)
                val full = runCatching { cm.isFullyAccelerated() }.getOrDefault(false)
                model = cm
                inputBuffers = cm.createInputBuffers()
                outputBuffers = cm.createOutputBuffers()
                usesGpu = isGpu
                Log.i(tag, "CompiledModel($assetName) ready: gpuFull=$isGpu fullyAccel=$full")
            }.onFailure {
                Log.w(tag, "GPU CompiledModel failed for $assetName, falling back to CPU", it)
            }.isSuccess
            if (gpuOk) return
        }

        // 2) Multi-threaded XNNPACK CPU with persistent weight cache.
        val cpuOpts = CompiledModel.Options(Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(
                numThreads = numThreads,
                xnnPackWeightCachePath = weightCache,
            )
        }
        val cm = CompiledModel.create(appCtx.assets, assetName, cpuOpts, localEnv)
        model = cm
        inputBuffers = cm.createInputBuffers()
        outputBuffers = cm.createOutputBuffers()
        usesGpu = false
        Log.i(tag, "CompiledModel($assetName) ready on XNNPACK CPU ($numThreads threads)")
    }

    fun warmUp() {
        worker.submit { ensureInitOnWorker() }.get(15, TimeUnit.SECONDS)
    }

    fun run(input: FloatArray, output: FloatArray) {
        val out = worker.submit(Callable {
            ensureInitOnWorker()
            val cm = model ?: error("CompiledModel not initialized")
            inputBuffers[0].writeFloat(input)
            cm.run(inputBuffers, outputBuffers)
            outputBuffers[0].readFloat()
        }).get(30, TimeUnit.SECONDS)
        val n = minOf(out.size, output.size)
        System.arraycopy(out, 0, output, 0, n)
    }

    fun lastInferenceMs(): Float =
        (model?.lastNativeInferenceDurationNanoseconds ?: 0L) / 1_000_000f

    override fun close() {
        if (closed) return
        closed = true
        runCatching {
            worker.submit {
                runCatching { inputBuffers.forEach { it.close() } }.getOrNull()
                runCatching { outputBuffers.forEach { it.close() } }.getOrNull()
                runCatching { model?.close() }.getOrNull()
                runCatching { env?.close() }.getOrNull()
                inputBuffers = emptyList()
                outputBuffers = emptyList()
                model = null
                env = null
            }.get(5, TimeUnit.SECONDS)
        }.getOrNull()
        worker.shutdown()
        Log.d(tag, "LiteRtRunner closed")
    }

    companion object {
        fun create(
            context: Context,
            assetName: String,
            tag: String,
            numThreads: Int = 4,
            preferFp32Gpu: Boolean = false,
        ): LiteRtRunner =
            LiteRtRunner(context, assetName, tag, numThreads, preferFp32Gpu).also { it.warmUp() }

        private fun isEmulator(): Boolean {
            val fp = Build.FINGERPRINT.lowercase()
            val hw = Build.HARDWARE.lowercase()
            val model = Build.MODEL.lowercase()
            val prod = Build.PRODUCT.lowercase()
            return fp.startsWith("generic") ||
                hw.contains("goldfish") || hw.contains("ranchu") ||
                model.contains("emulator") || model.contains("sdk_gphone") ||
                prod.contains("sdk_gphone") || prod.contains("emulator")
        }
    }
}
