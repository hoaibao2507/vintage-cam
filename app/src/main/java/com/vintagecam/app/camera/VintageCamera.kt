package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Preset
import com.vintagecam.filter.Presets
import com.vintagecam.filter.VintageEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Wraps CameraX. There is no regular Preview use case: the viewfinder is built from small
 * ImageAnalysis frames run through the same [VintageEngine] as the saved photo, so what you
 * see on screen is exactly the look you get — with the slightly soft, low-res feel of an old LCD.
 */
class VintageCamera(private val context: Context) {

    class Shot(val uri: Uri, val thumbnail: Bitmap)

    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview

    @Volatile var preset: Preset = Presets.IXUS
    @Volatile var dateStamp: Boolean = true

    var lensFacing: Int = CameraSelector.LENS_FACING_BACK
        private set
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var targetRotation = Surface.ROTATION_0

    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var capture: ImageCapture? = null

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    // Reused viewfinder buffers (only touched on analysisExecutor).
    private var rgba = ByteArray(0)
    private var px = IntArray(0)
    private var rotated = IntArray(0)
    private val pool = arrayOfNulls<Bitmap>(3)
    private var poolIndex = 0
    private var frameNo = 0
    @Volatile private var frameRotation = 90

    val hasFlash: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true

    fun bind(owner: LifecycleOwner, lens: Int, onError: (String) -> Unit) {
        lensFacing = lens
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                val selector = CameraSelector.Builder().requireLensFacing(lens).build()

                val a = ImageAnalysis.Builder()
                    .setResolutionSelector(resolution(Size(640, 480)))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.setAnalyzer(analysisExecutor, ::onFrame)

                // Ask for ~12 MP at most: the photo is downscaled to 5 MP anyway, and this
                // keeps the 200 MP main sensor of phones like the Redmi Note 13 Pro+ from
                // delivering a gigantic frame.
                val c = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(resolution(Size(4000, 3000)))
                    .setTargetRotation(targetRotation)
                    .build()

                provider.unbindAll()
                val cam = provider.bindToLifecycle(owner, selector, a, c)
                camera = cam
                analysis = a
                capture = c
                c.flashMode = if (cam.cameraInfo.hasFlashUnit()) flashMode else ImageCapture.FLASH_MODE_OFF
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                onError("Không mở được camera: ${e.message}")
            }
        }, mainExecutor)
    }

    private fun resolution(size: Size) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(
            ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
        )
        .build()

    fun setFlash(mode: Int) {
        flashMode = mode
        capture?.flashMode = if (hasFlash) mode else ImageCapture.FLASH_MODE_OFF
    }

    /** Device orientation, so photos taken in landscape are saved in landscape. */
    fun setTargetRotation(rotation: Int) {
        if (rotation == targetRotation) return
        targetRotation = rotation
        capture?.targetRotation = rotation
    }

    /** Tap-to-focus. [u], [v] are 0..1 coordinates on the displayed viewfinder. */
    fun focusAt(u: Float, v: Float) {
        val cam = camera ?: return
        val a = analysis ?: return
        val du = if (lensFacing == CameraSelector.LENS_FACING_FRONT) 1f - u else u
        val (sx, sy) = when (frameRotation) {
            90 -> v to 1f - du
            180 -> 1f - du to 1f - v
            270 -> 1f - v to du
            else -> du to v
        }
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f, a).createPoint(sx, sy)
        cam.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(4, TimeUnit.SECONDS)
                .build()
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

            val degrees = image.imageInfo.rotationDegrees
            frameRotation = degrees
            val mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
            VintageEngine.process(px, w, h, preset, frameNo++, parallel = true)
            val dw = VintageEngine.rotate(px, w, h, degrees, mirror, rotated)
            val dh = (w * h) / dw
            if (dateStamp) DateStamp.draw(rotated, dw, dh)

            val bmp = nextBitmap(dw, dh)
            bmp.setPixels(rotated, 0, dw, 0, 0, dw, dh)
            _preview.value = bmp
        } catch (t: Throwable) {
            Log.e(TAG, "frame failed", t)
        } finally {
            image.close()
        }
    }

    private fun nextBitmap(w: Int, h: Int): Bitmap {
        poolIndex = (poolIndex + 1) % pool.size
        val cur = pool[poolIndex]
        if (cur != null && cur.width == w && cur.height == h) return cur
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { pool[poolIndex] = it }
    }

    fun takePhoto(onDone: (Shot) -> Unit, onFailure: (String) -> Unit) {
        val c = capture
        if (c == null) {
            onFailure("Camera chưa sẵn sàng")
            return
        }
        val look = preset
        val stamp = dateStamp
        val mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
        c.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rotation = image.imageInfo.rotationDegrees
                try {
                    val bitmap = try { image.toBitmap() } finally { image.close() }
                    val shot = PhotoDeveloper.develop(context, bitmap, rotation, mirror, look, stamp)
                    mainExecutor.execute { onDone(shot) }
                } catch (t: Throwable) {
                    Log.e(TAG, "develop failed", t)
                    mainExecutor.execute { onFailure("Lưu ảnh thất bại: ${t.message}") }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "capture failed", exception)
                mainExecutor.execute { onFailure("Chụp thất bại: ${exception.message}") }
            }
        })
    }

    fun shutdown() {
        analysis?.clearAnalyzer()
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
    }

    private companion object {
        const val TAG = "VintageCamera"
    }
}
