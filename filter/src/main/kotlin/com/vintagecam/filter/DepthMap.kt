package com.vintagecam.filter

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Refined monocular inverse-depth map ([data] in `0..1`, `1` = closest, `0` = farthest) and
 * precomputed surface normals for 3D flash relighting in [Scene] and [VintageEngine].
 */
class DepthMap(val w: Int, val h: Int, val data: FloatArray) {
    init {
        require(w > 1 && h > 1 && data.size >= w * h) { "depth ${w}x$h has ${data.size} values" }
    }

    /** Precomputed smooth surface normals (nx, ny, nz) per cell, facing +Z toward the camera. */
    private val normals: FloatArray by lazy { computeNormals() }

    /** Bilinear inverse depth at normalized coordinates (u, v) in 0..1. */
    fun sample(u: Float, v: Float): Float {
        val fx = (u * w - 0.5f).coerceIn(0f, w - 1f)
        val fy = (v * h - 0.5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = fx - x0; val ty = fy - y0
        val a = data[y0 * w + x0]; val b = data[y0 * w + x1]
        val c = data[y1 * w + x0]; val d = data[y1 * w + x1]
        val top = a + (b - a) * tx
        return top + (c + (d - c) * tx - top) * ty
    }

    /**
     * Local 3×3 neighborhood max depth around normalized (u, v) so coarse neural depth edges
     * never clip slightly inside a foreground silhouette and create a dark border.
     */
    fun sampleMaxNear(u: Float, v: Float): Float {
        val cx = (u * w - 0.5f).toInt().coerceIn(0, w - 1)
        val cy = (v * h - 0.5f).toInt().coerceIn(0, h - 1)
        var best = data[cy * w + cx]
        val y0 = max(0, cy - 1); val y1 = min(h - 1, cy + 1)
        val x0 = max(0, cx - 1); val x1 = min(w - 1, cx + 1)
        for (y in y0..y1) {
            val row = y * w
            for (x in x0..x1) {
                val z = data[row + x]
                if (z > best) best = z
            }
        }
        return best
    }

    /**
     * Evaluates 3D flash Lambertian `ndotl` (out[0]) and Blinn-Phong `specular` (out[1]) at
     * normalized (u, v) for an on-camera flash aimed at (sx, sy).
     */
    fun shading(u: Float, v: Float, sx: Float, sy: Float, out: FloatArray) {
        val nrm = normals
        val fx = (u * w - 0.5f).coerceIn(0f, w - 1f)
        val fy = (v * h - 0.5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = fx - x0; val ty = fy - y0
        val i00 = (y0 * w + x0) * 3; val i10 = (y0 * w + x1) * 3
        val i01 = (y1 * w + x0) * 3; val i11 = (y1 * w + x1) * 3
        val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty; val w11 = tx * ty
        var nx = nrm[i00] * w00 + nrm[i10] * w10 + nrm[i01] * w01 + nrm[i11] * w11
        var ny = nrm[i00 + 1] * w00 + nrm[i10 + 1] * w10 + nrm[i01 + 1] * w01 + nrm[i11 + 1] * w11
        var nz = nrm[i00 + 2] * w00 + nrm[i10 + 2] * w10 + nrm[i01 + 2] * w01 + nrm[i11 + 2] * w11
        val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
        nx /= nLen; ny /= nLen; nz /= nLen

        // On-camera Xenon flash sits slightly above the lens, aimed toward the subject centre.
        var lx = (sx - u) * 0.28f
        var ly = (sy - v) * 0.28f - 0.18f
        var lz = 1.0f
        val lLen = sqrt(lx * lx + ly * ly + lz * lz)
        lx /= lLen; ly /= lLen; lz /= lLen

        val ndotl = max(0f, nx * lx + ny * ly + nz * lz)
        // Half-vector between L and view V=(0, 0, 1)
        var hx = lx; var hy = ly; var hz = lz + 1f
        val hLen = sqrt(hx * hx + hy * hy + hz * hz)
        hx /= hLen; hy /= hLen; hz /= hLen
        val d = max(0f, nx * hx + ny * hy + nz * hz)
        val d2 = d * d
        val d4 = d2 * d2
        val d8 = d4 * d4
        out[0] = ndotl
        out[1] = d8 * d8
    }

    private fun computeNormals(): FloatArray {
        // Three gentle 3×3 smoothing passes remove coarse 256×256 neural depth stair-stepping
        // so slim arms and shoulders get smooth, organic 3D shading instead of plastic stripes.
        var s = data.copyOf(w * h)
        var next = FloatArray(w * h)
        repeat(3) {
            for (y in 0 until h) {
                val ym = max(0, y - 1) * w; val y0 = y * w; val yp = min(h - 1, y + 1) * w
                for (x in 0 until w) {
                    val xm = max(0, x - 1); val xp = min(w - 1, x + 1)
                    next[y0 + x] = (
                        s[ym + xm] + 2f * s[ym + x] + s[ym + xp] +
                            2f * s[y0 + xm] + 4f * s[y0 + x] + 2f * s[y0 + xp] +
                            s[yp + xm] + 2f * s[yp + x] + s[yp + xp]
                        ) * (1f / 16f)
                }
            }
            val tmp = s; s = next; next = tmp
        }
        val out = FloatArray(w * h * 3)
        // Gentle normal scaling keeps close-up portraits (where the head spans 50–70 % of the
        // normalized depth range) luminous and wrap-lit instead of carving dark side contours.
        val scaleX = w * 0.12f
        val scaleY = h * 0.12f
        for (y in 0 until h) {
            val ym = max(0, y - 1) * w; val y0 = y * w; val yp = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val xm = max(0, x - 1); val xp = min(w - 1, x + 1)
                val dzx = s[y0 + xp] - s[y0 + xm]
                val dzy = s[yp + x] - s[ym + x]
                // Suppress gradients across steep foreground-to-sky occlusion cliffs so object
                // silhouettes never get a dark rim; keep smooth wrap relief inside faces/surfaces.
                val edgeJump = max(kotlin.math.abs(dzx), kotlin.math.abs(dzy))
                val cliffGate = 1f - smoothstep(0.030f, 0.085f, edgeJump)
                val gx = (dzx * scaleX * cliffGate).coerceIn(-0.72f, 0.72f)
                val gy = (dzy * scaleY * cliffGate).coerceIn(-0.72f, 0.72f)
                val nx = -gx
                val ny = -gy
                val nz = 1f
                val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                val o = (y0 + x) * 3
                out[o] = nx * inv
                out[o + 1] = ny * inv
                out[o + 2] = nz * inv
            }
        }
        return out
    }

    companion object {
        private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * Robustly normalizes raw MiDaS inverse depth via the 2nd–98th percentiles into `0..1`
         * (1 = closest, 0 = farthest), preventing stray outliers from compressing the depth range.
         */
        fun normalizeRobust(raw: FloatArray): FloatArray {
            val sorted = raw.copyOf().apply { sort() }
            val n = sorted.size
            val lo = sorted[(n * 0.02f).toInt().coerceIn(0, n - 1)]
            val hi = sorted[(n * 0.98f).toInt().coerceIn(0, n - 1)]
            val span = (hi - lo).coerceAtLeast(1e-5f)
            return FloatArray(raw.size) { i -> ((raw[i] - lo) / span).coerceIn(0f, 1f) }
        }

        /**
         * Joint bilateral filter that snaps coarse neural depth edges onto the sharp luminance
         * boundaries of [guideLuma] (`0..1`, size `w × h`), preventing sky/hat halos.
         */
        fun refineWithGuide(
            rawNorm: FloatArray,
            guideLuma: FloatArray,
            w: Int,
            h: Int,
            radius: Int = 4,
            sigmaS: Float = 2.2f,
            sigmaR: Float = 0.085f,
        ): DepthMap {
            val out = FloatArray(w * h)
            val inv2S2 = 1f / (2f * sigmaS * sigmaS)
            val inv2R2 = 1f / (2f * sigmaR * sigmaR)
            val side = 2 * radius + 1
            val spatial = FloatArray(side * side) { k ->
                val dx = (k % side) - radius
                val dy = (k / side) - radius
                exp(-(dx * dx + dy * dy) * inv2S2)
            }
            for (y in 0 until h) {
                val yMin = max(0, y - radius)
                val yMax = min(h - 1, y + radius)
                for (x in 0 until w) {
                    val idx = y * w + x
                    val g0 = guideLuma[idx]
                    val xMin = max(0, x - radius)
                    val xMax = min(w - 1, x + radius)
                    var sum = 0f
                    var wSum = 0f
                    for (ny in yMin..yMax) {
                        val sy = (ny - y + radius) * side
                        val nRow = ny * w
                        for (nx in xMin..xMax) {
                            val ni = nRow + nx
                            val dg = guideLuma[ni] - g0
                            val wt = spatial[sy + (nx - x + radius)] * exp(-dg * dg * inv2R2)
                            sum += rawNorm[ni] * wt
                            wSum += wt
                        }
                    }
                    out[idx] = if (wSum > 1e-6f) (sum / wSum).coerceIn(0f, 1f) else rawNorm[idx]
                }
            }
            return DepthMap(w, h, out)
        }
    }
}
