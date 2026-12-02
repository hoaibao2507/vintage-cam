package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.SaveLocation
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.app.settings.WhiteBalance
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Look
import com.vintagecam.filter.Presets
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.StampFormat
import com.vintagecam.filter.ToneMatch
import com.vintagecam.filter.VintageEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Wraps CameraX. Two viewfinder modes:
 * - SMOOTH: Preview → [GlViewfinder] shader, full resolution and frame rate.
 * - LCD: small ImageAnalysis frames run through [VintageEngine] on the CPU — the
 *   slightly laggy, low-res look of an old camera's screen.
 * Photos are always developed by [VintageEngine] via [PhotoDeveloper].
 */
class VintageCamera(private val context: Context) {

    class Shot(val uri: Uri, val thumbnail: Bitmap)
    data class ZoomInfo(val ratio: Float = 1f, val min: Float = 1f, val max: Float = 1f)
    /** [folder] is the MediaStore relative path photos are saved to, e.g. "DCIM/Camera". */
    data class Output(val longSide: Int, val ratio: AspectRatio, val jpegQuality: Int, val folder: String)
    data class Stamp(val format: StampFormat, val color: StampColor, val date: LocalDate?) {
        fun text(fallback: LocalDate = LocalDate.now()): String = format.format(date ?: fallback)
    }

    private val _lcdFrame = MutableStateFlow<Bitmap?>(null)
    val lcdFrame: StateFlow<Bitmap?> = _lcdFrame
    private val _zoom = MutableStateFlow(ZoomInfo())
    val zoom: StateFlow<ZoomInfo> = _zoom

    @Volatile var look: Look = Look(Presets.IXUS)
    @Volatile var stamp: Stamp? = null
    @Volatile var output: Output = Output(VintageEngine.REFERENCE_SIZE, AspectRatio.R4_3, 95, SaveLocation.CAMERA.relativePath)

    @Volatile var lensFacing: Int = CameraSelector.LENS_FACING_BACK
        private set
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var targetRotation = Surface.ROTATION_0
    private var ev = 0f
    private var wb = WhiteBalance.AUTO

    private var camera: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var capture: ImageCapture? = null
    private var reference: ImageAnalysis? = null
    private var boundOwner: LifecycleOwner? = null

    /** RGB histogram of the latest preview-pipeline frame, and when it was taken. */
    @Volatile private var refHist: IntArray? = null
    @Volatile private var refTime = 0L

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val developExecutor = Executors.newSingleThreadExecutor()
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    // LCD viewfinder buffers (only touched on analysisExecutor).
    private var rgba = ByteArray(0)
    private var px = IntArray(0)
    private var rotated = IntArray(0)
    private val pool = arrayOfNulls<Bitmap>(3)
    private var poolIndex = 0
    private var frameNo = 0

    val hasFlashUnit: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true
    val isFront: Boolean get() = lensFacing == CameraSelector.LENS_FACING_FRONT

    fun bind(owner: LifecycleOwner, lens: Int, mode: ViewfinderMode, glView: GlViewfinder?, onError: (String) -> Unit) {
        lensFacing = lens
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                val selector = CameraSelector.Builder().requireLensFacing(lens).build()
                boundOwner?.let { o -> camera?.cameraInfo?.zoomState?.removeObservers(o) }
                provider.unbindAll()
                camera = null; preview = null; analysis = null; capture = null
                reference?.clearAnalyzer()
                reference = null
                refHist = null
                _lcdFrame.value = null

                val useCases = mutableListOf<UseCase>()
                if (mode == ViewfinderMode.SMOOTH && glView != null) {
                    val p = Preview.Builder()
                        .setResolutionSelector(resolution(Size(1440, 1080)))
                        .build()
                    p.setSurfaceProvider(glView.surfaceProvider)
                    preview = p
                    useCases += p
                    // Tiny frames from the same preview pipeline: the tone reference that
                    // makes saved photos match what the viewfinder showed.
                    val r = ImageAnalysis.Builder()
                        .setResolutionSelector(resolution(Size(320, 240)))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    r.setAnalyzer(analysisExecutor, ::onReference)
                    reference = r
                    useCases += r
                } else {
                    val a = ImageAnalysis.Builder()
                        .setResolutionSelector(resolution(Size(640, 480)))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    a.setAnalyzer(analysisExecutor, ::onFrame)
                    analysis = a
                    useCases += a
                }
                // At most ~12 MP: the 200 MP sensor of phones like the Redmi Note 13 Pro+
                // would otherwise hand us a gigantic frame.
                val c = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(resolution(Size(4000, 3000)))
                    .setTargetRotation(targetRotation)
                    .build()
                capture = c
                useCases += c

                val cam = try {
                    provider.bindToLifecycle(owner, selector, *useCases.toTypedArray())
                } catch (e: Exception) {
                    // Some cameras can't run a third stream: bind without the tone reference.
                    val ref = reference ?: throw e
                    Log.w(TAG, "binding without tone reference", e)
                    ref.clearAnalyzer()
                    reference = null
                    useCases -= ref
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, selector, *useCases.toTypedArray())
                }
                camera = cam
                boundOwner = owner
                cam.cameraInfo.zoomState.observe(owner) { z ->
                    _zoom.value = ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
                }
                c.flashMode = if (cam.cameraInfo.hasFlashUnit()) flashMode else ImageCapture.FLASH_MODE_OFF
                applyEv()
                applyWhiteBalance()
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                onError("Không mở được camera: ${e.message}")
            }
        }, mainExecutor)
    }

    private fun resolution(size: Size) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        .build()

    /** Rear: real flash. Front: the UI lights the screen instead (screen flash). */
    fun setFlash(mode: Int) {
        flashMode = mode
        capture?.flashMode = if (hasFlashUnit) mode else ImageCapture.FLASH_MODE_OFF
    }

    fun setZoom(ratio: Float) {
        val z = _zoom.value
        camera?.cameraControl?.setZoomRatio(ratio.coerceIn(z.min, z.max))
    }

    fun setEv(value: Float) {
        ev = value
        applyEv()
    }

    private fun applyEv() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val range = state.exposureCompensationRange
        val index = (ev / step).roundToInt().coerceIn(range.lower, range.upper)
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    fun setWhiteBalance(value: WhiteBalance) {
        wb = value
        applyWhiteBalance()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyWhiteBalance() {
        val cam = camera ?: return
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wb.awbMode)
            .build()
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options)
    }

    /** Device orientation, so photos taken in landscape are saved in landscape. */
    fun setTargetRotation(rotation: Int) {
        if (rotation == targetRotation) return
        targetRotation = rotation
        capture?.targetRotation = rotation
    }

    /**
     * Tap-to-focus. [u], [v] are 0..1 coordinates on the viewfinder, whose width/height is
     * [viewAspect]; the camera image is centre-cropped into it.
     */
    fun focusAt(u: Float, v: Float, viewAspect: Float) {
        val cam = camera ?: return
        val useCase: UseCase = preview ?: analysis ?: return
        val rot = cam.cameraInfo.sensorRotationDegrees
        val contentAspect = if (rot % 180 == 90) 3f / 4f else 4f / 3f
        val sx = if (contentAspect > viewAspect) viewAspect / contentAspect else 1f
        val sy = if (contentAspect > viewAspect) 1f else contentAspect / viewAspect
        var cu = 0.5f + (u - 0.5f) * sx
        val cv = 0.5f + (v - 0.5f) * sy
        if (isFront) cu = 1f - cu
        val (x, y) = when (rot) {
            90 -> cv to 1f - cu
            180 -> 1f - cu to 1f - cv
            270 -> 1f - cv to cu
            else -> cu to cv
        }
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f, useCase).createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(point).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
        )
    }

    private fun onFrame(image: ImageProxy) {
        try {
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val buf = plane.buffer
            buf.rewind()
            val len = buf.remaining()
            if (rgba.size < len) rgba = ByteArray(len)
            buf.get(rgba, 0, len)
            if (px.size != w * h) {
                px = IntArray(w * h)
                rotated = IntArray(w * h)
            }
            var o = 0
            for (y in 0 until h) {
                var i = y * rowStride
                for (x in 0 until w) {
                    val r = rgba[i].toInt() and 0xff
                    val g = rgba[i + 1].toInt() and 0xff
                    val b = rgba[i + 2].toInt() and 0xff
                    px[o++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                    i += pixelStride
                }
            }

            // The LCD frames come from the preview pipeline too: use them as the tone reference.
            val hist = IntArray(3 * ToneMatch.BINS)
            ToneMatch.accumulate(px, w * h, 3, hist)
            refHist = hist
            refTime = System.currentTimeMillis()

            val degrees = image.imageInfo.rotationDegrees
            VintageEngine.process(px, w, h, look, frameNo++, parallel = true)
            val dw = VintageEngine.rotate(px, w, h, degrees, isFront, rotated)
            val dh = (w * h) / dw
            stamp?.let { DateStamp.draw(rotated, dw, dh, it.text(), it.color) }

            val bmp = nextBitmap(dw, dh)
            bmp.setPixels(rotated, 0, dw, 0, 0, dw, dh)
            _lcdFrame.value = bmp
        } catch (t: Throwable) {
            Log.e(TAG, "frame failed", t)
        } finally {
            image.close()
        }
    }

    /** Smooth mode: records the RGB histogram of a small preview-pipeline frame. */
    private fun onReference(image: ImageProxy) {
        try {
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val buf = plane.buffer
            val hist = IntArray(3 * ToneMatch.BINS)
            var y = 0
            while (y < h) {
                var i = y * rowStride
                var x = 0
                while (x < w) {
                    hist[buf.get(i).toInt() and 0xff]++
                    hist[ToneMatch.BINS + (buf.get(i + 1).toInt() and 0xff)]++
                    hist[2 * ToneMatch.BINS + (buf.get(i + 2).toInt() and 0xff)]++
                    i += pixelStride * 2
                    x += 2
                }
                y += 2
            }
            refHist = hist
            refTime = System.currentTimeMillis()
        } catch (t: Throwable) {
            Log.w(TAG, "reference frame failed", t)
        } finally {
            image.close()
        }
    }

    /** RGB histogram of a full-size still, sampled on a grid of roughly 300×225 points. */
    private fun histogramOf(bmp: Bitmap): IntArray {
        val hist = IntArray(3 * ToneMatch.BINS)
        val w = bmp.width
        val row = IntArray(w)
        val stepX = maxOf(1, w / 300)
        val stepY = maxOf(1, bmp.height / 225)
        var y = 0
        while (y < bmp.height) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            ToneMatch.accumulate(row, w, stepX, hist)
            y += stepY
        }
        return hist
    }

    private fun nextBitmap(w: Int, h: Int): Bitmap {
        poolIndex = (poolIndex + 1) % pool.size
        val cur = pool[poolIndex]
        if (cur != null && cur.width == w && cur.height == h) return cur
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { pool[poolIndex] = it }
    }

    /**
     * Takes one photo. [onCaptured] fires as soon as the sensor frame is in memory (the next
     * burst shot may start); [onSaved] or [onFailure] fires exactly once when it is done.
     */
    fun takePhoto(onCaptured: () -> Unit, onSaved: (Shot) -> Unit, onFailure: (String) -> Unit) {
        val c = capture
        if (c == null) {
            onFailure("Camera chưa sẵn sàng")
            return
        }
        val look = look
        val stamp = stamp
        val out = output
        val mirror = isFront
        // A real flash lights the still but not the preview frames: don't match tones then.
        val flashMayFire = !isFront && hasFlashUnit && flashMode != ImageCapture.FLASH_MODE_OFF
        c.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val prepared: Bitmap
                var tone: IntArray? = null
                try {
                    val rotation = image.imageInfo.rotationDegrees
                    val bitmap = try { image.toBitmap() } finally { image.close() }
                    mainExecutor.execute(onCaptured)
                    val ref = refHist
                    if (!flashMayFire && ref != null && System.currentTimeMillis() - refTime < 1500) {
                        tone = runCatching { ToneMatch.build(histogramOf(bitmap), ref) }
                            .onFailure { Log.w(TAG, "tone match failed", it) }
                            .getOrNull()
                    }
                    prepared = PhotoDeveloper.prepare(bitmap, rotation, mirror, out.longSide, out.ratio)
                } catch (t: Throwable) {
                    Log.e(TAG, "prepare failed", t)
                    mainExecutor.execute { onFailure("Chụp thất bại: ${t.message}") }
                    return
                }
                val toneCurves = tone
                developExecutor.execute {
                    try {
                        val shot = PhotoDeveloper.develop(
                            context, prepared, look,
                            stamp?.let { it.text() to it.color }, out.jpegQuality, out.folder,
                            tone = toneCurves,
                        )
                        mainExecutor.execute { onSaved(shot) }
                    } catch (t: Throwable) {
                        Log.e(TAG, "develop failed", t)
                        mainExecutor.execute { onFailure("Lưu ảnh thất bại: ${t.message}") }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "capture failed", exception)
                mainExecutor.execute { onFailure("Chụp thất bại: ${exception.message}") }
            }
        })
    }

    /** Suspends until the frame is captured; returns false if the capture failed. */
    suspend fun captureAwait(onSaved: (Shot) -> Unit, onFailure: (String) -> Unit): Boolean =
        suspendCancellableCoroutine { cont ->
            takePhoto(
                onCaptured = { if (cont.isActive) cont.resume(true) },
                onSaved = onSaved,
                onFailure = { msg ->
                    onFailure(msg)
                    if (cont.isActive) cont.resume(false)
                },
            )
        }

    fun shutdown() {
        analysis?.clearAnalyzer()
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
        developExecutor.shutdown()
    }

    private companion object {
        const val TAG = "VintageCamera"
    }
}
