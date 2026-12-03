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
import com.vintagecam.filter.Look
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.ToneMatch
import com.vintagecam.filter.VintageEngine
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
     * Applies the look (and the date stamp) to [bitmap], which is consumed (recycled).
     * Grain, softness and glow scale with the image size, so a small render looks like the photo.
     */
    fun render(
        bitmap: Bitmap,
        look: Look,
        stamp: Pair<String, StampColor>?,
        /** Curves from [ToneMatch.build] that bring the still in line with the preview. */
        tone: IntArray? = null,
    ): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        bitmap.recycle()

        tone?.let { ToneMatch.apply(px, it) }

        VintageEngine.process(px, w, h, look, seed = System.nanoTime().toInt(), parallel = true)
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
    ): VintageCamera.Shot {
        val out = render(bitmap, look, stamp, tone)
        val w = out.width
        val h = out.height
        val uri = save(context, out, jpegQuality, folder, prefix, taken)
        val ts = THUMB_SIZE.toFloat() / max(w, h)
        val thumb = Bitmap.createScaledBitmap(out, max(1, (w * ts).roundToInt()), max(1, (h * ts).roundToInt()), true)
        out.recycle()
        return VintageCamera.Shot(uri, thumb)
    }

    /** Re-develops a picture from the gallery with the current look. Keeps its aspect ratio. */
    fun importPhoto(
        context: Context,
        uri: Uri,
        look: Look,
        stamp: VintageCamera.Stamp?,
        longSide: Int,
        jpegQuality: Int,
        folder: String,
    ): VintageCamera.Shot {
        val resolver = context.contentResolver
        // ImageDecoder applies the EXIF orientation for us.
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val s = longSide.toFloat() / max(size.width, size.height)
            if (s < 1f) {
                decoder.setTargetSize(max(1, (size.width * s).roundToInt()), max(1, (size.height * s).roundToInt()))
            }
        }
        val argb = if (src.config == Bitmap.Config.ARGB_8888) src
        else src.copy(Bitmap.Config.ARGB_8888, false).also { src.recycle() }
        // The original's real time: stamped on the picture (unless the user picked a custom date)
        // and kept in the saved file's EXIF, so the copy sorts next to the original in any gallery.
        val original = exifDateTime(context, uri)
        val stampPair = stamp?.let { st ->
            val day = if (st.date == null) original?.toLocalDate() else null
            st.text(day ?: LocalDate.now()) to st.color
        }
        return develop(
            context, argb, look, stampPair, jpegQuality, folder,
            prefix = "VC_EDIT", taken = original ?: LocalDateTime.now(),
        )
    }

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
     * Writes the capture time into the finished JPEG. Google Photos and backups sort by EXIF, not
     * by MediaStore, so without it a shot (or an imported old photo) lands on the wrong day.
     * The picture is already upright, so the orientation tag stays "normal".
     */
    private fun writeExif(context: Context, uri: Uri, taken: LocalDateTime, w: Int, h: Int) {
        val stamp = taken.format(EXIF_TIME)
        context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp)
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Vintage Cam")
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, w.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, h.toString())
            exif.saveAttributes()
        }
    }

    /** [folder] is a MediaStore relative path such as "DCIM/Camera". */
    private fun save(context: Context, bmp: Bitmap, quality: Int, folder: String, prefix: String, taken: LocalDateTime): Uri {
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
                check(bmp.compress(Bitmap.CompressFormat.JPEG, quality, os)) { "JPEG encode failed" }
            }
            // A missing EXIF block must not lose the photo: it is saved either way.
            runCatching { writeExif(context, uri, taken, bmp.width, bmp.height) }
                .onFailure { Log.w(TAG, "EXIF not written", it) }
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
