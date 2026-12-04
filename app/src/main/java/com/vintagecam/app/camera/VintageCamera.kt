package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ExperimentalZeroShutterLag
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleOwner
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.SaveLocation
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.app.settings.WhiteBalance
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Look
import com.vintagecam.filter.Presets
import com.vintagecam.filter.Scene
import com.vintagecam.filter.SceneAnalyzer
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.StampFormat
import com.vintagecam.filter.ToneMatch
import com.vintagecam.filter.VintageEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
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
    private val _lowLightSupported = MutableStateFlow(false)
    /** Whether the bound camera can brighten a dark scene by itself (low-light boost). */
    val lowLightSupported: StateFlow<Boolean> = _lowLightSupported
    private val _bokehSupported = MutableStateFlow(false)
    /**
     * Whether the bound camera offers the phone maker's portrait (bokeh) mode through CameraX
     * Extensions, in the current viewfinder mode. The blur itself is the maker's processing.
     */
    val bokehSupported: StateFlow<Boolean> = _bokehSupported
    private val _aeAfLocked = MutableStateFlow(false)
    /** Focus and exposure are held where the user long-pressed (see [focusAt]). */
    val aeAfLocked: StateFlow<Boolean> = _aeAfLocked

    /**
     * While true the viewfinder shows the camera's picture without the look (the user is
     * holding the look's name to compare). Photos are not affected.
     */
    @Volatile var compare: Boolean = false

    @Volatile var look: Look = Look(Presets.IXUS)
    @Volatile var stamp: Stamp? = null
    @Volatile var output: Output = Output(VintageEngine.REFERENCE_SIZE, AspectRatio.R4_3, 95, SaveLocation.CAMERA.relativePath)

    @Volatile var lensFacing: Int = CameraSelector.LENS_FACING_BACK
        private set

    /**
     * LCD viewfinder frame cap. Each frame runs the full colour engine on the CPU, so this is
     * the main lever on heat in that mode; an old camera's screen was choppy anyway.
     */
    @Volatile var lcdMaxFps: Int = 20
    private var lastLcdAt = 0L
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var targetRotation = Surface.ROTATION_0
    private var ev = 0f
    private var wb = WhiteBalance.AUTO
    private var lowLight = false
    /** Fetched once per process; null until then, or where the phone has no extensions library. */
    private var extensions: ExtensionsManager? = null
    /** Counts bind/unbind calls so a bind still waiting for [extensions] can tell it is stale. */
    private var bindGen = 0
    /** Sensor frame-rate cap from [setMaxFrameRate]; null = none. */
    private var fpsCap: Int? = null
    /** Whether a cap was ever set: from then on the uncapped range is set explicitly too. */
    private var fpsCapped = false
    /** Zoom to restore when the same camera is bound again (after sleeping, or a resume). */
    private var wantedZoom = 1f
    private var boundLens = -1

    private var camera: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var capture: ImageCapture? = null
    private var boundOwner: LifecycleOwner? = null

    /** RGB histogram of the latest preview-pipeline frame, and when it was taken. */
    @Volatile private var refHist: IntArray? = null
    @Volatile private var refTime = 0L

    /** Finds the person in saved photos for the smart look and the flash light. */
    val subjects = SubjectFinder()
    /**
     * The viewfinder's [Scene], from the same small preview frames as the tone reference, eased
     * from frame to frame. Only touched on analysisExecutor (read by the GL thread via [sceneTarget]).
     */
    private var viewScene = Scene.NONE
    /** The GPU viewfinder to hand [viewScene] to, in SMOOTH mode. */
    @Volatile private var sceneTarget: GlViewfinder? = null

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val developExecutor = Executors.newSingleThreadExecutor()
    /** JPEG encoding and writing, so the next photo can be developed meanwhile. */
    private val saveExecutor = Executors.newSingleThreadExecutor()
    /** At most one developed photo waits for (or is in) [saveExecutor]: bounds the memory in a burst. */
    private val saveSlot = Semaphore(1)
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

    /**
     * [captureLongSide] is the long side of the saved photo; the still stream is sized to match.
     * [bokeh] asks for the phone maker's portrait mode (CameraX Extensions) where it is offered
     * (see [bokehSupported]); elsewhere the camera binds as usual.
     */
    fun bind(
        owner: LifecycleOwner,
        lens: Int,
        mode: ViewfinderMode,
        glView: GlViewfinder?,
        captureLongSide: Int,
        bokeh: Boolean,
        onError: (String) -> Unit,
    ) {
        lensFacing = lens
        if (lens != boundLens) wantedZoom = 1f
        boundLens = lens
        val gen = ++bindGen
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                withExtensions(provider) { ext ->
                    if (gen == bindGen) bindNow(provider, ext, owner, lens, mode, glView, captureLongSide, bokeh, onError)
                }
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                onError("Không mở được camera: ${e.message}")
            }
        }, mainExecutor)
    }

    /** Runs [then] on the main thread with the extensions manager (null if the phone has none). */
    private fun withExtensions(provider: ProcessCameraProvider, then: (ExtensionsManager?) -> Unit) {
        extensions?.let { return then(it) }
        val f = ExtensionsManager.getInstanceAsync(context, provider)
        f.addListener({
            val ext = runCatching { f.get() }.onFailure { Log.w(TAG, "camera extensions unavailable", it) }.getOrNull()
            extensions = ext
            then(ext)
        }, mainExecutor)
    }

    @androidx.annotation.OptIn(markerClass = [ExperimentalZeroShutterLag::class])
    private fun bindNow(
        provider: ProcessCameraProvider,
        ext: ExtensionsManager?,
        owner: LifecycleOwner,
        lens: Int,
        mode: ViewfinderMode,
        glView: GlViewfinder?,
        captureLongSide: Int,
        bokeh: Boolean,
        onError: (String) -> Unit,
    ) {
        try {
            val base = CameraSelector.Builder().requireLensFacing(lens).build()
            // LCD mode needs ImageAnalysis next to the extension, which only some phones allow.
            val canBokeh = ext != null && runCatching {
                ext.isExtensionAvailable(base, ExtensionMode.BOKEH) &&
                    (mode == ViewfinderMode.SMOOTH || ext.isImageAnalysisSupported(base, ExtensionMode.BOKEH))
            }.getOrDefault(false)
            _bokehSupported.value = canBokeh
            val selector = if (bokeh && canBokeh) {
                runCatching { ext!!.getExtensionEnabledCameraSelector(base, ExtensionMode.BOKEH) }
                    .onFailure { Log.w(TAG, "bokeh selector refused", it) }
                    .getOrDefault(base)
            } else base
            boundOwner?.let { o -> camera?.cameraInfo?.zoomState?.removeObservers(o) }
            provider.unbindAll()
            camera = null; preview = null; analysis = null; capture = null
            refHist = null
            _lcdFrame.value = null
            // a fresh session starts unlocked: the lock belonged to the old one
            _aeAfLocked.value = false
            sceneTarget?.onReference = null
            sceneTarget = if (mode == ViewfinderMode.SMOOTH) glView else null

            val useCases = mutableListOf<UseCase>()
            if (mode == ViewfinderMode.SMOOTH && glView != null) {
                val p = Preview.Builder()
                    .setResolutionSelector(resolution(Size(1440, 1080)))
                    .build()
                p.setSurfaceProvider(glView.surfaceProvider)
                preview = p
                useCases += p
                // The tone reference that makes saved photos match what the viewfinder
                // showed: the GPU reads back the very frames it draws (see onReference).
                glView.onReference = { px, w, h -> analysisExecutor.execute { onReference(px, w, h) } }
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
            // Zero shutter lag: the camera keeps the last frames in a ring buffer and the photo is
            // the one from the moment the shutter was pressed, instead of a new capture started
            // after it (0.1–0.3 s sooner, and the moment the viewfinder showed). CameraX itself
            // falls back to the normal capture where the phone can't reprocess frames, on phones
            // known to misbehave, and for shots the real flash lights. Not under an extension
            // (portrait mode), which takes its own pictures.
            val captureMode = if (selector === base) ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
            else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            val c = ImageCapture.Builder()
                .setCaptureMode(captureMode)
                .setResolutionSelector(stillResolution(captureLongSide))
                .setTargetRotation(targetRotation)
                .build()
            capture = c
            useCases += c

            val cases = useCases.toTypedArray()
            val cam = if (selector === base) provider.bindToLifecycle(owner, base, *cases) else {
                // Some makers list the mode but refuse this set of streams: fall back to normal.
                runCatching { provider.bindToLifecycle(owner, selector, *cases) }.getOrElse {
                    Log.w(TAG, "bokeh bind failed, binding without it", it)
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, base, *cases)
                }
            }
            camera = cam
            boundOwner = owner
            cam.cameraInfo.zoomState.observe(owner) { z ->
                _zoom.value = ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
            }
            c.flashMode = if (cam.cameraInfo.hasFlashUnit()) flashMode else ImageCapture.FLASH_MODE_OFF
            updateRealFlash()
            applyEv()
            applyInterop()
            _lowLightSupported.value = runCatching { cam.cameraInfo.isLowLightBoostSupported }.getOrDefault(false)
            applyLowLight()
            if (wantedZoom != 1f) {
                val z = cam.cameraInfo.zoomState.value
                val r = if (z != null) wantedZoom.coerceIn(z.minZoomRatio, z.maxZoomRatio) else wantedZoom
                cam.cameraControl.setZoomRatio(r)
            }
        } catch (e: Exception) {
            Log.e(TAG, "bind failed", e)
            onError("Không mở được camera: ${e.message}")
        }
    }

    /**
     * Lets the camera sleep (e.g. while the photo viewer covers the screen): the sensor, the
     * ISP and the viewfinder all stop. [bind] wakes it again.
     */
    fun unbind() {
        bindGen++
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                boundOwner?.let { o -> camera?.cameraInfo?.zoomState?.removeObservers(o) }
                future.get().unbindAll()
            } catch (e: Exception) {
                Log.w(TAG, "unbind failed", e)
            }
            analysis?.clearAnalyzer()
            camera = null; preview = null; analysis = null; capture = null
            refHist = null
            _aeAfLocked.value = false
        }, mainExecutor)
    }

    private fun resolution(size: Size) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        .build()

    /**
     * Stills only as big as the saved photo needs (at least that big): a 5 MP photo no longer
     * waits for the camera to encode, and us to decode, a 12 MP JPEG. Never above ~12 MP: the
     * 200 MP sensor of phones like the Redmi Note 13 Pro+ would otherwise hand us a gigantic frame.
     */
    private fun stillResolution(longSide: Int): ResolutionSelector {
        val l = longSide.coerceIn(1280, 4000)
        val rule = if (l >= 4000) ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
        else ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
        return ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(l, l * 3 / 4), rule))
            .build()
    }

    /** Rear: real flash. Front: the UI lights the screen instead (screen flash). */
    fun setFlash(mode: Int) {
        flashMode = mode
        capture?.flashMode = if (hasFlashUnit) mode else ImageCapture.FLASH_MODE_OFF
        updateRealFlash()
    }

    /**
     * Whether the real flash will light the next photo for sure: then the viewfinder shows no
     * simulated flash. (On AUTO the photo's EXIF decides afterwards.)
     */
    @Volatile private var realFlashOn = false

    private fun updateRealFlash() {
        realFlashOn = !isFront && hasFlashUnit && flashMode == ImageCapture.FLASH_MODE_ON
    }

    fun setZoom(ratio: Float) {
        val z = _zoom.value
        val r = ratio.coerceIn(z.min, z.max)
        wantedZoom = r
        camera?.cameraControl?.setZoomRatio(r)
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

    fun setLowLightBoost(on: Boolean) {
        lowLight = on
        applyLowLight()
    }

    private fun applyLowLight() {
        val cam = camera ?: return
        if (!_lowLightSupported.value) return
        runCatching { cam.cameraControl.enableLowLightBoostAsync(lowLight) }
            .onFailure { Log.w(TAG, "low-light boost not applied", it) }
    }

    fun setWhiteBalance(value: WhiteBalance) {
        wb = value
        applyInterop()
    }

    /**
     * Caps how many frames per second the sensor delivers (null = no cap). Fewer frames means
     * less work for the sensor, the ISP and the viewfinder at once, which is what heats the
     * phone; the LCD mode's CPU cap ([lcdMaxFps]) only saves the last of those.
     */
    fun setMaxFrameRate(cap: Int?) {
        if (cap == fpsCap) return
        fpsCap = cap
        if (cap != null) fpsCapped = true
        applyInterop()
    }

    /**
     * White balance, the exposure lock and the frame-rate cap go out together in one request:
     * each call is a full set of our Camera2 options, so none can drop the others.
     */
    private fun applyInterop() {
        val cam = camera ?: return
        val range = frameRateRange(cam)
        // Under a maker's extension (bokeh) these options may be refused; the maker's own
        // white balance and frame rate then apply.
        runCatching {
            cam.cameraControl.applyCamera2InteropAsync {
                setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wb.awbMode)
                setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, _aeAfLocked.value)
                if (range != null) setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            }
        }.onFailure { Log.w(TAG, "Camera2 options not applied", it) }
    }

    /**
     * The sensor frame-rate range for the current cap. Until a cap has been used the camera
     * keeps its own choice (null); afterwards "no cap" has to be said out loud, as a normal
     * ≤ 30 fps range, because the capped range would otherwise stay in force.
     */
    private fun frameRateRange(cam: Camera): Range<Int>? {
        if (!fpsCapped) return null
        val supported = runCatching { cam.cameraInfo.supportedFrameRateRanges }.getOrNull() ?: return null
        val pick = FrameRates.pick(supported.map { it.lower to it.upper }, fpsCap ?: FrameRates.NORMAL_MAX)
            ?: return null
        return Range(pick.first, pick.second)
    }

    /**
     * The LCD viewfinder's latest frame, at most [maxSide] px on its long side: an instant
     * stand-in for a shot. Null in SMOOTH mode (see [GlViewfinder.snapshot]) or before a frame.
     */
    fun lcdSnapshot(maxSide: Int): Bitmap? {
        val src = _lcdFrame.value ?: return null
        // A copy: the analysis thread reuses its bitmaps for later frames.
        val s = min(1f, maxSide.toFloat() / max(src.width, src.height))
        return runCatching {
            Bitmap.createScaledBitmap(src, max(1, (src.width * s).roundToInt()), max(1, (src.height * s).roundToInt()), true)
                .let { if (it === src) src.copy(Bitmap.Config.ARGB_8888, false) else it }
        }.getOrNull()
    }

    /** Device orientation, so photos taken in landscape are saved in landscape. */
    fun setTargetRotation(rotation: Int) {
        if (rotation == targetRotation) return
        targetRotation = rotation
        capture?.targetRotation = rotation
    }

    /**
     * Tap-to-focus. [u], [v] are 0..1 coordinates on the viewfinder, whose width/height is
     * [viewAspect]; the camera image is centre-cropped into it. With [lock] (a long press) focus
     * and exposure are measured there and then held until the next tap or a new session, like
     * half-pressing a compact's shutter; otherwise the camera returns to auto after a few seconds
     * and any lock is released. [onResult] gets, on the main thread, whether focus was found
     * (not called if a newer request replaced this one).
     */
    fun focusAt(u: Float, v: Float, viewAspect: Float, lock: Boolean = false, onResult: (Boolean) -> Unit = {}) {
        val cam = camera ?: return
        if (_aeAfLocked.value) {
            _aeAfLocked.value = false
            applyInterop()
        }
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
        val action = FocusMeteringAction.Builder(point).apply {
            if (lock) disableAutoCancel() else setAutoCancelDuration(4, TimeUnit.SECONDS)
        }.build()
        val future = cam.cameraControl.startFocusAndMetering(action)
        val gen = ++focusGen
        future.addListener({
            // A newer request (or a rebind) cancels this one: its outcome no longer matters.
            if (gen != focusGen || camera !== cam) return@addListener
            val focused = runCatching { future.get().isFocusSuccessful }.getOrNull() ?: return@addListener
            if (lock) {
                // exposure was metered on the point by now: hold it there
                _aeAfLocked.value = true
                applyInterop()
            }
            onResult(focused)
        }, mainExecutor)
    }

    /** Counts focus requests, so only the latest one reports back. */
    private var focusGen = 0

    private fun onFrame(image: ImageProxy) {
        // Frames beyond the cap are dropped before any work is done.
        val now = SystemClock.uptimeMillis()
        if (now - lastLcdAt < 1000L / lcdMaxFps.coerceAtLeast(1)) {
            image.close()
            return
        }
        lastLcdAt = now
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
            if (System.currentTimeMillis() - refTime >= REF_INTERVAL_MS) {
                val hist = IntArray(3 * ToneMatch.BINS)
                ToneMatch.accumulate(px, w * h, 3, hist)
                refHist = hist
                refTime = System.currentTimeMillis()
                updateViewScene(px, w, h)
            }

            val degrees = image.imageInfo.rotationDegrees
            val comparing = compare
            if (!comparing) VintageEngine.process(px, w, h, look, frameNo++, parallel = true, scene = viewScene)
            val dw = VintageEngine.rotate(px, w, h, degrees, isFront, rotated)
            val dh = (w * h) / dw
            if (!comparing) stamp?.let { DateStamp.draw(rotated, dw, dh, it.text(), it.color) }

            val bmp = nextBitmap(dw, dh)
            bmp.setPixels(rotated, 0, dw, 0, 0, dw, dh)
            _lcdFrame.value = bmp
        } catch (t: Throwable) {
            Log.e(TAG, "frame failed", t)
        } finally {
            image.close()
        }
    }

    /**
     * Smooth mode: a small ungraded frame read back from the GPU viewfinder (see
     * [GlViewfinder.onReference]). Its RGB histogram is the tone reference for the next photo,
     * and the viewfinder's scene is read from it, so both come from the pixels on screen.
     */
    private fun onReference(px: IntArray, w: Int, h: Int) {
        try {
            val hist = IntArray(3 * ToneMatch.BINS)
            ToneMatch.accumulate(px, w * h, 1, hist)
            refHist = hist
            refTime = System.currentTimeMillis()
            updateViewScene(px, w, h)
        } catch (t: Throwable) {
            Log.w(TAG, "reference frame failed", t)
        }
    }

    /**
     * Works out the viewfinder's [Scene] from a small preview frame (sensor orientation: the
     * viewfinder's subject is centred, so that doesn't matter). The fitted highlight level is
     * eased over a few frames so the picture doesn't pump when someone walks through.
     */
    private fun updateViewScene(px: IntArray, w: Int, h: Int) {
        val lk = look
        val fresh = runCatching { SceneAnalyzer.analyze(px, w, h, lk, flashFired = realFlashOn) }
            .onFailure { Log.w(TAG, "scene failed", it) }
            .getOrDefault(Scene.NONE)
        val prev = viewScene
        val next = if (prev === Scene.NONE || fresh === Scene.NONE) fresh
        else SceneAnalyzer.withTop(lk, fresh, prev.top + (fresh.top - prev.top) * SCENE_EASE)
        viewScene = next
        sceneTarget?.scene = next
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
     * Takes one photo, in three steps so nothing waits on the slow part:
     * 1. [onCaptured] as soon as the camera's JPEG is copied out (the shutter is free again);
     * 2. [onPreview] with a small developed copy, ~0.1 s later, for the thumbnail and viewer;
     * 3. [onSaved] (or [onFailure], exactly once) when the full-size photo is in the gallery.
     */
    fun takePhoto(
        onCaptured: () -> Unit,
        onPreview: (Bitmap) -> Unit,
        onSaved: (Shot) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val c = capture
        if (c == null) {
            onFailure("Camera chưa sẵn sàng")
            return
        }
        val look = look
        val stamp = stamp?.let { it.text() to it.color }
        val out = output
        val mirror = isFront
        // A real flash lights the still but not the preview frames: don't match tones then.
        val flashMayFire = !isFront && hasFlashUnit && flashMode != ImageCapture.FLASH_MODE_OFF
        c.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val frame = try {
                    Frame.grab(image)
                } catch (t: Throwable) {
                    Log.e(TAG, "reading the capture failed", t)
                    mainExecutor.execute { onFailure("Chụp thất bại: ${t.message}") }
                    return
                } finally {
                    image.close()
                }
                mainExecutor.execute(onCaptured)
                val taken = LocalDateTime.now()
                // the photo's own EXIF knows whether the real flash fired (it decides on AUTO)
                val flashFired = frame.flashFired ?: flashMayFire

                // The full-size photo is decoded right away, next to the quick look below (JPEG
                // decoding is one core's work, while the quick look runs the person finder), and
                // then waits for the tone curves and scene the quick look works out.
                val quick = CompletableFuture<Pair<IntArray?, Scene?>>()
                developExecutor.execute {
                    try {
                        // a non-JPEG frame is handed over by decodeFull: the quick look must be done with it
                        if (!frame.isJpeg) quick.get()
                        val full = frame.decodeFull(out.longSide)
                        val prepared = PhotoDeveloper.prepare(full, frame.rotation, mirror, out.longSide, out.ratio)
                        val (toneCurves, previewScene) = quick.get()
                        val sc = previewScene ?: PhotoDeveloper.sceneOf(prepared, look, toneCurves, subjects, flashFired)
                        val rendered = PhotoDeveloper.render(prepared, look, stamp, toneCurves, sc)
                        // encoding (one core) overlaps the next photo's developing (all cores)
                        saveSlot.acquire()
                        saveExecutor.execute {
                            try {
                                val shot = PhotoDeveloper.store(
                                    context, rendered, look, out.jpegQuality, out.folder, taken = taken,
                                )
                                mainExecutor.execute { onSaved(shot) }
                            } catch (t: Throwable) {
                                Log.e(TAG, "saving failed", t)
                                mainExecutor.execute { onFailure("Lưu ảnh thất bại: ${t.message}") }
                            } finally {
                                saveSlot.release()
                            }
                        }
                    } catch (t: Throwable) {
                        Log.e(TAG, "develop failed", t)
                        mainExecutor.execute { onFailure("Lưu ảnh thất bại: ${t.message}") }
                    }
                }

                // Quick look: a subsampled decode is a fraction of the work of the full photo.
                var tone: IntArray? = null
                var scene: Scene? = null
                try {
                    val small = frame.decodePreview(PREVIEW_DECODE_SIDE)
                    val ref = refHist
                    if (!flashMayFire && ref != null && System.currentTimeMillis() - refTime < 1500) {
                        // The whole frame, before cropping: the preview reference is uncropped too.
                        tone = runCatching { ToneMatch.build(histogramOf(small), ref) }
                            .onFailure { Log.w(TAG, "tone match failed", it) }
                            .getOrNull()
                    }
                    val prepared = PhotoDeveloper.prepare(
                        small, frame.rotation, mirror, min(PREVIEW_LONG_SIDE, out.longSide), out.ratio,
                    )
                    // person mask and highlights, worked out once here and reused for the full photo
                    val sc = PhotoDeveloper.sceneOf(prepared, look, tone, subjects, flashFired)
                    scene = sc
                    // the full photo can go on now; the quick look's own render runs alongside
                    quick.complete(tone to sc)
                    val preview = PhotoDeveloper.render(prepared, look, stamp, tone, sc)
                    mainExecutor.execute { onPreview(preview) }
                } catch (t: Throwable) {
                    // Not fatal: the thumbnail then appears when the photo is saved.
                    Log.w(TAG, "quick preview failed", t)
                } finally {
                    // never leave the full photo waiting
                    quick.complete(tone to scene)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "capture failed", exception)
                mainExecutor.execute { onFailure("Chụp thất bại: ${exception.message}") }
            }
        })
    }

    /** Suspends until the frame is captured; returns false if the capture failed. */
    suspend fun captureAwait(
        onPreview: (Bitmap) -> Unit,
        onSaved: (Shot) -> Unit,
        onFailure: (String) -> Unit,
    ): Boolean =
        suspendCancellableCoroutine { cont ->
            takePhoto(
                onCaptured = { if (cont.isActive) cont.resume(true) },
                onPreview = onPreview,
                onSaved = onSaved,
                onFailure = { msg ->
                    onFailure(msg)
                    if (cont.isActive) cont.resume(false)
                },
            )
        }

    /**
     * A captured still. The camera's JPEG bytes are copied out so the ImageProxy (and the
     * camera's buffer) is released at once; decoding happens later, at the size each step needs.
     */
    private class Frame private constructor(
        private val jpeg: ByteArray?,
        /** Already-decoded frame, for the rare camera that doesn't deliver JPEG. */
        private val decoded: Bitmap?,
        val rotation: Int,
    ) {
        val isJpeg: Boolean get() = jpeg != null

        /** Whether the real flash fired, from the JPEG's EXIF; null if unknown. */
        val flashFired: Boolean? = jpeg?.let { bytes ->
            runCatching { PhotoDeveloper.flashFired(ExifInterface(ByteArrayInputStream(bytes))) }.getOrNull()
        }

        private val longSide: Int = if (jpeg != null) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            max(o.outWidth, o.outHeight)
        } else {
            max(decoded!!.width, decoded.height)
        }

        /** A new bitmap, subsampled while decoding, with a long side of at least [minLongSide]. */
        fun decodePreview(minLongSide: Int): Bitmap {
            if (jpeg != null) return decodeJpeg(minLongSide)
            val src = decoded!!
            val s = minLongSide.toFloat() / longSide
            // Always a copy: the full-size step still needs the original.
            return if (s >= 1f) src.copy(Bitmap.Config.ARGB_8888, true)
            else Bitmap.createScaledBitmap(
                src, max(1, (src.width * s).roundToInt()), max(1, (src.height * s).roundToInt()), true,
            )
        }

        /** The photo-sized bitmap. Call once, last: the decoded fallback frame is handed over. */
        fun decodeFull(minLongSide: Int): Bitmap = if (jpeg != null) decodeJpeg(minLongSide) else decoded!!

        private fun decodeJpeg(minLongSide: Int): Bitmap {
            val bytes = jpeg!!
            // Power-of-two subsampling is done inside the JPEG decoder (DCT scaling): much faster.
            var sample = 1
            while (longSide / (sample * 2) >= minLongSide) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                // Some phones tag their JPEGs Display P3: decode into sRGB, the space the
                // viewfinder, the LUTs and the saved JPEG all work in, or colours shift.
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: error("JPEG decode failed")
        }

        companion object {
            fun grab(image: ImageProxy): Frame {
                val rotation = image.imageInfo.rotationDegrees
                if (image.format == ImageFormat.JPEG) {
                    val buf = image.planes[0].buffer
                    buf.rewind()
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    return Frame(bytes, null, rotation)
                }
                return Frame(null, image.toBitmap(), rotation)
            }
        }
    }

    fun shutdown() {
        analysis?.clearAnalyzer()
        sceneTarget?.onReference = null
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
        // queued behind the photos still being developed, which may need it
        developExecutor.execute { subjects.close() }
        // after the photos still developing have been handed over
        developExecutor.execute { saveExecutor.shutdown() }
        developExecutor.shutdown()
    }

    private companion object {
        const val TAG = "VintageCamera"
        /** The quick preview is decoded with a long side of at least this… */
        const val PREVIEW_DECODE_SIDE = 1024
        /** …and developed at most this big: sharp on a phone screen, ~10× less work than 12 MP. */
        const val PREVIEW_LONG_SIDE = 1440
        /** How often the tone reference is refreshed from the preview stream. */
        const val REF_INTERVAL_MS = 150L
        /** Share of the way the viewfinder's fitted highlight level moves toward a new frame's. */
        const val SCENE_EASE = 0.35f
    }
}
