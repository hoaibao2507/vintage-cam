package com.vintagecam.filter

import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The two lens accessories ([Look.fisheye], [Look.edgeBlur]): things screwed onto the camera, not
 * part of a look, so they don't scale with its intensity. GlViewfinder.FRAGMENT_SHADER computes the
 * same (`lensUv`, `edgeW`).
 *
 * Fisheye: a full-frame (diagonal) fisheye converter. The phone's lens is rectilinear and sees
 * about 75° across the diagonal; the converter bends that picture as if it were a fisheye of a
 * wider view: the middle swells, straight lines away from the centre bow outward, and the corners
 * stay corners (no black circle, nothing left unfilled). It can only bend what the phone saw, not
 * widen it, so the middle is enlarged (about 1.65×) and comes out a little softer.
 *
 * Edge blur: a cheap plastic lens, sharp in the middle and melting into a soft blur toward the
 * edges and corners.
 */
object Lens {

    /**
     * Half the diagonal angle the fisheye pretends to see, in radians (60°). A point at a share ρ
     * of the half diagonal from the centre (output) is read from ρ_s = tan(ρ·Θ) / tan(Θ) of it in
     * the source: an equidistant fisheye laid over a rectilinear picture. Larger = stronger bulge.
     */
    const val FISHEYE_ANGLE = 1.0471976f

    /** tan([FISHEYE_ANGLE]). */
    val FISHEYE_TAN: Float = tan(FISHEYE_ANGLE)

    /**
     * Width of the edge blur's gaussian, as a share of the picture's short side (≈ 39 px on a
     * 5 MP photo). Wide enough that detail at the edges is gone, not just softened.
     */
    const val EDGE_BLUR_SIGMA = 0.02f

    /** Short side of the small, blurred copy the edge blur mixes in (as the glow map). */
    const val EDGE_SMALL_SIDE = 160

    /** The edge blur starts at this squared radius (0 = centre, 0.5 = middle of an edge, 1 = corner). */
    const val EDGE_START = 0.10f

    /** Squared radius from which the edge blur is complete. */
    const val EDGE_FULL = 0.80f

    /**
     * Share of the blurred copy at squared radius [r2] (as the vignette's: ((x/cx)² + (y/cy)²) / 2,
     * so 1 in the corners). Smooth from [EDGE_START] to [EDGE_FULL].
     */
    fun edgeWeight(r2: Float): Float = Scene.smoothstep(EDGE_START, EDGE_FULL, r2)

    /**
     * Source scale of the fisheye at relative radius [rho] (share of the half diagonal): the
     * source point is the centre + (output point − centre) × this.
     */
    fun fisheyeScale(rho: Float): Float =
        if (rho < 1e-4f) FISHEYE_ANGLE / FISHEYE_TAN else tan(rho * FISHEYE_ANGLE) / (rho * FISHEYE_TAN)

    /**
     * Remaps [px] (w × h) through the fisheye, in place. [work] is a buffer of at least w × h
     * pixels to copy the source into; null = a new one (or the per-thread scratch for small frames).
     */
    fun fisheye(px: IntArray, w: Int, h: Int, parallel: Boolean, work: IntArray? = null) {
        val n = w * h
        val src = work ?: VintageEngine.Softness.scratchFor(n)
        System.arraycopy(px, 0, src, 0, n)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val invHalfDiag = 1f / (0.5f * sqrt(w.toFloat() * w + h.toFloat() * h))
        VintageEngine.forRows(h, parallel) { y0, y1 ->
            for (y in y0 until y1) {
                val dy = y + 0.5f - cy
                val row = y * w
                for (x in 0 until w) {
                    val dx = x + 0.5f - cx
                    val s = fisheyeScale(sqrt(dx * dx + dy * dy) * invHalfDiag)
                    px[row + x] = bilinear(src, w, h, cx + dx * s - 0.5f, cy + dy * s - 0.5f)
                }
            }
        }
    }

    /**
     * Where a point of the source picture (u, v in 0..1 across a w × h picture) lands in the
     * fisheye picture: the inverse of [fisheye]'s mapping. Writes (u, v) into out[0..1] and
     * returns the local magnification there (mean of the radial and the tangential one).
     */
    fun fisheyeForward(u: Float, v: Float, w: Int, h: Int, out: FloatArray): Float {
        val dx = (u - 0.5f) * w
        val dy = (v - 0.5f) * h
        val halfDiag = 0.5f * sqrt(w.toFloat() * w + h.toFloat() * h)
        val rs = sqrt(dx * dx + dy * dy) / halfDiag
        if (rs < 1e-4f) {
            out[0] = u; out[1] = v
            return FISHEYE_TAN / FISHEYE_ANGLE
        }
        val ro = atan(rs * FISHEYE_TAN) / FISHEYE_ANGLE
        val k = ro / rs
        out[0] = 0.5f + (u - 0.5f) * k
        out[1] = 0.5f + (v - 0.5f) * k
        val radial = FISHEYE_TAN / (FISHEYE_ANGLE * (1f + rs * rs * FISHEYE_TAN * FISHEYE_TAN))
        return 0.5f * (k + radial)
    }

    /**
     * [scene] (worked out on the source picture) as it lands in the fisheye picture: the person
     * mask bent the same way, the subject moved and resized, so the flash light and the skin
     * guard still follow the person.
     */
    fun fisheyeScene(scene: Scene, w: Int, h: Int): Scene {
        if (scene === Scene.NONE) return scene
        val out = FloatArray(2)
        val mag = fisheyeForward(scene.subjectX, scene.subjectY, w, h, out)
        val mask = scene.mask?.let { m ->
            val cx = w * 0.5f
            val cy = h * 0.5f
            val invHalfDiag = 1f / (0.5f * sqrt(w.toFloat() * w + h.toFloat() * h))
            SubjectMask(m.w, m.h, FloatArray(m.w * m.h) { i ->
                // this mask cell's centre in the output picture, read through the lens
                val dx = ((i % m.w) + 0.5f) / m.w * w - cx
                val dy = ((i / m.w) + 0.5f) / m.h * h - cy
                val s = fisheyeScale(sqrt(dx * dx + dy * dy) * invHalfDiag)
                m.sample((cx + dx * s) / w, (cy + dy * s) / h)
            })
        }
        return Scene(
            knee = scene.knee, shoulder = scene.shoulder, skinGuard = scene.skinGuard, flash = scene.flash,
            subjectX = out[0], subjectY = out[1], subjectR = (scene.subjectR * mag).coerceIn(0.10f, 0.60f),
            mask = mask, top = scene.top,
        )
    }

    /**
     * Mixes the edge blur into [px]: [map] is the small blurred copy of the same picture
     * ([VintageEngine.Bloom.build] without a threshold).
     */
    internal fun mixEdgeBlur(px: IntArray, w: Int, h: Int, map: VintageEngine.Bloom.Map, parallel: Boolean) {
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val invCx = 1f / max(cx, 1f)
        val invCy = 1f / max(cy, 1f)
        VintageEngine.forRows(h, parallel) { y0, y1 ->
            val b = FloatArray(3)
            for (y in y0 until y1) {
                val ny = (y - cy) * invCy
                val ny2 = ny * ny
                val row = y * w
                for (x in 0 until w) {
                    val nx = (x - cx) * invCx
                    val k = edgeWeight((nx * nx + ny2) * 0.5f)
                    if (k <= 0f) continue
                    val i = row + x
                    val c = px[i]
                    map.sample(x, y, b)
                    val r = ((c shr 16) and 0xff) / 255f
                    val g = ((c shr 8) and 0xff) / 255f
                    val bl = (c and 0xff) / 255f
                    px[i] = VintageEngine.pack(r + (b[0] - r) * k, g + (b[1] - g) * k, bl + (b[2] - bl) * k)
                }
            }
        }
    }

    /** Radius of the box blurs (3 passes) on a small map whose short side is [smallShort] px. */
    internal fun edgeBlurRadius(smallShort: Int): Int {
        // three box blurs of radius r spread σ² = r(r + 1)
        val sigma = EDGE_BLUR_SIGMA * smallShort
        return max(1, (sqrt(sigma * sigma + 0.25f) - 0.5f + 0.5f).toInt())
    }

    private fun bilinear(src: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val x = fx.coerceIn(0f, w - 1f)
        val y = fy.coerceIn(0f, h - 1f)
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = x - x0; val ty = y - y0
        val a = src[y0 * w + x0]; val b = src[y0 * w + x1]
        val c = src[y1 * w + x0]; val d = src[y1 * w + x1]
        return (0xff shl 24) or (mix(a, b, c, d, tx, ty, 16) shl 16) or (mix(a, b, c, d, tx, ty, 8) shl 8) or
            mix(a, b, c, d, tx, ty, 0)
    }

    /** Bilinear blend of one 8-bit channel (at bit [shift]) of four neighbouring pixels. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun mix(a: Int, b: Int, c: Int, d: Int, tx: Float, ty: Float, shift: Int): Int {
        val ca = (a shr shift) and 0xff; val cb = (b shr shift) and 0xff
        val cc = (c shr shift) and 0xff; val cd = (d shr shift) and 0xff
        val top = ca + (cb - ca) * tx
        val v = top + (cc + (cd - cc) * tx - top) * ty
        return (v + 0.5f).toInt().coerceIn(0, 255)
    }
}
