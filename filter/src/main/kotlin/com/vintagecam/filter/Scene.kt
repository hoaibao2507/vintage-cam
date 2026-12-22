package com.vintagecam.filter

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A soft person mask from a segmentation model: [data] holds 0..1 per cell, row-major. It is
 * stretched over the whole picture whatever its size, so one mask serves both the quick preview
 * and the full photo.
 */
class SubjectMask(val w: Int, val h: Int, val data: FloatArray) {
    init {
        require(w > 0 && h > 0 && data.size >= w * h) { "mask ${w}x$h has ${data.size} values" }
    }

    /** Bilinear value at (u, v), each 0..1 across the picture. */
    fun sample(u: Float, v: Float): Float = bilinear(data, u, v)

    /** The mask blurred over about a sixth of the picture: the glow of light around the subject. */
    private val soft: FloatArray by lazy {
        var a = data.copyOf(w * h)
        val r = max(2, min(w, h) / 6)
        // three box blurs of the whole mask ≈ a gaussian; no tight edge, so no visible outline
        repeat(3) { a = boxBlur(boxBlur(a, w, h, r, horizontal = true), w, h, r, horizontal = false) }
        a
    }

    /** The mask feathered by ~1 % of the short side: smooth edges without a wide sky halo. */
    private val feathered: FloatArray by lazy {
        var a = data.copyOf(w * h)
        val r = max(1, min(w, h) / 96)
        a = boxBlur(boxBlur(a, w, h, r, horizontal = true), w, h, r, horizontal = false)
        a
    }

    /**
     * How much the flash reaches this point, 0..1: the person themselves plus a wide soft halo
     * around them (things next to someone are nearly as close to the camera as they are, and the
     * light fades gradually, not along their outline). This is what the flash's light map follows,
     * instead of the round disc of the viewfinder's stand-in subject.
     */
    fun near(u: Float, v: Float): Float = NEAR_SHARP * sample(u, v) + (1f - NEAR_SHARP) * bilinear(soft, u, v)

    /** Tightly feathered subject coverage, 0..1, for strong flash relighting without a sky halo. */
    fun tight(u: Float, v: Float): Float = Scene.smoothstep(0.12f, 0.88f, bilinear(feathered, u, v))

    private fun bilinear(src: FloatArray, u: Float, v: Float): Float {
        val fx = (u * w - 0.5f).coerceIn(0f, w - 1f)
        val fy = (v * h - 0.5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val tx = fx - x0; val ty = fy - y0
        val a = src[y0 * w + x0]; val b = src[y0 * w + x1]
        val c = src[y1 * w + x0]; val d = src[y1 * w + x1]
        val top = a + (b - a) * tx
        return top + (c + (d - c) * tx - top) * ty
    }

    /** Share of the picture covered by the subject (mean of the mask). */
    val coverage: Float by lazy { (0 until w * h).sumOf { data[it].toDouble() }.toFloat() / (w * h) }

    private companion object {
        /** Share of [near] taken from the mask itself; the rest from its blurred copy. */
        const val NEAR_SHARP = 0.6f

        /** Box blur of radius [r] along one axis, edges clamped (running sum). */
        fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int, horizontal: Boolean): FloatArray {
            val out = FloatArray(w * h)
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            val step = if (horizontal) 1 else w
            val inv = 1f / (2 * r + 1)
            for (line in 0 until lines) {
                val base = if (horizontal) line * w else line
                var acc = 0f
                for (k in -r..r) acc += src[base + k.coerceIn(0, len - 1) * step]
                for (i in 0 until len) {
                    out[base + i * step] = acc * inv
                    acc += src[base + min(i + r + 1, len - 1) * step] - src[base + max(i - r, 0) * step]
                }
            }
            return out
        }
    }
}

/**
 * What the engine adapts to in one picture, worked out by [SceneAnalyzer]. Applied right before the
 * colour LUT, the same way on the CPU ([VintageEngine]) and the GPU (GlViewfinder):
 *
 * 1. light: the simulated on-camera flash ([Preset.flash]), multiplying the picture by a light map:
 *    the subject lifted, the background falling off with its distance from the subject, a soft hot
 *    spot where the flash lands;
 * 2. a highlight shoulder on the brightest channel, fitted to this picture so faces and lit subjects
 *    roll off below the look's clipping point instead of blowing out.
 *
 * And during the optics step, [skinGuard] takes sharpening off skin.
 *
 * The person [mask] only exists for saved photos (a segmentation model runs on the capture). The
 * viewfinder and pictures without a person use a centred subject instead; the formulas are the same.
 */
class Scene(
    /** Start of the highlight shoulder, as a level of the brightest channel; 1 = no shoulder. */
    val knee: Float = 1f,
    /** Strength `a` of the shoulder `knee + d / (1 + a·d)`, d = level − knee; 0 = none. */
    val shoulder: Float = 0f,
    /** Share of the sharpening taken off skin, 0..1. */
    val skinGuard: Float = 0f,
    /** Flash light strength actually used, 0..1 (0 when the real flash fired). */
    val flash: Float = 0f,
    /** Subject centre, 0..1 across the picture's width and height. */
    val subjectX: Float = 0.5f,
    val subjectY: Float = 0.5f,
    /** Subject radius, in units of the picture's long side. */
    val subjectR: Float = FALLBACK_RADIUS,
    /** Person mask; null = the centred subject (viewfinder, no person found). */
    val mask: SubjectMask? = null,
    /**
     * The bright level the shoulder was fitted to (brightest channel after the light, 0..~3.5).
     * Kept so the viewfinder can ease it from frame to frame instead of jumping.
     */
    val top: Float = 0f,
    /** Relight flash strength, 0..1 (0 = off; > 0 uses linear-light relighting instead of [flash]). */
    val relight: Float = 0f,
    /** Linear-light multiplier on the subject at full strength. */
    val relightSubj: Float = 1f,
    /** Linear-light multiplier on the far background at full strength. */
    val relightBg: Float = 1f,
    /** Extra linear-light hot-spot gain at the flash centre. */
    val relightHot: Float = 0f,
    /** Linear-light veil floor subtracted from lifted subject shadows. */
    val relightVeil: Float = 0f,
    /** Linear-space highlight rolloff on heavily lifted subject pixels (preserves shirts/clothes). */
    val relightRoll: Float = 0f,
    /** When no person mask exists, suppresses relight on bright sky/highlights (0..1). */
    val relightSkyGuard: Float = 0f,
    /** Outdoor daylight sky transition blend for masked photos (prevents sharp sky cutout halos). */
    val relightSkyBlend: Float = 0f,
    /** Adaptive face/shadow-skin brightness lift, 0..~1.35 (0 = off). */
    val skinLift: Float = 0f,
    /** Radiant, anti-sallow skin tone balancing, 0..1 (0 = off). */
    val skinFresh: Float = 0f,
    /** Refined 3D inverse-depth map (`1` = closest, `0` = farthest), if available. */
    val depth: DepthMap? = null,
    /** Subject's median inverse depth (0..1) for 3D flash distance falloff. */
    val subjectZ: Float = 0.5f,
    /** Normalized unit vector pointing from subject toward the brightest ambient key light. */
    val lightDirX: Float = 0f,
    val lightDirY: Float = 0f,
    /** Asymmetry/strength of directional ambient key light (0 = even/frontal, 1 = strong side light). */
    val lightAsym: Float = 0f,
    /** Ambient-matched fill-flash colour multipliers (R, G, B), kept close to 1.0. */
    val tintR: Float = 1f,
    val tintG: Float = 1f,
    val tintB: Float = 1f,
    /** 0 = outdoor shadow-only fill, 1 = dark night/indoor full Xenon rescue. */
    val nightAmt: Float = 0f,
    /** Linear-light Xenon flash irradiance injected onto the subject (intrinsic additive model). */
    val relightFlashIrr: Float = 0f,
    /** Share of existing ambient illumination kept on the subject (0.32..0.58; suppresses harsh side-sun). */
    val relightAmbKeep: Float = 1f,
    /** Scene-adaptive 3D LUT override (null = use [Preset.grade]). */
    val gradeLut: Lut3D? = null,
    /**
     * Skin fill-flash, multiplicative part `m` of the skin's new illumination `m·I + c·ρ`
     * (linear light; 1 = none). See [relightPixel].
     */
    val skinFillM: Float = 1f,
    /**
     * Skin fill-flash, additive irradiance `c` (linear max-channel units, 0 = off). Added equally
     * to lit and shadowed skin, like a real on-camera flash: it compresses the lit/shadow ratio
     * instead of multiplying it, so shaded skin opens up and the complexion evens out.
     */
    val skinFillC: Float = 0f,
    /** Reflectance colour of the lit skin as G/R and B/R, so fill light carries the skin's own colour. */
    val skinChromaG: Float = 0.80f,
    val skinChromaB: Float = 0.65f,
) {
    /** Whether the colour step needs the per-pixel light, skin enhancement or shoulder at all. */
    val adaptsColour: Boolean get() = flash > 0f || relight > 0f || shoulder > 0f || skinLift > 0f || skinFresh > 0f

    companion object {
        val NONE = Scene()

        /** Radius of the centred stand-in subject, in long-side units. */
        const val FALLBACK_RADIUS = 0.26f

        /** Tighter stand-in radius for [FLASH_PLUS] when no person mask is found. */
        const val FALLBACK_RELIGHT_RADIUS = 0.28f

        /** How much brighter the flash makes the subject, at full strength. */
        const val FLASH_LIFT = 0.12f

        /** How much darker the background gets, at full strength and far from the subject. */
        const val FLASH_DROP = 0.38f

        /** Extra light in the middle of the subject, where the flash is aimed. */
        const val FLASH_HOT = 0.05f

        /**
         * Width of the bell the light follows around the subject's centre, in subject radii (the
         * gaussian's sigma). Wide on purpose: a plateau with an edge reads as a spotlight dome.
         */
        const val REACH = 1.5f

        /** Broad vertically-elongated flash falloff width so full standing subjects stay lit. */
        const val RELIGHT_REACH = 1.65f

        /** Directional Xenon flash center beam peak at the aim centre for [FLASH_PLUS]. */
        const val RELIGHT_HOT = 0.16f

        /** Bright, unmistakable direct-flash skin exposure in linear light (~0.65 sRGB). */
        const val TARGET_SUBJ_LIN = 0.38f

        private const val GAMMA = 2.2
        private const val INV_GAMMA = 1.0 / 2.2
        private val LIN_8 = FloatArray(256) { Math.pow(it / 255.0, GAMMA).toFloat() }
        private const val LIN_LUT_N = 4096
        private val LIN_LUT = FloatArray(LIN_LUT_N + 1) { Math.pow(it.toDouble() / LIN_LUT_N, GAMMA).toFloat() }
        private const val SRGB_LUT_N = 4096
        private val SRGB_LUT = FloatArray(SRGB_LUT_N + 1) { Math.pow(it.toDouble() / SRGB_LUT_N, INV_GAMMA).toFloat() }

        fun toLinear8(v8: Int): Float = LIN_8[v8]
        fun toLinear(v: Float): Float {
            if (v <= 0f) return 0f
            if (v <= 1f) {
                val f = v * LIN_LUT_N
                val i = f.toInt()
                if (i >= LIN_LUT_N) return 1f
                return LIN_LUT[i] + (LIN_LUT[i + 1] - LIN_LUT[i]) * (f - i)
            }
            return Math.pow(v.toDouble(), GAMMA).toFloat()
        }
        fun toSrgb(v: Float): Float {
            if (v <= 0f) return 0f
            if (v <= 1f) {
                val f = v * SRGB_LUT_N
                val i = f.toInt()
                if (i >= SRGB_LUT_N) return 1f
                return SRGB_LUT[i] + (SRGB_LUT[i + 1] - SRGB_LUT[i]) * (f - i)
            }
            return Math.pow(v.toDouble(), INV_GAMMA).toFloat()
        }

        /** Vertically-elongated bell around the flash aim point for [FLASH_PLUS], 0..1. */
        fun relightBell(px: Float, py: Float, sx: Float, sy: Float, r: Float): Float {
            val dx = (px - sx) * 0.90f
            val dy = (py - sy) * 0.58f
            val d = sqrt(dx * dx + dy * dy) / (r * RELIGHT_REACH)
            return exp(-0.5f * d * d)
        }

        /**
         * Natural relight subject weight at a point:
         * - With a person mask ([tight] >= 0): strictly hugs the RGB-guided & colour-matted
         *   silhouette with zero halo bleed onto sky, ocean, or foliage behind the subject.
         * - Without a mask ([tight] < 0): uses a broad spread gated away from bright sky so there
         *   is no round spotlight dome floating in the sky.
         * GlViewfinder.FRAGMENT_SHADER `relightAt` computes the unmasked path the same way.
         */
        fun relightWeight(
            bell: Float, lumaIn: Float, tight: Float, near: Float, skyGuard: Float, skyBlend: Float = 0f,
        ): Float {
            if (tight >= 0f) return tight
            val gate = 1f - skyGuard * smoothstep(0.62f, 0.86f, lumaIn)
            return bell * gate
        }

        /**
         * 3D foreground depth gate (`0.04..1.0`) suppressing background ocean/sky inside
         * uncertain concave segmentation pockets (armpits, waist gaps) before guided matting.
         */
        fun depthForegroundGate(depthZ: Float, subjZ: Float): Float {
            if (depthZ < 0f) return 1f
            val r = smoothstep(max(0f, subjZ - 0.24f), max(0.02f, subjZ - 0.05f), depthZ)
            return 0.04f + 0.96f * r
        }

        /**
         * 3D depth-aware relight weight combining [SubjectMask], radial [bell], and [depthZ]
         * relative to [subjZ]. Falls back to [relightWeight] when [depthZ] < 0.
         *
         * Keeps the matted silhouette strictly halo-free (no background sky/ocean glow) while
         * suppressing distant sky/ocean holes (e.g. gaps between raised arms and torso) that
         * coarse segmentation filled in.
         */
        fun relightWeight3D(
            bell: Float, lumaIn: Float, tight: Float, near: Float,
            depthZ: Float, subjZ: Float, skyGuard: Float, skyBlend: Float = 0f,
        ): Float {
            if (depthZ < 0f) return relightWeight(bell, lumaIn, tight, near, skyGuard, skyBlend)
            if (tight >= 0f) {
                val farBg = 1f - smoothstep(max(0f, subjZ - 0.48f), max(0.02f, subjZ - 0.26f), depthZ)
                val brightHole = smoothstep(0.48f, 0.72f, lumaIn) * farBg
                return tight * (1f - 0.90f * brightHole) * (1f - 0.75f * farBg)
            }
            val depthReach = smoothstep(max(0f, subjZ - 0.30f), max(0.02f, subjZ - 0.05f), depthZ)
            val gate = 1f - skyGuard * smoothstep(0.62f, 0.86f, lumaIn)
            return bell * depthReach * gate
        }

        /**
         * Linear-light multiplier for [FLASH_PLUS] with subject weight [w] and radial [bell].
         * Directional beam peaks on the face/aim point and tapers gently toward the outer body;
         * exposure blends in stop (log) space with zero background rings.
         */
        fun relightGain(bell: Float, w: Float, subjGain: Float, bgGain: Float, hotGain: Float): Float {
            val bg = bgGain
            val fg = subjGain * (0.96f + (0.04f + hotGain) * bell)
            return when {
                w <= 0.001f -> bg
                w >= 0.999f -> fg
                else -> bg * Math.pow((fg / bg).toDouble(), w.toDouble()).toFloat()
            }
        }

        /**
         * Applies **Reflectance-Safe Direct Xenon Flash** in linear light, writing sRGB into [out].
         *
         * Driven by smooth low-frequency illumination ([lBase]) so every micro-detail inside a
         * patch (skin pores, hair strands, hat weave, fabric ruffles, printed text) receives the
         * exact same linear gain — preserving 100 % of input sharpness with zero contrast crushing:
         *
         * - **Dark-material protection (`albedoLift`)**: very dark surfaces (black hair, navy gowns,
         *   dark pants) have low physical albedo, so flash never lifts them 5–7× into noisy grey
         *   JPEG blotches; only true pitch-dark night scenes (`nightAmt → 1`) open deep shadows.
         * - **Highlight headroom (`hlTaper`)**: white shirts and sunlit tops taper smoothly toward
         *   a crisp luminous +8..20 % instead of blowing out or turning dull grey (`>= 1.0×`).
         * - **Clean ~5600 K Xenon colour**: neutral-bright flash illumination without red/orange
         *   blotchiness, plus a soft optical specular sheen strictly on smooth facing skin crests.
         */
        fun relightPixel(
            lr0: Float, lg0: Float, lb0: Float,
            gain: Float, veil: Float, tight: Float, roll: Float,
            out: FloatArray,
            spec: Float = 0f,
            lumaIn: Float = 0.25f,
            ndotl: Float = -1f,
            lBase: Float = -1f,
            side: Float = 0f,
            lightAsym: Float = 0f,
            tintR: Float = 1f,
            tintG: Float = 1f,
            tintB: Float = 1f,
            nightAmt: Float = 0f,
            flashIrr: Float = 0f,
            ambKeep: Float = 1f,
            bell: Float = 1f,
            bgGain: Float = 1f,
            fillM: Float = 1f,
            fillC: Float = 0f,
            fillG: Float = 0.80f,
            fillB: Float = 0.65f,
            fillScale: Float = 1f,
        ) {
            val vSub = veil * tight
            val lr = max(lr0 - vSub, 0f)
            val lg = max(lg0 - vSub, 0f)
            val lb = max(lb0 - vSub, 0f)
            val lMax = max(lr, max(lg, lb))

            val useSmoothBase = flashIrr > 0.001f && tight > 0.001f
            val dirMask = if (lightAsym > 0.01f && tight > 0f) {
                val litSide = smoothstep(-0.20f, 0.60f, side)
                1f - 0.10f * lightAsym * litSide
            } else 1f
            val shade = if (ndotl >= 0f) 1f + ((0.97f + 0.06f * ndotl) - 1f) * tight else 1f

            var effInGain: Float
            var flashFrac: Float
            val trueBlack = smoothstep(0.0025f, 0.012f, lMax)
            if (useSmoothBase) {
                // Smooth low-frequency illumination reference (mask-weighted Retinex base).
                val lRef = if (lBase >= 0f) lBase else lMax
                // Cliff-free dark-material guard: true black hair, pupils, and lashes stay silky
                // black via trueBlack, while shaded facial skin (even cool/deeply shadowed) opens
                // cleanly into luminous flash exposure without dark contour bands.
                val srD = toSrgb(lr); val sgD = toSrgb(lg); val sbD = toSrgb(lb)
                val skDark = max(skin(srD, sgD, sbD), skinBroad(srD, sgD, sbD))
                val darkScale = (1f - 0.65f * nightAmt) * (1f - 0.80f * skDark)
                val darkLo = 0.016f * darkScale
                val darkHi = 0.095f * darkScale
                val albedoLift = smoothstep(darkLo, darkHi, lRef) * trueBlack
                // Smooth highlight headroom: bright white blouses & sunlit fabric stay luminous
                // and crisp (>= 1.0×, never darkened grey and never clipped flat).
                val gPeak = max(1f, flashIrr * (0.88f + 0.16f * bell) * dirMask)
                val hlExcess = max(0f, lRef - 0.14f)
                val hlTaper = 1f / (1f + 4.6f * hlExcess * (1f + 0.55f * (gPeak - 1f)))
                val gSubj = ((1.0f + (gPeak - 1.0f) * albedoLift * hlTaper) * shade).coerceIn(1.0f, 7.2f)
                // Blend subject gain with background ambient drop in stop (log) space with soft
                // rim falloff (smoothstep) so curved edges & hair strands blend seamlessly into
                // the scene instead of looking pasted on like a cutout sticker.
                val wSoft = tight * tight * (3f - 2f * tight)
                val rimDrop = 1f - 0.10f * (1f - wSoft) * (1f - nightAmt * 0.6f)
                val gRim = 1.0f + (gSubj - 1.0f) * rimDrop
                val bg = bgGain.coerceAtLeast(0.05f)
                effInGain = when {
                    tight >= 0.999f -> gSubj
                    tight <= 0.001f -> bg
                    else -> bg * Math.pow((gRim / bg).toDouble(), wSoft.toDouble()).toFloat()
                }
                flashFrac = ((gRim - 1.0f) / (gRim + 0.55f)).coerceIn(0f, 1f) * wSoft
            } else {
                val srD = toSrgb(lr); val sgD = toSrgb(lg); val sbD = toSrgb(lb)
                val skDark = max(skin(srD, sgD, sbD), skinBroad(srD, sgD, sbD))
                val darkScale = (1f - 0.65f * nightAmt) * (1f - 0.80f * skDark)
                val darkLo = 0.016f * darkScale
                val darkHi = 0.095f * darkScale
                val albedoLift = smoothstep(darkLo, darkHi, lMax) * trueBlack
                effInGain = if (gain > 1.0f && tight > 0f) {
                    val rawLift = (gain - 1.0f) * albedoLift * dirMask
                    val hlExcess = max(0f, lMax - 0.14f)
                    val hlTaper = 1f / (1f + 4.6f * hlExcess * (1f + 0.55f * rawLift))
                    val sGain = ((1.0f + rawLift * hlTaper) * shade).coerceAtLeast(1f)
                    1.0f + (sGain - 1.0f) * tight
                } else gain
                flashFrac = if (effInGain > 1.0f) {
                    ((effInGain - 1.0f) / (effInGain + 0.55f)).coerceIn(0f, 1f) * tight
                } else 0f
            }

            // Clean Xenon balance scaled by how much light came from the flash — zero red/orange shift.
            val tr = 1f + (tintR - 1f) * flashFrac
            val tg = 1f + (tintG - 1f) * flashFrac
            val tb = 1f + (tintB - 1f) * flashFrac
            var rOut = lr * effInGain * tr
            var gOut = lg * effInGain * tg
            var bOut = lb * effInGain * tb

            // Skin & shaded-subject fill-flash (physical, additive): a frontal Xenon flash adds
            // irradiance across lit and shaded skin alike (`m·I + c·ρ`), compressing the harsh
            // lit/shadow ratio instead of multiplying it. Uses a wide soft `skinBroad` (covers
            // cool hat shadows, pink blush, and deep tan skin) blended smoothly across the whole
            // shaded face/body — zero sharp cliff or mauve cheek blotches.
            if (fillC > 0f && tight > 0.001f) {
                val lRef = if (lBase >= 0f) max(lBase, 1e-4f) else max(lMax, 1e-4f)
                val sr0 = toSrgb(lr); val sg0 = toSrgb(lg); val sb0 = toSrgb(lb)
                val skBroad = skinBroad(sr0, sg0, sb0)
                // Keep true-black hair, pupils, and lashes rich (no milky veil), while letting
                // shaded facial skin open cleanly and evenly with bright Xenon fill.
                val trueBlackF = smoothstep(0.0025f, 0.013f, lMax)
                val darkGuard = trueBlackF * (
                    smoothstep(0.003f, 0.024f, lMax) * skBroad +
                        smoothstep(0.012f, 0.058f, lRef) * (1f - skBroad)
                    )
                // Smoothly taper off on bright highlights (never clips sunlit nose/blouse/shorts).
                val bright = 1f - smoothstep(0.32f, 0.68f, lRef)
                // Protect blue clothing and low-chroma brown/ashy hair from milky white haze;
                // real lit or shaded facial skin has higher R-B chroma (or passes strict skin()).
                val sat0 = max(0f, sr0 - sb0) / max(sr0, 0.01f)
                val skStrict = skin(sr0, sg0, sb0)
                val skChroma = max(skStrict, skBroad * smoothstep(0.14f, 0.26f, sat0))
                val notBlue = 1f - smoothstep(0.04f, 0.14f, sb0 - sr0)
                val wFill = skChroma * notBlue * darkGuard * bright
                if (wFill > 0.001f) {
                    val mEff = 1f + (fillM - 1f) * bright
                    // Gentle detail factor keeps pores/lashes crisp without deepening cheek hollows.
                    val detail = if (lBase >= 0f) (lMax / lRef).coerceIn(0.86f, 1.22f) else 1f
                    // Open shaded contours cleanly (0.58 floor) so faces read luminous and flat-lit
                    // like a real direct Xenon flash instead of dark-sculpted.
                    val veilGuard = smoothstep(0.006f, 0.050f, lRef)
                    val cEff = fillC * fillScale * bright * detail * (0.58f + 0.42f * veilGuard)
                    // Blend fill colour smoothly from neutral Xenon (non-skin) to bright white-blended
                    // skin reflectance ρ so the complexion looks crisp and brightly flash-lit.
                    val gCh = 1f + (fillG - 1f) * skBroad
                    val bCh = 1f + (fillB - 1f) * skBroad
                    var sR = lr * mEff + cEff
                    var sG = lg * mEff + cEff * gCh
                    var sB = lb * mEff + cEff * bCh
                    // Keep saturation clean and luminous (real white Xenon flash never flushes dark orange).
                    val sLum = 0.2126f * sR + 0.7152f * sG + 0.0722f * sB
                    val satKeep = 1f + 0.04f * skBroad * bright * veilGuard
                    sR = max(0f, sLum + (sR - sLum) * satKeep)
                    sG = max(0f, sLum + (sG - sLum) * satKeep)
                    sB = max(0f, sLum + (sB - sLum) * satKeep)
                    val sMax = max(sR, max(sG, sB))
                    val lim = SKIN_GAIN_CAP * max(lMax, 0.004f)
                    if (sMax > lim && sMax > 0f) {
                        val k = lim / sMax
                        sR *= k; sG *= k; sB *= k
                    }
                    val wSkin = wFill * tight * tight * (3f - 2f * tight)
                    rOut += (sR - rOut) * wSkin
                    gOut += (sG - gOut) * wSkin
                    bOut += (sB - bOut) * wSkin
                }
            }

            if (spec > 0.001f && tight > 0.01f) {
                val sp = spec * tight * (0.35f + 0.65f * flashFrac)
                rOut += sp * 1.00f
                gOut += sp * 1.00f
                bOut += sp * 1.01f
            }

            // Single gentle photographic highlight roll-off above 0.84 linear: only kisses extreme
            // specular peaks so white blouses, sunlit tank tops, and skin sheen stay crisp & luminous.
            val topOut = max(rOut, max(gOut, bOut))
            val knee = 0.84f
            if (tight > 0.01f && topOut > knee) {
                val head = 0.990f - knee
                val d = topOut - knee
                val rolled = knee + (d * head) / (d + head)
                val targetTop = topOut + (rolled - topOut) * tight
                val kR = targetTop / topOut
                rOut *= kR; gOut *= kR; bOut *= kR
            }
            var outR = toSrgb(rOut)
            var outG = toSrgb(gOut)
            var outB = toSrgb(bOut)
            // Softly suppress unnatural blue-violet sky-bounce cast on relit skin (where B climbs
            // above 0.90*G, turning subtle cheek sky reflections into bright lavender smudges).
            // Blue/cyan clothing (r < b), white shirts (g/r >= 0.93), and berry/magenta lips
            // (g/r < 0.56) are left untouched; healthy rosy skin (B/G <= 0.90) is also unchanged.
            if (tight > 0.01f && outR > 0.10f) {
                val skinTintMask = smoothstep(0.02f, 0.08f, outR - outB) *
                    smoothstep(0.56f, 0.68f, outG / outR) *
                    (1f - smoothstep(0.92f, 0.99f, outG / outR))
                val bCeil = outG * 0.90f
                val bEx = max(0f, outB - bCeil)
                if (bEx > 0f && skinTintMask > 0.001f) {
                    val bFixed = bCeil + bEx * 0.14f
                    outB += (bFixed - outB) * skinTintMask * tight * 0.90f
                }
            }
            out[0] = outR
            out[1] = outG
            out[2] = outB
        }

        /**
         * Light map of the flash at a point (px, py, in long-side units) for a subject at (sx, sy)
         * with radius [r]. [near] is how much the point belongs to the subject (0..1, from
         * [SubjectMask.near]), or a negative value for the centred stand-in, which follows the same
         * wide bell as the hot spot: lit in the middle, falling off smoothly, with no edge.
         * When [tight] >= 0 and [lumaIn] is a bright outdoor sky, suppresses [near]'s silhouette
         * spillover and attenuates highlight boost/background drop so hats and arms stay halo-free.
         * GlViewfinder.FRAGMENT_SHADER `lightAt` computes the unmasked path the same way.
         */
        fun light(
            px: Float, py: Float, sx: Float, sy: Float, r: Float, flash: Float, near: Float,
            tight: Float = -1f, lumaIn: Float = 0f,
        ): Float {
            val dx = px - sx
            val dy = py - sy
            val d = sqrt(dx * dx + dy * dy) / (r * REACH)
            val bell = exp(-0.5f * d * d)
            val n = when {
                near < 0f -> bell
                tight >= 0f && near > tight -> {
                    val spillGate = 1f - smoothstep(0.35f, 0.56f, lumaIn)
                    tight + (near - tight) * spillGate
                }
                else -> near
            }
            val skyArea = smoothstep(0.45f, 0.72f, lumaIn)
            val hlFade = 1f - smoothstep(0.48f, 0.74f, lumaIn)
            val bg = 1f - FLASH_DROP * flash * (1f - 0.82f * skyArea)
            val subject = 1f + FLASH_LIFT * flash * hlFade
            val hot = 1f + FLASH_HOT * flash * bell * hlFade
            return (bg + (subject - bg) * (n * (1f - 0.65f * skyArea))) * hot
        }

        /**
         * The highlight shoulder on a level of the brightest channel: unchanged up to [knee], then
         * bent smoothly (same slope at the knee) so it approaches its ceiling gradually.
         */
        fun shoulder(v: Float, knee: Float, a: Float): Float {
            if (v <= knee || a <= 0f) return v
            val d = v - knee
            return knee + d / (1f + a * d)
        }

        /** Target natural skin luma (sRGB) for smart portrait face illumination. */
        const val TARGET_SKIN_LUMA = 0.60f

        /** Largest linear gain the skin fill-flash may apply to a pixel (keeps shadow noise down). */
        const val SKIN_GAIN_CAP = 8.0f

        /**
         * Adaptive face lift and anti-sallow skin radiance applied right before the highlight
         * shoulder, writing into [out] (3 floats). [personW] is 0..1 from [SubjectMask.tight]
         * or the radial bell when no person mask is available.
         * GlViewfinder.FRAGMENT_SHADER `enhanceSkin` computes the same.
         */
        fun enhanceSkin(
            ri: Float, gi: Float, bi: Float,
            personW: Float, skinLift: Float, skinFresh: Float,
            out: FloatArray,
        ) {
            var r = ri; var g = gi; var b = bi
            if (skinLift > 0f && personW > 0.001f) {
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                val sw0 = skin(r, g, b)
                // Lift shadowed skin cleanly without blowing out bright sky caught inside mask padding.
                val hlProtect = (1f - smoothstep(0.44f, 0.70f, l)) *
                    (1f - (1f - sw0) * smoothstep(0.36f, 0.54f, l))
                val darkToe = smoothstep(0.03f, 0.14f, l)
                val k = 1f + skinLift * personW * (0.82f + 0.18f * sw0) * hlProtect * darkToe
                r *= k; g *= k; b *= k
            }
            if (skinFresh > 0f) {
                val sw = skin(r, g, b) * personW
                if (sw > 0.001f) {
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    val mid = 1f - smoothstep(0.68f, 0.92f, l)
                    val w = sw * skinFresh * mid
                    // Luminous rosy-peach complexion lift (brightens fair/tan skin cleanly while
                    // adding healthy blush and keeping B <= G to avoid any purple/ashy cast).
                    r += w * (0.056f * (1f - l) + 0.022f)
                    g += w * (0.026f * (1f - l) + 0.006f)
                    b += w * (0.022f * (1f - l) + 0.003f)
                    val l2 = 0.299f * r + 0.587f * g + 0.114f * b
                    val satBoost = 1f + 0.18f * w
                    r = l2 + (r - l2) * satBoost
                    g = l2 + (g - l2) * satBoost
                    b = l2 + (b - l2) * satBoost
                }
            }
            out[0] = r; out[1] = g; out[2] = b
        }

        /**
         * How much an RGB colour (0..1) looks like skin, 0..1: red the strongest and blue the
         * weakest channel, a hue between red-orange and yellow-orange, moderate saturation, not
         * too dark. Catches sand and light wood as well; the person mask removes those in photos.
         * GlViewfinder.FRAGMENT_SHADER `skinW` computes the same.
         */
        fun skin(r: Float, g: Float, b: Float): Float {
            val d = r - b
            if (d <= 1e-4f || g > r) return 0f
            // 0 = pure red, 1 = yellow (with red the strongest channel)
            val hue = (g - b) / d
            val sat = d / r
            return band(hue, 0.04f, 0.22f, 0.70f, 0.85f) * band(sat, 0.07f, 0.16f, 0.62f, 0.78f) *
                smoothstep(0.01f, 0.025f, d) * smoothstep(0.08f, 0.22f, r)
        }

        /**
         * Broad, C1-smooth skin/blush weight for additive flash fill and dark-shadow protection:
         * covers cool sky-bounced cheeks, pink blush, shaded necks (g ≈ b or b ≈ r), and tan skin
         * with zero hard channel-order cliffs, while rejecting blue clothing, foliage, and black hair.
         */
        fun skinBroad(r: Float, g: Float, b: Float): Float {
            if (r <= 0.04f) return 0f
            val d = r - b
            val warmOrNeutral = smoothstep(-0.055f, 0.025f, d)
            val hue = (g - b) / max(d, 0.004f)
            val sat = max(0f, d) / r
            val warmHue = band(hue, -0.40f, 0.08f, 0.78f, 1.05f) * (1f - smoothstep(0.68f, 0.90f, sat))
            val coolCheck = 1f - smoothstep(0.015f, 0.075f, g - r)
            val useWarm = smoothstep(0.008f, 0.030f, d)
            val chromaOk = coolCheck + (warmHue - coolCheck) * useWarm
            return warmOrNeutral * chromaOk * smoothstep(0.06f, 0.18f, r)
        }

        private fun band(x: Float, a: Float, b: Float, c: Float, d: Float): Float =
            smoothstep(a, b, x) * (1f - smoothstep(c, d, x))

        /** GLSL's smoothstep. */
        fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}

/**
 * Works out a [Scene] from a picture (any size; it is sampled on a sparse grid) and the look.
 * The viewfinder calls it a few times a second on small preview frames, a photo once.
 */
object SceneAnalyzer {

    /** Roughly how many pixels are sampled. */
    private const val SAMPLES = 24_000

    /** A subject mask covering less than this share of the picture is treated as "no person". */
    private const val MIN_COVERAGE = 0.02f

    /**
     * The shoulder is fitted to skin only: the brightest 1 % of it may clip (a shine on the nose),
     * the rest keeps its gradation. White walls, sky and lamps are left to clip as the look does:
     * fitting to them made whole pictures greyer.
     */
    private const val TOP_SKIN = 0.99f

    /** Subject highlight percentile for relight shoulder fitting when skin isn't detected. */
    private const val TOP_RELIGHT_SUBJECT = 0.96f

    /** Sharpening taken off skin by the smart look. */
    const val SKIN_GUARD = 0.68f

    private const val BINS = 512
    private const val RANGE = 3.5f
    private const val METER_BINS = 256

    /** Skin fill-flash: moderate multiplicative part so additive Xenon fill dominates and flattens dark contours. */
    private const val SKIN_FILL_M = 1.38f

    /** Target brightest-channel level of the median skin (linear) = gain · median^pow, clamped. */
    private const val SKIN_TARGET_GAIN = 1.06f
    private const val SKIN_TARGET_POW = 0.36
    private const val SKIN_TARGET_MIN = 0.46f
    private const val SKIN_TARGET_MAX = 0.66f
    private const val SKIN_FILL_MAX_C = 0.36f

    /**
     * @param mask person mask of the picture, if a segmentation model found one.
     * @param flashFired the real flash lit the picture: no simulated flash on top.
     * @param aimX optional manual flash aim X (0..1 across width), e.g. user tap on import preview.
     * @param aimY optional manual flash aim Y (0..1 across height).
     */
    fun analyze(
        px: IntArray, w: Int, h: Int, look: Look,
        mask: SubjectMask? = null,
        flashFired: Boolean = false,
        aimX: Float? = null,
        aimY: Float? = null,
        depth: DepthMap? = null,
    ): Scene {
        val relight = if (flashFired) 0f else look.relightAmount
        val flash = if (flashFired || relight > 0f) 0f else look.flashAmount
        val adaptiveLut = pickAdaptiveLut(px, w, h, look.preset, flashFired)
        if (!look.smart && flash <= 0f && relight <= 0f) {
            return if (adaptiveLut != null) Scene(gradeLut = adaptiveLut) else Scene.NONE
        }

        val rawPerson = mask?.takeIf { it.coverage >= MIN_COVERAGE }
        val fallbackR = if (relight > 0f) Scene.FALLBACK_RELIGHT_RADIUS else Scene.FALLBACK_RADIUS
        val (sx, sy, sr, person) = if (aimX != null && aimY != null) {
            val ax = aimX.coerceIn(0f, 1f)
            val ay = aimY.coerceIn(0f, 1f)
            val onPerson = rawPerson != null && rawPerson.sample(ax, ay) >= 0.3f
            if (onPerson) {
                val (_, _, pr) = subjectOf(rawPerson, w, h)
                Quad(ax, ay, pr, rawPerson)
            } else {
                // Build a fast edge-and-colour-aware mask around the tapped subject instead of a circle.
                val tappedMask = if (relight > 0f) regionMaskFromSeed(px, w, h, ax, ay) else null
                val r = if (tappedMask != null) {
                    sqrt(tappedMask.coverage * w * h / Math.PI.toFloat()) / max(w, h)
                } else fallbackR
                Quad(ax, ay, r.coerceIn(0.12f, 0.45f), tappedMask)
            }
        } else if (rawPerson != null) {
            val (px0, py0, pr) = subjectOf(rawPerson, w, h)
            Quad(px0, py0, pr, rawPerson)
        } else {
            Quad(0.5f, 0.5f, fallbackR, null)
        }

        val longSide = max(w, h).toFloat()
        val step = max(1, sqrt(w.toFloat() * h / SAMPLES).toInt())
        val inv = 1f / 255f
        val scx = sx * w / longSide
        val scy = sy * h / longSide

        var subjGain = 1f
        var bgGain = 1f
        var hotGain = 0f
        var veil = 0f
        var roll = 0f
        var skyGuard = 0f
        var skyBlend = 0f
        var subjectZ = 0.5f
        var lightDirX = 0f
        var lightDirY = 0f
        var lightAsym = 0f
        var tintR = 1f
        var tintG = 1f
        var tintB = 1f
        var nightAmt = 0f
        var flashIrr = 0f
        var ambKeep = 1f
        var skinFillM = 1f
        var skinFillC = 0f
        var skinChromaG = 0.80f
        var skinChromaB = 0.65f

        if (relight > 0f) {
            val meterHist = IntArray(METER_BINS)
            val skinMeterHist = IntArray(METER_BINS)
            val subjLumaHist = IntArray(METER_BINS)
            val bgHist = IntArray(METER_BINS)
            // skin of the person only: brightest-channel histogram + linear colour sums per bin,
            // to find how bright the complexion is and what colour its lit part has
            val skinMaxHist = IntArray(METER_BINS)
            val skinSumR = DoubleArray(METER_BINS)
            val skinSumG = DoubleArray(METER_BINS)
            val skinSumB = DoubleArray(METER_BINS)
            var nSkinMax = 0
            // Fallback histogram using broad skin detection (covers cool/shaded close-up faces)
            val skinBroadHist = IntArray(METER_BINS)
            val skinBroadSumR = DoubleArray(METER_BINS)
            val skinBroadSumG = DoubleArray(METER_BINS)
            val skinBroadSumB = DoubleArray(METER_BINS)
            var nSkinBroad = 0
            val subjZHist = if (depth != null) IntArray(METER_BINS) else null
            var nMeter = 0; var nSkinMeter = 0; var nSubj = 0; var nBg = 0; var nSubjZ = 0
            var keyX = 0.0; var keyY = 0.0; var keyW = 0.0
            var y = step / 2
            while (y < h) {
                val v = (y + 0.5f) / h
                val py = (y + 0.5f) / longSide
                var x = step / 2
                while (x < w) {
                    val c = px[y * w + x]
                    val r8 = (c shr 16) and 0xff
                    val g8 = (c shr 8) and 0xff
                    val b8 = c and 0xff
                    val r = r8 * inv; val g = g8 * inv; val b = b8 * inv
                    val u = (x + 0.5f) / w
                    val pxx = (x + 0.5f) / longSide
                    val luma = 0.299f * r + 0.587f * g + 0.114f * b
                    val dist = sqrt((pxx - scx) * (pxx - scx) + (py - scy) * (py - scy)) / sr
                    val m = person?.sample(u, v)
                    val inSubj = if (m != null) m > 0.55f else dist < 0.9f
                    val inMeter = if (m != null) m > 0.55f && dist < 0.9f else dist < 0.75f
                    val inBg = if (m != null) m < 0.15f else dist > 1.35f
                    val personW0 = m ?: (if (dist < 0.9f) 1f else 0f)
                    val skinProb = Scene.skin(r, g, b) * personW0
                    if (skinProb > 0.45f) {
                        val bin = bin256(max(r, max(g, b)))
                        skinMaxHist[bin]++; nSkinMax++
                        skinSumR[bin] += Scene.toLinear(r)
                        skinSumG[bin] += Scene.toLinear(g)
                        skinSumB[bin] += Scene.toLinear(b)
                    }
                    val skinBProb = Scene.skinBroad(r, g, b) * personW0
                    if (skinBProb > 0.45f && r > b - 0.02f) {
                        val bin = bin256(max(r, max(g, b)))
                        skinBroadHist[bin]++; nSkinBroad++
                        skinBroadSumR[bin] += Scene.toLinear(r)
                        skinBroadSumG[bin] += Scene.toLinear(g)
                        skinBroadSumB[bin] += Scene.toLinear(b)
                    }
                    if (inSubj) {
                        subjLumaHist[bin256(luma)]++; nSubj++
                        if (subjZHist != null && depth != null) {
                            subjZHist[bin256(depth.sample(u, v))]++; nSubjZ++
                        }
                    }
                    if (inMeter) { meterHist[bin256(luma)]++; nMeter++ }
                    val dSkin = r - b
                    val isSubjSkin = inSubj && dSkin > 0.018f && g <= r * 1.03f && r >= 0.08f &&
                        (dSkin / r) >= 0.06f && ((g - b) / dSkin) in -0.05f..0.88f
                    if (isSubjSkin) {
                        skinMeterHist[bin256(luma)]++; nSkinMeter++
                    }
                    if (inBg) {
                        bgHist[bin256(luma)]++; nBg++
                        if (luma > 0.35f) {
                            val wk = (luma * luma * luma).toDouble()
                            keyX += wk * (pxx - scx)
                            keyY += wk * (py - scy)
                            keyW += wk
                        }
                    }
                    x += step
                }
                y += step
            }
            val zoneP = if (person != null) 0.55f else 0.50f
            val zoneSrgb = if (nMeter > 0) percentile256(meterHist, nMeter, zoneP) else 0.35f
            val skinSrgb = if (nSkinMeter >= max(10, nSubj / 30)) percentile256(skinMeterHist, nSkinMeter, 0.62f) else -1f
            val subjSrgb = if (skinSrgb >= 0f) skinSrgb else zoneSrgb
            val subjLin = Scene.toLinear(subjSrgb)

            val bgSrgb = if (nBg > 0) percentile256(bgHist, nBg, 0.65f) else 0.35f
            val bgLin = Scene.toLinear(bgSrgb)
            // Use BOTH background and subject exposure to judge true night vs daytime shade
            // (a well-lit daytime portrait in front of a dark doorway is NOT pitch-black night).
            val sceneLin = max(bgLin, subjLin * 1.15f)
            val dusk = Scene.smoothstep(0.04f, 0.15f, sceneLin)
            val day = Scene.smoothstep(0.18f, 0.45f, bgLin)
            nightAmt = (1f - dusk) * relight

            // Detect ambient key-light direction from bright background glow (e.g. sunset on left).
            if (keyW > 1e-4 && dusk > 0.15f) {
                val kx = (keyX / keyW).toFloat()
                val ky = (keyY / keyW).toFloat()
                val kLen = sqrt(kx * kx + ky * ky)
                if (kLen > 0.04f) {
                    lightDirX = kx / kLen
                    lightDirY = ky / kLen
                    lightAsym = Scene.smoothstep(0.08f, 0.32f, kLen) * dusk * relight
                }
            }
            // Clean neutral-white ~5600 K Xenon balance (zero orange or magenta cast).
            tintR = 1f
            tintG = 1f
            tintB = (1f + 0.008f * relight).coerceIn(1.0f, 1.012f)

            // Balanced on-camera Xenon flash separation (unmistakable pop, never pasted cutout):
            // - Night / dim indoor (dusk → 0): deep Xenon drop (0.28–0.44×), subject up to 5.4×.
            // - Dusk / twilight: moody drop (~0.58×, -0.78 EV), bright smooth fill (up to 3.2×).
            // - Bright golden sunset / daylight backlit: crisp sky (~0.68×, -0.55 EV), lifted skin.
            val targetBgLin = (0.006f + 0.34f * bgLin).coerceAtMost(0.22f)
            val baseBgGain = (targetBgLin / max(bgLin, 0.006f)).coerceIn(0.28f, 0.44f)
            val rawBgGain = baseBgGain + (0.58f - baseBgGain) * dusk + (0.68f - 0.58f) * day
            val targetSubjLin = 0.42f + (0.39f - 0.42f) * dusk + (0.40f - 0.39f) * day
            val maxSubjGain = 5.4f + (3.2f - 5.4f) * dusk + (3.0f - 3.2f) * day
            val rawSubjGain = (targetSubjLin / max(subjLin, 0.018f)).coerceIn(1.32f, maxSubjGain)

            subjGain = Math.pow(rawSubjGain.toDouble(), relight.toDouble()).toFloat()
            bgGain = Math.pow(rawBgGain.toDouble(), relight.toDouble()).toFloat()
            hotGain = Scene.RELIGHT_HOT * relight
            veil = 0f
            roll = ((subjGain - 1.5f) * 0.045f).coerceIn(0.02f, 0.22f) * relight
            // Pass the smooth-base peak subject gain via relightFlashIrr (reused uniform slot).
            flashIrr = subjGain
            ambKeep = 1f
            skyGuard = if (person == null && subjLin < 0.14f && bgLin > subjLin * 2.0f) {
                Scene.smoothstep(0.20f, 0.45f, bgLin) * relight
            } else 0f
            skyBlend = 0f
            if (subjZHist != null && nSubjZ > 0) {
                subjectZ = percentile256(subjZHist, nSubjZ, 0.55f)
            }

            // Skin fill-flash: additive white-balanced Xenon fill closes harsh facial shadow ratios
            // so even side-lit close-up portraits glow bright and even instead of showing dark bands.
            // Falls back to broad skin metering if strict hue rejects cool/shaded portrait skin.
            val minSkinSamples = max(10, nSubj / 40)
            val useBroad = nSkinMax < minSkinSamples && nSkinBroad >= minSkinSamples
            val activeHist = if (useBroad) skinBroadHist else skinMaxHist
            val activeSumR = if (useBroad) skinBroadSumR else skinSumR
            val activeSumG = if (useBroad) skinBroadSumG else skinSumG
            val activeSumB = if (useBroad) skinBroadSumB else skinSumB
            val activeN = if (useBroad) nSkinBroad else nSkinMax
            if (activeN >= minSkinSamples) {
                val m50 = Scene.toLinear(percentile256(activeHist, activeN, 0.50f)).coerceAtLeast(0.004f)
                val target = (SKIN_TARGET_GAIN * Math.pow(m50.toDouble(), SKIN_TARGET_POW).toFloat())
                    .coerceIn(SKIN_TARGET_MIN, SKIN_TARGET_MAX)
                val c0 = max(0f, target - SKIN_FILL_M * m50).coerceAtMost(SKIN_FILL_MAX_C)
                skinFillM = 1f + (SKIN_FILL_M - 1f) * relight
                skinFillC = c0 * relight
                // colour of the lit part of the skin (40..90th percentile of brightness)
                var acc = 0; var sr = 0.0; var sg = 0.0; var sb = 0.0
                val lo = (activeN * 0.40f).toInt(); val hi = (activeN * 0.90f).toInt()
                for (i in 0 until METER_BINS) {
                    val n0 = acc; acc += activeHist[i]
                    if (activeHist[i] > 0 && acc > lo && n0 < hi) {
                        sr += activeSumR[i]; sg += activeSumG[i]; sb += activeSumB[i]
                    }
                }
                if (sr > 1e-6) {
                    // Blend measured skin reflectance 38 % toward clean ~5600 K Xenon white so
                    // direct flash illuminates skin bright & clean without muddy terracotta shadows.
                    val rawG = ((sg / sr).toFloat() * 1.02f).coerceIn(0.68f, 0.96f)
                    val rawB = ((sb / sr).toFloat() * 1.12f).coerceIn(0.56f, 0.93f)
                    skinChromaG = rawG + (0.96f - rawG) * 0.38f
                    skinChromaB = rawB + (0.94f - rawB) * 0.38f
                }
            }
        }

        // Auto face illumination and anti-sallow skin radiance when smart look is active.
        var skinLift = 0f
        var skinFresh = 0f
        if (look.smart && look.intensity > 0f) {
            val skinLumaHist = IntArray(METER_BINS)
            val faceZoneHist = IntArray(METER_BINS)
            var nSkinMeter = 0; var nZone = 0; var nSampled = 0
            var y = step / 2
            while (y < h) {
                val v = (y + 0.5f) / h
                val py = (y + 0.5f) / longSide
                var x = step / 2
                while (x < w) {
                    val c = px[y * w + x]
                    val r = ((c shr 16) and 0xff) * inv
                    val g = ((c shr 8) and 0xff) * inv
                    val b = (c and 0xff) * inv
                    val u = (x + 0.5f) / w
                    val pxx = (x + 0.5f) / longSide
                    val luma = 0.299f * r + 0.587f * g + 0.114f * b
                    val m = person?.sample(u, v)
                    val sw = Scene.skin(r, g, b) * (m ?: 1f)
                    if (sw > 0.35f) {
                        skinLumaHist[bin256(luma)]++; nSkinMeter++
                    }
                    if (m != null && m > 0.6f) {
                        val dist = sqrt((pxx - scx) * (pxx - scx) + (py - scy) * (py - scy)) / sr
                        if (dist < 0.85f) { faceZoneHist[bin256(luma)]++; nZone++ }
                    }
                    nSampled++
                    x += step
                }
                y += step
            }
            val hasSkin = nSkinMeter >= max(8, nSampled / 200)
            // Gentle radiance on FLASH+ keeps skin luminous white-bright without over-flushed orange/red.
            if (!look.preset.monochrome && (person != null || hasSkin)) {
                val baseFresh = if (relight > 0f) 0.35f else if (person != null) 1.0f else 0.50f
                skinFresh = baseFresh * look.intensity
            }
            if (relight <= 0f && (person != null || nSkinMeter >= max(10, nSampled / 120))) {
                val skinLevel = when {
                    hasSkin -> percentile256(skinLumaHist, nSkinMeter, 0.65f)
                    person != null && nZone > 0 -> percentile256(faceZoneHist, nZone, 0.70f)
                    else -> 1f
                }
                if (skinLevel < Scene.TARGET_SKIN_LUMA) {
                    var need = ((Scene.TARGET_SKIN_LUMA - skinLevel) / max(skinLevel, 0.12f)).coerceIn(0f, 1.35f)
                    if (person == null) need = need.coerceAtMost(0.45f)
                    skinLift = need * look.intensity
                }
            }
        }

        val skin = IntArray(BINS)
        val subjHi = if (relight > 0f) IntArray(BINS) else null
        var nAll = 0
        var nSkin = 0
        var nSubjHi = 0
        val tmpRgb = FloatArray(3)
        var y = step / 2
        while (y < h) {
            val v = (y + 0.5f) / h
            val py = (y + 0.5f) / longSide
            var x = step / 2
            while (x < w) {
                val c = px[y * w + x]
                val r8 = (c shr 16) and 0xff
                val g8 = (c shr 8) and 0xff
                val b8 = c and 0xff
                val r = r8 * inv
                val g = g8 * inv
                val b = b8 * inv
                val u = (x + 0.5f) / w
                val pxx = (x + 0.5f) / longSide
                val m = person?.sample(u, v)
                val bell = if (relight > 0f) Scene.relightBell(pxx, py, scx, scy, sr)
                else {
                    val dx = pxx - scx; val dy = py - scy
                    val d = sqrt(dx * dx + dy * dy) / (sr * Scene.REACH)
                    exp(-0.5f * d * d)
                }
                var rr: Float; var gg: Float; var bb: Float
                if (relight > 0f) {
                    val lumaIn = 0.299f * r + 0.587f * g + 0.114f * b
                    val dz = depth?.sample(u, v) ?: -1f
                    val wRelight = Scene.relightWeight3D(
                        bell, lumaIn, person?.tight(u, v) ?: -1f, person?.near(u, v) ?: -1f,
                        dz, subjectZ, skyGuard, skyBlend,
                    )
                    var gain = Scene.relightGain(bell, wRelight, subjGain, bgGain, hotGain)
                    if (dz >= 0f && wRelight > 0.01f) {
                        val zRel = (dz - subjectZ).coerceIn(-0.24f, 0.24f)
                        gain *= 1f + 0.08f * zRel * wRelight
                    }
                    val side = ((pxx - scx) * lightDirX + (py - scy) * lightDirY) / max(0.05f, sr)
                    Scene.relightPixel(
                        Scene.toLinear8(r8), Scene.toLinear8(g8), Scene.toLinear8(b8),
                        gain, veil, wRelight, roll, tmpRgb, lumaIn = lumaIn,
                        side = side, lightAsym = lightAsym,
                        tintR = tintR, tintG = tintG, tintB = tintB, nightAmt = nightAmt,
                        flashIrr = flashIrr, ambKeep = ambKeep, bell = bell, bgGain = bgGain,
                    )
                    rr = tmpRgb[0]; gg = tmpRgb[1]; bb = tmpRgb[2]
                } else {
                    val lit = if (flash > 0f) {
                        val lumaIn = 0.299f * r + 0.587f * g + 0.114f * b
                        Scene.light(
                            pxx, py, scx, scy, sr, flash,
                            person?.near(u, v) ?: -1f, person?.tight(u, v) ?: -1f, lumaIn,
                        )
                    } else 1f
                    rr = r * lit; gg = g * lit; bb = b * lit
                }
                if (skinLift > 0f || skinFresh > 0f) {
                    val pw = person?.tight(u, v) ?: if (skinLift > 0f) bell else 1f
                    Scene.enhanceSkin(rr, gg, bb, pw, skinLift, skinFresh, tmpRgb)
                    rr = tmpRgb[0]; gg = tmpRgb[1]; bb = tmpRgb[2]
                }
                val topChan = max(rr, max(gg, bb))
                nAll++
                if (Scene.skin(rr, gg, bb) * (m ?: 1f) > 0.5f) { skin[binOf(topChan)]++; nSkin++ }
                if (subjHi != null) {
                    val inSubj = if (m != null) m > 0.6f else {
                        val dx = pxx - scx; val dy = py - scy
                        sqrt(dx * dx + dy * dy) < sr * 0.9f
                    }
                    if (inSubj) { subjHi[binOf(topChan)]++; nSubjHi++ }
                }
                x += step
            }
            y += step
        }
        // only a real patch of skin counts, not a few stray pixels
        val topSkin = if (nSkin > 0 && nSkin >= nAll / 200) percentile(skin, nSkin, TOP_SKIN) else 0f
        val topSubj = if (subjHi != null && nSubjHi > 0) percentile(subjHi, nSubjHi, TOP_RELIGHT_SUBJECT) else 0f
        val top = max(topSkin, topSubj)
        return fit(
            look, top, flash, sx, sy, sr, person, relight, subjGain, bgGain, hotGain, veil, roll,
            skyGuard, skyBlend, skinLift, skinFresh, depth, subjectZ,
            lightDirX, lightDirY, lightAsym, tintR, tintG, tintB, nightAmt, flashIrr, ambKeep, adaptiveLut,
            skinFillM = skinFillM, skinFillC = skinFillC, skinChromaG = skinChromaG, skinChromaB = skinChromaB,
        )
    }

    /** Picks a scene-adaptive LUT (e.g. Superia 400 daylight / indoor / flash), or null for default. */
    private fun pickAdaptiveLut(px: IntArray, w: Int, h: Int, preset: Preset, flashFired: Boolean): Lut3D? {
        if (preset.indoorLut == null && preset.flashLut == null) return null
        if (flashFired && preset.flashLut != null) return preset.flashLut
        if (preset.indoorLut == null) return null
        val step = max(1, sqrt(w.toFloat() * h / 4_000f).toInt())
        var sum = 0.0
        var cnt = 0
        var y = step / 2
        while (y < h) {
            val row = y * w
            var x = step / 2
            while (x < w) {
                val c = px[row + x]
                val l = (0.299f * ((c shr 16) and 0xff) + 0.587f * ((c shr 8) and 0xff) + 0.114f * (c and 0xff)) / 255f
                sum += Scene.toLinear(l)
                cnt++
                x += step
            }
            y += step
        }
        val avgLin = if (cnt > 0) (sum / cnt).toFloat() else 0.25f
        return if (avgLin < 0.14f) preset.indoorLut else null
    }

    /**
     * The scene for a given bright level [top], e.g. one the viewfinder has eased over a few
     * frames; the rest is taken from [scene].
     */
    fun withTop(look: Look, scene: Scene, top: Float): Scene =
        if (scene === Scene.NONE) scene
        else fit(
            look, top, scene.flash, scene.subjectX, scene.subjectY, scene.subjectR, scene.mask,
            scene.relight, scene.relightSubj, scene.relightBg, scene.relightHot, scene.relightVeil,
            scene.relightRoll, scene.relightSkyGuard, scene.relightSkyBlend, scene.skinLift, scene.skinFresh,
            scene.depth, scene.subjectZ,
            scene.lightDirX, scene.lightDirY, scene.lightAsym,
            scene.tintR, scene.tintG, scene.tintB, scene.nightAmt,
            scene.relightFlashIrr, scene.relightAmbKeep, scene.gradeLut,
            skinFillM = scene.skinFillM, skinFillC = scene.skinFillC,
            skinChromaG = scene.skinChromaG, skinChromaB = scene.skinChromaB,
        )

    /** Eases [fresh] from [prev] over viewfinder frames so brightness and shoulder don't pump. */
    fun ease(look: Look, prev: Scene, fresh: Scene, alpha: Float): Scene {
        if (prev === Scene.NONE || fresh === Scene.NONE) return fresh
        val top = prev.top + (fresh.top - prev.top) * alpha
        val subj = prev.relightSubj + (fresh.relightSubj - prev.relightSubj) * alpha
        val bg = prev.relightBg + (fresh.relightBg - prev.relightBg) * alpha
        val veil = prev.relightVeil + (fresh.relightVeil - prev.relightVeil) * alpha
        val roll = prev.relightRoll + (fresh.relightRoll - prev.relightRoll) * alpha
        val skyG = prev.relightSkyGuard + (fresh.relightSkyGuard - prev.relightSkyGuard) * alpha
        val skyB = prev.relightSkyBlend + (fresh.relightSkyBlend - prev.relightSkyBlend) * alpha
        val lift = prev.skinLift + (fresh.skinLift - prev.skinLift) * alpha
        val sf = prev.skinFresh + (fresh.skinFresh - prev.skinFresh) * alpha
        val ldx = prev.lightDirX + (fresh.lightDirX - prev.lightDirX) * alpha
        val ldy = prev.lightDirY + (fresh.lightDirY - prev.lightDirY) * alpha
        val la = prev.lightAsym + (fresh.lightAsym - prev.lightAsym) * alpha
        val tr = prev.tintR + (fresh.tintR - prev.tintR) * alpha
        val tg = prev.tintG + (fresh.tintG - prev.tintG) * alpha
        val tb = prev.tintB + (fresh.tintB - prev.tintB) * alpha
        val na = prev.nightAmt + (fresh.nightAmt - prev.nightAmt) * alpha
        val fi = prev.relightFlashIrr + (fresh.relightFlashIrr - prev.relightFlashIrr) * alpha
        val ak = prev.relightAmbKeep + (fresh.relightAmbKeep - prev.relightAmbKeep) * alpha
        return fit(
            look, top, fresh.flash, fresh.subjectX, fresh.subjectY, fresh.subjectR, fresh.mask,
            fresh.relight, subj, bg, fresh.relightHot, veil, roll, skyG, skyB, lift, sf,
            fresh.depth, fresh.subjectZ, ldx, ldy, la, tr, tg, tb, na, fi, ak, fresh.gradeLut,
            skinFillM = fresh.skinFillM, skinFillC = fresh.skinFillC,
            skinChromaG = fresh.skinChromaG, skinChromaB = fresh.skinChromaB,
        )
    }

    private fun fit(
        look: Look, top: Float, flash: Float, sx: Float, sy: Float, sr: Float, mask: SubjectMask?,
        relight: Float = 0f, relightSubj: Float = 1f, relightBg: Float = 1f, relightHot: Float = 0f, relightVeil: Float = 0f,
        relightRoll: Float = 0f, relightSkyGuard: Float = 0f, relightSkyBlend: Float = 0f, skinLift: Float = 0f, skinFresh: Float = 0f,
        depth: DepthMap? = null, subjectZ: Float = 0.5f,
        lightDirX: Float = 0f, lightDirY: Float = 0f, lightAsym: Float = 0f,
        tintR: Float = 1f, tintG: Float = 1f, tintB: Float = 1f, nightAmt: Float = 0f,
        relightFlashIrr: Float = 0f, relightAmbKeep: Float = 1f, gradeLut: Lut3D? = null,
        skinFillM: Float = 1f, skinFillC: Float = 0f, skinChromaG: Float = 0.80f, skinChromaB: Float = 0.65f,
    ): Scene {
        // where this look clips; without the look (intensity 0) nothing clips below white
        val clip = 1f + (look.preset.clipLevel - 1f) * look.intensity
        // land the fitted level just under the clip, so it keeps a trace of gradation
        val ceiling = clip * 0.98f
        var knee = 1f
        var a = 0f
        // relightPixel already applies its own single monotonic highlight roll-off; avoid a
        // second heavy shoulder that flattens sunlit fabric folds & white shorts.
        if (relight <= 0f && top > ceiling) {
            knee = max(0.4f, ceiling - 0.22f)
            a = ((top - knee) / (ceiling - knee) - 1f) / (top - knee)
        }
        return Scene(
            knee = knee, shoulder = a,
            skinGuard = if (look.smart) SKIN_GUARD else 0f,
            flash = flash, subjectX = sx, subjectY = sy, subjectR = sr, mask = mask, top = top,
            relight = relight, relightSubj = relightSubj, relightBg = relightBg, relightHot = relightHot,
            relightVeil = relightVeil, relightRoll = relightRoll, relightSkyGuard = relightSkyGuard,
            relightSkyBlend = relightSkyBlend, skinLift = skinLift, skinFresh = skinFresh,
            depth = depth, subjectZ = subjectZ,
            lightDirX = lightDirX, lightDirY = lightDirY, lightAsym = lightAsym,
            tintR = tintR, tintG = tintG, tintB = tintB, nightAmt = nightAmt,
            relightFlashIrr = relightFlashIrr, relightAmbKeep = relightAmbKeep, gradeLut = gradeLut,
            skinFillM = skinFillM, skinFillC = skinFillC, skinChromaG = skinChromaG, skinChromaB = skinChromaB,
        )
    }

    /**
     * Builds a fast edge-and-colour-aware [SubjectMask] around a manual tap ([seedX], [seedY])
     * using 4-pass geodesic sweeping on a ~96 px grid: light flows along smooth surfaces of the
     * tapped object and stops at strong edges (such as a bright sky), avoiding a round dome.
     */
    internal fun regionMaskFromSeed(px: IntArray, w: Int, h: Int, seedX: Float, seedY: Float): SubjectMask {
        val s = 96f / max(w, h)
        val gw = max(12, (w * s).toInt())
        val gh = max(12, (h * s).toInt())
        val rf = FloatArray(gw * gh)
        val gf = FloatArray(gw * gh)
        val bf = FloatArray(gw * gh)
        val inv = 1f / 255f
        for (gy in 0 until gh) {
            val sy = ((gy + 0.5f) * h / gh).toInt().coerceIn(0, h - 1)
            for (gx in 0 until gw) {
                val sx = ((gx + 0.5f) * w / gw).toInt().coerceIn(0, w - 1)
                val c = px[sy * w + sx]
                val idx = gy * gw + gx
                rf[idx] = ((c shr 16) and 0xff) * inv
                gf[idx] = ((c shr 8) and 0xff) * inv
                bf[idx] = (c and 0xff) * inv
            }
        }
        val ix = (seedX * gw).toInt().coerceIn(0, gw - 1)
        val iy = (seedY * gh).toInt().coerceIn(0, gh - 1)
        var r0 = 0f; var g0 = 0f; var b0 = 0f; var cnt = 0
        for (dy in -1..1) for (dx in -1..1) {
            val x = (ix + dx).coerceIn(0, gw - 1)
            val y = (iy + dy).coerceIn(0, gh - 1)
            val idx = y * gw + x
            r0 += rf[idx]; g0 += gf[idx]; b0 += bf[idx]; cnt++
        }
        r0 /= cnt; g0 /= cnt; b0 /= cnt

        val dist = FloatArray(gw * gh) { 1e6f }
        dist[iy * gw + ix] = 0f
        val stepCost = 0.7f / max(gw, gh)
        fun relax(x: Int, y: Int, nx: Int, ny: Int) {
            val i = y * gw + x
            val j = ny * gw + nx
            val dr = rf[i] - rf[j]; val dg = gf[i] - gf[j]; val db = bf[i] - bf[j]
            val dEdge = sqrt(0.30f * dr * dr + 0.59f * dg * dg + 0.11f * db * db)
            val ar = rf[i] - r0; val ag = gf[i] - g0; val ab = bf[i] - b0
            val dSeed = sqrt(0.30f * ar * ar + 0.59f * ag * ag + 0.11f * ab * ab)
            val cand = dist[j] + stepCost + 2.8f * dEdge + 0.25f * dSeed
            if (cand < dist[i]) dist[i] = cand
        }
        repeat(2) {
            for (y in 0 until gh) for (x in 0 until gw) {
                if (x > 0) relax(x, y, x - 1, y)
                if (y > 0) relax(x, y, x, y - 1)
            }
            for (y in gh - 1 downTo 0) for (x in gw - 1 downTo 0) {
                if (x + 1 < gw) relax(x, y, x + 1, y)
                if (y + 1 < gh) relax(x, y, x, y + 1)
            }
            for (y in 0 until gh) for (x in gw - 1 downTo 0) {
                if (x + 1 < gw) relax(x, y, x + 1, y)
                if (y > 0) relax(x, y, x, y - 1)
            }
            for (y in gh - 1 downTo 0) for (x in 0 until gw) {
                if (x > 0) relax(x, y, x - 1, y)
                if (y + 1 < gh) relax(x, y, x, y + 1)
            }
        }
        val data = FloatArray(gw * gh) { idx ->
            val d = dist[idx]
            exp(-d * d * 1.1f).coerceIn(0f, 1f)
        }
        return SubjectMask(gw, gh, data)
    }

    private class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D) {
        operator fun component1() = first
        operator fun component2() = second
        operator fun component3() = third
        operator fun component4() = fourth
    }

    private fun bin256(v: Float): Int = (v * 255f + 0.5f).toInt().coerceIn(0, METER_BINS - 1)

    private fun percentile256(hist: IntArray, n: Int, p: Float): Float {
        if (n == 0) return 0f
        val target = (n * p).toLong()
        var acc = 0L
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return (i + 0.5f) / METER_BINS
        }
        return 1f
    }

    /** Centre (0..1) and radius (long-side units) of the subject: its skin if visible, else the whole mask. */
    private fun subjectOf(mask: SubjectMask, w: Int, h: Int): Triple<Float, Float, Float> {
        var sum = 0.0; var sx = 0.0; var sy = 0.0
        for (y in 0 until mask.h) for (x in 0 until mask.w) {
            val m = mask.data[y * mask.w + x]
            sum += m; sx += m * (x + 0.5) / mask.w; sy += m * (y + 0.5) / mask.h
        }
        val cx = (sx / sum).toFloat()
        val cy = (sy / sum).toFloat()
        // radius of a disc with the subject's area, in long-side units
        val area = mask.coverage * w * h
        val r = sqrt(area / Math.PI.toFloat()) / max(w, h)
        // a person's middle is their chest; the flash is aimed a little higher, at the face
        val up = (0.35f * r * max(w, h) / h).coerceAtMost(cy)
        return Triple(cx, cy - up, r.coerceIn(0.10f, 0.50f))
    }

    private fun binOf(v: Float): Int = (v / RANGE * BINS).toInt().coerceIn(0, BINS - 1)

    private fun percentile(hist: IntArray, n: Int, p: Float): Float {
        if (n == 0) return 0f
        val target = (n * p).toLong()
        var acc = 0L
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return (i + 1f) / BINS * RANGE
        }
        return RANGE
    }
}
