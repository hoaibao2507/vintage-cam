package com.vintagecam.app.camera

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.util.Log
import com.vintagecam.filter.Look
import com.vintagecam.filter.Lut3D
import com.vintagecam.filter.Scene
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Offscreen **OpenGL ES 3.0 + PBO async readback** processor for high-resolution still captures
 * and gallery imports (up to `GL_MAX_TEXTURE_SIZE`).
 *
 * Pipeline (mirrors [com.vintagecam.filter.VintageEngine]):
 * 1. Optics: lateral chromatic aberration → unsharp/softness (`skinGuard`) → micro-contrast.
 * 2. Linear-space 2.5D relighting (`FLASH+` / `FLASH`):
 *    - Soft person alpha matte (`uMask`, `GL_R8` from MODNet / guided matting).
 *    - High-res inverse depth (`uDepth`, `GL_R8` from Depth Anything V2 Small 686×518).
 *    - Smooth bilateral `lBase` diffuse fill with dark-material protection & highlight taper.
 *    - 3D surface normals derived directly from `uDepth` (cliff-gated central differences) driving
 *      gentle Lambertian fill + **positive-only** specular sheen (zero negative halo).
 *    - Linear highlight roll-off (`knee = 0.84`) before 3D LUT grading.
 * 3. Finish: bloom → high-threshold CCD halation (probed `RGBA16F` FBO, `RGBA8` fallback) →
 *    vignette → resolution-invariant grain + chroma noise.
 *
 * Callers gracefully fall back to CPU [com.vintagecam.filter.VintageEngine] when [process]
 * returns `null` (e.g. emulators, textures exceeding `GL_MAX_TEXTURE_SIZE`, or GL errors).
 */
internal object CaptureGlRenderer {

    private const val TAG = "CaptureGlRenderer"
    private const val MICRO_TAP_SPACING = 0.6455f
    private const val GLOW_SMALL_SIDE = 160
    private const val HALATION_SMALL_SIDE = 220
    private const val HALATION_THRESHOLD = 0.89f
    private const val HALATION_STRENGTH = 0.11f
    private const val BLUR_TAP_SPACING = 2f

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gl-capture").apply { isDaemon = true }
    }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var maxTextureSize = 0
    private var useHalfFloatFbo = false
    private var program = 0
    private var blurProgram = 0
    private var lutTex = 0
    private var maskTex = 0
    private var depthTex = 0
    private var cachedLut: Lut3D? = null
    private var fbo = 0
    private var outTex = 0
    private var hdrFbo = 0
    private var hdrTex = 0
    private var pbo = 0
    private var fboW = 0
    private var fboH = 0
    private val glowTex = IntArray(2)
    private val glowFbo = IntArray(2)
    private var glowW = 0
    private var glowH = 0
    private val halTex = IntArray(2)
    private val halFbo = IntArray(2)
    private var halW = 0
    private var halH = 0
    private val loc = HashMap<String, Int>()
    private var aPos = -1
    private var bPos = -1
    private var bSrc = -1
    private var bStep = -1
    private var bK = -1
    private var initFailed = false

    private val quad: FloatBuffer by lazy {
        ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    }

    /**
     * Renders [src] (`ARGB_8888`, NOT recycled by this method) on the GPU and returns a freshly
     * allocated `ARGB_8888` bitmap, or `null` if GPU processing is unavailable or skipped.
     *
     * Optional [guidedMask] (`0..255` single-channel bytes of size [guidedW] × [guidedH], built by
     * [com.vintagecam.filter.GuidedFilter.refineToBytes]) overrides raw `scene.mask` for exact
     * hair/finger/hat-brim edge parity with CPU [com.vintagecam.filter.VintageEngine].
     */
    fun process(
        src: Bitmap,
        look: Look,
        scene: Scene,
        seed: Int,
        guidedMask: ByteArray? = null,
        guidedW: Int = 0,
        guidedH: Int = 0,
    ): Bitmap? {
        if (initFailed || isEmulator()) return null
        val w = src.width
        val h = src.height
        if (w < 8 || h < 8) return null
        return runCatching {
            worker.submit(Callable { renderOnThread(src, w, h, look, scene, seed, guidedMask, guidedW, guidedH) })
                .get(25, TimeUnit.SECONDS)
        }.onFailure {
            Log.w(TAG, "Offscreen GL render failed, falling back to CPU", it)
        }.getOrNull()
    }

    private fun ensureGl(): Boolean {
        if (eglContext !== EGL14.EGL_NO_CONTEXT && program != 0) return true
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display === EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, num, 0) || num[0] == 0) {
            return false
        }
        val cfg = configs[0] ?: return false
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (ctx === EGL14.EGL_NO_CONTEXT) return false
        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        val surf = EGL14.eglCreatePbufferSurface(display, cfg, pbufAttribs, 0)
        if (surf === EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(display, surf, surf, ctx)) return false

        eglDisplay = display
        eglContext = ctx
        eglSurface = surf

        val maxArr = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxArr, 0)
        maxTextureSize = maxArr[0]

        val exts = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        useHalfFloatFbo = exts.contains("GL_EXT_color_buffer_half_float") ||
            exts.contains("GL_EXT_color_buffer_float")

        program = buildProgram(CAPTURE_VERTEX_SHADER, CAPTURE_FRAGMENT_SHADER)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        blurProgram = runCatching {
            buildProgram(GlViewfinder.BLUR_VERTEX_SHADER, GlViewfinder.BLUR_FRAGMENT_SHADER)
        }.getOrDefault(0)
        if (blurProgram != 0) {
            bPos = GLES20.glGetAttribLocation(blurProgram, "aPos")
            bSrc = GLES20.glGetUniformLocation(blurProgram, "uSrc")
            bStep = GLES20.glGetUniformLocation(blurProgram, "uStep")
            bK = GLES20.glGetUniformLocation(blurProgram, "uK")
        }
        val texIds = IntArray(3)
        GLES20.glGenTextures(3, texIds, 0)
        lutTex = texIds[0]
        maskTex = texIds[1]
        depthTex = texIds[2]
        // 1x1 dummy textures bound when mask/depth are absent.
        uploadSingleByteTex(maskTex, 3, ByteArray(1), 1, 1)
        uploadSingleByteTex(depthTex, 4, ByteArray(1), 1, 1)
        Log.i(TAG, "EGL ES 3.0 offscreen ready (maxTex=$maxTextureSize, fp16Fbo=$useHalfFloatFbo)")
        return true
    }

    private fun renderOnThread(
        src: Bitmap, w: Int, h: Int, look: Look, scene: Scene, seed: Int,
        guidedMask: ByteArray?, guidedW: Int, guidedH: Int,
    ): Bitmap? {
        if (!ensureGl()) {
            initFailed = true
            return null
        }
        if (maxTextureSize > 0 && max(w, h) > maxTextureSize) {
            Log.i(TAG, "Skipping GPU render: ${w}x$h > maxTex=$maxTextureSize")
            return null
        }
        ensureTargets(w, h)

        val inputIds = IntArray(1)
        GLES20.glGenTextures(1, inputIds, 0)
        val inputTex = inputIds[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTex)
        setLinearClamp()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, src, 0)

        val p = look.preset
        val lut = scene.gradeLut ?: p.grade
        if (cachedLut !== lut) {
            uploadLut(lut)
            cachedLut = lut
        }

        val mask = scene.mask
        val useGuided = guidedMask != null && guidedW > 0 && guidedH > 0 && guidedMask.size >= guidedW * guidedH
        val hasMask = useGuided || mask != null
        val isHighResMask = useGuided || (mask != null && max(mask.w, mask.h) >= 480)
        when {
            useGuided -> uploadSingleByteTex(maskTex, 3, guidedMask, guidedW, guidedH)
            mask != null -> {
                val mw = mask.w; val mh = mask.h
                val bytes = ByteArray(mw * mh)
                for (i in 0 until mw * mh) {
                    bytes[i] = (mask.data[i] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
                uploadSingleByteTex(maskTex, 3, bytes, mw, mh)
            }
            else -> {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
            }
        }

        val depth = scene.depth
        val hasDepth = depth != null
        val isHighResDepth = depth != null && max(depth.w, depth.h) >= 400
        if (depth != null) {
            val dw = depth.w; val dh = depth.h
            val bytes = ByteArray(dw * dh)
            for (i in 0 until dw * dh) {
                bytes[i] = (depth.data[i] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
            uploadSingleByteTex(depthTex, 4, bytes, dw, dh)
        } else {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
        }

        val longSide = max(w, h).toFloat()
        val softK = look.softK
        val softKEdge = look.softKEdge
        val softR = if (abs(softK) > 0.02f || abs(softKEdge) > 0.02f) max(1f, look.softRadius(max(w, h))) else 0f
        val microK = if (min(w, h) >= 16 && abs(look.microK) > 0.02f) look.microK else 0f
        val microPx = if (microK != 0f) max(1f, look.microRadius(max(w, h))) * MICRO_TAP_SPACING else 0f
        val ca = if (abs(look.aberration) * longSide * 0.5f > 0.1f) look.aberration else 0f
        val bloom = look.glowAmount()
        val useGlow = bloom > 0f && blurProgram != 0
        val useHalation = useGlow && scene.relight > 0f && min(w, h) >= 32
        val basePx = max(6f, min(w, h) * 0.04f)
        val denoisePx = max(2f, min(w, h) * 0.0032f)
        val spPx = max(3f, min(w, h) / 220f)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTex)
        GLES20.glUniform1i(u("uSrc"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        GLES20.glUniform1i(u("uLut"), 1)
        GLES20.glUniform1i(u("uMask"), 3)
        GLES20.glUniform1i(u("uHasMask"), if (hasMask) 1 else 0)
        GLES20.glUniform1i(u("uHighResMask"), if (isHighResMask) 1 else 0)
        GLES20.glUniform1i(u("uDepth"), 4)
        GLES20.glUniform1i(u("uHasDepth"), if (hasDepth) 1 else 0)
        GLES20.glUniform1i(u("uHighResDepth"), if (isHighResDepth) 1 else 0)
        GLES20.glUniform2f(u("uDepthSize"), (depth?.w ?: 1).toFloat(), (depth?.h ?: 1).toFloat())
        GLES20.glUniform1f(u("uSubjectZ"), scene.subjectZ)
        GLES20.glUniform1f(u("uLutSize"), lut.size.toFloat())
        GLES20.glUniform3f(u("uLutMin"), lut.domainMin[0], lut.domainMin[1], lut.domainMin[2])
        GLES20.glUniform3f(
            u("uLutScale"),
            1f / (lut.domainMax[0] - lut.domainMin[0]),
            1f / (lut.domainMax[1] - lut.domainMin[1]),
            1f / (lut.domainMax[2] - lut.domainMin[2]),
        )
        GLES20.glUniform1f(u("uIntensity"), look.intensity)
        GLES20.glUniform1f(u("uSoftK"), if (softR > 0f) softK else 0f)
        GLES20.glUniform1f(u("uSoftKEdge"), if (softR > 0f) softKEdge else 0f)
        GLES20.glUniform1f(u("uCa"), ca)
        GLES20.glUniform1f(u("uMicroK"), microK)
        GLES20.glUniform2f(u("uBlurStep"), softR / w, softR / h)
        GLES20.glUniform2f(u("uMicroStep"), microPx / w, microPx / h)
        GLES20.glUniform2f(u("uBaseStep"), basePx / w, basePx / h)
        GLES20.glUniform2f(u("uDenoiseStep"), denoisePx / w, denoisePx / h)
        GLES20.glUniform2f(u("uSpecStep"), spPx / w, spPx / h)
        GLES20.glUniform1f(u("uSkinGuard"), scene.skinGuard)
        GLES20.glUniform1f(u("uKnee"), scene.knee)
        GLES20.glUniform1f(u("uShoulder"), scene.shoulder)
        GLES20.glUniform3f(
            u("uFlash"), Scene.FLASH_LIFT * scene.flash, Scene.FLASH_DROP * scene.flash, Scene.FLASH_HOT * scene.flash,
        )
        GLES20.glUniform4f(u("uRelight"), scene.relight, scene.relightSubj, scene.relightBg, scene.relightHot)
        GLES20.glUniform3f(u("uRelightExtra"), scene.relightVeil, scene.relightRoll, scene.relightSkyGuard)
        GLES20.glUniform2f(u("uRelightIntrinsic"), scene.relightFlashIrr, scene.relightAmbKeep)
        GLES20.glUniform4f(u("uLightDir"), scene.lightDirX, scene.lightDirY, scene.lightAsym, scene.nightAmt)
        GLES20.glUniform3f(u("uRelightTint"), scene.tintR, scene.tintG, scene.tintB)
        GLES20.glUniform4f(u("uSkinFill"), scene.skinFillM, scene.skinFillC, scene.skinChromaG, scene.skinChromaB)
        GLES20.glUniform2f(u("uSkinEnhance"), scene.skinLift, scene.skinFresh)
        GLES20.glUniform3f(u("uSubject"), scene.subjectX, scene.subjectY, scene.subjectR)
        GLES20.glUniform1f(u("uBloom"), if (useGlow) bloom else 0f)
        GLES20.glUniform3f(u("uBloomTint"), p.bloomTint[0], p.bloomTint[1], p.bloomTint[2])
        GLES20.glUniform1f(u("uBloomThr"), p.bloomThreshold)
        GLES20.glUniform1f(u("uHalation"), if (useHalation) HALATION_STRENGTH * scene.relight else 0f)
        GLES20.glUniform1f(u("uHalationThr"), HALATION_THRESHOLD)
        GLES20.glUniform1i(u("uGlow"), 2)
        GLES20.glUniform1i(u("uHalTex"), 5)
        GLES20.glUniform1f(u("uVignette"), look.vignetteAmount())
        GLES20.glUniform1f(u("uGrain"), look.grainAmount(max(w, h)))
        GLES20.glUniform1f(u("uGrainEven"), p.grainEven)
        GLES20.glUniform1f(u("uChroma"), look.chromaAmount(max(w, h)))
        GLES20.glUniform1f(u("uGrainCell"), look.grainCell(max(w, h)))
        GLES20.glUniform1f(u("uChromaCell"), look.chromaCell(max(w, h)))
        GLES20.glUniform2f(u("uViewSize"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(u("uSeed"), (seed and 0x3fff) * 0.17f)

        // Pass 3 (optional FP16 intermediate): compute optics + linear 2.5D relight into RGBA16F
        // so bloom, halation, and LUT grading preserve full half-float headroom with zero banding.
        val useHdrStage = hdrFbo != 0 && (scene.relight > 0f || scene.flash > 0f)
        GLES20.glUniform1i(u("uSrcIsHdr"), 0)
        if (useHdrStage) {
            GLES20.glUniform1i(u("uPass"), 3)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, hdrFbo)
            GLES20.glViewport(0, 0, w, h)
            drawQuad(aPos)
        }

        if (useGlow) {
            ensurePairTargets(w, h, GLOW_SMALL_SIDE, glowFbo, glowTex, isHalation = false)
            renderBlurPass(uPassId = 1, fboPair = glowFbo, texPair = glowTex, tw = glowW, th = glowH, unit = 2, blurDiv = 24f)
        }
        if (useHalation) {
            ensurePairTargets(w, h, HALATION_SMALL_SIDE, halFbo, halTex, isHalation = true)
            renderBlurPass(uPassId = 2, fboPair = halFbo, texPair = halTex, tw = halW, th = halH, unit = 5, blurDiv = 42f)
        }

        // Main full-res render into FBO (matches Bitmap top-down row order).
        GLES20.glUseProgram(program)
        if (useHdrStage) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, hdrTex)
            GLES20.glUniform1i(u("uSrcIsHdr"), 1)
        } else {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTex)
            GLES20.glUniform1i(u("uSrcIsHdr"), 0)
        }
        if (useGlow) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glowTex[0])
        }
        if (useHalation) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, halTex[0])
        }
        GLES20.glUniform1i(u("uPass"), 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
        drawQuad(aPos)

        // PBO async DMA readback overlaps with releasing temporary input texture.
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
        GLES30.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0)
        GLES30.glDeleteTextures(1, inputIds, 0)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val mapped = GLES30.glMapBufferRange(
            GLES30.GL_PIXEL_PACK_BUFFER, 0, w * h * 4, GLES30.GL_MAP_READ_BIT,
        ) as? ByteBuffer
        if (mapped != null) {
            mapped.order(ByteOrder.nativeOrder())
            out.copyPixelsFromBuffer(mapped)
            GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
        } else {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            val fallback = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, fallback)
            fallback.rewind()
            out.copyPixelsFromBuffer(fallback)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return out
    }

    private fun renderBlurPass(
        uPassId: Int,
        fboPair: IntArray,
        texPair: IntArray,
        tw: Int,
        th: Int,
        unit: Int,
        blurDiv: Float,
    ) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glUniform2f(u("uDownStep"), 0.25f / tw, 0.25f / th)
        GLES20.glUniform1i(u("uPass"), uPassId)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboPair[0])
        GLES20.glViewport(0, 0, tw, th)
        drawQuad(aPos)

        val sigma = max(1.5f, min(tw, th) / blurDiv) / BLUR_TAP_SPACING
        val k = 1f / (2f * sigma * sigma)
        GLES20.glUseProgram(blurProgram)
        GLES20.glUniform1f(bK, k)
        GLES20.glUniform1i(bSrc, unit)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texPair[0])
        GLES20.glUniform2f(bStep, BLUR_TAP_SPACING / tw, 0f)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboPair[1])
        GLES20.glViewport(0, 0, tw, th)
        drawQuad(bPos)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texPair[1])
        GLES20.glUniform2f(bStep, 0f, BLUR_TAP_SPACING / th)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboPair[0])
        GLES20.glViewport(0, 0, tw, th)
        drawQuad(bPos)
    }

    private fun ensureTargets(w: Int, h: Int) {
        if (fbo != 0 && w == fboW && h == fboH) return
        if (fbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(outTex), 0)
            GLES20.glDeleteBuffers(1, intArrayOf(pbo), 0)
        }
        if (hdrFbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(hdrFbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(hdrTex), 0)
            hdrFbo = 0; hdrTex = 0
        }
        val fIds = IntArray(1); val tIds = IntArray(1); val bIds = IntArray(1)
        GLES20.glGenFramebuffers(1, fIds, 0)
        GLES20.glGenTextures(1, tIds, 0)
        GLES20.glGenBuffers(1, bIds, 0)
        fbo = fIds[0]; outTex = tIds[0]; pbo = bIds[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, outTex)
        setLinearClamp()
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, outTex, 0)

        // Probe full-res RGBA16F intermediate target (keeps linear/relight math 16-bit float before LUT).
        if (useHalfFloatFbo) {
            val hf = IntArray(1); val ht = IntArray(1)
            GLES20.glGenFramebuffers(1, hf, 0)
            GLES20.glGenTextures(1, ht, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ht[0])
            setLinearClamp()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, hf[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, ht[0], 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                hdrFbo = hf[0]; hdrTex = ht[0]
            } else {
                GLES20.glDeleteFramebuffers(1, hf, 0)
                GLES20.glDeleteTextures(1, ht, 0)
            }
        }

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
        GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, w * h * 4, null, GLES30.GL_STREAM_READ)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        fboW = w; fboH = h
    }

    private fun ensurePairTargets(
        w: Int, h: Int, smallSide: Int,
        fboPair: IntArray, texPair: IntArray,
        isHalation: Boolean,
    ) {
        val s = smallSide.toFloat() / min(w, h)
        val tw = max(16, (w * s).toInt())
        val th = max(16, (h * s).toInt())
        val curW = if (isHalation) halW else glowW
        val curH = if (isHalation) halH else glowH
        if (fboPair[0] != 0 && tw == curW && th == curH) return
        if (fboPair[0] != 0) {
            GLES20.glDeleteFramebuffers(2, fboPair, 0)
            GLES20.glDeleteTextures(2, texPair, 0)
        }
        GLES20.glGenFramebuffers(2, fboPair, 0)
        GLES20.glGenTextures(2, texPair, 0)

        val tryFp16 = useHalfFloatFbo
        var ok = allocPair(tw, th, fboPair, texPair, fp16 = tryFp16)
        if (!ok && tryFp16) {
            Log.w(TAG, "RGBA16F FBO incomplete, falling back to RGBA8")
            useHalfFloatFbo = false
            ok = allocPair(tw, th, fboPair, texPair, fp16 = false)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (isHalation) { halW = tw; halH = th } else { glowW = tw; glowH = th }
    }

    private fun allocPair(tw: Int, th: Int, fboPair: IntArray, texPair: IntArray, fp16: Boolean): Boolean {
        val internal = if (fp16) GLES30.GL_RGBA16F else GLES20.GL_RGBA
        val type = if (fp16) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE
        var ok = true
        for (i in 0 until 2) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texPair[i])
            setLinearClamp()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, internal, tw, th, 0, GLES20.GL_RGBA, type, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboPair[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texPair[i], 0)
            ok = ok && GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        }
        return ok
    }

    private fun uploadSingleByteTex(tex: Int, unit: Int, data: ByteArray, w: Int, h: Int) {
        val buf = ByteBuffer.allocateDirect(data.size).order(ByteOrder.nativeOrder())
        buf.put(data).position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        setLinearClamp()
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0,
            GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, buf,
        )
    }

    private fun uploadLut(lut: Lut3D) {
        val buf = ByteBuffer.allocateDirect(lut.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(lut.data).position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F,
            lut.size, lut.size, lut.size, 0, GLES20.GL_RGB, GLES20.GL_FLOAT, buf,
        )
    }

    private fun drawQuad(posAttr: Int) {
        quad.position(0)
        GLES20.glEnableVertexAttribArray(posAttr)
        GLES20.glVertexAttribPointer(posAttr, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun setLinearClamp() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun u(name: String): Int = loc.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }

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

    private fun isEmulator(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        val hw = Build.HARDWARE.lowercase()
        val model = Build.MODEL.lowercase()
        return fp.startsWith("generic") || hw.contains("goldfish") || hw.contains("ranchu") || model.contains("emulator")
    }

    internal const val CAPTURE_VERTEX_SHADER = """#version 300 es
in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    internal const val CAPTURE_FRAGMENT_SHADER = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 vUv;
out vec4 outColor;

uniform sampler2D uSrc;
uniform sampler3D uLut;
uniform sampler2D uGlow;
uniform sampler2D uMask;
uniform sampler2D uDepth;
uniform sampler2D uHalTex;

uniform int uHasMask;
uniform int uHighResMask;
uniform int uHasDepth;
uniform int uHighResDepth;
uniform vec2 uDepthSize;
uniform float uSubjectZ;

uniform float uLutSize;
uniform vec3 uLutMin;
uniform vec3 uLutScale;
uniform float uIntensity;
uniform float uSoftK;
uniform float uSoftKEdge;
uniform float uCa;
uniform float uMicroK;
uniform vec2 uBlurStep;
uniform vec2 uMicroStep;
uniform vec2 uBaseStep;
uniform vec2 uDenoiseStep;
uniform vec2 uSpecStep;
uniform vec2 uDownStep;
uniform float uSkinGuard;
uniform float uKnee;
uniform float uShoulder;
uniform vec3 uFlash;
uniform vec4 uRelight;
uniform vec3 uRelightExtra;
uniform vec2 uRelightIntrinsic;
uniform vec4 uLightDir;
uniform vec3 uRelightTint;
uniform vec4 uSkinFill;
uniform vec2 uSkinEnhance;
uniform vec3 uSubject;
uniform float uBloom;
uniform vec3 uBloomTint;
uniform float uBloomThr;
uniform float uHalation;
uniform float uHalationThr;
uniform float uVignette;
uniform float uGrain;
uniform float uGrainEven;
uniform float uChroma;
uniform float uGrainCell;
uniform float uChromaCell;
uniform vec2 uViewSize;
uniform float uSeed;
uniform int uPass;
uniform int uSrcIsHdr;

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
vec2 hash2(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}
float valueNoise(vec2 q, float seed) {
    vec2 i = floor(q); vec2 f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    vec2 o = i + seed;
    float a = hash(o) + hash(o + 17.3) - 1.0;
    float b = hash(o + vec2(1.0, 0.0)) + hash(o + vec2(18.3, 17.3)) - 1.0;
    float c = hash(o + vec2(0.0, 1.0)) + hash(o + vec2(17.3, 18.3)) - 1.0;
    float d = hash(o + vec2(1.0, 1.0)) + hash(o + 18.3) - 1.0;
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}
vec2 valueNoise2(vec2 q, float seed) {
    vec2 i = floor(q); vec2 f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    vec2 o = i + seed;
    vec2 a = hash2(o) + hash2(o + 17.3) - 1.0;
    vec2 b = hash2(o + vec2(1.0, 0.0)) + hash2(o + vec2(18.3, 17.3)) - 1.0;
    vec2 c = hash2(o + vec2(0.0, 1.0)) + hash2(o + vec2(17.3, 18.3)) - 1.0;
    vec2 d = hash2(o + vec2(1.0, 1.0)) + hash2(o + 18.3) - 1.0;
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}
float skinW(vec3 c) {
    float d = c.r - c.b;
    if (d <= 0.0001 || c.g > c.r) return 0.0;
    float hue = (c.g - c.b) / d;
    float sat = d / c.r;
    return smoothstep(0.04, 0.22, hue) * (1.0 - smoothstep(0.70, 0.85, hue))
         * smoothstep(0.07, 0.16, sat) * (1.0 - smoothstep(0.62, 0.78, sat))
         * smoothstep(0.01, 0.025, d) * smoothstep(0.08, 0.22, c.r);
}
float skinBroad(vec3 c) {
    if (c.r <= 0.04) return 0.0;
    float d = c.r - c.b;
    float warmOrNeutral = smoothstep(-0.055, 0.025, d);
    float hue = (c.g - c.b) / max(d, 0.004);
    float sat = max(0.0, d) / c.r;
    float warmHue = smoothstep(-0.40, 0.08, hue) * (1.0 - smoothstep(0.78, 1.05, hue))
                  * (1.0 - smoothstep(0.68, 0.90, sat));
    float coolCheck = 1.0 - smoothstep(0.015, 0.075, c.g - c.r);
    float useWarm = smoothstep(0.008, 0.030, d);
    float chromaOk = mix(coolCheck, warmHue, useWarm);
    return warmOrNeutral * chromaOk * smoothstep(0.06, 0.18, c.r);
}

// Smooth 5-tap filtered, cliff-gated surface normal from high-res monocular inverse depth.
// Gentle slope scaling keeps close-up portraits (where the head spans 50-70% of depth range)
// luminous and wrap-lit instead of carving dark contours across cheeks and nose sides.
vec2 depthShading(vec2 uv) {
    vec2 tx = 3.0 / max(uDepthSize, vec2(3.0));
    float dL = 0.5 * (texture(uDepth, uv - vec2(tx.x, 0.0)).r
                    + 0.5 * (texture(uDepth, uv + vec2(-tx.x, tx.y)).r + texture(uDepth, uv + vec2(-tx.x, -tx.y)).r));
    float dR = 0.5 * (texture(uDepth, uv + vec2(tx.x, 0.0)).r
                    + 0.5 * (texture(uDepth, uv + vec2(tx.x, tx.y)).r + texture(uDepth, uv + vec2(tx.x, -tx.y)).r));
    float dU = 0.5 * (texture(uDepth, uv - vec2(0.0, tx.y)).r
                    + 0.5 * (texture(uDepth, uv + vec2(tx.x, -tx.y)).r + texture(uDepth, uv + vec2(-tx.x, -tx.y)).r));
    float dD = 0.5 * (texture(uDepth, uv + vec2(0.0, tx.y)).r
                    + 0.5 * (texture(uDepth, uv + vec2(tx.x, tx.y)).r + texture(uDepth, uv + vec2(-tx.x, tx.y)).r));
    float dzx = dR - dL;
    float dzy = dD - dU;
    float jump = max(abs(dzx), abs(dzy));
    float cliffGate = 1.0 - smoothstep(0.030, 0.085, jump);
    vec2 g = clamp(vec2(dzx, dzy) * (uDepthSize * 0.032) * cliffGate, vec2(-0.72), vec2(0.72));
    vec3 n = normalize(vec3(-g.x, -g.y, 1.0));
    vec3 l = normalize(vec3((uSubject.x - uv.x) * 0.22, (uSubject.y - uv.y) * 0.22 - 0.14, 1.0));
    float ndotl = max(0.0, dot(n, l));
    vec3 h = normalize(l + vec3(0.0, 0.0, 1.0));
    float d = max(0.0, dot(n, h));
    float d2 = d * d;
    float d4 = d2 * d2;
    float d8 = d4 * d4;
    return vec2(ndotl, d8 * d8);
}

float lightAt(vec3 c, vec2 uv) {
    float ls = max(uViewSize.x, uViewSize.y);
    vec2 p = uv * uViewSize / ls;
    vec2 s = uSubject.xy * uViewSize / ls;
    float d = length(p - s) / (uSubject.z * 1.5);
    float bell = exp(-0.5 * d * d);
    float n = uHasMask != 0 ? max(texture(uMask, uv).r, bell * 0.25) : bell;
    float l = luma(c);
    float skyArea = smoothstep(0.45, 0.72, l);
    float hlFade = 1.0 - smoothstep(0.48, 0.74, l);
    float bg = 1.0 - uFlash.y * (1.0 - 0.82 * skyArea);
    return mix(bg, 1.0 + uFlash.x * hlFade, n * (1.0 - 0.65 * skyArea)) * (1.0 + uFlash.z * bell * hlFade);
}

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
    float dz = uHasDepth != 0 ? texture(uDepth, uv).r : -1.0;

    float w;
    if (uHasMask != 0) {
        float tight = smoothstep(0.14, 0.88, texture(uMask, uv).r);
        if (uHighResMask != 0 || dz < 0.0) {
            w = tight;
        } else {
            float farBg = 1.0 - smoothstep(max(0.0, uSubjectZ - 0.48), max(0.02, uSubjectZ - 0.26), dz);
            float brightHole = smoothstep(0.48, 0.72, lumIn) * farBg;
            w = tight * (1.0 - 0.90 * brightHole) * (1.0 - 0.75 * farBg);
        }
    } else {
        float gate = 1.0 - uRelightExtra.z * smoothstep(0.62, 0.86, lumIn);
        float depthReach = dz >= 0.0 ? smoothstep(max(0.0, uSubjectZ - 0.30), max(0.02, uSubjectZ - 0.05), dz) : 1.0;
        w = bell * depthReach * gate;
    }

    float bg = uRelight.z;
    float fg = uRelight.y * (0.96 + (0.04 + uRelight.w) * bell);
    float gain = w <= 0.001 ? bg : (w >= 0.999 ? fg : bg * pow(fg / bg, w));
    float bgLocal = bg;
    if (dz >= 0.0) {
        if (w > 0.01) {
            gain *= 1.0 + 0.05 * clamp(dz - uSubjectZ, -0.24, 0.24) * w;
        }
        if (w < 0.99 && lumIn < 0.58) {
            float nearDepth = smoothstep(uSubjectZ - 0.22, uSubjectZ + 0.04, dz);
            float nonSky = 1.0 - smoothstep(0.36, 0.58, lumIn);
            float prox = nearDepth * nonSky * bell * uRelight.x;
            bgLocal = bg + (0.94 - bg) * (0.62 * prox);
            if (w <= 0.001) gain = bgLocal;
        }
    }

    vec3 lin = max(pow(max(c, vec3(1e-5)), vec3(2.2)) - uRelightExtra.x * w, vec3(0.0));
    float lMax = max(lin.r, max(lin.g, lin.b));
    float flashIrr = uRelightIntrinsic.x;
    bool useSmoothBase = flashIrr > 0.001 && w > 0.001;

    // Fast dual-radius bilateral shadow-chroma denoise (GPU equivalent of ShadowDenoise):
    // wipes out 8x8/16x16 JPEG chroma blocks on shaded cheeks, temples, necks & shoulders
    // before relight/skin detection while preserving 100% of fine luma detail and dark hair edges.
    vec3 cClean = c;
    if (useSmoothBase && lMax < 0.14) {
        float lc0 = luma(c);
        vec3 acc = c;
        float wAcc = 1.0;
        vec2 d1 = uDenoiseStep;
        vec2 d2 = uDenoiseStep * 1.9;
        vec2 dOff[8] = vec2[8](
            vec2( d1.x,  d1.y), vec2( d1.x, -d1.y),
            vec2(-d1.x,  d1.y), vec2(-d1.x, -d1.y),
            vec2( d2.x,  0.0),  vec2(-d2.x,  0.0),
            vec2( 0.0,   d2.y), vec2( 0.0,  -d2.y)
        );
        for (int i = 0; i < 8; i++) {
            vec3 sn = texture(uSrc, uv + dOff[i]).rgb;
            float dl = luma(sn) - lc0;
            float bw = exp(-(dl * dl) / 0.0038);
            acc += sn * bw;
            wAcc += bw;
        }
        cClean = acc / wAcc;
        float shadowW = 1.0 - smoothstep(0.06, 0.14, lMax);
        vec3 linClean = max(pow(max(cClean, vec3(1e-5)), vec3(2.2)) - uRelightExtra.x * w, vec3(0.0));
        float lC = max(dot(linClean, vec3(0.2126, 0.7152, 0.0722)), 0.0001);
        float lO = max(dot(lin, vec3(0.2126, 0.7152, 0.0722)), 0.0001);
        float lTarget = mix(lO, lC, 0.28 * (1.0 - smoothstep(0.008, 0.045, lMax)));
        vec3 linDen = linClean * (lTarget / lC);
        lin = mix(lin, linDen, shadowW);
        lMax = max(lin.r, max(lin.g, lin.b));
    }

    float side = dot(p - s, uLightDir.xy) / max(0.05, uSubject.z);
    float dirMask = (uLightDir.z > 0.01 && w > 0.0)
        ? 1.0 - 0.10 * uLightDir.z * smoothstep(-0.20, 0.60, side)
        : 1.0;

    float ndotl = -1.0;
    float normalSpec = 0.0;
    if (dz >= 0.0 && (uHighResDepth != 0 || uHighResMask == 0) && w > 0.01) {
        vec2 sh = depthShading(uv);
        ndotl = sh.x;
        if (uHighResDepth != 0) normalSpec = sh.y;
    }
    float shade = ndotl >= 0.0 ? 1.0 + ((0.97 + 0.06 * ndotl) - 1.0) * w : 1.0;

    float sk = skinW(cClean);
    float skDark = max(sk, skinBroad(cClean));
    float darkScale = (1.0 - 0.65 * uLightDir.w) * (1.0 - 0.80 * skDark);
    float darkLo = 0.016 * darkScale;
    float darkHi = 0.095 * darkScale;
    float trueBlack = smoothstep(0.0025, 0.012, lMax);
    float lBase = lMax;
    float effInGain = gain;
    float flashFrac = 0.0;
    if (useSmoothBase) {
        float num = lMax;
        float den = 1.0;
        vec2 bx = vec2(uBaseStep.x, 0.0);
        vec2 by = vec2(0.0, uBaseStep.y);
        vec2 offsets[8] = vec2[8](
            bx, -bx, by, -by,
            (bx + by) * 0.7, (bx - by) * 0.7,
            (-bx + by) * 0.7, (-bx - by) * 0.7
        );
        for (int i = 0; i < 8; i++) {
            vec3 sn = texture(uSrc, uv + offsets[i]).rgb;
            float ln = pow(max(max(sn.r, max(sn.g, sn.b)), 1e-5), 2.2);
            float dl = ln - lMax;
            float wb = exp(-(dl * dl) / 0.056);
            num += ln * wb;
            den += wb;
        }
        lBase = num / den;
        float albedoLift = smoothstep(darkLo, darkHi, lBase) * trueBlack;
        float gPeak = max(1.0, flashIrr * (0.88 + 0.16 * bell) * dirMask);
        float hlExcess = max(0.0, lBase - 0.14);
        float hlTaper = 1.0 / (1.0 + 4.6 * hlExcess * (1.0 + 0.55 * (gPeak - 1.0)));
        float gSubj = clamp((1.0 + (gPeak - 1.0) * albedoLift * hlTaper) * shade, 1.0, 7.2);
        float wSoft = w * w * (3.0 - 2.0 * w);
        float rimDrop = 1.0 - 0.10 * (1.0 - wSoft) * (1.0 - uLightDir.w * 0.6);
        float gRim = 1.0 + (gSubj - 1.0) * rimDrop;
        effInGain = w >= 0.999 ? gSubj : (w <= 0.001 ? bgLocal : bgLocal * pow(gRim / max(bgLocal, 0.05), wSoft));
        flashFrac = clamp((gRim - 1.0) / (gRim + 0.55), 0.0, 1.0) * wSoft;
    } else if (gain > 1.0 && w > 0.0) {
        float albedoLift = smoothstep(darkLo, darkHi, lMax) * trueBlack;
        float rawLift = (gain - 1.0) * albedoLift * dirMask;
        float hlExcess = max(0.0, lMax - 0.14);
        float hlTaper = 1.0 / (1.0 + 4.6 * hlExcess * (1.0 + 0.55 * rawLift));
        float sGain = max(1.0, (1.0 + rawLift * hlTaper) * shade);
        effInGain = 1.0 + (sGain - 1.0) * w;
        flashFrac = clamp((effInGain - 1.0) / (effInGain + 0.55), 0.0, 1.0) * w;
    }
    vec3 tint = mix(vec3(1.0), uRelightTint, flashFrac);
    vec3 outLin = lin * effInGain * tint;

    // Additive white-balanced Xenon skin fill-flash (mirrors Scene.relightPixel): keeps true-black
    // hair/pupils/lashes rich while opening shaded facial contours into luminous bright flash skin.
    if (uSkinFill.y > 0.0 && w > 0.001) {
        float lRef = max(lBase, 0.0001);
        vec3 srgb0 = pow(max(lin, vec3(1e-5)), vec3(1.0 / 2.2));
        float skB = skinBroad(srgb0);
        float trueBlackF = smoothstep(0.0025, 0.013, lMax);
        float darkGuard = trueBlackF * (
            smoothstep(0.003, 0.024, lMax) * skB
          + smoothstep(0.012, 0.058, lRef) * (1.0 - skB)
        );
        float bright = 1.0 - smoothstep(0.32, 0.68, lRef);
        float sat0 = max(0.0, srgb0.r - srgb0.b) / max(srgb0.r, 0.01);
        float skStrict = skinW(srgb0);
        float skChroma = max(skStrict, skB * smoothstep(0.14, 0.26, sat0));
        float notBlue = 1.0 - smoothstep(0.04, 0.14, srgb0.b - srgb0.r);
        float wFill = skChroma * notBlue * darkGuard * bright;
        if (wFill > 0.001) {
            float mEff = 1.0 + (uSkinFill.x - 1.0) * bright;
            float detail = useSmoothBase ? clamp(lMax / lRef, 0.86, 1.22) : 1.0;
            float zf = dz >= 0.0 ? 1.0 + 0.09 * (clamp(dz - uSubjectZ, -0.24, 0.24) / 0.24) : 1.0;
            float nf = ndotl >= 0.0 ? 0.88 + 0.12 * clamp(ndotl, 0.0, 1.0) : 1.0;
            float fillScale = zf * nf * (0.93 + 0.07 * bell);
            float veilGuard = smoothstep(0.006, 0.050, lRef);
            float cEff = uSkinFill.y * fillScale * bright * detail * (0.58 + 0.42 * veilGuard);
            vec3 fillCol = vec3(1.0, 1.0 + (uSkinFill.z - 1.0) * skB, 1.0 + (uSkinFill.w - 1.0) * skB);
            vec3 sLin = lin * mEff + cEff * fillCol;
            float sLum = dot(sLin, vec3(0.2126, 0.7152, 0.0722));
            float satKeep = 1.0 + 0.04 * skB * bright * veilGuard;
            sLin = max(vec3(0.0), mix(vec3(sLum), sLin, satKeep));
            float sMax = max(sLin.r, max(sLin.g, sLin.b));
            float lim = 8.0 * max(lMax, 0.004);
            if (sMax > lim && sMax > 0.0) sLin *= lim / sMax;
            float wSoftS = w * w * (3.0 - 2.0 * w);
            outLin = mix(outLin, sLin, wFill * wSoftS);
        }
    }

    // Positive-only Xenon specular sheen on facing skin crests and jewelry (zero negative halo).
    if (w > 0.10) {
        vec3 s0 = texture(uSrc, uv + vec2(uSpecStep.x, uSpecStep.y)).rgb;
        vec3 s1 = texture(uSrc, uv + vec2(uSpecStep.x, -uSpecStep.y)).rgb;
        vec3 s2 = texture(uSrc, uv + vec2(-uSpecStep.x, uSpecStep.y)).rgb;
        vec3 s3 = texture(uSrc, uv + vec2(-uSpecStep.x, -uSpecStep.y)).rgb;
        float lAvg = 0.25 * (
            pow(max(max(s0.r, max(s0.g, s0.b)), 1e-5), 2.2) +
            pow(max(max(s1.r, max(s1.g, s1.b)), 1e-5), 2.2) +
            pow(max(max(s2.r, max(s2.g, s2.b)), 1e-5), 2.2) +
            pow(max(max(s3.r, max(s3.g, s3.b)), 1e-5), 2.2)
        );
        float crest = max(0.0, lMax - lAvg);
        float macroCrest = useSmoothBase ? max(0.0, lMax - lBase) : crest;
        float isMetal = smoothstep(0.08, 0.20, crest) * 0.85;
        float skinCrest = sk * smoothstep(0.025, 0.10, macroCrest) * smoothstep(0.12, 0.28, lMax);
        float skinMask = max(skinCrest, isMetal);
        float normalGate = uHighResDepth != 0 ? (0.35 + 0.65 * normalSpec) : 1.0;
        if (skinMask > 0.02) {
            float sheenBand = smoothstep(0.12, 0.30, lMax) * (1.0 - smoothstep(0.62, 0.88, lMax));
            float sp = max(0.0, (0.085 * sheenBand * skinMask * normalGate + 0.045 * sk * normalSpec * sheenBand)
                * (0.45 + 0.55 * bell) * w * (0.35 + 0.65 * flashFrac));
            outLin += vec3(sp, sp, sp * 1.01);
        }
    }

    float topOut = max(outLin.r, max(outLin.g, outLin.b));
    float knee = 0.84;
    if (w > 0.01 && topOut > knee) {
        float head = 0.990 - knee;
        float dd = topOut - knee;
        float rolled = knee + (dd * head) / (dd + head);
        outLin *= mix(topOut, rolled, w) / topOut;
    }
    vec3 outSrgb = pow(max(outLin, vec3(1e-5)), vec3(1.0 / 2.2));
    // Softly suppress unnatural blue-violet sky-bounce cast on relit skin (mirrors Scene.relightPixel).
    if (w > 0.01 && outSrgb.r > 0.10) {
        float gr = outSrgb.g / outSrgb.r;
        float skinTintMask = smoothstep(0.02, 0.08, outSrgb.r - outSrgb.b)
                           * smoothstep(0.56, 0.68, gr)
                           * (1.0 - smoothstep(0.92, 0.99, gr));
        float bCeil = outSrgb.g * 0.90;
        float bEx = max(0.0, outSrgb.b - bCeil);
        if (bEx > 0.0 && skinTintMask > 0.001) {
            float bFixed = bCeil + bEx * 0.14;
            outSrgb.b += (bFixed - outSrgb.b) * skinTintMask * w * 0.90;
        }
    }
    return outSrgb;
}

vec3 enhanceSkin(vec3 c, float personW) {
    float lift = uSkinEnhance.x;
    float fresh = uSkinEnhance.y;
    if (lift > 0.0 && personW > 0.001) {
        float l = luma(c);
        float sw0 = skinW(c);
        float hlProtect = (1.0 - smoothstep(0.44, 0.70, l))
                        * (1.0 - (1.0 - sw0) * smoothstep(0.36, 0.54, l));
        float darkToe = smoothstep(0.03, 0.14, l);
        c *= 1.0 + lift * personW * (0.82 + 0.18 * sw0) * hlProtect * darkToe;
    }
    if (fresh > 0.0) {
        float sw = skinW(c) * personW;
        if (sw > 0.001) {
            float l = luma(c);
            float w = sw * fresh * (1.0 - smoothstep(0.68, 0.92, l));
            c.r += w * (0.056 * (1.0 - l) + 0.022);
            c.g += w * (0.026 * (1.0 - l) + 0.006);
            c.b += w * (0.022 * (1.0 - l) + 0.003);
            float l2 = luma(c);
            c = mix(vec3(l2), c, 1.0 + 0.18 * w);
        }
    }
    return c;
}

vec3 adapt(vec3 c, vec2 uv) {
    vec3 outC = uRelight.x > 0.0 ? relightAt(c, uv) : (uFlash.y > 0.0 ? c * lightAt(c, uv) : c);
    if (uSkinEnhance.x > 0.0 || uSkinEnhance.y > 0.0) {
        float pw = 1.0;
        if (uHasMask != 0) {
            pw = smoothstep(0.14, 0.88, texture(uMask, uv).r);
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

vec3 grade(vec3 c) {
    vec3 n = clamp((c - uLutMin) * uLutScale, 0.0, 1.0);
    vec3 g = texture(uLut, n * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize).rgb;
    return clamp(mix(c, g, uIntensity), 0.0, 1.0);
}

void main() {
    if (uPass == 1 || uPass == 2) {
        vec3 s = 0.25 * (
            texture(uSrc, vUv + vec2(uDownStep.x, uDownStep.y)).rgb +
            texture(uSrc, vUv + vec2(uDownStep.x, -uDownStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uDownStep.x, uDownStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uDownStep.x, -uDownStep.y)).rgb
        );
        vec3 g = grade(adapt(s, vUv));
        float thr = uPass == 2 ? uHalationThr : uBloomThr;
        float k = clamp((luma(g) - thr) / max(1e-4, 1.0 - thr), 0.0, 1.0);
        outColor = vec4(g * k, 1.0);
        return;
    }
    if (uPass == 0 && uSrcIsHdr != 0) {
        // Input already contains FP16 optics + 2.5D linear relight from uPass == 3.
        vec3 col = grade(texture(uSrc, vUv).rgb);
        vec2 nc = vUv * 2.0 - 1.0;
        float r2 = dot(nc, nc) * 0.5;
        if (uBloom > 0.0) {
            vec3 glow = texture(uGlow, vUv).rgb;
            col = 1.0 - (1.0 - col) * (1.0 - glow * uBloomTint * uBloom);
        }
        if (uHalation > 0.0) {
            vec3 hal = texture(uHalTex, vUv).rgb;
            col = min(col + hal * vec3(1.06, 0.96, 0.90) * uHalation, vec3(1.0));
        }
        if (uVignette > 0.0) {
            col *= 1.0 - uVignette * r2 * (0.4 + 0.6 * r2);
        }
        if (uGrain > 0.0) {
            vec2 p = floor(vUv * uViewSize) + uSeed;
            float shadow = 1.0 - luma(col);
            float g = uGrainCell > 1.2 ? valueNoise(vUv * uViewSize / uGrainCell, uSeed) * 1.35
                                       : hash(p) + hash(p + 17.3) - 1.0;
            col += g * uGrain * (0.45 + mix(shadow, 0.5, uGrainEven));
            if (uChroma > 0.0) {
                vec2 u = uChromaCell > 1.2
                    ? valueNoise2(vUv * uViewSize / uChromaCell, uSeed + 311.7) * 0.955
                    : vec2(hash(p + 41.7) - 0.5, hash(p + 73.1) - 0.5);
                float k = uChroma * shadow * shadow;
                col.r += u.x * k;
                col.b += u.y * k;
                col.g -= (u.x + u.y) * k * 0.4;
            }
        }
        outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
        return;
    }
    vec3 c = texture(uSrc, vUv).rgb;
    vec2 nc = vUv * 2.0 - 1.0;
    float r2 = dot(nc, nc) * 0.5;
    if (uCa != 0.0) {
        vec2 d = vUv - 0.5;
        c.r = texture(uSrc, 0.5 + d * (1.0 - 0.5 * uCa)).r;
        c.b = texture(uSrc, 0.5 + d * (1.0 - uCa)).b;
    }
    if (uSoftK != 0.0 || uSoftKEdge != 0.0) {
        vec3 b = (
            texture(uSrc, vUv + vec2(uBlurStep.x, uBlurStep.y)).rgb +
            texture(uSrc, vUv + vec2(uBlurStep.x, -uBlurStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uBlurStep.x, uBlurStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uBlurStep.x, -uBlurStep.y)).rgb + c
        ) / 5.0;
        float k = mix(uSoftK, uSoftKEdge, r2);
        if (uSkinGuard > 0.0 && k > 0.0) k *= 1.0 - uSkinGuard * skinW(c);
        c = clamp(c + k * (c - b), 0.0, 1.0);
    }
    if (uMicroK != 0.0) {
        vec3 m = (
            texture(uSrc, vUv + vec2(uMicroStep.x, uMicroStep.y)).rgb +
            texture(uSrc, vUv + vec2(uMicroStep.x, -uMicroStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uMicroStep.x, uMicroStep.y)).rgb +
            texture(uSrc, vUv + vec2(-uMicroStep.x, -uMicroStep.y)).rgb + c
        ) / 5.0;
        c = clamp(c + uMicroK * (c - m), 0.0, 1.0);
    }
    if (uPass == 3) {
        outColor = vec4(adapt(c, vUv), 1.0);
        return;
    }
    vec3 col = grade(adapt(c, vUv));
    if (uBloom > 0.0) {
        vec3 glow = texture(uGlow, vUv).rgb;
        col = 1.0 - (1.0 - col) * (1.0 - glow * uBloomTint * uBloom);
    }
    if (uHalation > 0.0) {
        vec3 hal = texture(uHalTex, vUv).rgb;
        col = min(col + hal * vec3(1.06, 0.96, 0.90) * uHalation, vec3(1.0));
    }
    if (uVignette > 0.0) {
        col *= 1.0 - uVignette * r2 * (0.4 + 0.6 * r2);
    }
    if (uGrain > 0.0) {
        vec2 p = floor(vUv * uViewSize) + uSeed;
        float shadow = 1.0 - luma(col);
        float g = uGrainCell > 1.2 ? valueNoise(vUv * uViewSize / uGrainCell, uSeed) * 1.35
                                   : hash(p) + hash(p + 17.3) - 1.0;
        col += g * uGrain * (0.45 + mix(shadow, 0.5, uGrainEven));
        if (uChroma > 0.0) {
            vec2 u = uChromaCell > 1.2
                ? valueNoise2(vUv * uViewSize / uChromaCell, uSeed + 311.7) * 0.955
                : vec2(hash(p + 41.7) - 0.5, hash(p + 73.1) - 0.5);
            float k = uChroma * shadow * shadow;
            col.r += u.x * k;
            col.b += u.y * k;
            col.g -= (u.x + u.y) * k * 0.4;
        }
    }
    outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
}
