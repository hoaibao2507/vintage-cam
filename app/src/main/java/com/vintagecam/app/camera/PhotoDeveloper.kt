package com.vintagecam.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.DepthMap
import com.vintagecam.filter.Look
import com.vintagecam.filter.Scene
import com.vintagecam.filter.SceneAnalyzer
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.SubjectMask
import com.vintagecam.filter.ToneMatch
import com.vintagecam.filter.VintageEngine
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns a camera frame (or an imported picture) into a finished "digicam" JPEG in the phone gallery. */
object PhotoDeveloper {

    private const val TAG = "PhotoDeveloper"
    private const val THUMB_SIZE = 240
    /** Long side of the copy the scene statistics are read from. */
    private const val SCENE_SIDE = 480

    /**
     * Orients, downscales (long side ≤ [longSide]) and centre-crops to [ratio] (null = keep), in
     * one step: the crop is worked out for the upright picture and mapped back onto the
     * sensor-oriented source, so no full-size intermediate bitmap is made (at 12 MP that was a
     * second 48 MB copy next to the source). [src] is consumed.
     */
    fun prepare(src: Bitmap, rotationDegrees: Int, mirror: Boolean, longSide: Int, ratio: AspectRatio?): Bitmap {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val turned = rot == 90 || rot == 270
        val uprightW = if (turned) src.height else src.width
        val uprightH = if (turned) src.width else src.height
        val (cw, ch) = if (ratio == null) uprightW to uprightH else cropSize(uprightW, uprightH, ratio.long, ratio.short)
        // the same crop on the source, which is still turned the sensor's way
        val sw = if (turned) ch else cw
        val sh = if (turned) cw else ch
        // scaled by the whole frame, as before: a square crop is the short side squared
        val s = min(1f, longSide.toFloat() / max(src.width, src.height))
        if (s == 1f && rot == 0 && !mirror && sw == src.width && sh == src.height) return src
        val m = Matrix().apply {
            postScale(s, s)
            postRotate(rot.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val out = Bitmap.createBitmap(src, (src.width - sw) / 2, (src.height - sh) / 2, sw, sh, m, true)
        if (out !== src) src.recycle()
        return out
    }

    /**
     * The largest centred [w] × [h] crop with the aspect ratio ratioLong : ratioShort, keeping
     * the picture's orientation (a portrait picture gets a portrait crop). Unchanged if the
     * picture is already within 1 % of it.
     */
    fun cropSize(w: Int, h: Int, ratioLong: Int, ratioShort: Int): Pair<Int, Int> {
        val landscape = w >= h
        val target = ratioLong.toFloat() / ratioShort
        val current = max(w, h).toFloat() / min(w, h)
        if (abs(current - target) < 0.01f) return w to h
        var cw = w
        var ch = h
        if (current > target) {
            if (landscape) cw = (h * target).roundToInt() else ch = (w * target).roundToInt()
        } else {
            if (landscape) ch = (w / target).roundToInt() else cw = (h / target).roundToInt()
        }
        return cw.coerceIn(1, w) to ch.coerceIn(1, h)
    }

    /**
     * Works out the [Scene] of a prepared (upright, cropped) picture, which is not consumed: the
     * person mask from [subjects], then the skin highlights of its tone-matched pixels. Its
     * geometry is relative to the picture, so the scene of the quick preview serves the full
     * photo too. [flashFired]: the real flash lit it, so no simulated flash on top.
     */
    fun sceneOf(
        bitmap: Bitmap,
        look: Look,
        tone: IntArray?,
        subjects: SubjectFinder?,
        flashFired: Boolean,
        cachedMask: SubjectMask? = null,
        aimX: Float? = null,
        aimY: Float? = null,
        depths: DepthFinder? = null,
        cachedDepth: DepthMap? = null,
    ): Scene {
        if (!look.smart && (flashFired || (look.flashAmount <= 0f && look.relightAmount <= 0f))) return Scene.NONE
        val mask = cachedMask ?: subjects?.find(bitmap)
        val depth = cachedDepth ?: if (!flashFired && look.relightAmount > 0f) depths?.find(bitmap) else null
        // the statistics are sampled sparsely anyway: a small copy is plenty
        val s = min(1f, SCENE_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val small = if (s < 1f) {
            Bitmap.createScaledBitmap(
                bitmap, max(1, (bitmap.width * s).roundToInt()), max(1, (bitmap.height * s).roundToInt()), true,
            )
        } else bitmap
        val w = small.width
        val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        tone?.let { ToneMatch.apply(px, it) }
        return SceneAnalyzer.analyze(px, w, h, look, mask, flashFired, aimX, aimY, depth)
    }

    /**
     * Applies the look (and the date stamp) to [bitmap], which is consumed (recycled).
     * Grain, softness and glow scale with the image size, so a small render looks like the photo.
     */
    fun render(
        bitmap: Bitmap,
        look: Look,
        stamp: Pair<String, StampColor>?,
        /** Curves from [ToneMatch.build] that bring the still in line with the preview. */
        tone: IntArray? = null,
        /** What the picture adapts to, from [sceneOf]. */
        scene: Scene = Scene.NONE,
    ): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        bitmap.recycle()

        tone?.let { ToneMatch.apply(px, it) }

        VintageEngine.process(px, w, h, look, seed = System.nanoTime().toInt(), parallel = true, scene = scene)
        stamp?.let { (text, color) -> DateStamp.draw(px, w, h, text, color) }

        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun develop(
        context: Context,
        bitmap: Bitmap,
        look: Look,
        stamp: Pair<String, StampColor>?,
        jpegQuality: Int,
        folder: String,
        prefix: String = "VC",
        tone: IntArray? = null,
        /** When the picture was really taken: goes into EXIF and the gallery's "date taken". */
        taken: LocalDateTime = LocalDateTime.now(),
        scene: Scene = Scene.NONE,
    ): VintageCamera.Shot {
        val out = render(bitmap, look, stamp, tone, scene)
        return store(context, out, look, jpegQuality, folder, prefix, taken)
    }

    /**
     * Saves a [render]ed picture ([out], consumed) as a JPEG in the gallery and makes its
     * thumbnail. Split from [develop] so the camera can encode one photo while it develops the next.
     */
    fun store(
        context: Context,
        out: Bitmap,
        look: Look,
        jpegQuality: Int,
        folder: String,
        prefix: String = "VC",
        taken: LocalDateTime = LocalDateTime.now(),
    ): VintageCamera.Shot {
        val w = out.width
        val h = out.height
        val uri = save(context, out, jpegQuality, folder, prefix, taken, describe(look))
        val ts = THUMB_SIZE.toFloat() / max(w, h)
        val thumb = Bitmap.createScaledBitmap(out, max(1, (w * ts).roundToInt()), max(1, (h * ts).roundToInt()), true)
        out.recycle()
        return VintageCamera.Shot(uri, thumb)
    }

    /**
     * What the photo's EXIF ImageDescription says about how it was made, e.g. "MEMORY · 80%":
     * the in-app viewer shows it, and so do most gallery apps.
     */
    fun describe(look: Look): String = "${look.preset.name} · ${(look.intensity * 100).roundToInt()}%"

    /** Re-develops a picture from the gallery with [look]. Keeps its aspect ratio. */
    fun importPhoto(
        context: Context,
        uri: Uri,
        look: Look,
        stamp: VintageCamera.Stamp?,
        longSide: Int,
        jpegQuality: Int,
        folder: String,
        subjects: SubjectFinder? = null,
        cachedMask: SubjectMask? = null,
        aimX: Float? = null,
        aimY: Float? = null,
        depths: DepthFinder? = null,
        cachedDepth: DepthMap? = null,
    ): VintageCamera.Shot {
        val argb = decodeImport(context, uri, longSide)
        // The original's real time: stamped on the picture (unless the user picked a custom date)
        // and kept in the saved file's EXIF, so the copy sorts next to the original in any gallery.
        val original = exifDateTime(context, uri)
        // Explicit flash relight on an import always runs even if EXIF says a weak fill flash fired.
        val fired = if (look.relightAmount > 0f) false else exifFlashFired(context, uri)
        val scene = sceneOf(
            argb, look, null, subjects, flashFired = fired,
            cachedMask = cachedMask, aimX = aimX, aimY = aimY, depths = depths, cachedDepth = cachedDepth,
        )
        return develop(
            context, argb, look, importStamp(stamp, original), jpegQuality, folder,
            prefix = IMPORT_PREFIX, taken = original ?: LocalDateTime.now(), scene = scene,
        )
    }

    /**
     * How [uri] would come out of [importPhoto] with [look], without saving it: rendered from
     * [base] (from [decodeImport], not consumed), for the import screen's previews.
     */
    fun previewImport(
        context: Context,
        uri: Uri,
        base: Bitmap,
        look: Look,
        stamp: VintageCamera.Stamp?,
        subjects: SubjectFinder? = null,
        cachedMask: SubjectMask? = null,
        aimX: Float? = null,
        aimY: Float? = null,
        depths: DepthFinder? = null,
        cachedDepth: DepthMap? = null,
    ): Bitmap {
        val copy = base.copy(Bitmap.Config.ARGB_8888, true)
        val fired = if (look.relightAmount > 0f) false else exifFlashFired(context, uri)
        val scene = sceneOf(
            copy, look, null, subjects, flashFired = fired,
            cachedMask = cachedMask, aimX = aimX, aimY = aimY, depths = depths, cachedDepth = cachedDepth,
        )
        return render(copy, look, importStamp(stamp, exifDateTime(context, uri)), scene = scene)
    }

    /** The date imprint of an imported photo: its own day, unless the user picked a date. */
    private fun importStamp(stamp: VintageCamera.Stamp?, original: LocalDateTime?): Pair<String, StampColor>? =
        stamp?.let { st ->
            val day = if (st.date == null) original?.toLocalDate() else null
            st.text(day ?: LocalDate.now()) to st.color
        }

    /** File-name prefix of re-coloured imports (shots use "VC"). */
    const val IMPORT_PREFIX = "VC_EDIT"

    /** A gallery picture, upright, in sRGB ARGB_8888, with a long side of at most [longSide]. */
    fun decodeImport(context: Context, uri: Uri, longSide: Int): Bitmap {
        val resolver = context.contentResolver
        // ImageDecoder applies the EXIF orientation for us.
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // the look works in sRGB, as the camera path does: convert wide-gamut originals
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            val size = info.size
            val s = longSide.toFloat() / max(size.width, size.height)
            if (s < 1f) {
                decoder.setTargetSize(max(1, (size.width * s).roundToInt()), max(1, (size.height * s).roundToInt()))
            }
        }
        return if (src.config == Bitmap.Config.ARGB_8888) src
        else src.copy(Bitmap.Config.ARGB_8888, false).also { src.recycle() }
    }

    /** Whether the photo's EXIF says the flash fired. */
    private fun exifFlashFired(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input -> flashFired(ExifInterface(input)) } ?: false
    }.getOrDefault(false)

    /** Bit 0 of the EXIF Flash tag: the flash fired. */
    fun flashFired(exif: ExifInterface): Boolean = exif.getAttributeInt(ExifInterface.TAG_FLASH, 0) and 1 != 0

    private val EXIF_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

    private fun exifDateTime(context: Context, uri: Uri): LocalDateTime? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                ?: return@use null
            LocalDateTime.parse(raw.trim(), EXIF_TIME)
        }
    }.getOrNull()

    /**
     * The EXIF block of the finished JPEG, as an APP1 segment ([JpegExif.app1]). Google Photos and
     * backups sort by EXIF, not by MediaStore, so without the capture time a shot (or an imported
     * old photo) lands on the wrong day. The picture is already upright, so the orientation tag
     * stays "normal". ExifInterface only writes into files, so it fills in the block of a tiny
     * stand-in JPEG, which goes into the real one as that is written: the photo itself is never
     * read back or written twice.
     */
    private fun exifSegment(context: Context, taken: LocalDateTime, w: Int, h: Int, description: String?): ByteArray {
        val stamp = taken.format(EXIF_TIME)
        val tmp = File.createTempFile("exif", ".jpg", context.cacheDir)
        try {
            val tiny = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            tmp.outputStream().use { check(tiny.compress(Bitmap.CompressFormat.JPEG, 50, it)) }
            tiny.recycle()
            val exif = ExifInterface(tmp)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp)
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Vintage Cam")
            if (description != null) exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, description)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            // the stand-in's own size was read from its header: the photo's goes in instead
            exif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, w.toString())
            exif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, h.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, w.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, h.toString())
            exif.saveAttributes()
            return JpegExif.app1(tmp.readBytes()) ?: error("no EXIF block written")
        } finally {
            tmp.delete()
        }
    }

    /** A ByteArrayOutputStream whose bytes can be read without copying them. */
    private class JpegBuffer(size: Int) : ByteArrayOutputStream(size) {
        val bytes: ByteArray get() = buf
        val length: Int get() = count
    }

    /**
     * Encodes [bmp] and saves it in the gallery; [folder] is a MediaStore relative path such as
     * "DCIM/Camera".
     */
    private fun save(
        context: Context,
        bmp: Bitmap,
        quality: Int,
        folder: String,
        prefix: String,
        taken: LocalDateTime,
        description: String?,
    ): Uri {
        // Encoded into memory, sized for a grainy high-quality JPEG so the buffer rarely grows,
        // then written in one piece: the gallery's storage is slow to write in small pieces (as
        // the encoder writes), and adding EXIF to a saved file reads and writes it all again.
        val jpeg = JpegBuffer(bmp.width * bmp.height * 3 / 4 + 64 * 1024)
        check(bmp.compress(Bitmap.CompressFormat.JPEG, quality, jpeg)) { "JPEG encode failed" }
        // A missing EXIF block must not lose the photo: it is saved either way.
        val exif = runCatching { exifSegment(context, taken, bmp.width, bmp.height, description) }
            .onFailure { Log.w(TAG, "EXIF not written", it) }
            .getOrNull()

        val name = prefix + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            put(MediaStore.Images.Media.DATE_TAKEN, taken.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri).use { os ->
                requireNotNull(os) { "Cannot open output stream" }
                JpegExif.writeWith(jpeg.bytes, jpeg.length, exif, os)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return uri
    }
}
