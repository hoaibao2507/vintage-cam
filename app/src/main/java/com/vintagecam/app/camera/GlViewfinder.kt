package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Look
import com.vintagecam.filter.Lut3D
import com.vintagecam.filter.Scene
import com.vintagecam.filter.StampColor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-resolution, smooth viewfinder: the camera preview goes into an OES texture and a
 * fragment shader applies the same steps as [com.vintagecam.filter.VintageEngine].
 * The glow is built like the CPU's: graded highlights rendered small (~160 px short side),
 * blurred in two cheap passes, then sampled once per pixel.
 */
class GlViewfinder(context: Context) : GLSurfaceView(context) {

    data class Stamp(val text: String, val color: StampColor)

    @Volatile var look: Look? = null
    /** What the picture adapts to (smart look, flash light), from [VintageCamera]'s preview frames. */
    @Volatile var scene: Scene = Scene.NONE
    @Volatile var stamp: Stamp? = null
    @Volatile var mirror: Boolean = false
    /** Show the camera's picture without the look (before/after comparison). */
    @Volatile var compare: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestRender()
            }
        }

    /**
     * The viewfinder is covered (the photo viewer, the import screen): frames are still taken
     * from the camera, so it keeps running, but nothing is drawn or read back, which leaves the
     * GPU and CPU to the screen on top. Uncovering redraws the last frame at once.
     */
    @Volatile var hidden: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) requestRender()
            }
        }

    /**
     * Receives, every [REF_INTERVAL_MS], a small ungraded copy of the whole camera frame as this
     * shader samples it (ARGB pixels, width, height; sensor orientation, rows bottom-up). It is the
     * tone reference saved photos are matched to and the frame the viewfinder's [Scene] is read
     * from. Called on the GL thread with a fresh array: hand it off, don't work there.
     *
     * Why from here and not from an ImageAnalysis stream: the shader's external texture and
     * CameraX's RGBA conversion turn the camera's YUV into RGB with different code (and, on many
     * phones, different range/matrix), so a reference from the other stream made photos come out
     * with a different contrast than the viewfinder had shown.
     */
    @Volatile var onReference: ((IntArray, Int, Int) -> Unit)? = null

    /** 0 = full quality · 1 = warm: no softness pass · 2 = hot: no glow either. */
    @Volatile private var quality = 0
    /** Shader pixels per view pixel; the display compositor scales the surface up for free. */
    private var renderScale = 1f
    @Volatile private var surfaceScale = 1f

    /** Rounded corners are drawn by the shader (a SurfaceView cannot be clipped by Compose). */
    @Volatile var cornerRadiusPx: Float = 0f
    /** RGB (0..1) painted outside the rounded corners; should match the page background. */
    @Volatile var outsideColor: FloatArray = floatArrayOf(0f, 0f, 0f)

    /**
     * Glass panels laid over the picture, as x0, y0, x1, y1, corner radius per panel (view pixels,
     * top-left origin). The picture behind each is replaced by a blurred copy, so the panel looks
     * frosted. Skipped when the phone runs warm.
     */
    @Volatile private var frostRects: FloatArray = FloatArray(0)

    fun setFrostRects(rects: FloatArray) {
        if (!rects.contentEquals(frostRects)) {
            frostRects = rects
            requestRender()
        }
    }

    /**
     * The next viewfinder frame as the photo will look (no glass panels, no rounded corners),
     * at most [maxSide] px on its long side: an instant stand-in for the shot until the camera's
     * own frame is developed. [onResult] runs on the main thread, with null if it failed.
     * If the viewfinder is paused it answers only once it draws again, so callers should
     * ignore a late answer.
     */
    fun snapshot(maxSide: Int, onResult: (Bitmap?) -> Unit) {
        queueEvent { renderer.requestSnapshot(maxSide) { bmp -> mainExecutor.execute { onResult(bmp) } } }
        requestRender()
    }

    /**
     * Uploads a new single-channel `0..255` live person mask (from CameraX `ImageAnalysis` running
     * MODNet-LiteRT) for GPU temporal smoothing: `mix(prev, cur, uMaskAlpha)`. Safe from any thread.
     */
    fun updatePersonMask(data: ByteArray, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || data.size < width * height) return
        queueEvent { renderer.uploadPersonMask(data, width, height) }
        requestRender()
    }

    /** Clears the live person mask so the shader falls back to the centred stand-in bell. */
    fun clearPersonMask() {
        queueEvent { renderer.clearPersonMask() }
        requestRender()
    }

    /** Called on the main thread if OpenGL setup fails, with a message for the user. */
    var onError: ((String) -> Unit)? = null

    private val renderer = VfRenderer()
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    val surfaceProvider = Preview.SurfaceProvider { request -> queueEvent { renderer.onSurfaceRequest(request) } }

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /**
     * Lowers the GPU load when the phone is hot or saving battery ([level] 0, 1 or 2): fewer
     * shader passes, and a smaller surface that the display hardware stretches to fit.
     * Call on the main thread.
     */
    fun setQuality(level: Int) {
        quality = level.coerceIn(0, 2)
        val scale = when (quality) { 0 -> 1f; 1 -> 0.8f; else -> 0.6f }
        if (scale != renderScale) {
            renderScale = scale
            applyRenderScale()
        }
    }

    private fun applyRenderScale() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (renderScale >= 0.999f) {
            holder.setSizeFromLayout()
            surfaceScale = 1f
        } else {
            val sw = max(1, (w * renderScale).toInt())
            val sh = max(1, (h * renderScale).toInt())
            holder.setFixedSize(sw, sh)
            surfaceScale = sw.toFloat() / w
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (renderScale < 0.999f) applyRenderScale()
    }

    private class CamSurface(val tex: Int, val st: SurfaceTexture, val width: Int, val height: Int) {
        @Volatile var rotation = -1
        /** True when the camera already wrote its orientation (and front mirror) into the texture matrix. */
        @Volatile var cameraTransform = true
        var cameraDone = false
        var superseded = false
    }

    private inner class VfRenderer : Renderer {
        private var program = 0
        private var lutTex = 0
        private var stampTex = 0
        private var current: CamSurface? = null
        private var pending: SurfaceRequest? = null
        private var viewW = 1
        private var viewH = 1
        private val texMatrix = FloatArray(16)
        private val uvToTex = FloatArray(16)
        private var uploadedLut: Lut3D? = null
        private var uploadedStamp: Any? = null
        private var frame = 0
        private var failed = false
        private var aPos = -1
        private val loc = HashMap<String, Int>()
        private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        // Glow: two small render targets ping-ponged through a separable blur.
        private var blurProgram = 0
        private var bPos = -1
        private var bSrc = -1
        private var bStep = -1
        private var bK = -1
        private val glowTex = IntArray(2)
        private val glowFbo = IntArray(2)
        private var glowW = 0
        private var glowH = 0
        private var glowOk = false
        private var blurK = 0f

        // Frost: the graded picture, tiny and blurred, for the glass panels to show.
        private val frostTex = IntArray(2)
        private val frostFbo = IntArray(2)
        private var frostW = 0
        private var frostH = 0
        private var frostOk = false
        private var frostBlurK = 0f
        private val frostRectBuf = FloatArray(MAX_FROST * 4)
        private val frostRadBuf = FloatArray(MAX_FROST)

        // Snapshot: one small target the next frame is drawn into again and read back.
        private var snapCallback: ((Bitmap?) -> Unit)? = null
        private var snapMaxSide = 0
        private val snapTex = IntArray(1)
        private val snapFbo = IntArray(1)
        private var snapW = 0
        private var snapH = 0

        // Live MODNet person mask ping-pong textures (GL_R8: 1 byte/pixel, ~256 KB at 512×512).
        private val maskTex = IntArray(2)
        private var maskCurIdx = 0
        private var maskW = 0
        private var maskH = 0
        private var maskAspect = 0f
        private var hasMask = false
        private var maskPrevValid = false
        private var maskUploadedAt = 0L
        private var maskBuf: ByteBuffer? = null

        // Tone reference: the raw camera frame, small, read back a few times a second.
        private val refTex = IntArray(1)
        private val refFbo = IntArray(1)
        private var refW = 0
        private var refH = 0
        private var refAt = 0L
        private var refBuf: ByteBuffer? = null
        // Read back through a pixel buffer, a frame late: a plain glReadPixels makes the CPU wait
        // for the GPU to finish the frame, several times a second.
        private val refPbo = IntArray(1)
        private var refPboSize = 0
        private var refPending = false
        private var pendW = 0
        private var pendH = 0
        /** The camera stream the pending read came from: after a switch it is dropped, not used. */
        private var pendFrom: CamSurface? = null
        private var usePbo = true
        private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            try {
                // A new EGL context: everything from a previous one is gone.
                current = null
                uploadedLut = null
                uploadedStamp = null
                loc.clear()
                glowTex.fill(0)
                glowFbo.fill(0)
                glowW = 0
                glowH = 0
                glowOk = false
                frostTex.fill(0)
                frostFbo.fill(0)
                frostW = 0
                frostH = 0
                frostOk = false
                snapTex[0] = 0
                snapFbo[0] = 0
                snapW = 0
                snapH = 0
                maskTex.fill(0)
                maskCurIdx = 0
                maskW = 0
                maskH = 0
                maskAspect = 0f
                hasMask = false
                maskPrevValid = false
                maskUploadedAt = 0L
                refTex[0] = 0
                refFbo[0] = 0
                refW = 0
                refH = 0
                refPbo[0] = 0
                refPboSize = 0
                refPending = false
                pendFrom = null
                program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
                aPos = GLES20.glGetAttribLocation(program, "aPos")
                // Without the blur program the viewfinder still works, just without glow.
                blurProgram = runCatching { buildProgram(BLUR_VERTEX_SHADER, BLUR_FRAGMENT_SHADER) }
                    .onFailure { Log.w(TAG, "glow blur unavailable", it) }
                    .getOrDefault(0)
                if (blurProgram != 0) {
                    bPos = GLES20.glGetAttribLocation(blurProgram, "aPos")
                    bSrc = GLES20.glGetUniformLocation(blurProgram, "uSrc")
                    bStep = GLES20.glGetUniformLocation(blurProgram, "uStep")
                    bK = GLES20.glGetUniformLocation(blurProgram, "uK")
                }
                val ids = IntArray(2)
                GLES20.glGenTextures(2, ids, 0)
                lutTex = ids[0]; stampTex = ids[1]
                uploadLut(Lut3D.identity(2))
                pending?.let { pending = null; fulfill(it) }
            } catch (t: Throwable) {
                fail(t)
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = max(1, width)
            viewH = max(1, height)
            GLES20.glViewport(0, 0, viewW, viewH)
        }

        fun onSurfaceRequest(request: SurfaceRequest) {
            if (failed) {
                request.willNotProvideSurface()
                return
            }
            if (program == 0 || EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) {
                pending?.willNotProvideSurface()
                pending = request
                return
            }
            fulfill(request)
        }

        private fun fulfill(request: SurfaceRequest) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val tex = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val res = request.resolution
            val st = SurfaceTexture(tex)
            st.setDefaultBufferSize(res.width, res.height)
            st.setOnFrameAvailableListener { requestRender() }
            val cs = CamSurface(tex, st, res.width, res.height)
            val surface = Surface(st)

            current?.let { it.superseded = true; maybeRelease(it) }
            current = cs
            // Never carry a silhouette from the previous camera stream into the new one.
            clearPersonMask()

            request.setTransformationInfoListener(mainExecutor) { info ->
                cs.cameraTransform = info.hasCameraTransform()
                cs.rotation = info.rotationDegrees
                requestRender()
            }
            request.provideSurface(surface, mainExecutor) {
                surface.release()
                queueEvent {
                    cs.cameraDone = true
                    maybeRelease(cs)
                }
            }
        }

        fun uploadPersonMask(data: ByteArray, w: Int, h: Int) {
            if (failed) return
            val need = w * h
            val buf = maskBuf?.takeIf { it.capacity() >= need }
                ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { maskBuf = it }
            buf.clear()
            buf.put(data, 0, need)
            buf.rewind()

            // Use texture unit 6 explicitly so we never disturb active camera/LUT/stamp bindings.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE6)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            if (maskTex[0] == 0) {
                GLES20.glGenTextures(2, maskTex, 0)
                for (i in 0 until 2) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex[i])
                    setLinearClamp(GLES20.GL_TEXTURE_2D)
                }
            }
            if (w != maskW || h != maskH || !hasMask || !maskPrevValid) {
                // First upload after clear/switch/resize: seed both ping-pong textures identically
                // so a stale mask from before the reset can never ghost back as `prev`.
                for (i in 0 until 2) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex[i])
                    if (w != maskW || h != maskH) {
                        GLES20.glTexImage2D(
                            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0,
                            GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, buf,
                        )
                    } else {
                        GLES20.glTexSubImage2D(
                            GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                            GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, buf,
                        )
                    }
                    buf.rewind()
                }
                maskW = w
                maskH = h
                maskCurIdx = 0
                maskPrevValid = true
            } else {
                // Ping-pong: write incoming mask into the inactive texture so prev stays intact.
                val nextIdx = 1 - maskCurIdx
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex[nextIdx])
                GLES20.glTexSubImage2D(
                    GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                    GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, buf,
                )
                maskCurIdx = nextIdx
            }
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
            maskAspect = w.toFloat() / h
            maskUploadedAt = android.os.SystemClock.uptimeMillis()
            hasMask = true
        }

        fun clearPersonMask() {
            hasMask = false
            maskPrevValid = false
            maskUploadedAt = 0L
        }

        private fun maybeRelease(cs: CamSurface) {
            if (cs.cameraDone && cs.superseded) {
                cs.st.release()
                GLES20.glDeleteTextures(1, intArrayOf(cs.tex), 0)
            }
        }

        override fun onDrawFrame(gl: GL10?) {
            val cs = current
            val lk = look
            if (failed || cs == null || lk == null || cs.rotation < 0) {
                // Until we know how the frames are oriented, consume them and show black.
                if (cs != null && !failed) runCatching { cs.st.updateTexImage() }
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                answerSnapshot(null)
                return
            }
            if (hidden) {
                // covered: take the frame so the camera never waits on us, draw nothing
                runCatching { cs.st.updateTexImage() }
                GLES20.glClearColor(outsideColor[0], outsideColor[1], outsideColor[2], 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                answerSnapshot(null)
                return
            }
            try {
                cs.st.updateTexImage()
                cs.st.getTransformMatrix(texMatrix)
                draw(cs, lk)
                if (snapCallback != null) answerSnapshot(readSnapshot())
                val sink = onReference
                val now = android.os.SystemClock.uptimeMillis()
                if (sink != null && now - refAt >= REF_INTERVAL_MS) {
                    refAt = now
                    readReference(cs, sink)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "draw failed", t)
                // don't leave a glow target bound for the next frame
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, viewW, viewH)
                answerSnapshot(null)
            }
        }

        /** GL thread. A newer request replaces an unanswered one (which then gets null). */
        fun requestSnapshot(maxSide: Int, callback: (Bitmap?) -> Unit) {
            answerSnapshot(null)
            snapMaxSide = maxSide
            snapCallback = callback
        }

        private fun answerSnapshot(bmp: Bitmap?) {
            val cb = snapCallback ?: return
            snapCallback = null
            cb(bmp)
        }

        /**
         * Draws the picture pass again, right after [draw] (all its uniforms and textures are
         * still set), into a small target without the glass panels and corners, and reads it back.
         */
        private fun readSnapshot(): Bitmap? {
            val s = min(1f, snapMaxSide.toFloat() / max(viewW, viewH))
            val w = max(1, (viewW * s).toInt())
            val h = max(1, (viewH * s).toInt())
            if (!ensureSnapTarget(w, h)) return null
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, snapFbo[0])
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(program)
            GLES20.glUniform1i(u("uFrostN"), 0)
            GLES20.glUniform1f(u("uCorner"), 0f)
            GLES20.glUniform1i(u("uPass"), 0)
            drawQuad(aPos)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, viewW, viewH)
            // ARGB_8888 is stored as R, G, B, A bytes: the same layout glReadPixels gives.
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            raw.copyPixelsFromBuffer(buf)
            // GL rows run bottom-up.
            val upright = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { preScale(1f, -1f) }, false)
            if (upright !== raw) raw.recycle()
            return upright
        }

        /**
         * Draws the whole camera frame, ungraded (pass 3, no centre-crop), into a small target
         * and hands its ARGB pixels to [sink]. Runs right after [draw], whose program and camera
         * texture are still bound. With a pixel buffer the pixels of the previous call are
         * handed over and this frame's are only requested, so nothing waits on the GPU; the
         * reference is then one interval ([REF_INTERVAL_MS]) old, which nothing notices.
         */
        private fun readReference(cs: CamSurface, sink: (IntArray, Int, Int) -> Unit) {
            if (usePbo && refPending) {
                val px = collectReference()
                if (px != null && pendFrom === cs) sink(px, pendW, pendH)
            }
            val s = REF_LONG_SIDE.toFloat() / max(cs.width, cs.height)
            val w = max(8, (cs.width * s).toInt())
            val h = max(8, (cs.height * s).toInt())
            if (!ensureRefTarget(w, h)) return
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, refFbo[0])
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(program)
            // uv 0..1 straight onto the texture: the full frame, as the still captures it
            GLES20.glUniformMatrix4fv(u("uUvToTex"), 1, false, identity, 0)
            GLES20.glUniform1i(u("uPass"), 3)
            drawQuad(aPos)
            val bytes = w * h * 4
            if (usePbo && ensureRefPbo(bytes)) {
                GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, refPbo[0])
                GLES30.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0)
                GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                refPending = true
                pendFrom = cs
                pendW = w
                pendH = h
            } else {
                val buf = refBuf?.takeIf { it.capacity() >= bytes }
                    ?: ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).also { refBuf = it }
                buf.rewind()
                GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                buf.rewind()
                sink(rgbaToArgb(buf, w * h), w, h)
            }
            GLES20.glUniformMatrix4fv(u("uUvToTex"), 1, false, uvToTex, 0)
            GLES20.glUniform1i(u("uPass"), 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, viewW, viewH)
        }

        /** The pixels the last [readReference] asked for; null (and no more buffers) if mapping fails. */
        private fun collectReference(): IntArray? {
            refPending = false
            val n = pendW * pendH
            GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, refPbo[0])
            val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, n * 4, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            val px = mapped?.let { rgbaToArgb(it.order(ByteOrder.nativeOrder()), n) }
            if (mapped != null) GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (px == null) {
                Log.w(TAG, "pixel buffer readback unavailable: reading the reference directly")
                usePbo = false
            }
            return px
        }

        private fun ensureRefPbo(bytes: Int): Boolean {
            if (refPbo[0] == 0) GLES20.glGenBuffers(1, refPbo, 0)
            if (refPbo[0] == 0) {
                usePbo = false
                return false
            }
            if (refPboSize != bytes) {
                GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, refPbo[0])
                GLES20.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ)
                GLES20.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                refPboSize = bytes
            }
            return true
        }

        /** [n] RGBA pixels (GL's byte order) as ARGB ints, read as whole ints rather than byte by byte. */
        private fun rgbaToArgb(buf: ByteBuffer, n: Int): IntArray {
            val px = IntArray(n)
            // little-endian: the bytes R, G, B, A read as one int are 0xAABBGGRR
            buf.asIntBuffer().get(px, 0, n)
            for (i in 0 until n) {
                val v = px[i]
                px[i] = (v and 0x0000ff00) or ((v and 0xff) shl 16) or ((v ushr 16) and 0xff) or (0xff shl 24)
            }
            return px
        }

        private fun ensureRefTarget(w: Int, h: Int): Boolean {
            if (refTex[0] != 0 && w == refW && h == refH) return true
            if (refTex[0] == 0) {
                GLES20.glGenTextures(1, refTex, 0)
                GLES20.glGenFramebuffers(1, refFbo, 0)
            }
            // Use unused unit 8 so unit 6 (uMaskCur) is never clobbered by refTex setup.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE8)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, refTex[0])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            setLinearClamp(GLES20.GL_TEXTURE_2D)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, refFbo[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, refTex[0], 0,
            )
            val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            refW = if (ok) w else 0
            refH = if (ok) h else 0
            if (!ok) Log.w(TAG, "tone reference target incomplete")
            return ok
        }

        private fun ensureSnapTarget(w: Int, h: Int): Boolean {
            if (snapTex[0] != 0 && w == snapW && h == snapH) return true
            if (snapTex[0] == 0) {
                GLES20.glGenTextures(1, snapTex, 0)
                GLES20.glGenFramebuffers(1, snapFbo, 0)
            }
            // Use unused unit 8 so unit 6 (uMaskCur) stays intact for readSnapshot().
            GLES20.glActiveTexture(GLES20.GL_TEXTURE8)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, snapTex[0])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            setLinearClamp(GLES20.GL_TEXTURE_2D)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, snapFbo[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, snapTex[0], 0,
            )
            val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            snapW = if (ok) w else 0
            snapH = if (ok) h else 0
            if (!ok) Log.w(TAG, "snapshot target incomplete")
            return ok
        }

        private fun draw(cs: CamSurface, look: Look) {
            val original = compare
            val lk = if (original) look.original() else look
            val p = lk.preset
            val sc = if (original) Scene.NONE else scene
            // the preset's colour pipeline (scene-adaptive LUT when active, e.g. Superia 400)
            val lut = sc.gradeLut ?: p.grade
            if (uploadedLut !== lut) {
                uploadLut(lut)
                uploadedLut = lut
            }
            val stp = if (original) null else stamp
            val stampKey = stp?.let { Triple(it, viewW, viewH) }
            if (stp != null && stampKey != uploadedStamp) {
                uploadStamp(stp)
                uploadedStamp = stampKey
            }

            // ── display uv → camera texture mapping (centre-crop, mirror, rotation) ──
            // When the Surface is connected straight to the camera (the normal case), the
            // SurfaceTexture matrix already turns the sensor image upright for the phone's
            // natural (portrait) orientation and mirrors the front camera. Rotating again by
            // rotationDegrees showed the picture sideways and squashed, so our own rotation
            // and mirror are only applied when the camera did not do it.
            val camXform = cs.cameraTransform
            val rot = if (camXform) 0 else cs.rotation
            val flip = mirror && !camXform
            // Size of the image as seen through texMatrix (swapped if the matrix holds a 90° turn).
            val texTurned = abs(texMatrix[0]) < abs(texMatrix[4])
            val (bw, bh) = if (texTurned) cs.height to cs.width else cs.width to cs.height
            val (cw, ch) = if (rot % 180 == 90) bh to bw else bw to bh
            val contentAspect = cw.toFloat() / ch
            val viewAspect = viewW.toFloat() / viewH
            val sx = if (contentAspect > viewAspect) viewAspect / contentAspect else 1f
            val sy = if (contentAspect > viewAspect) 1f else contentAspect / viewAspect
            var m = affine(sx, 0f, 0.5f * (1 - sx), 0f, sy, 0.5f * (1 - sy))
            if (flip) m = mul(affine(-1f, 0f, 1f, 0f, 1f, 0f), m)
            val r = when (rot) {
                90 -> affine(0f, 1f, 0f, -1f, 0f, 1f)
                180 -> affine(-1f, 0f, 1f, 0f, -1f, 1f)
                270 -> affine(0f, -1f, 1f, 1f, 0f, 0f)
                else -> affine(1f, 0f, 0f, 0f, 1f, 0f)
            }
            m = mul(r, m)
            m = mul(affine(1f, 0f, 0f, 0f, -1f, 1f), m) // image y-down → GL t-up
            toMat4(m, uvToTex)

            // Linear part of (texMatrix ∘ m): converts display-space steps into texture-space steps.
            val l00 = texMatrix[0] * m[0] + texMatrix[4] * m[3]
            val l01 = texMatrix[0] * m[1] + texMatrix[4] * m[4]
            val l10 = texMatrix[1] * m[0] + texMatrix[5] * m[3]
            val l11 = texMatrix[1] * m[1] + texMatrix[5] * m[4]
            fun step(du: Float, dv: Float) = floatArrayOf(l00 * du + l01 * dv, l10 * du + l11 * dv)

            val q = quality
            val longSide = max(viewW, viewH)
            val softK = if (q >= 1) 0f else lk.softK.let { if (abs(it) > 0.02f) it else 0f }
            val softKEdge = if (q >= 1) 0f else lk.softKEdge.let { if (abs(it) > 0.02f) it else 0f }
            // the lens's colour fringes: two extra taps, dropped only when the phone is hot
            val ca = if (q >= 2) 0f else lk.aberration
            val blurPx = lk.softRadius(longSide) * 0.7f
            val blurX = step(blurPx / viewW, 0f)
            val blurY = step(0f, blurPx / viewH)
            // micro-contrast: a wider mask, only for looks that set it (and not when the phone is warm)
            val microK = if (q >= 1) 0f else lk.microK.let { if (abs(it) > 0.02f) it else 0f }
            // Five equal taps (centre + four diagonals d apart) spread 4/5·d² per axis; the CPU's
            // box blur of radius r spreads ≈ r²/3, so d = r·√(5/12). The camera texture is
            // sampled 4 fewer times per pixel than with the old 3×3 grid, at the same spread.
            val microPx = lk.microRadius(longSide) * MICRO_TAP_SPACING
            val microX = step(microPx / viewW, 0f)
            val microY = step(0f, microPx / viewH)
            val bloom = if (q >= 2) 0f else lk.glowAmount()
            val useGlow = bloom > 0f && blurProgram != 0 && ensureGlowTargets()

            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cs.tex)
            GLES20.glUniform1i(u("uCam"), 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES20.glUniform1i(u("uLut"), 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stampTex)
            GLES20.glUniform1i(u("uStamp"), 3)
            val nowMs = android.os.SystemClock.uptimeMillis()
            val maskAge = if (maskUploadedAt > 0L) (nowMs - maskUploadedAt).coerceAtLeast(0L) else MASK_MAX_AGE_MS
            val maskWeight = when {
                !hasMask || maskTex[0] == 0 || original -> 0f
                maskAge <= MASK_STALE_START_MS -> 1f
                maskAge >= MASK_MAX_AGE_MS -> 0f
                else -> 1f - (maskAge - MASK_STALE_START_MS).toFloat() / (MASK_MAX_AGE_MS - MASK_STALE_START_MS)
            }
            val useMask = maskWeight > 0.01f
            val timeAlpha = if (maskPrevValid) {
                (MASK_TEMPORAL_ALPHA + (1f - MASK_TEMPORAL_ALPHA) * (maskAge.toFloat() / MASK_BLEND_MS))
                    .coerceIn(MASK_TEMPORAL_ALPHA, 1f)
            } else 1f
            val maskSx = if (maskAspect > 0f && maskAspect > viewAspect) viewAspect / maskAspect else if (maskAspect > 0f) 1f else sx
            val maskSy = if (maskAspect > 0f && maskAspect <= viewAspect) maskAspect / viewAspect else if (maskAspect > 0f) 1f else sy
            if (useMask) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE6)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex[maskCurIdx])
                GLES20.glActiveTexture(GLES20.GL_TEXTURE7)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex[1 - maskCurIdx])
                // Keep driving frames briefly until the temporal blend settles to `cur` (1.0)
                // or a stale mask finishes fading out.
                if (maskAge < MASK_BLEND_MS || maskAge in MASK_STALE_START_MS..MASK_MAX_AGE_MS) {
                    requestRender()
                }
            }
            GLES20.glUniform1i(u("uMaskCur"), 6)
            GLES20.glUniform1i(u("uMaskPrev"), 7)
            GLES20.glUniform1i(u("uHasMask"), if (useMask) 1 else 0)
            GLES20.glUniform1f(u("uMaskAlpha"), timeAlpha)
            GLES20.glUniform1f(u("uMaskWeight"), maskWeight)
            GLES20.glUniform2f(u("uMaskScale"), maskSx, maskSy)

            GLES20.glUniformMatrix4fv(u("uTexMatrix"), 1, false, texMatrix, 0)
            GLES20.glUniformMatrix4fv(u("uUvToTex"), 1, false, uvToTex, 0)

            GLES20.glUniform1f(u("uLutSize"), lut.size.toFloat())
            GLES20.glUniform3f(u("uLutMin"), lut.domainMin[0], lut.domainMin[1], lut.domainMin[2])
            GLES20.glUniform3f(
                u("uLutScale"),
                1f / (lut.domainMax[0] - lut.domainMin[0]),
                1f / (lut.domainMax[1] - lut.domainMin[1]),
                1f / (lut.domainMax[2] - lut.domainMin[2]),
            )
            GLES20.glUniform1f(u("uIntensity"), lk.intensity)
            GLES20.glUniform1f(u("uSoftK"), softK)
            GLES20.glUniform1f(u("uSoftKEdge"), softKEdge)
            GLES20.glUniform1f(u("uCa"), ca)
            GLES20.glUniform1f(u("uGrainCell"), lk.grainCell(longSide))
            GLES20.glUniform1f(u("uChromaCell"), lk.chromaCell(longSide))
            GLES20.glUniform1f(u("uMicroK"), microK)
            // the scene step (Scene): skin guard on the sharpening, flash light and shoulder before the LUT
            GLES20.glUniform1f(u("uSkinGuard"), sc.skinGuard)
            GLES20.glUniform1f(u("uKnee"), sc.knee)
            GLES20.glUniform1f(u("uShoulder"), sc.shoulder)
            GLES20.glUniform3f(
                u("uFlash"), Scene.FLASH_LIFT * sc.flash, Scene.FLASH_DROP * sc.flash, Scene.FLASH_HOT * sc.flash,
            )
            GLES20.glUniform4f(
                u("uRelight"), sc.relight, sc.relightSubj, sc.relightBg, sc.relightHot,
            )
            GLES20.glUniform3f(u("uRelightExtra"), sc.relightVeil, sc.relightRoll, sc.relightSkyGuard)
            GLES20.glUniform2f(u("uRelightIntrinsic"), sc.relightFlashIrr, sc.relightAmbKeep)
            GLES20.glUniform4f(u("uLightDir"), sc.lightDirX, sc.lightDirY, sc.lightAsym, sc.nightAmt)
            GLES20.glUniform3f(u("uRelightTint"), sc.tintR, sc.tintG, sc.tintB)
            val basePx = max(6f, min(viewW, viewH) * 0.04f)
            val baseX = step(basePx / viewW, 0f)
            val baseY = step(0f, basePx / viewH)
            GLES20.glUniform2f(u("uBaseX"), baseX[0], baseX[1])
            GLES20.glUniform2f(u("uBaseY"), baseY[0], baseY[1])
            GLES20.glUniform2f(u("uSkinEnhance"), sc.skinLift, sc.skinFresh)
            GLES20.glUniform3f(u("uSubject"), sc.subjectX, sc.subjectY, sc.subjectR)
            GLES20.glUniform2f(u("uMicroX"), microX[0], microX[1])
            GLES20.glUniform2f(u("uMicroY"), microY[0], microY[1])
            GLES20.glUniform2f(u("uBlurX"), blurX[0], blurX[1])
            GLES20.glUniform2f(u("uBlurY"), blurY[0], blurY[1])
            GLES20.glUniform1f(u("uBloom"), if (useGlow) bloom else 0f)
            GLES20.glUniform3f(u("uBloomTint"), p.bloomTint[0], p.bloomTint[1], p.bloomTint[2])
            GLES20.glUniform1f(u("uBloomThr"), p.bloomThreshold)
            GLES20.glUniform1i(u("uGlow"), 4)
            if (useGlow) {
                // 2×2 taps per small glow pixel, so the downsampled highlights don't shimmer
                val dx = step(0.25f / glowW, 0f)
                val dy = step(0f, 0.25f / glowH)
                GLES20.glUniform2f(u("uDownX"), dx[0], dx[1])
                GLES20.glUniform2f(u("uDownY"), dy[0], dy[1])
            }
            val bg = outsideColor
            GLES20.glUniform3f(u("uBg"), bg[0], bg[1], bg[2])
            // corner radius is in view pixels; the surface may be smaller than the view
            GLES20.glUniform1f(u("uCorner"), cornerRadiusPx * surfaceScale)
            GLES20.glUniform1f(u("uVignette"), lk.vignetteAmount())
            GLES20.glUniform1f(u("uGrain"), lk.grainAmount(longSide))
            GLES20.glUniform1f(u("uGrainEven"), p.grainEven)
            GLES20.glUniform1f(u("uChroma"), lk.chromaAmount(longSide))
            GLES20.glUniform2f(u("uViewSize"), viewW.toFloat(), viewH.toFloat())
            frame = (frame + 1) % 997
            GLES20.glUniform1f(u("uSeed"), frame * 7.31f)
            GLES20.glUniform1i(u("uUseStamp"), if (stp != null) 1 else 0)

            if (useGlow) {
                // 1. graded highlights into the small target (unit 4 unbound: no feedback loop)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, glowFbo[0])
                GLES20.glViewport(0, 0, glowW, glowH)
                GLES20.glUniform1i(u("uPass"), 1)
                drawQuad(aPos)
                // 2. wide blur: horizontal into target 1, vertical back into target 0
                blur(glowTex[0], glowFbo[1], 1f / glowW, 0f)
                blur(glowTex[1], glowFbo[0], 0f, 1f / glowH)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glUseProgram(program)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glowTex[0])
            }

            // 3. frost for the glass panels: the graded picture, tiny, blurred twice over
            val rects = frostRects
            val panels = min(rects.size / 5, MAX_FROST)
            val useFrost = panels > 0 && q == 0 && blurProgram != 0 && ensureFrostTargets()
            if (useFrost) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frostFbo[0])
                GLES20.glViewport(0, 0, frostW, frostH)
                val fx = step(0.5f / frostW, 0f)
                val fy = step(0f, 0.5f / frostH)
                GLES20.glUniform2f(u("uDownX"), fx[0], fx[1])
                GLES20.glUniform2f(u("uDownY"), fy[0], fy[1])
                GLES20.glUniform1i(u("uPass"), 2)
                drawQuad(aPos)
                repeat(2) {
                    blur(frostTex[0], frostFbo[1], 1f / frostW, 0f, frostW, frostH, frostBlurK)
                    blur(frostTex[1], frostFbo[0], 0f, 1f / frostH, frostW, frostH, frostBlurK)
                }
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glUseProgram(program)
                // blur() borrowed unit 4: give the glow its texture back
                if (useGlow) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glowTex[0])
                }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frostTex[0])
                for (i in 0 until panels) {
                    // view pixels → surface pixels (the surface may be rendered smaller)
                    frostRectBuf[i * 4] = rects[i * 5] * surfaceScale
                    frostRectBuf[i * 4 + 1] = rects[i * 5 + 1] * surfaceScale
                    frostRectBuf[i * 4 + 2] = rects[i * 5 + 2] * surfaceScale
                    frostRectBuf[i * 4 + 3] = rects[i * 5 + 3] * surfaceScale
                    frostRadBuf[i] = rects[i * 5 + 4] * surfaceScale
                }
                GLES20.glUniform4fv(u("uFrostRect[0]"), panels, frostRectBuf, 0)
                GLES20.glUniform1fv(u("uFrostRad[0]"), panels, frostRadBuf, 0)
            }
            GLES20.glUniform1i(u("uFrost"), 5)
            GLES20.glUniform1i(u("uFrostN"), if (useFrost) panels else 0)

            // 4. the picture, one sample of the blurred glow per pixel
            GLES20.glViewport(0, 0, viewW, viewH)
            GLES20.glUniform1i(u("uPass"), 0)
            drawQuad(aPos)
        }

        private fun drawQuad(attr: Int) {
            GLES20.glEnableVertexAttribArray(attr)
            GLES20.glVertexAttribPointer(attr, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(attr)
        }

        /**
         * One direction of a Gaussian blur, from texture [src] into framebuffer [dstFbo], which is
         * [w] × [h] pixels. Defaults to the glow targets.
         */
        private fun blur(src: Int, dstFbo: Int, du: Float, dv: Float, w: Int = glowW, h: Int = glowH, k: Float = blurK) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dstFbo)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(blurProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src)
            GLES20.glUniform1i(bSrc, 4)
            GLES20.glUniform2f(bStep, du * BLUR_TAP_SPACING, dv * BLUR_TAP_SPACING)
            GLES20.glUniform1f(bK, k)
            drawQuad(bPos)
        }

        /**
         * (Re)creates the two frost targets: [FROST_SHORT_SIDE] px on the short side, plenty for
         * something that is blurred anyway. Returns false if unsupported.
         */
        private fun ensureFrostTargets(): Boolean {
            val s = FROST_SHORT_SIDE.toFloat() / max(1, min(viewW, viewH))
            val w = max(8, (viewW * s).toInt())
            val h = max(8, (viewH * s).toInt())
            if (frostTex[0] != 0 && w == frostW && h == frostH) return frostOk
            if (frostTex[0] == 0) {
                GLES20.glGenTextures(2, frostTex, 0)
                GLES20.glGenFramebuffers(2, frostFbo, 0)
            }
            var ok = true
            for (i in 0 until 2) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frostTex[i])
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
                )
                setLinearClamp(GLES20.GL_TEXTURE_2D)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frostFbo[i])
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, frostTex[i], 0,
                )
                ok = ok && GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            frostW = w
            frostH = h
            frostOk = ok
            // σ ≈ 2.5 taps (5 texels); two rounds of it make the wide, milky blur of frosted glass
            val sigmaTaps = 2.5f
            frostBlurK = 1f / (2f * sigmaTaps * sigmaTaps)
            if (!ok) Log.w(TAG, "frost targets incomplete: glass panels stay unblurred")
            return ok
        }

        /**
         * (Re)creates the two small glow targets for the current surface size. Their short side
         * is [GLOW_SHORT_SIDE] px, like the CPU engine's glow map. Returns false if unsupported.
         */
        private fun ensureGlowTargets(): Boolean {
            val s = GLOW_SHORT_SIDE.toFloat() / max(1, min(viewW, viewH))
            val w = max(8, (viewW * s).toInt())
            val h = max(8, (viewH * s).toInt())
            if (glowTex[0] != 0 && w == glowW && h == glowH) return glowOk
            if (glowTex[0] == 0) {
                GLES20.glGenTextures(2, glowTex, 0)
                GLES20.glGenFramebuffers(2, glowFbo, 0)
            }
            var ok = true
            for (i in 0 until 2) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glowTex[i])
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
                )
                setLinearClamp(GLES20.GL_TEXTURE_2D)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, glowFbo[i])
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, glowTex[i], 0,
                )
                ok = ok && GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            glowW = w
            glowH = h
            glowOk = ok
            // σ ≈ 4 % of the short side, as the photo's glow (3 box blurs of radius short/24)
            val sigmaTaps = 0.0405f * min(w, h) / BLUR_TAP_SPACING
            blurK = 1f / (2f * sigmaTaps * sigmaTaps)
            if (!ok) Log.w(TAG, "glow targets incomplete: viewfinder glow off")
            return ok
        }

        private fun u(name: String): Int = loc.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }

        private fun uploadLut(lut: Lut3D) {
            val buf = ByteBuffer.allocateDirect(lut.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buf.put(lut.data).position(0)
            GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F, lut.size, lut.size, lut.size, 0, GLES20.GL_RGB, GLES20.GL_FLOAT, buf)
            setLinearClamp(GLES30.GL_TEXTURE_3D)
            GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES20.GL_CLAMP_TO_EDGE)
        }

        private fun uploadStamp(s: Stamp) {
            // Draw the stamp over black; the shader screens it onto the image.
            val px = IntArray(viewW * viewH) { 0xFF000000.toInt() }
            DateStamp.draw(px, viewW, viewH, s.text, s.color)
            val bmp = Bitmap.createBitmap(px, viewW, viewH, Bitmap.Config.ARGB_8888)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stampTex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            setLinearClamp(GLES20.GL_TEXTURE_2D)
            bmp.recycle()
        }

        private fun setLinearClamp(target: Int) {
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        private fun fail(t: Throwable) {
            Log.e(TAG, "GL viewfinder failed", t)
            failed = true
            pending?.willNotProvideSurface()
            pending = null
            mainExecutor.execute { onError?.invoke("Khung ngắm GPU lỗi: ${t.message}") }
        }
    }

    /** Shader sources are internal so a unit test can compile-check them off the phone. */
    internal companion object {
        private const val TAG = "GlViewfinder"

        /** Short side of the glow targets, as the CPU engine's glow map. */
        private const val GLOW_SHORT_SIDE = 160
        /** Starting blend factor for stationary mask smoothing; decays rapidly to 1.0 over [MASK_BLEND_MS]. */
        private const val MASK_TEMPORAL_ALPHA = 0.72f
        /** Time window after an upload before the mask fully settles onto `cur` (eliminates permanent ghost). */
        private const val MASK_BLEND_MS = 90L
        /** Age at which an unrefreshed mask begins fading smoothly away instead of sticking on screen. */
        private const val MASK_STALE_START_MS = 320L
        /** Age at which an unrefreshed mask is dropped completely. */
        private const val MASK_MAX_AGE_MS = 650L
        /** Short side of the frost targets. */
        private const val FROST_SHORT_SIDE = 72
        /** Most glass panels frosted at once; the shader has the same limit. */
        private const val MAX_FROST = 4
        /** Glow blur taps sit this many texels apart (bilinear filtering fills the gaps). */
        private const val BLUR_TAP_SPACING = 2f
        /** Diagonal micro-contrast tap offset per unit of [Look.microRadius]: √(5/12). */
        private const val MICRO_TAP_SPACING = 0.6455f
        /** How often the tone reference ([onReference]) is read back from the GPU. */
        const val REF_INTERVAL_MS = 150L
        /** Long side of the tone reference frame: ~30 k pixels, plenty for histograms and the scene. */
        private const val REF_LONG_SIDE = 200

        const val BLUR_VERTEX_SHADER = """#version 300 es
in vec2 aPos;
out vec2 vT;
void main() {
    vT = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        /** 13-tap Gaussian along [uStep]; [uK] = 1 / (2σ²) with σ in taps. */
        const val BLUR_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec2 vT;
out vec4 outColor;
uniform sampler2D uSrc;
uniform vec2 uStep;
uniform float uK;
void main() {
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    for (int i = -6; i <= 6; i++) {
        float f = float(i);
        float w = exp(-f * f * uK);
        acc += texture(uSrc, vT + uStep * f).rgb * w;
        wsum += w;
    }
    outColor = vec4(acc / wsum, 1.0);
}
"""

        /** Row-major 2D affine: x' = a x + b y + c ; y' = d x + e y + f. */
        private fun affine(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = floatArrayOf(a, b, c, d, e, f, 0f, 0f, 1f)

        private fun mul(p: FloatArray, q: FloatArray): FloatArray {
            val r = FloatArray(9)
            for (i in 0 until 3) for (j in 0 until 3) {
                r[i * 3 + j] = p[i * 3] * q[j] + p[i * 3 + 1] * q[3 + j] + p[i * 3 + 2] * q[6 + j]
            }
            return r
        }

        /** Row-major 3x3 affine → column-major 4x4 acting on (x, y, 0, 1). */
        private fun toMat4(m: FloatArray, out: FloatArray) {
            out.fill(0f)
            out[0] = m[0]; out[1] = m[3]
            out[4] = m[1]; out[5] = m[4]
            out[10] = 1f
            out[12] = m[2]; out[13] = m[5]; out[15] = 1f
        }

        private fun buildProgram(vs: String, fs: String): Int {
            val v = compile(GLES20.GL_VERTEX_SHADER, vs)
            val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, v)
            GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) error("link: " + GLES20.glGetProgramInfoLog(p))
            return p
        }

        private fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) error("compile: " + GLES20.glGetShaderInfoLog(s))
            return s
        }

        const val VERTEX_SHADER = """#version 300 es
in vec2 aPos;
uniform mat4 uTexMatrix;
uniform mat4 uUvToTex;
out vec2 vTex;
out vec2 vTexC;
out vec2 vUv;
void main() {
    vec2 uv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
    vUv = uv;
    vTex = (uTexMatrix * uUvToTex * vec4(uv, 0.0, 1.0)).xy;
    // centre of the picture in texture space: the lens's colour fringes scale around it
    vTexC = (uTexMatrix * uUvToTex * vec4(0.5, 0.5, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        // Mirrors VintageEngine step by step.
        const val FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp sampler3D;
in vec2 vTex;
in vec2 vTexC;
in vec2 vUv;
out vec4 outColor;

uniform samplerExternalOES uCam;
uniform sampler3D uLut;
uniform sampler2D uStamp;

uniform float uLutSize;
uniform vec3 uLutMin;
uniform vec3 uLutScale;
uniform float uIntensity;
uniform float uSoftK;
uniform float uSoftKEdge;
uniform float uCa;
uniform float uGrainCell;
uniform float uChromaCell;
uniform float uMicroK;
uniform float uSkinGuard;
uniform float uKnee;
uniform float uShoulder;
uniform vec3 uFlash;
uniform vec4 uRelight;
uniform vec3 uRelightExtra;
uniform vec2 uRelightIntrinsic;
uniform vec4 uLightDir;
uniform vec3 uRelightTint;
uniform vec2 uBaseX;
uniform vec2 uBaseY;
uniform vec2 uSkinEnhance;
uniform vec3 uSubject;
uniform vec2 uMicroX;
uniform vec2 uMicroY;
uniform vec2 uBlurX;
uniform vec2 uBlurY;
uniform float uBloom;
uniform vec3 uBloomTint;
uniform float uBloomThr;
uniform sampler2D uGlow;
uniform sampler2D uMaskCur;
uniform sampler2D uMaskPrev;
uniform int uHasMask;
uniform float uMaskAlpha;
uniform float uMaskWeight;
uniform vec2 uMaskScale;
uniform vec2 uDownX;
uniform vec2 uDownY;
uniform int uPass;
uniform vec3 uBg;
uniform float uCorner;
uniform float uVignette;
uniform float uGrain;
uniform float uGrainEven;
uniform float uChroma;
uniform vec2 uViewSize;
uniform float uSeed;
uniform bool uUseStamp;
uniform sampler2D uFrost;
uniform int uFrostN;
uniform vec4 uFrostRect[4];
uniform float uFrostRad[4];

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// Smooth value noise at q (lattice units): a triangular -1..1 value per lattice point, blended
// with smoothstep weights (VintageEngine.valueNoise; same kind of noise, not the same pattern).
vec2 hash2(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

float valueNoise(vec2 q, float seed) {
    vec2 i = floor(q);
    vec2 f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    vec2 o = i + seed;
    float a = hash(o) + hash(o + 17.3) - 1.0;
    float b = hash(o + vec2(1.0, 0.0)) + hash(o + vec2(18.3, 17.3)) - 1.0;
    float c = hash(o + vec2(0.0, 1.0)) + hash(o + vec2(17.3, 18.3)) - 1.0;
    float d = hash(o + vec2(1.0, 1.0)) + hash(o + 18.3) - 1.0;
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

// Two independent value-noise fields from one lattice walk (the red and blue colour noise):
// half the hashing of two valueNoise calls.
vec2 valueNoise2(vec2 q, float seed) {
    vec2 i = floor(q);
    vec2 f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    vec2 o = i + seed;
    vec2 a = hash2(o) + hash2(o + 17.3) - 1.0;
    vec2 b = hash2(o + vec2(1.0, 0.0)) + hash2(o + vec2(18.3, 17.3)) - 1.0;
    vec2 c = hash2(o + vec2(0.0, 1.0)) + hash2(o + vec2(17.3, 18.3)) - 1.0;
    vec2 d = hash2(o + vec2(1.0, 1.0)) + hash2(o + 18.3) - 1.0;
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

// How much a colour looks like skin, 0..1 (Scene.skin).
float skinW(vec3 c) {
    float d = c.r - c.b;
    if (d <= 0.0001 || c.g > c.r) return 0.0;
    float hue = (c.g - c.b) / d;
    float sat = d / c.r;
    return smoothstep(0.04, 0.22, hue) * (1.0 - smoothstep(0.70, 0.85, hue))
         * smoothstep(0.07, 0.16, sat) * (1.0 - smoothstep(0.62, 0.78, sat))
         * smoothstep(0.01, 0.025, d) * smoothstep(0.08, 0.22, c.r);
}

// Live MODNet person alpha matte with motion-gated, time-decaying smoothing:
// moving silhouettes snap straight to `cur` so previous frames never leave ghost shadows.
float maskAt(vec2 uv) {
    vec2 mUv = (uv - 0.5) * uMaskScale + 0.5;
    if (mUv.x < 0.0 || mUv.x > 1.0 || mUv.y < 0.0 || mUv.y > 1.0) return 0.0;
    float cur = texture(uMaskCur, mUv).r;
    float prev = texture(uMaskPrev, mUv).r;
    float motionSnap = smoothstep(0.06, 0.22, abs(cur - prev));
    float a = mix(uMaskAlpha, 1.0, motionSnap);
    return mix(prev, cur, a);
}

// The flash's light map at uv (Scene.light): follows the live MODNet mask when available, or
// falls back to the centred stand-in bell.
float lightAt(vec3 c, vec2 uv) {
    float ls = max(uViewSize.x, uViewSize.y);
    vec2 p = uv * uViewSize / ls;
    vec2 s = uSubject.xy * uViewSize / ls;
    // one wide bell (Scene.REACH = 1.5 subject radii) for both the lit area and the hot spot:
    // no plateau, so no visible edge
    float d = length(p - s) / (uSubject.z * 1.5);
    float bell = exp(-0.5 * d * d);
    float n = uHasMask != 0 ? mix(bell, max(maskAt(uv), bell * 0.25), uMaskWeight) : bell;
    float l = luma(c);
    float skyArea = smoothstep(0.45, 0.72, l);
    float hlFade = 1.0 - smoothstep(0.48, 0.74, l);
    float bg = 1.0 - uFlash.y * (1.0 - 0.82 * skyArea);
    return mix(bg, 1.0 + uFlash.x * hlFade, n * (1.0 - 0.65 * skyArea)) * (1.0 + uFlash.z * bell * hlFade);
}

// Lightweight preview fallback for FLASH+: skips heavy per-pixel 8-tap BaseLuma and 4-tap
// specular fetches so live framing stays smooth and cool. Full MODNet + 3D depth + linear
// physical relighting + specular + halation run exclusively on Capture and Import.
vec3 relightAt(vec3 c, vec2 uv) {
    float ls = max(uViewSize.x, uViewSize.y);
    vec2 p = uv * uViewSize / ls;
    vec2 s = uSubject.xy * uViewSize / ls;
    vec2 dv = p - s;
    dv.x *= 0.90;
    dv.y *= 0.58;
    float d = length(dv) / (uSubject.z * 1.65);
    float bell = exp(-0.5 * d * d);
    float lumIn = luma(c);
    float w = bell * (1.0 - uRelightExtra.z * smoothstep(0.62, 0.86, lumIn));
    float bg = uRelight.z;
    float fg = uRelight.y * (0.96 + (0.04 + uRelight.w) * bell);
    float gain = w <= 0.001 ? bg : (w >= 0.999 ? fg : bg * pow(fg / bg, w));
    vec3 lin = max(pow(max(c, vec3(1e-5)), vec3(2.2)) - uRelightExtra.x * w, vec3(0.0));
    float lMax = max(lin.r, max(lin.g, lin.b));
    float effInGain = gain;
    if (gain > 1.0 && w > 0.0) {
        float sk = skinW(c);
        float darkScale = (1.0 - 0.68 * uLightDir.w) * (1.0 - 0.62 * sk);
        float albedoLift = smoothstep(0.009 * darkScale, 0.068 * darkScale, lMax);
        float rawLift = (gain - 1.0) * albedoLift;
        float hlExcess = max(0.0, lMax - 0.14);
        float hlTaper = 1.0 / (1.0 + 4.6 * hlExcess * (1.0 + 0.55 * rawLift));
        effInGain = 1.0 + rawLift * hlTaper * w;
    }
    vec3 outLin = lin * effInGain;
    float topOut = max(outLin.r, max(outLin.g, outLin.b));
    float knee = 0.84;
    if (w > 0.01 && topOut > knee) {
        float head = 0.990 - knee;
        float dd = topOut - knee;
        float rolled = knee + (dd * head) / (dd + head);
        outLin *= mix(topOut, rolled, w) / topOut;
    }
    return pow(max(outLin, vec3(1e-5)), vec3(1.0 / 2.2));
}

// Adaptive face lift and anti-sallow skin radiance (Scene.enhanceSkin).
vec3 enhanceSkin(vec3 c, float personW) {
    float lift = uSkinEnhance.x;
    float fresh = uSkinEnhance.y;
    if (lift > 0.0 && personW > 0.001) {
        float l = luma(c);
        float sw0 = skinW(c);
        float hlProtect = (1.0 - smoothstep(0.44, 0.70, l))
                        * (1.0 - (1.0 - sw0) * smoothstep(0.36, 0.54, l));
        float darkToe = smoothstep(0.03, 0.14, l);
        float k = 1.0 + lift * personW * (0.82 + 0.18 * sw0) * hlProtect * darkToe;
        c *= k;
    }
    if (fresh > 0.0) {
        float sw = skinW(c) * personW;
        if (sw > 0.001) {
            float l = luma(c);
            float mid = 1.0 - smoothstep(0.68, 0.92, l);
            float w = sw * fresh * mid;
            c.r += w * (0.056 * (1.0 - l) + 0.022);
            c.g += w * (0.026 * (1.0 - l) + 0.006);
            c.b += w * (0.022 * (1.0 - l) + 0.003);
            float l2 = luma(c);
            c = mix(vec3(l2), c, 1.0 + 0.18 * w);
        }
    }
    return c;
}

// The scene step in front of the LUT (VintageEngine.adaptiveColorPass): the flash light,
// adaptive skin enhancement, then the highlight shoulder on the brightest channel.
vec3 adapt(vec3 c, vec2 uv) {
    vec3 outC = uRelight.x > 0.0 ? relightAt(c, uv) : (uFlash.y > 0.0 ? c * lightAt(c, uv) : c);
    if (uSkinEnhance.x > 0.0 || uSkinEnhance.y > 0.0) {
        float pw = 1.0;
        if (uHasMask != 0) {
            float fallbackPw = 1.0;
            if (uSkinEnhance.x > 0.0) {
                float ls = max(uViewSize.x, uViewSize.y);
                vec2 p = uv * uViewSize / ls;
                vec2 s = uSubject.xy * uViewSize / ls;
                float d = length(p - s) / (uSubject.z * 1.5);
                fallbackPw = exp(-0.5 * d * d);
            }
            pw = mix(fallbackPw, maskAt(uv), uMaskWeight);
        } else if (uSkinEnhance.x > 0.0) {
            float ls = max(uViewSize.x, uViewSize.y);
            vec2 p = uv * uViewSize / ls;
            vec2 s = uSubject.xy * uViewSize / ls;
            float d = length(p - s) / (uSubject.z * 1.5);
            pw = exp(-0.5 * d * d);
        }
        outC = enhanceSkin(outC, pw);
    }
    float top = max(outC.r, max(outC.g, outC.b));
    if (uShoulder > 0.0 && top > uKnee) {
        float d = top - uKnee;
        outC *= (uKnee + d / (1.0 + uShoulder * d)) / top;
    }
    return outC;
}

// The preset's colour pipeline, baked into a 3D LUT on the CPU (ColorGrade): one lookup.
vec3 grade(vec3 c) {
    vec3 n = clamp((c - uLutMin) * uLutScale, 0.0, 1.0);
    vec3 g = texture(uLut, n * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize).rgb;
    return clamp(mix(c, g, uIntensity), 0.0, 1.0);
}

void main() {
    if (uPass == 1) {
        // Glow source, drawn into a small target: the graded picture, kept where it is bright.
        vec3 s = 0.25 * (texture(uCam, vTex + uDownX + uDownY).rgb
                       + texture(uCam, vTex + uDownX - uDownY).rgb
                       + texture(uCam, vTex - uDownX + uDownY).rgb
                       + texture(uCam, vTex - uDownX - uDownY).rgb);
        vec3 g = grade(adapt(s, vUv));
        float k = clamp((luma(g) - uBloomThr) / (1.0 - uBloomThr), 0.0, 1.0);
        outColor = vec4(g * k, 1.0);
        return;
    }
    if (uPass == 2) {
        // Frost source, drawn into a small target: the graded picture, nothing else.
        vec3 s = 0.25 * (texture(uCam, vTex + uDownX + uDownY).rgb
                       + texture(uCam, vTex + uDownX - uDownY).rgb
                       + texture(uCam, vTex - uDownX + uDownY).rgb
                       + texture(uCam, vTex - uDownX - uDownY).rgb);
        outColor = vec4(grade(adapt(s, vUv)), 1.0);
        return;
    }
    if (uPass == 3) {
        // Tone reference: the camera frame exactly as this shader receives it, ungraded. Saved
        // photos are matched to it (ToneMatch), so they start from the colours shown here.
        outColor = vec4(texture(uCam, vTex).rgb, 1.0);
        return;
    }

    vec3 c = texture(uCam, vTex).rgb;
    vec2 nc = vUv * 2.0 - 1.0;
    float r2 = dot(nc, nc) * 0.5; // 0 in the centre, 1 in the corners
    if (uCa != 0.0) {
        // lateral chromatic aberration: red and blue imaged a little larger than green
        vec2 d = vTex - vTexC;
        c.r = texture(uCam, vTexC + d * (1.0 - 0.5 * uCa)).r;
        c.b = texture(uCam, vTexC + d * (1.0 - uCa)).b;
    }
    if (uSoftK != 0.0 || uSoftKEdge != 0.0) {
        vec3 b = texture(uCam, vTex + uBlurX + uBlurY).rgb
               + texture(uCam, vTex + uBlurX - uBlurY).rgb
               + texture(uCam, vTex - uBlurX + uBlurY).rgb
               + texture(uCam, vTex - uBlurX - uBlurY).rgb;
        b = (b + c) / 5.0;
        // a compact lens: crisp in the centre, softer toward the corners
        float k = mix(uSoftK, uSoftKEdge, r2);
        // the smart look spares skin the sharpening
        if (uSkinGuard > 0.0 && k > 0.0) k *= 1.0 - uSkinGuard * skinW(c);
        c = clamp(c + k * (c - b), 0.0, 1.0);
    }
    if (uMicroK != 0.0) {
        // wider unsharp mask: flattens (or boosts) mid-size detail. Four diagonal taps around the
        // centre, spaced so the mask spreads as far as the CPU's box blur (see microPx in draw()).
        vec3 m = texture(uCam, vTex + uMicroX + uMicroY).rgb + texture(uCam, vTex + uMicroX - uMicroY).rgb
               + texture(uCam, vTex - uMicroX + uMicroY).rgb + texture(uCam, vTex - uMicroX - uMicroY).rgb;
        m = (m + c) / 5.0;
        c = clamp(c + uMicroK * (c - m), 0.0, 1.0);
    }
    vec3 col = grade(adapt(c, vUv));

    if (uBloom > 0.0) {
        // Like VintageEngine: graded highlights, downsampled and blurred wide (earlier passes).
        // The small target was drawn with GL's y-up rows; vUv runs top-down.
        vec3 glow = texture(uGlow, vec2(vUv.x, 1.0 - vUv.y)).rgb;
        col = 1.0 - (1.0 - col) * (1.0 - glow * uBloomTint * uBloom);
    }

    if (uVignette > 0.0) {
        col *= 1.0 - uVignette * r2 * (0.4 + 0.6 * r2);
    }

    if (uGrain > 0.0) {
        vec2 p = floor(vUv * uViewSize) + uSeed;
        float shadow = 1.0 - luma(col);
        // film grain: smooth value noise on a lattice of clump-sized cells (as VintageEngine)
        float g = uGrainCell > 1.2 ? valueNoise(vUv * uViewSize / uGrainCell, uSeed) * 1.35
                                   : hash(p) + hash(p + 17.3) - 1.0;
        float n = g * uGrain * (0.45 + mix(shadow, 0.5, uGrainEven));
        col += n;
        if (uChroma > 0.0) {
            float u3;
            float u4;
            if (uChromaCell > 1.2) {
                // CCD colour noise: soft blotches, coarser than the grain (VintageEngine's chroma)
                vec2 u = valueNoise2(vUv * uViewSize / uChromaCell, uSeed + 311.7) * 0.955;
                u3 = u.x;
                u4 = u.y;
            } else {
                u3 = hash(p + 41.7) - 0.5;
                u4 = hash(p + 73.1) - 0.5;
            }
            float k = uChroma * shadow * shadow;
            col.r += u3 * k;
            col.b += u4 * k;
            col.g -= (u3 + u4) * k * 0.4;
        }
    }

    if (uFrostN > 0) {
        // Glass panels: the blurred picture, a touch richer, instead of the sharp one.
        vec2 fp = vUv * uViewSize;
        vec3 fb = texture(uFrost, vec2(vUv.x, 1.0 - vUv.y)).rgb;
        fb = mix(vec3(luma(fb)), fb, 1.3) * 0.82 + 0.03;
        float fm = 0.0;
        for (int i = 0; i < 4; i++) {
            if (i >= uFrostN) break;
            vec4 r = uFrostRect[i];
            vec2 hs = 0.5 * (r.zw - r.xy);
            vec2 q = abs(fp - 0.5 * (r.xy + r.zw)) - (hs - vec2(uFrostRad[i]));
            float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uFrostRad[i];
            fm = max(fm, 1.0 - smoothstep(-1.0, 1.0, d));
        }
        col = mix(col, fb, fm);
    }

    if (uUseStamp) {
        vec3 s = texture(uStamp, vUv).rgb;
        col = 1.0 - (1.0 - clamp(col, 0.0, 1.0)) * (1.0 - s);
    }
    col = clamp(col, 0.0, 1.0);

    if (uCorner > 0.0) {
        // anti-aliased rounded-rectangle mask
        vec2 p = vUv * uViewSize;
        vec2 q = abs(p - 0.5 * uViewSize) - (0.5 * uViewSize - vec2(uCorner));
        float d = length(max(q, 0.0)) - uCorner;
        col = mix(col, uBg, smoothstep(-1.0, 1.0, d));
    }
    outColor = vec4(col, 1.0);
}
"""
    }
}
