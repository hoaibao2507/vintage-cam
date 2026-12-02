package com.vintagecam.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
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
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns a camera frame (or an imported picture) into a finished "digicam" JPEG in the phone gallery. */
object PhotoDeveloper {

    private const val THUMB_SIZE = 240

    /** Orients, downscales (long side ≤ [longSide]) and centre-crops to [ratio] (null = keep). */
    fun prepare(src: Bitmap, rotationDegrees: Int, mirror: Boolean, longSide: Int, ratio: AspectRatio?): Bitmap {
        val s = min(1f, longSide.toFloat() / max(src.width, src.height))
        val m = Matrix().apply {
            postScale(s, s)
            postRotate(rotationDegrees.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val oriented = if (s == 1f && rotationDegrees % 360 == 0 && !mirror) src
        else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also { if (it !== src) src.recycle() }
        if (ratio == null) return oriented

        val w = oriented.width
        val h = oriented.height
        val landscape = w >= h
        val target = ratio.long.toFloat() / ratio.short
        val current = max(w, h).toFloat() / min(w, h)
        if (abs(current - target) < 0.01f) return oriented
        var cw = w
        var ch = h
        if (current > target) {
            if (landscape) cw = (h * target).roundToInt() else ch = (w * target).roundToInt()
        } else {
            if (landscape) ch = (w / target).roundToInt() else cw = (h / target).roundToInt()
        }
        val cropped = Bitmap.createBitmap(oriented, (w - cw) / 2, (h - ch) / 2, cw, ch)
        if (cropped !== oriented) oriented.recycle()
        return cropped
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
    ): VintageCamera.Shot {
        val out = render(bitmap, look, stamp, tone)
        val w = out.width
        val h = out.height
        val uri = save(context, out, jpegQuality, folder, prefix)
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
        // Stamp the day the photo was really taken, unless the user picked a custom date.
        val stampPair = stamp?.let { st ->
            val taken = if (st.date == null) exifDate(context, uri) else null
            st.text(taken ?: LocalDate.now()) to st.color
        }
        return develop(context, argb, look, stampPair, jpegQuality, folder, prefix = "VC_EDIT")
    }

    private fun exifDate(context: Context, uri: Uri): LocalDate? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                ?: return@use null
            LocalDateTime.parse(raw.trim(), DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")).toLocalDate()
        }
    }.getOrNull()

    /** [folder] is a MediaStore relative path such as "DCIM/Camera". */
    private fun save(context: Context, bmp: Bitmap, quality: Int, folder: String, prefix: String): Uri {
        val name = prefix + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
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
