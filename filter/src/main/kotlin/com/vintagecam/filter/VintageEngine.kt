package com.vintagecam.filter

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin image pipeline working on ARGB_8888 pixels (IntArray). It renders the saved
 * photo and the desktop tests. The GPU viewfinder shader mirrors
 * these steps one for one (see GlViewfinder in the app module):
 *
 * 1. optics: sharpen / soften (less sharpening on skin with [Scene.skinGuard])
 * 2. colour: the scene's light and highlight shoulder ([Scene]), then one 3D LUT lookup
 *    ([Preset.grade]: white balance + exposure → channel mixer → per-hue tune → tone curve →
 *    saturation → split toning, or an imported LUT), blended with the original by `intensity`
 * 3. glow (bloom) → vignette → grain
 */
object VintageEngine {

    /** Reference long side of a 5 MP photo; grain is tuned for this size. */
    const val REFERENCE_SIZE = 2592

    private const val INV255 = 1f / 255f
    private const val BLOOM_SMALL_SIDE = 160

    /**
     * Applies [look] to [px] in place.
     *
     * @param seed changes the grain pattern (use a frame counter for live preview).
     * @param parallel split the work over all cores.
     * @param scene what this picture adapts to ([SceneAnalyzer]); [Scene.NONE] = the plain look.
     */
    fun process(px: IntArray, w: Int, h: Int, look: Look, seed: Int, parallel: Boolean, scene: Scene = Scene.NONE) {
        val longSide = max(w, h)
        // A full-size photo is too big for the per-thread scratch, so each optics step used to
        // allocate a buffer as big as the photo (48 MB at 12 MP). They now share one.
        val big = if (w * h > Softness.SCRATCH_MAX) lazy(LazyThreadSafetyMode.NONE) { IntArray(w * h) } else null
        // the lens first: colour fringes, then its sharpness (crisper in the centre than the corners)
        val ca = look.aberration
        if (abs(ca) * longSide * 0.5f > 0.1f) Aberration.apply(px, w, h, ca, parallel, big?.value)
        val k = look.softK
        val kEdge = look.softKEdge
        if (abs(k) > 0.02f || abs(kEdge) > 0.02f) {
            val radius = max(1, look.softRadius(longSide).roundToInt())
            // skin is spared the sharpening (pores, fine lines), not the softening
            val guard = if (k > 0f || kEdge > 0f) scene.skinGuard else 0f
            Softness.apply(px, w, h, k, radius, parallel, kEdge, big?.value, guard, scene.mask)
        }
        // wider mask on top: flattens (or boosts) mid-size detail, the micro-contrast of the optics
        val microK = look.microK
        // (not on tiny strips such as the look swatches: there is no mid-size detail to flatten)
        if (abs(microK) > 0.02f && min(w, h) >= 16) {
            val radius = max(1, look.microRadius(longSide).roundToInt())
            Softness.apply(px, w, h, microK, radius, parallel, work = big?.value)
        }
        val denoise = if (scene.relight > 0f || scene.skinLift > 0.15f) {
            ShadowDenoise.prepare(px, w, h, scene, parallel, big?.value)
        } else null
        val isHighResMatte = scene.mask != null && max(scene.mask.w, scene.mask.h) >= 480
        val guidedTight = if (scene.mask != null && (scene.relight > 0f || scene.flash > 0f)) {
            val dMap = if (scene.relight > 0f) scene.depth else null
            if (isHighResMatte) {
                GuidedFilter.refineToBytes(
                    px, w, h, parallel,
                    radius = max(6, min(w, h) / 96),
                    eps = 0.0035f,
                    lo = 0.02f,
                    hi = 0.98f,
                ) { u, v ->
                    val base = scene.mask.sample(u, v)
                    if (dMap != null && base > 0.02f && max(dMap.w, dMap.h) >= 400) {
                        val dz = dMap.sample(u, v)
                        val farGap = 1f - Scene.smoothstep(
                            max(0f, scene.subjectZ - 0.50f),
                            max(0.02f, scene.subjectZ - 0.30f),
                            dz,
                        )
                        val ix = (u * w).toInt().coerceIn(0, w - 1)
                        val iy = (v * h).toInt().coerceIn(0, h - 1)
                        val c = px[iy * w + ix]
                        val r = ((c shr 16) and 0xff) * INV255
                        val g = ((c shr 8) and 0xff) * INV255
                        val b = (c and 0xff) * INV255
                        val lum = 0.299f * r + 0.587f * g + 0.114f * b
                        val skyOrSea = max(
                            Scene.smoothstep(0.50f, 0.72f, lum),
                            Scene.smoothstep(0.02f, 0.08f, b - r),
                        )
                        base * (1f - 0.94f * farGap * skyOrSea)
                    } else base
                }
            } else {
                GuidedFilter.refineToBytes(px, w, h, parallel) { u, v ->
                    val base = scene.mask.sample(u, v)
                    if (dMap != null && base > 0.03f) {
                        val dz = dMap.sample(u, v)
                        val edgeGate = Scene.depthForegroundGate(dz, scene.subjectZ)
                        val certainty = Scene.smoothstep(0.50f, 0.85f, base)
                        val uncertainGated = edgeGate + (1f - edgeGate) * certainty
                        val farHole = Scene.smoothstep(
                            max(0f, scene.subjectZ - 0.44f),
                            max(0.02f, scene.subjectZ - 0.26f),
                            dz,
                        )
                        base * uncertainGated * farHole
                    } else base
                }
            }
        } else null
        val baseLuma: BaseLuma.Map? = if (scene.relight > 0f && scene.relightFlashIrr > 0.001f && min(w, h) >= 24) {
            BaseLuma.build(px, w, h, guidedTight)
        } else null
        // Immutable snapshot of max(R,G,B) for FLASH+ specular crest detection (prevents parallel
        // row-boundary races and uses only 1 byte/pixel).
        val specMax8 = if (scene.relight > 0f) {
            ByteArray(w * h).also { buf ->
                forRows(h, parallel) { y0, y1 ->
                    for (i in y0 * w until y1 * w) {
                        val c = px[i]
                        buf[i] = max((c shr 16) and 0xff, max((c shr 8) and 0xff, c and 0xff)).toByte()
                    }
                }
            }
        } else null
        forRows(h, parallel) { y0, y1 ->
            if (scene.adaptsColour) adaptiveColorPass(px, w, h, y0, y1, look, scene, denoise, guidedTight, baseLuma, specMax8) else colorPass(px, w, y1 = y1, y0 = y0, look = look, lutOverride = scene.gradeLut)
        }
        val glowAmount = look.glowAmount()
        val glow = if (glowAmount > 0f) Bloom.build(px, w, h, look.preset.bloomThreshold, parallel) else null
        // High-threshold CCD halation strictly on extreme specular highlights during FLASH+ relight
        // (respects the user's glow toggle and keeps midtones/white fabric crisp with zero halo).
        val halation = if (glowAmount > 0f && scene.relight > 0f && min(w, h) >= 32) {
            Bloom.build(px, w, h, threshold = HALATION_THRESHOLD, parallel = parallel, smallSide = 220, blurDiv = 42)
        } else null
        val fin = Finish(
            vignette = look.vignetteAmount(),
            bloom = glowAmount,
            bloomTint = look.preset.bloomTint,
            grain = look.grainAmount(longSide),
            grainCell = look.grainCell(longSide),
            grainEven = look.preset.grainEven,
            chroma = look.chromaAmount(longSide),
            chromaCell = look.chromaCell(longSide),
            halation = if (halation != null) HALATION_STRENGTH * scene.relight else 0f,
        )
        forRows(h, parallel) { y0, y1 -> finishPass(px, w, h, y0, y1, fin, glow, halation, seed) }
    }

    private class Finish(
        val vignette: Float, val bloom: Float, val bloomTint: FloatArray, val grain: Float, val grainCell: Float,
        val grainEven: Float, val chroma: Float, val chromaCell: Float, val halation: Float = 0f,
    )

    internal inline fun forRows(n: Int, parallel: Boolean, crossinline block: (Int, Int) -> Unit) {
        if (!parallel || n < 64) {
            block(0, n)
            return
        }
        val chunks = min(n, Runtime.getRuntime().availableProcessors() * 4)
        IntStream.range(0, chunks).parallel().forEach { c ->
            block(n * c / chunks, n * (c + 1) / chunks)
        }
    }

    private fun colorPass(px: IntArray, w: Int, y0: Int, y1: Int, look: Look, lutOverride: Lut3D? = null) {
        val t = look.intensity
        // every colour step of the preset, baked into one LUT (see ColorGrade), or scene-adaptive LUT
        val lut = lutOverride ?: look.preset.grade
        val tmp = FloatArray(3)

        for (i in y0 * w until y1 * w) {
            val c = px[i]
            val ri = ((c shr 16) and 0xff) * INV255
            val gi = ((c shr 8) and 0xff) * INV255
            val bi = (c and 0xff) * INV255

            lut.sample8((c shr 16) and 0xff, (c shr 8) and 0xff, c and 0xff, tmp)
            var r = tmp[0]
            var g = tmp[1]
            var b = tmp[2]
            if (t < 1f) {
                r = ri + (r - ri) * t
                g = gi + (g - gi) * t
                b = bi + (b - bi) * t
            }
            px[i] = pack(r, g, b)
        }
    }

    /**
     * [colorPass] with the scene's flash light and highlight shoulder in front of the LUT. Both
     * scale the colour as a whole (all channels by one factor), so hues stay put.
     */
    private fun adaptiveColorPass(
        px: IntArray, w: Int, h: Int, y0: Int, y1: Int, look: Look, s: Scene,
        denoise: ShadowDenoise?, guidedTight: ByteArray?, baseLuma: BaseLuma.Map? = null,
        specMax8: ByteArray? = null,
    ) {
        if (s.flash <= 0f && s.relight <= 0f && s.skinLift <= 0f && s.skinFresh <= 0f) {
            shoulderColorPass(px, w, y0, y1, look, s)
            return
        }
        val t = look.intensity
        val lut = s.gradeLut ?: look.preset.grade
        val tmp = FloatArray(3)
        val shadeTmp = FloatArray(2)
        val longSide = max(w, h).toFloat()
        val invLong = 1f / longSide
        val sx = s.subjectX * w * invLong
        val sy = s.subjectY * h * invLong
        val flash = s.flash
        val relight = s.relight
        val subjGain = s.relightSubj
        val bgGain = s.relightBg
        val hotGain = s.relightHot
        val veil = s.relightVeil
        val roll = s.relightRoll
        val skyGuard = s.relightSkyGuard
        val skyBlend = s.relightSkyBlend
        val skinLift = s.skinLift
        val skinFresh = s.skinFresh
        val mask = s.mask
        val knee = s.knee
        val a = s.shoulder
        for (y in y0 until y1) {
            val py = (y + 0.5f) * invLong
            val v = (y + 0.5f) / h
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = px[i]
                val r8 = (c shr 16) and 0xff
                val g8 = (c shr 8) and 0xff
                val b8 = c and 0xff
                val u = (x + 0.5f) / w
                val pxx = (x + 0.5f) * invLong
                var ri: Float
                var gi: Float
                var bi: Float
                var bell = -1f
                val tightAt = if (guidedTight != null) (guidedTight[i].toInt() and 0xff) * INV255
                else mask?.tight(u, v) ?: -1f
                val personW = if (skinLift > 0f || skinFresh > 0f) {
                    if (tightAt >= 0f) tightAt else if (skinLift > 0f) {
                        if (bell < 0f) {
                            val dx = pxx - sx; val dy = py - sy
                            val d = kotlin.math.sqrt(dx * dx + dy * dy) / (s.subjectR * Scene.REACH)
                            kotlin.math.exp(-0.5f * d * d)
                        } else bell
                    } else 1f
                } else 0f
                if (relight > 0f) {
                    bell = Scene.relightBell(pxx, py, sx, sy, s.subjectR)
                    val lumaIn = (0.299f * r8 + 0.587f * g8 + 0.114f * b8) * INV255
                    val dz = s.depth?.sample(u, v) ?: -1f
                    val isHighRes = mask != null && max(mask.w, mask.h) >= 480
                    val wRelight = if (isHighRes && tightAt >= 0f) tightAt
                    else Scene.relightWeight3D(
                        bell, lumaIn, tightAt, mask?.near(u, v) ?: -1f,
                        dz, s.subjectZ, skyGuard, skyBlend,
                    )
                    var gain = Scene.relightGain(bell, wRelight, subjGain, bgGain, hotGain)
                    // Physical 3D inverse-square foreground falloff: nearby foliage/props at the
                    // subject's depth catch soft partial flash light instead of becoming a dead
                    // black cutout ring, while distant sky and ocean stay deeply moody.
                    var bgLocal = bgGain
                    if (dz >= 0f) {
                        if (wRelight > 0.01f) {
                            val zRel = (dz - s.subjectZ).coerceIn(-0.24f, 0.24f)
                            gain *= 1f + 0.05f * zRel * wRelight
                        }
                        if (wRelight < 0.99f && lumaIn < 0.58f) {
                            val nearDepth = Scene.smoothstep(s.subjectZ - 0.22f, s.subjectZ + 0.04f, dz)
                            val nonSky = 1f - Scene.smoothstep(0.36f, 0.58f, lumaIn)
                            val prox = nearDepth * nonSky * bell * s.relight
                            bgLocal = bgGain + (0.94f - bgGain) * (0.62f * prox)
                            if (wRelight <= 0.001f) gain = bgLocal
                        }
                    }
                    val lBase = baseLuma?.sample(x, y) ?: -1f
                    // Enable smooth 3D surface-normal shading & Blinn-Phong specular when using
                    // high-resolution monocular depth (Depth Anything V2 Small, >= 400 px); keep
                    // it off only for coarse 256×256 MiDaS maps on high-res portraits.
                    val isHighResDepth = s.depth != null && max(s.depth.w, s.depth.h) >= 400
                    var ndotl = -1f
                    var normalSpec = 0f
                    if (s.depth != null && (isHighResDepth || !isHighRes) && wRelight > 0.01f) {
                        s.depth.shading(u, v, s.subjectX, s.subjectY, shadeTmp)
                        ndotl = shadeTmp[0]
                        if (isHighResDepth) normalSpec = shadeTmp[1]
                    }
                    val side = ((pxx - sx) * s.lightDirX + (py - sy) * s.lightDirY) / max(0.05f, s.subjectR)
                    // Positive-only optical Xenon specular sheen strictly on smooth facing bright
                    // skin crests (nose bridge, cheekbone, lower lip) and jewelry — zero negative
                    // halo or gritty pixel sparkle.
                    var spec = 0f
                    if (wRelight > 0.10f && specMax8 != null) {
                        val spD = max(3, min(w, h) / 220)
                        val ym = max(0, y - spD) * w; val yp = min(h - 1, y + spD) * w
                        val xm = max(0, x - spD); val xp = min(w - 1, x + spD)
                        val lSelf = Scene.toLinear8(specMax8[i].toInt() and 0xff)
                        val lAvg = 0.25f * (
                            Scene.toLinear8(specMax8[ym + xm].toInt() and 0xff) +
                                Scene.toLinear8(specMax8[ym + xp].toInt() and 0xff) +
                                Scene.toLinear8(specMax8[yp + xm].toInt() and 0xff) +
                                Scene.toLinear8(specMax8[yp + xp].toInt() and 0xff)
                            )
                        val crest = max(0f, lSelf - lAvg)
                        val macroCrest = if (lBase >= 0f) max(0f, lSelf - lBase) else crest
                        val sk = Scene.skin(r8 * INV255, g8 * INV255, b8 * INV255)
                        val isMetal = Scene.smoothstep(0.08f, 0.20f, crest) * 0.85f
                        val skinCrest = sk * Scene.smoothstep(0.025f, 0.10f, macroCrest) * Scene.smoothstep(0.12f, 0.28f, lSelf)
                        val skinMask = max(skinCrest, isMetal)
                        val normalGate = if (isHighResDepth) (0.35f + 0.65f * normalSpec) else 1f
                        if (skinMask > 0.02f) {
                            val sheenBand = Scene.smoothstep(0.12f, 0.30f, lSelf) * (1f - Scene.smoothstep(0.62f, 0.88f, lSelf))
                            spec = max(0f, (0.085f * sheenBand * skinMask * normalGate + 0.045f * sk * normalSpec * sheenBand) * (0.45f + 0.55f * bell))
                        }
                    }
                    // Gentle 3D distance & wrap-around Lambert falloff for skin fill-flash:
                    // avoids carving dark shadows onto ears, temples, or cheeks in close-up portraits.
                    var fillScale = 1f
                    if (s.skinFillC > 0f) {
                        val zf = if (dz >= 0f) 1f + 0.09f * ((dz - s.subjectZ).coerceIn(-0.24f, 0.24f) / 0.24f) else 1f
                        val nf = if (ndotl >= 0f) 0.88f + 0.12f * ndotl.coerceIn(0f, 1f) else 1f
                        fillScale = zf * nf * (0.93f + 0.07f * bell)
                    }
                    val liftsSkin = s.skinFillC > 0f && wRelight > 0.05f
                    if (denoise != null && (gain > 1.05f || liftsSkin || (s.relightFlashIrr > 0.001f && wRelight > 0.05f))) {
                        denoise.sample(x, y, max(gain, if (wRelight > 0.05f) 2.2f else 1f), tmp)
                        Scene.relightPixel(
                            Scene.toLinear(tmp[0]), Scene.toLinear(tmp[1]), Scene.toLinear(tmp[2]),
                            gain, veil, wRelight, roll, tmp, spec = spec, lumaIn = lumaIn, ndotl = ndotl, lBase = lBase,
                            side = side, lightAsym = s.lightAsym,
                            tintR = s.tintR, tintG = s.tintG, tintB = s.tintB, nightAmt = s.nightAmt,
                            flashIrr = s.relightFlashIrr, ambKeep = s.relightAmbKeep, bell = bell, bgGain = bgLocal,
                            fillM = s.skinFillM, fillC = s.skinFillC, fillG = s.skinChromaG, fillB = s.skinChromaB,
                            fillScale = fillScale, softEdge = isHighRes,
                        )
                    } else {
                        Scene.relightPixel(
                            Scene.toLinear8(r8), Scene.toLinear8(g8), Scene.toLinear8(b8),
                            gain, veil, wRelight, roll, tmp, spec = spec, lumaIn = lumaIn, ndotl = ndotl, lBase = lBase,
                            side = side, lightAsym = s.lightAsym,
                            tintR = s.tintR, tintG = s.tintG, tintB = s.tintB, nightAmt = s.nightAmt,
                            flashIrr = s.relightFlashIrr, ambKeep = s.relightAmbKeep, bell = bell, bgGain = bgLocal,
                            fillM = s.skinFillM, fillC = s.skinFillC, fillG = s.skinChromaG, fillB = s.skinChromaB,
                            fillScale = fillScale, softEdge = isHighRes,
                        )
                    }
                    ri = tmp[0]; gi = tmp[1]; bi = tmp[2]
                } else if (flash > 0f) {
                    val lumaIn = (0.299f * r8 + 0.587f * g8 + 0.114f * b8) * INV255
                    val near = mask?.near(u, v) ?: -1f
                    val k = Scene.light(pxx, py, sx, sy, s.subjectR, flash, near, tightAt, lumaIn)
                    val estGain = max(1f, k) * (1f + skinLift * personW)
                    if (denoise != null && estGain > 1.05f) {
                        denoise.sample(x, y, estGain, tmp)
                        ri = tmp[0]; gi = tmp[1]; bi = tmp[2]
                    } else {
                        ri = r8 * INV255; gi = g8 * INV255; bi = b8 * INV255
                    }
                    ri *= k; gi *= k; bi *= k
                } else {
                    val estGain = 1f + skinLift * personW
                    if (denoise != null && estGain > 1.05f) {
                        denoise.sample(x, y, estGain, tmp)
                        ri = tmp[0]; gi = tmp[1]; bi = tmp[2]
                    } else {
                        ri = r8 * INV255; gi = g8 * INV255; bi = b8 * INV255
                    }
                }
                if (skinLift > 0f || skinFresh > 0f) {
                    Scene.enhanceSkin(ri, gi, bi, personW, skinLift, skinFresh, tmp)
                    ri = tmp[0]; gi = tmp[1]; bi = tmp[2]
                }
                val top = max(ri, max(gi, bi))
                if (top > knee && a > 0f) {
                    val ks = Scene.shoulder(top, knee, a) / top
                    ri *= ks; gi *= ks; bi *= ks
                }

                lut.sample(ri, gi, bi, tmp)
                var r = tmp[0]
                var g = tmp[1]
                var b = tmp[2]
                if (t < 1f) {
                    r = ri + (r - ri) * t
                    g = gi + (g - gi) * t
                    b = bi + (b - bi) * t
                }
                px[i] = pack(r, g, b)
            }
        }
    }

    /**
     * [adaptiveColorPass] without the flash: the shoulder's factor then depends only on the
     * brightest channel's 8-bit level, so it comes from a 256-entry table, and the pixels below
     * the knee (most of a picture) take the LUT's table-driven 8-bit lookup. Same result to the
     * last bit: the table holds the very factor the per-pixel formula gives.
     */
    private fun shoulderColorPass(px: IntArray, w: Int, y0: Int, y1: Int, look: Look, s: Scene) {
        val t = look.intensity
        val lut = s.gradeLut ?: look.preset.grade
        val tmp = FloatArray(3)
        val knee = s.knee
        val a = s.shoulder
        val factor = FloatArray(256) { level ->
            val top = level * INV255
            if (top > knee) Scene.shoulder(top, knee, a) / top else 1f
        }
        for (i in y0 * w until y1 * w) {
            val c = px[i]
            val r8 = (c shr 16) and 0xff
            val g8 = (c shr 8) and 0xff
            val b8 = c and 0xff
            var ri = r8 * INV255
            var gi = g8 * INV255
            var bi = b8 * INV255
            val k = factor[max(r8, max(g8, b8))]
            if (k == 1f) {
                lut.sample8(r8, g8, b8, tmp)
            } else {
                ri *= k; gi *= k; bi *= k
                lut.sample(ri, gi, bi, tmp)
            }
            var r = tmp[0]
            var g = tmp[1]
            var b = tmp[2]
            if (t < 1f) {
                r = ri + (r - ri) * t
                g = gi + (g - gi) * t
                b = bi + (b - bi) * t
            }
            px[i] = pack(r, g, b)
        }
    }

    private fun finishPass(
        px: IntArray, w: Int, h: Int, y0: Int, y1: Int,
        f: Finish, glow: Bloom.Map?, halation: Bloom.Map?, seed: Int,
    ) {
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val invCx = 1f / max(cx, 1f)
        val invCy = 1f / max(cy, 1f)
        val vig = f.vignette
        val bloom = f.bloom
        val bloomR = bloom * f.bloomTint[0]
        val bloomG = bloom * f.bloomTint[1]
        val bloomB = bloom * f.bloomTint[2]
        val hal = f.halation
        val grain = f.grain
        val even = f.grainEven
        val chroma = f.chroma
        // grain clumps bigger than a pixel: smooth value noise on a lattice of that size
        val clumped = f.grainCell > CLUMP_MIN
        val invCell = 1f / f.grainCell
        // colour noise: soft blotches of their own size, or per-pixel when they'd be under a pixel
        val blotchy = f.chromaCell > CLUMP_MIN
        val invChromaCell = 1f / f.chromaCell
        val gs = FloatArray(3)
        val hs = FloatArray(3)
        val grainNoise = NoiseRow(seed)
        val chromaR = NoiseRow(seed + CHROMA_SEED_R)
        val chromaB = NoiseRow(seed + CHROMA_SEED_B)

        for (y in y0 until y1) {
            var rng = (seed * -0x61c88647) xor ((y + 1) * -0x7a143595) or 1
            val ny = (y - cy) * invCy
            val ny2 = ny * ny
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = px[i]
                var r = ((c shr 16) and 0xff) * INV255
                var g = ((c shr 8) and 0xff) * INV255
                var b = (c and 0xff) * INV255

                if (glow != null) {
                    glow.sample(x, y, gs)
                    r = 1f - (1f - r) * (1f - gs[0] * bloomR)
                    g = 1f - (1f - g) * (1f - gs[1] * bloomG)
                    b = 1f - (1f - b) * (1f - gs[2] * bloomB)
                }
                if (halation != null && hal > 0f) {
                    halation.sample(x, y, hs)
                    // Subtle warm-neutral Xenon CCD halation added gently on extreme highlights only.
                    r = (r + hs[0] * hal * 1.06f).coerceAtMost(1f)
                    g = (g + hs[1] * hal * 0.96f).coerceAtMost(1f)
                    b = (b + hs[2] * hal * 0.90f).coerceAtMost(1f)
                }

                if (vig > 0f) {
                    val nx = (x - cx) * invCx
                    val d2 = (nx * nx + ny2) * 0.5f
                    val fv = 1f - vig * d2 * (0.4f + 0.6f * d2)
                    r *= fv; g *= fv; b *= fv
                }

                if (grain > 0f) {
                    val v = if (clumped) {
                        grainNoise.at(x * invCell, y * invCell) * CLUMP_GAIN
                    } else {
                        rng = xorshift(rng); val u1 = (rng ushr 8) * INV_2_24
                        rng = xorshift(rng); val u2 = (rng ushr 8) * INV_2_24
                        u1 + u2 - 1f
                    }
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    val shadow = 1f - l
                    // weighted toward the shadows, or (grainEven) the mid-grey weight everywhere
                    val n = v * grain * (0.45f + shadow + (0.5f - shadow) * even)
                    r += n; g += n; b += n
                    if (chroma > 0f) {
                        val u3: Float
                        val u4: Float
                        if (blotchy) {
                            // two independent fields (other seeds), same spread as the per-pixel draw
                            val cx2 = x * invChromaCell
                            val cy2 = y * invChromaCell
                            u3 = chromaR.at(cx2, cy2) * CHROMA_BLOTCH_GAIN
                            u4 = chromaB.at(cx2, cy2) * CHROMA_BLOTCH_GAIN
                        } else {
                            rng = xorshift(rng); u3 = (rng ushr 8) * INV_2_24 - 0.5f
                            rng = xorshift(rng); u4 = (rng ushr 8) * INV_2_24 - 0.5f
                        }
                        val k = chroma * shadow * shadow
                        r += u3 * k
                        b += u4 * k
                        g -= (u3 + u4) * k * 0.4f
                    }
                }
                px[i] = pack(r, g, b)
            }
        }
    }

    private const val INV_2_24 = 1f / 16777216f
    private const val HALATION_THRESHOLD = 0.89f
    private const val HALATION_STRENGTH = 0.11f

    /** Grain cells below this many pixels stay per-pixel noise. */
    private const val CLUMP_MIN = 1.2f

    /** Interpolating the lattice lowers the noise's spread; this brings it back to the per-pixel level. */
    private const val CLUMP_GAIN = 1.35f

    /**
     * Value noise is triangular in -1..1 (σ ≈ 0.41 before interpolation); the per-pixel colour
     * draw is uniform in -0.5..0.5 (σ ≈ 0.29). This brings the blotches to the same spread.
     */
    private const val CHROMA_BLOTCH_GAIN = CLUMP_GAIN * 0.29f / 0.41f

    /** Seed offsets of the two colour-noise fields (the GPU uses its own, same idea). */
    private const val CHROMA_SEED_R = 0x3c6ef372
    private const val CHROMA_SEED_B = 0x5be0cd19

    /**
     * Smooth value noise at (x, y) in lattice units: each lattice point holds a triangular random
     * value in -1..1 (like the per-pixel grain), blended with smoothstep weights. The GPU
     * viewfinder computes the same kind of noise (not the same pattern) for its grain.
     */
    internal fun valueNoise(x: Float, y: Float, seed: Int): Float {
        val ix = x.toInt(); val iy = y.toInt()
        var tx = x - ix; var ty = y - iy
        tx = tx * tx * (3f - 2f * tx)
        ty = ty * ty * (3f - 2f * ty)
        val a = lattice(ix, iy, seed); val b = lattice(ix + 1, iy, seed)
        val c = lattice(ix, iy + 1, seed); val d = lattice(ix + 1, iy + 1, seed)
        val top = a + (b - a) * tx
        val bottom = c + (d - c) * tx
        return top + (bottom - top) * ty
    }

    /**
     * [valueNoise] for a pass that walks rows left to right: a lattice cell spans several pixels,
     * so its four corner values are kept while x stays in it, and two are reused when it moves
     * one cell on. Same values as [valueNoise], for a fraction of the hashing. One per thread.
     */
    private class NoiseRow(private val seed: Int) {
        private var cx = Int.MIN_VALUE
        private var cy = Int.MIN_VALUE
        private var a = 0f; private var b = 0f; private var c = 0f; private var d = 0f

        fun at(x: Float, y: Float): Float {
            val ix = x.toInt(); val iy = y.toInt()
            if (ix != cx || iy != cy) {
                if (iy == cy && ix == cx + 1) {
                    a = b; c = d
                } else {
                    a = lattice(ix, iy, seed); c = lattice(ix, iy + 1, seed)
                }
                b = lattice(ix + 1, iy, seed); d = lattice(ix + 1, iy + 1, seed)
                cx = ix; cy = iy
            }
            var tx = x - ix; var ty = y - iy
            tx = tx * tx * (3f - 2f * tx)
            ty = ty * ty * (3f - 2f * ty)
            val top = a + (b - a) * tx
            val bottom = c + (d - c) * tx
            return top + (bottom - top) * ty
        }
    }

    private fun lattice(x: Int, y: Int, seed: Int): Float {
        var hsh = x * 0x27d4eb2d xor (y * 0x165667b1) xor (seed * -0x61c88647)
        hsh = (hsh xor (hsh ushr 15)) * 0x2c1b3c6d
        hsh = (hsh xor (hsh ushr 12)) * 0x297a2d39
        hsh = hsh xor (hsh ushr 15)
        val u1 = (hsh ushr 20) * (1f / 4096f)
        val u2 = ((hsh ushr 8) and 0xfff) * (1f / 4096f)
        return u1 + u2 - 1f
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun xorshift(s: Int): Int {
        var x = s
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        return x
    }

    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pack(r: Float, g: Float, b: Float): Int {
        val ri = clamp255(r)
        val gi = clamp255(g)
        val bi = clamp255(b)
        return (0xff shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    @Suppress("NOTHING_TO_INLINE")
    internal inline fun clamp255(v: Float): Int {
        val i = (v * 255f + 0.5f).toInt()
        return if (i < 0) 0 else if (i > 255) 255 else i
    }

    /**
     * Rotates (clockwise, multiples of 90) and optionally mirrors horizontally after rotation.
     * Returns the new width; the new height is `size / width`.
     */
    fun rotate(src: IntArray, w: Int, h: Int, degrees: Int, mirror: Boolean, dst: IntArray): Int {
        val deg = ((degrees % 360) + 360) % 360
        val dw = if (deg == 90 || deg == 270) h else w
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var dx: Int
                val dy: Int
                when (deg) {
                    90 -> { dx = h - 1 - y; dy = x }
                    180 -> { dx = w - 1 - x; dy = h - 1 - y }
                    270 -> { dx = y; dy = w - 1 - x }
                    else -> { dx = x; dy = y }
                }
                if (mirror) dx = dw - 1 - dx
                dst[dy * dw + dx] = src[row + x]
            }
        }
        return dw
    }

    /** Unsharp mask (k > 0) or soft-focus blend (k < 0) using a separable box blur. */
    internal object Softness {
        /** Reused per thread for preview-sized frames, so the live viewfinder doesn't churn the GC. */
        private val scratch = ThreadLocal<IntArray>()
        internal const val SCRATCH_MAX = 1_000_000

        /**
         * [k] is the amount at the centre, [kEdge] at the corners; in between it follows the
         * squared distance from the centre, like the vignette.
         */
        fun apply(
            px: IntArray, w: Int, h: Int, k: Float, radius: Int, parallel: Boolean, kEdge: Float = k,
            /** A buffer of at least w × h pixels to use; null = the per-thread scratch. */
            work: IntArray? = null,
            /** Share of the sharpening (k > 0) taken off skin-coloured pixels, 0..1. */
            skinGuard: Float = 0f,
            /** Limits [skinGuard] to the person, when known. */
            mask: SubjectMask? = null,
        ) {
            val tmp = work ?: scratchFor(w * h)
            forRows(h, parallel) { y0, y1 -> blurRows(px, tmp, w, radius, y0, y1) }
            forRows(h, parallel) { y0, y1 -> blurColsAndMix(tmp, px, w, h, radius, k, kEdge, y0, y1, skinGuard, mask) }
        }

        /** A buffer of at least [n] pixels: reused per thread for preview-sized frames. */
        internal fun scratchFor(n: Int): IntArray = if (n <= SCRATCH_MAX) {
            scratch.get()?.takeIf { it.size >= n } ?: IntArray(n).also { scratch.set(it) }
        } else {
            IntArray(n)
        }

        private fun blurRows(src: IntArray, dst: IntArray, w: Int, r: Int, y0: Int, y1: Int) {
            val div = 2 * r + 1
            for (y in y0 until y1) {
                val row = y * w
                var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val c = src[row + k.coerceIn(0, w - 1)]
                    sr += (c shr 16) and 0xff; sg += (c shr 8) and 0xff; sb += c and 0xff
                }
                for (x in 0 until w) {
                    dst[row + x] = (0xff shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val cin = src[row + min(x + r + 1, w - 1)]
                    val cout = src[row + max(x - r, 0)]
                    sr += ((cin shr 16) and 0xff) - ((cout shr 16) and 0xff)
                    sg += ((cin shr 8) and 0xff) - ((cout shr 8) and 0xff)
                    sb += (cin and 0xff) - (cout and 0xff)
                }
            }
        }

        /**
         * Vertical blur of [blur] fused with the final mix into [px] (no extra buffer), for rows
         * [y0] until [y1]. It walks the picture row by row with one running sum per column, so
         * memory is read in order: walking it column by column jumps a whole row per step and
         * misses the cache on every pixel of a full-size photo.
         */
        private fun blurColsAndMix(
            blur: IntArray, px: IntArray, w: Int, h: Int, r: Int, kc: Float, ke: Float, y0: Int, y1: Int,
            guard: Float, mask: SubjectMask?,
        ) {
            val inv = 1f / (2 * r + 1)
            val cx = (w - 1) * 0.5f
            val cy = (h - 1) * 0.5f
            val invCx = 1f / max(cx, 1f)
            val invCy = 1f / max(cy, 1f)
            val dk = (ke - kc) * 0.5f
            // per column: the amount's horizontal part, and the running r/g/b sums of the window
            val kx = FloatArray(w) { x -> val nx = (x - cx) * invCx; kc + dk * nx * nx }
            val sum = IntArray(w * 3)
            for (kk in -r..r) addRow(blur, sum, w, (y0 + kk).coerceIn(0, h - 1), 1)
            for (y in y0 until y1) {
                val ny = (y - cy) * invCy
                val ky = dk * ny * ny
                val row = y * w
                val v = (y + 0.5f) / h
                for (x in 0 until w) {
                    var k = kx[x] + ky
                    val i = row + x
                    val o = px[i]
                    val oRed = (o shr 16) and 0xff
                    val oGreen = (o shr 8) and 0xff
                    val oBlue = o and 0xff
                    if (guard > 0f && k > 0f) {
                        var s = Scene.skin(oRed * INV255, oGreen * INV255, oBlue * INV255)
                        if (mask != null) {
                            val m = mask.sample((x + 0.5f) / w, v)
                            s *= m
                            // Spare dark shadowed subject areas (e.g. backlit faces) from sharpening
                            // JPEG compression blocks before ShadowDenoise lifts them.
                            val luma = (0.299f * oRed + 0.587f * oGreen + 0.114f * oBlue) * INV255
                            val darkPerson = m * (1f - Scene.smoothstep(0.24f, 0.42f, luma))
                            s = max(s, darkPerson * 0.85f)
                        }
                        k *= 1f - guard * s
                    }
                    val j = x * 3
                    val nr = oRed + k * (oRed - sum[j] * inv)
                    val ng = oGreen + k * (oGreen - sum[j + 1] * inv)
                    val nb = oBlue + k * (oBlue - sum[j + 2] * inv)
                    px[i] = (0xff shl 24) or (clampByte(nr) shl 16) or (clampByte(ng) shl 8) or clampByte(nb)
                }
                // slide the window down one row
                addRow(blur, sum, w, min(y + r + 1, h - 1), 1)
                addRow(blur, sum, w, max(y - r, 0), -1)
            }
        }

        /** Adds ([sign] 1) or removes (-1) row [y] of [src] to the per-column r/g/b [sum]s. */
        private fun addRow(src: IntArray, sum: IntArray, w: Int, y: Int, sign: Int) {
            val row = y * w
            for (x in 0 until w) {
                val c = src[row + x]
                val j = x * 3
                sum[j] += sign * ((c shr 16) and 0xff)
                sum[j + 1] += sign * ((c shr 8) and 0xff)
                sum[j + 2] += sign * (c and 0xff)
            }
        }

        @Suppress("NOTHING_TO_INLINE")
        private inline fun clampByte(v: Float): Int {
            val i = (v + 0.5f).toInt()
            return if (i < 0) 0 else if (i > 255) 255 else i
        }
    }

    /**
     * Lateral chromatic aberration of a cheap zoom lens: red and blue are imaged a little larger
     * than green (blue the most), so a bright edge toward the corners gets a purple fringe on its
     * outer side. Done by resampling red and blue from a slightly smaller radius.
     */
    internal object Aberration {
        /** [work] is a buffer of at least w × h pixels to use; null = the per-thread scratch. */
        fun apply(px: IntArray, w: Int, h: Int, s: Float, parallel: Boolean, work: IntArray? = null) {
            val n = w * h
            val src = work ?: Softness.scratchFor(n)
            System.arraycopy(px, 0, src, 0, n)
            val cx = (w - 1) * 0.5f
            val cy = (h - 1) * 0.5f
            val sr = 1f - 0.5f * s
            val sb = 1f - s
            forRows(h, parallel) { y0, y1 ->
                for (y in y0 until y1) {
                    val dy = y - cy
                    val row = y * w
                    // the rows red and blue are read from are the same along the whole row
                    val redY = (cy + dy * sr).coerceIn(0f, h - 1f)
                    val redY0 = redY.toInt()
                    val redTop = redY0 * w
                    val redBottom = min(redY0 + 1, h - 1) * w
                    val redTy = redY - redY0
                    val blueY = (cy + dy * sb).coerceIn(0f, h - 1f)
                    val blueY0 = blueY.toInt()
                    val blueTop = blueY0 * w
                    val blueBottom = min(blueY0 + 1, h - 1) * w
                    val blueTy = blueY - blueY0
                    for (x in 0 until w) {
                        val dx = x - cx
                        val red = channel(src, w, redTop, redBottom, redTy, cx + dx * sr, 16)
                        val blue = channel(src, w, blueTop, blueBottom, blueTy, cx + dx * sb, 0)
                        px[row + x] = (src[row + x] and -0xff0100) or (red shl 16) or blue
                    }
                }
            }
        }

        /**
         * Bilinear sample of one 8-bit channel (at bit [shift]) at column [fx] (clamped to the
         * image), between the rows starting at [top] and [bottom], [ty] of the way down.
         */
        @Suppress("NOTHING_TO_INLINE")
        private inline fun channel(src: IntArray, w: Int, top: Int, bottom: Int, ty: Float, fx: Float, shift: Int): Int {
            val x = fx.coerceIn(0f, w - 1f)
            val x0 = x.toInt()
            val x1 = min(x0 + 1, w - 1)
            val tx = x - x0
            val a = (src[top + x0] shr shift) and 0xff
            val b = (src[top + x1] shr shift) and 0xff
            val c = (src[bottom + x0] shr shift) and 0xff
            val d = (src[bottom + x1] shr shift) and 0xff
            val upper = a + (b - a) * tx
            val lower = c + (d - c) * tx
            return (upper + (lower - upper) * ty + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    /** Glow map: thresholded highlights, downscaled and blurred, sampled back with bilinear filtering. */
    /**
     * Halo-free luminance-only local contrast (Clarity + fine micro-detail) applied strictly to
     * flash-lit subject pixels ([Presets.FLASH_PLUS]).
     *
     * Lifting shadowed clothing and skin reduces perceived local contrast; restoring mid-frequency
     * folds/weave (`rMid`) and subtle fine texture (`rFine`, spared on smooth skin) brings back
     * the signature crisp bite of direct Xenon flash without silhouette halos or colour shifts.
     */
    /**
     * Fast edge-preserving linear base luminance map (self-guided filter on a ~4× downsampled grid)
     * for Base-Detail Adaptive Fill-Flash. Flattens subtle fabric folds (~15% contrast) so bright
     * lit and folded pixels share the same moderate gain, while keeping sharp boundaries (e.g.
     * dark skin against white shorts) crisp without halos.
     */
    internal object BaseLuma {
        class Map(
            private val sw: Int, private val sh: Int,
            private val scaleX: Float, private val scaleY: Float,
            private val data: FloatArray,
        ) {
            fun sample(x: Int, y: Int): Float {
                val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, sw - 1f)
                val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, sh - 1f)
                val x0 = fx.toInt(); val y0 = fy.toInt()
                val x1 = min(x0 + 1, sw - 1); val y1 = min(y0 + 1, sh - 1)
                val tx = fx - x0; val ty = fy - y0
                val top = data[y0 * sw + x0] + (data[y0 * sw + x1] - data[y0 * sw + x0]) * tx
                val bot = data[y1 * sw + x0] + (data[y1 * sw + x1] - data[y1 * sw + x0]) * tx
                return top + (bot - top) * ty
            }
        }

        fun build(px: IntArray, w: Int, h: Int, mask: ByteArray? = null): Map {
            val ds = max(1, min(w, h) / 200)
            val sw = max(8, (w + ds - 1) / ds)
            val sh = max(8, (h + ds - 1) / ds)
            val n = sw * sh
            val src = FloatArray(n)
            val wt = FloatArray(n)
            val inv255 = 1f / 255f
            for (sy in 0 until sh) {
                val y0 = sy * ds; val y1 = min(y0 + ds, h)
                for (sx in 0 until sw) {
                    val x0 = sx * ds; val x1 = min(x0 + ds, w)
                    var acc = 0f; var wAcc = 0f; var cnt = 0
                    for (yy in y0 until y1) {
                        val row = yy * w
                        for (xx in x0 until x1) {
                            val idx = row + xx
                            val c = px[idx]
                            val m = max((c shr 16) and 0xff, max((c shr 8) and 0xff, c and 0xff))
                            val lv = Scene.toLinear8(m)
                            val mw = if (mask != null) (mask[idx].toInt() and 0xff) * inv255 else 1f
                            acc += lv * mw
                            wAcc += mw
                            cnt++
                        }
                    }
                    val i = sy * sw + sx
                    if (wAcc > 0.01f) {
                        src[i] = acc / wAcc
                        wt[i] = (wAcc / max(1, cnt)).coerceIn(0f, 1f)
                    } else {
                        val c = px[(y0 * w + x0)]
                        val m = max((c shr 16) and 0xff, max((c shr 8) and 0xff, c and 0xff))
                        src[i] = Scene.toLinear8(m)
                        wt[i] = 0f
                    }
                }
            }
            // Normalized mask-weighted self-guided filter: bright sky & dark bushes outside the
            // mask never contaminate the subject's illumination base, while sharp material edges
            // (dark hair vs skin, skin vs white shirt) stay crisp without halos.
            val r = max(4, min(sw, sh) / 14)
            val eps = 0.028f
            val tmp = FloatArray(n)
            val wSrc = FloatArray(n) { src[it] * wt[it] }
            val wSrc2 = FloatArray(n) { src[it] * src[it] * wt[it] }
            val hasMask = mask != null
            val meanW = if (hasMask) boxMean1(wt, sw, sh, r, tmp) else FloatArray(n) { 1f }
            val meanI = boxMean1(wSrc, sw, sh, r, tmp)
            val meanII = boxMean1(wSrc2, sw, sh, r, tmp)
            val a = FloatArray(n)
            val b = FloatArray(n)
            for (i in 0 until n) {
                val ww = meanW[i]
                if (ww > 0.02f) {
                    val mi = meanI[i] / ww
                    val mii = meanII[i] / ww
                    val v = max(0f, mii - mi * mi)
                    val ai = v / (v + eps)
                    a[i] = ai
                    b[i] = mi * (1f - ai)
                } else {
                    a[i] = 1f
                    b[i] = 0f
                }
            }
            val meanA = boxMean1(a, sw, sh, r, tmp)
            val meanB = boxMean1(b, sw, sh, r, tmp)
            val out = FloatArray(n)
            for (i in 0 until n) out[i] = (meanA[i] * src[i] + meanB[i]).coerceIn(0f, 1f)
            return Map(sw, sh, sw.toFloat() / w, sh.toFloat() / h, out)
        }

        private fun boxMean1(src: FloatArray, w: Int, h: Int, r: Int, tmp: FloatArray): FloatArray {
            val out = FloatArray(w * h)
            val inv = 1f / (2 * r + 1)
            for (y in 0 until h) {
                val row = y * w
                var acc = 0f
                for (k in -r..r) acc += src[row + k.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    tmp[row + x] = acc * inv
                    acc += src[row + min(x + r + 1, w - 1)] - src[row + max(x - r, 0)]
                }
            }
            for (x in 0 until w) {
                var acc = 0f
                for (k in -r..r) acc += tmp[k.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    out[y * w + x] = acc * inv
                    acc += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
                }
            }
            return out
        }
    }

    internal object FlashClarity {
        fun apply(px: IntArray, w: Int, h: Int, s: Scene, guidedTight: ByteArray?, parallel: Boolean) {
            // Crisp compact-camera direct-flash micro-contrast (hair, hat weave, jewelry, straps)
            // while strongly sparing smooth skin so cheeks never look blotchy.
            val strength = Scene.smoothstep(1.6f, 3.8f, s.relightSubj) * s.relight
            if (strength <= 0.01f) return
            val kMid = 0.10f * strength
            val kFine = 0.06f * strength
            val n = w * h
            val luma = FloatArray(n)
            forRows(h, parallel) { y0, y1 ->
                for (i in y0 * w until y1 * w) {
                    val c = px[i]
                    luma[i] = (0.299f * ((c shr 16) and 0xff) + 0.587f * ((c shr 8) and 0xff) + 0.114f * (c and 0xff)) * INV255
                }
            }
            val tmp = FloatArray(n)
            val rMid = max(4, min(w, h) / 110)
            val rFine = max(1, min(w, h) / 600)
            val yMid = boxMean(luma, w, h, rMid, tmp)
            val yFine = boxMean(luma, w, h, rFine, tmp)

            val longSide = max(w, h).toFloat()
            val invLong = 1f / longSide
            val sx = s.subjectX * w * invLong
            val sy = s.subjectY * h * invLong
            val mask = s.mask

            forRows(h, parallel) { y0, y1 ->
                for (y in y0 until y1) {
                    val row = y * w
                    val py = (y + 0.5f) * invLong
                    val v = (y + 0.5f) / h
                    for (x in 0 until w) {
                        val i = row + x
                        val wSubj = when {
                            guidedTight != null -> (guidedTight[i].toInt() and 0xff) * INV255
                            mask != null -> mask.sample((x + 0.5f) / w, v)
                            else -> Scene.relightBell((x + 0.5f) * invLong, py, sx, sy, s.subjectR)
                        }
                        if (wSubj <= 0.05f) continue
                        val yc = luma[i]
                        if (yc <= 0.015f) continue
                        val c = px[i]
                        val r = ((c shr 16) and 0xff) * INV255
                        val g = ((c shr 8) and 0xff) * INV255
                        val b = (c and 0xff) * INV255

                        val dMid = (yc - yMid[i]).coerceIn(-0.08f, 0.08f)
                        val dFine = (yc - yFine[i]).coerceIn(-0.06f, 0.06f)
                        val edgeSafe = 1f - Scene.smoothstep(0.05f, 0.14f, abs(dMid))
                        val skin = Scene.skin(r, g, b)
                        val fineSafe = 1f - 0.96f * skin
                        val midSafe = 1f - 0.72f * skin
                        val hlSafe = 1f - 0.45f * Scene.smoothstep(0.84f, 0.99f, yc)
                        val boost = (dMid * kMid * edgeSafe * midSafe + dFine * kFine * fineSafe) * wSubj * hlSafe
                        val scale = ((yc + boost) / yc).coerceIn(0.93f, 1.14f)
                        px[i] = pack(r * scale, g * scale, b * scale)
                    }
                }
            }
        }

        private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int, tmp: FloatArray): FloatArray {
            val out = FloatArray(w * h)
            val inv = 1f / (2 * r + 1)
            for (y in 0 until h) {
                val base = y * w
                var acc = 0f
                for (k in -r..r) acc += src[base + k.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    tmp[base + x] = acc * inv
                    acc += src[base + min(x + r + 1, w - 1)] - src[base + max(x - r, 0)]
                }
            }
            for (x in 0 until w) {
                var acc = 0f
                for (k in -r..r) acc += tmp[k.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    out[y * w + x] = acc * inv
                    acc += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
                }
            }
            return out
        }
    }

    internal object Bloom {
        class Map(private val sw: Int, private val sh: Int, private val scaleX: Float, private val scaleY: Float, private val data: FloatArray) {
            /** Writes the glow colour at (x, y) into out[0..2]. Thread-safe: no shared state. */
            fun sample(x: Int, y: Int, out: FloatArray) {
                val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, sw - 1f)
                val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, sh - 1f)
                val x0 = fx.toInt(); val y0 = fy.toInt()
                val x1 = min(x0 + 1, sw - 1); val y1 = min(y0 + 1, sh - 1)
                val tx = fx - x0; val ty = fy - y0
                val i00 = (y0 * sw + x0) * 3; val i10 = (y0 * sw + x1) * 3
                val i01 = (y1 * sw + x0) * 3; val i11 = (y1 * sw + x1) * 3
                val w00 = (1 - tx) * (1 - ty); val w10 = tx * (1 - ty)
                val w01 = (1 - tx) * ty; val w11 = tx * ty
                out[0] = data[i00] * w00 + data[i10] * w10 + data[i01] * w01 + data[i11] * w11
                out[1] = data[i00 + 1] * w00 + data[i10 + 1] * w10 + data[i01 + 1] * w01 + data[i11 + 1] * w11
                out[2] = data[i00 + 2] * w00 + data[i10 + 2] * w10 + data[i01 + 2] * w01 + data[i11 + 2] * w11
            }
        }

        /** [parallel] splits the downsampling (one read of every pixel) over all cores. */
        fun build(
            px: IntArray,
            w: Int,
            h: Int,
            threshold: Float,
            parallel: Boolean = false,
            smallSide: Int = BLOOM_SMALL_SIDE,
            blurDiv: Int = 24,
        ): Map {
            val ds = max(1, min(w, h) / smallSide)
            val sw = max(1, w / ds)
            val sh = max(1, h / ds)
            val data = FloatArray(sw * sh * 3)
            val norm = 1f / (ds * ds * 255f)
            val invRange = 1f / (1f - threshold)
            // Each band of output rows reads its own input rows and writes its own data: no sharing.
            forRows(sh, parallel) { sy0, sy1 ->
                for (sy in sy0 until sy1) {
                    for (sx in 0 until sw) {
                        var ar = 0; var ag = 0; var ab = 0
                        for (yy in sy * ds until sy * ds + ds) {
                            val row = yy * w
                            for (xx in sx * ds until sx * ds + ds) {
                                val c = px[row + xx]
                                ar += (c shr 16) and 0xff; ag += (c shr 8) and 0xff; ab += c and 0xff
                            }
                        }
                        val r = ar * norm; val g = ag * norm; val b = ab * norm
                        val l = 0.299f * r + 0.587f * g + 0.114f * b
                        val k = ((l - threshold) * invRange).coerceIn(0f, 1f)
                        val o = (sy * sw + sx) * 3
                        data[o] = r * k; data[o + 1] = g * k; data[o + 2] = b * k
                    }
                }
            }
            val radius = max(2, min(sw, sh) / blurDiv)
            repeat(3) { boxBlur(data, sw, sh, radius) }
            return Map(sw, sh, sw.toFloat() / w, sh.toFloat() / h, data)
        }

        private fun boxBlur(d: FloatArray, w: Int, h: Int, r: Int) {
            val tmp = FloatArray(max(w, h) * 3)
            val div = 1f / (2 * r + 1)
            for (y in 0 until h) {
                for (c in 0 until 3) {
                    var acc = 0f
                    for (k in -r..r) acc += d[(y * w + k.coerceIn(0, w - 1)) * 3 + c]
                    for (x in 0 until w) {
                        tmp[x * 3 + c] = acc * div
                        acc += d[(y * w + (x + r + 1).coerceAtMost(w - 1)) * 3 + c] -
                            d[(y * w + (x - r).coerceAtLeast(0)) * 3 + c]
                    }
                }
                System.arraycopy(tmp, 0, d, y * w * 3, w * 3)
            }
            for (x in 0 until w) {
                for (c in 0 until 3) {
                    var acc = 0f
                    for (k in -r..r) acc += d[(k.coerceIn(0, h - 1) * w + x) * 3 + c]
                    for (y in 0 until h) {
                        tmp[y * 3 + c] = acc * div
                        acc += d[((y + r + 1).coerceAtMost(h - 1) * w + x) * 3 + c] -
                            d[((y - r).coerceAtLeast(0) * w + x) * 3 + c]
                    }
                }
                for (y in 0 until h) {
                    val o = (y * w + x) * 3
                    d[o] = tmp[y * 3]; d[o + 1] = tmp[y * 3 + 1]; d[o + 2] = tmp[y * 3 + 2]
                }
            }
        }
    }
}
