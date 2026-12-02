package com.vintagecam.app.camera

import android.content.Context
import android.graphics.Bitmap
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
import com.vintagecam.filter.Preset
import com.vintagecam.filter.StampColor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-resolution, smooth viewfinder: the camera preview goes into an OES texture and a
 * fragment shader applies the same steps as [com.vintagecam.filter.VintageEngine].
 * The glow is approximated with a ring of taps instead of the CPU's blurred map.
 */
class GlViewfinder(context: Context) : GLSurfaceView(context) {

    data class Stamp(val text: String, val color: StampColor)

    @Volatile var look: Look? = null
    @Volatile var stamp: Stamp? = null
    @Volatile var mirror: Boolean = false

    /** Rounded corners are drawn by the shader (a SurfaceView cannot be clipped by Compose). */
    @Volatile var cornerRadiusPx: Float = 0f
    /** RGB (0..1) painted outside the rounded corners; should match the page background. */
    @Volatile var outsideColor: FloatArray = floatArrayOf(0f, 0f, 0f)

    /** Called on the main thread if OpenGL setup fails, so the app can fall back to LCD mode. */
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

    private class CamSurface(val tex: Int, val st: SurfaceTexture, val width: Int, val height: Int) {
        @Volatile var rotation = -1
        /** True when the camera already wrote its orientation (and front mirror) into the texture matrix. */
        @Volatile var cameraTransform = true
        var cameraDone = false
        var superseded = false
    }

    private inner class VfRenderer : Renderer {
        private var program = 0
        private var curveTex = 0
        private var lutTex = 0
        private var stampTex = 0
        private var current: CamSurface? = null
        private var pending: SurfaceRequest? = null
        private var viewW = 1
        private var viewH = 1
        private val texMatrix = FloatArray(16)
        private val uvToTex = FloatArray(16)
        private var uploadedCurve: Preset? = null
        private var uploadedLut: Lut3D? = null
        private var uploadedStamp: Any? = null
        private var frame = 0
        private var failed = false
        private var aPos = -1
        private val loc = HashMap<String, Int>()
        private val glowOffsets = FloatArray(24)
        private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            try {
                // A new EGL context: everything from a previous one is gone.
                current = null
                uploadedCurve = null
                uploadedLut = null
                uploadedStamp = null
                loc.clear()
                program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
                aPos = GLES20.glGetAttribLocation(program, "aPos")
                val ids = IntArray(3)
                GLES20.glGenTextures(3, ids, 0)
                curveTex = ids[0]; lutTex = ids[1]; stampTex = ids[2]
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
                return
            }
            try {
                cs.st.updateTexImage()
                cs.st.getTransformMatrix(texMatrix)
                draw(cs, lk)
            } catch (t: Throwable) {
                Log.e(TAG, "draw failed", t)
            }
        }

        private fun draw(cs: CamSurface, lk: Look) {
            val p = lk.preset
            if (uploadedCurve !== p) {
                uploadCurve(p.curve)
                uploadedCurve = p
            }
            val lut = p.lut
            if (lut != null && uploadedLut !== lut) {
                uploadLut(lut)
                uploadedLut = lut
            }
            val stp = stamp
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

            val longSide = max(viewW, viewH)
            val softK = lk.softK.let { if (abs(it) > 0.02f) it else 0f }
            val blurPx = lk.softRadius(longSide) * 0.7f
            val blurX = step(blurPx / viewW, 0f)
            val blurY = step(0f, blurPx / viewH)
            // Glow taps: two rings of 6 (≈1σ and ≈2σ of the photo's blur, σ ≈ 4% of the short
            // side), precomputed here instead of per pixel in the shader.
            val short = min(viewW, viewH).toFloat()
            for (i in 0 until 12) {
                val outer = i >= 6
                val radius = short * if (outer) 0.085f else 0.04f
                val a = (i % 6) * (Math.PI / 3).toFloat() + if (outer) (Math.PI / 6).toFloat() else 0f
                val o = step(cos(a) * radius / viewW, sin(a) * radius / viewH)
                glowOffsets[i * 2] = o[0]
                glowOffsets[i * 2 + 1] = o[1]
            }

            GLES20.glViewport(0, 0, viewW, viewH)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cs.tex)
            GLES20.glUniform1i(u("uCam"), 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTex)
            GLES20.glUniform1i(u("uCurve"), 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES20.glUniform1i(u("uLut"), 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stampTex)
            GLES20.glUniform1i(u("uStamp"), 3)

            GLES20.glUniformMatrix4fv(u("uTexMatrix"), 1, false, texMatrix, 0)
            GLES20.glUniformMatrix4fv(u("uUvToTex"), 1, false, uvToTex, 0)

            GLES20.glUniform1i(u("uUseLut"), if (lut != null) 1 else 0)
            if (lut != null) {
                GLES20.glUniform1f(u("uLutSize"), lut.size.toFloat())
                GLES20.glUniform3f(u("uLutMin"), lut.domainMin[0], lut.domainMin[1], lut.domainMin[2])
                GLES20.glUniform3f(
                    u("uLutScale"),
                    1f / (lut.domainMax[0] - lut.domainMin[0]),
                    1f / (lut.domainMax[1] - lut.domainMin[1]),
                    1f / (lut.domainMax[2] - lut.domainMin[2]),
                )
            }
            GLES20.glUniform1i(u("uMono"), if (p.monochrome) 1 else 0)
            GLES20.glUniform3f(u("uGain"), p.wb[0] * p.exposure, p.wb[1] * p.exposure, p.wb[2] * p.exposure)
            GLES30.glUniformMatrix3fv(u("uMixer"), 1, true, p.mixer, 0)
            GLES20.glUniform1f(u("uSat"), p.saturation)
            GLES20.glUniform3f(u("uShadowTint"), p.shadowTint[0], p.shadowTint[1], p.shadowTint[2])
            GLES20.glUniform3f(u("uHighTint"), p.highlightTint[0], p.highlightTint[1], p.highlightTint[2])
            GLES20.glUniform1f(u("uIntensity"), lk.intensity)
            GLES20.glUniform1f(u("uSoftK"), softK)
            GLES20.glUniform2f(u("uBlurX"), blurX[0], blurX[1])
            GLES20.glUniform2f(u("uBlurY"), blurY[0], blurY[1])
            GLES20.glUniform1f(u("uBloom"), lk.glowAmount())
            GLES20.glUniform1f(u("uBloomThr"), p.bloomThreshold)
            GLES20.glUniform2fv(u("uGlowOff"), 12, glowOffsets, 0)
            val bg = outsideColor
            GLES20.glUniform3f(u("uBg"), bg[0], bg[1], bg[2])
            GLES20.glUniform1f(u("uCorner"), cornerRadiusPx)
            GLES20.glUniform1f(u("uVignette"), lk.vignetteAmount())
            GLES20.glUniform1f(u("uGrain"), lk.grainAmount(longSide))
            GLES20.glUniform1f(u("uChroma"), lk.chromaAmount(longSide))
            GLES20.glUniform2f(u("uViewSize"), viewW.toFloat(), viewH.toFloat())
            frame = (frame + 1) % 997
            GLES20.glUniform1f(u("uSeed"), frame * 7.31f)
            GLES20.glUniform1i(u("uUseStamp"), if (stp != null) 1 else 0)

            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
        }

        private fun u(name: String): Int = loc.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }

        private fun uploadCurve(curve: FloatArray) {
            val buf = ByteBuffer.allocateDirect(curve.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buf.put(curve).position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTex)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R16F, curve.size, 1, 0, GLES30.GL_RED, GLES20.GL_FLOAT, buf)
            setLinearClamp(GLES20.GL_TEXTURE_2D)
        }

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
            mainExecutor.execute { onError?.invoke("Khung ngắm GPU lỗi, đã chuyển sang LCD: ${t.message}") }
        }
    }

    private companion object {
        const val TAG = "GlViewfinder"

        /** Row-major 2D affine: x' = a x + b y + c ; y' = d x + e y + f. */
        fun affine(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = floatArrayOf(a, b, c, d, e, f, 0f, 0f, 1f)

        fun mul(p: FloatArray, q: FloatArray): FloatArray {
            val r = FloatArray(9)
            for (i in 0 until 3) for (j in 0 until 3) {
                r[i * 3 + j] = p[i * 3] * q[j] + p[i * 3 + 1] * q[3 + j] + p[i * 3 + 2] * q[6 + j]
            }
            return r
        }

        /** Row-major 3x3 affine → column-major 4x4 acting on (x, y, 0, 1). */
        fun toMat4(m: FloatArray, out: FloatArray) {
            out.fill(0f)
            out[0] = m[0]; out[1] = m[3]
            out[4] = m[1]; out[5] = m[4]
            out[10] = 1f
            out[12] = m[2]; out[13] = m[5]; out[15] = 1f
        }

        fun buildProgram(vs: String, fs: String): Int {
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

        fun compile(type: Int, src: String): Int {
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
out vec2 vUv;
void main() {
    vec2 uv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
    vUv = uv;
    vTex = (uTexMatrix * uUvToTex * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        // Mirrors VintageEngine step by step.
        const val FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp sampler3D;
in vec2 vTex;
in vec2 vUv;
out vec4 outColor;

uniform samplerExternalOES uCam;
uniform sampler2D uCurve;
uniform sampler3D uLut;
uniform sampler2D uStamp;

uniform bool uUseLut;
uniform float uLutSize;
uniform vec3 uLutMin;
uniform vec3 uLutScale;
uniform bool uMono;
uniform vec3 uGain;
uniform mat3 uMixer;
uniform float uSat;
uniform vec3 uShadowTint;
uniform vec3 uHighTint;
uniform float uIntensity;
uniform float uSoftK;
uniform vec2 uBlurX;
uniform vec2 uBlurY;
uniform float uBloom;
uniform float uBloomThr;
uniform vec2 uGlowOff[12];
uniform vec3 uBg;
uniform float uCorner;
uniform float uVignette;
uniform float uGrain;
uniform float uChroma;
uniform vec2 uViewSize;
uniform float uSeed;
uniform bool uUseStamp;

float curve(float x) {
    return texture(uCurve, vec2(clamp(x, 0.0, 1.0) * (1023.0 / 1024.0) + 0.5 / 1024.0, 0.5)).r;
}
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 grade(vec3 c) {
    vec3 g;
    if (uUseLut) {
        vec3 n = clamp((c - uLutMin) * uLutScale, 0.0, 1.0);
        g = texture(uLut, n * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize).rgb;
    } else {
        vec3 x = uMixer * (c * uGain);
        if (uMono) x = vec3(dot(x, vec3(0.30, 0.59, 0.11)));
        x = vec3(curve(x.r), curve(x.g), curve(x.b));
        float l = luma(x);
        if (!uMono) x = vec3(l) + (x - vec3(l)) * uSat;
        float inv = 1.0 - l;
        x += uShadowTint * (inv * inv) + uHighTint * (l * l);
        g = x;
    }
    return clamp(mix(c, g, uIntensity), 0.0, 1.0);
}

void main() {
    vec3 c = texture(uCam, vTex).rgb;
    if (uSoftK != 0.0) {
        vec3 b = texture(uCam, vTex + uBlurX + uBlurY).rgb
               + texture(uCam, vTex + uBlurX - uBlurY).rgb
               + texture(uCam, vTex - uBlurX + uBlurY).rgb
               + texture(uCam, vTex - uBlurX - uBlurY).rgb;
        b = (b + c) / 5.0;
        c = clamp(c + uSoftK * (c - b), 0.0, 1.0);
    }
    vec3 col = grade(c);

    if (uBloom > 0.0) {
        // Like VintageEngine: the glow comes from the *graded* image, blurred wide.
        // Weights approximate a Gaussian: centre 0.12, inner ring 0.56, outer ring 0.32.
        float kc = clamp((luma(col) - uBloomThr) / (1.0 - uBloomThr), 0.0, 1.0);
        vec3 glow = col * kc * 0.12;
        for (int i = 0; i < 12; i++) {
            vec3 s = grade(texture(uCam, vTex + uGlowOff[i]).rgb);
            float k = clamp((luma(s) - uBloomThr) / (1.0 - uBloomThr), 0.0, 1.0);
            glow += s * k * (i < 6 ? 0.56 / 6.0 : 0.32 / 6.0);
        }
        col = 1.0 - (1.0 - col) * (1.0 - glow * uBloom);
    }

    if (uVignette > 0.0) {
        vec2 n = vUv * 2.0 - 1.0;
        float d2 = dot(n, n) * 0.5;
        col *= 1.0 - uVignette * d2 * (0.4 + 0.6 * d2);
    }

    if (uGrain > 0.0) {
        vec2 p = floor(vUv * uViewSize) + uSeed;
        float shadow = 1.0 - luma(col);
        float n = (hash(p) + hash(p + 17.3) - 1.0) * uGrain * (0.45 + shadow);
        col += n;
        if (uChroma > 0.0) {
            float u3 = hash(p + 41.7) - 0.5;
            float u4 = hash(p + 73.1) - 0.5;
            float k = uChroma * shadow * shadow;
            col.r += u3 * k;
            col.b += u4 * k;
            col.g -= (u3 + u4) * k * 0.4;
        }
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
