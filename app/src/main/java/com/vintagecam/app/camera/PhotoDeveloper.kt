package com.vintagecam.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.vintagecam.filter.DateStamp
import com.vintagecam.filter.Preset
import com.vintagecam.filter.VintageEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns a raw camera frame into a finished "digicam" JPEG in DCIM/VintageCam. */
object PhotoDeveloper {

    private const val JPEG_QUALITY = 90
    private const val THUMB_SIZE = 240

    fun develop(
        context: Context,
        source: Bitmap,
        rotationDegrees: Int,
        mirror: Boolean,
        preset: Preset,
        dateStamp: Boolean,
    ): VintageCamera.Shot {
        // 1. Orient + downscale to ~5 MP in a single filtered pass (old CCDs were 4–6 MP).
        val s = min(1f, VintageEngine.REFERENCE_SIZE.toFloat() / max(source.width, source.height))
        val m = Matrix().apply {
            postScale(s, s)
            postRotate(rotationDegrees.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val oriented = Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
        if (oriented !== source) source.recycle()

        val w = oriented.width
        val h = oriented.height
        val px = IntArray(w * h)
        oriented.getPixels(px, 0, w, 0, 0, w, h)
        oriented.recycle()

        // 2. Develop with the exact same engine as the viewfinder.
        VintageEngine.process(px, w, h, preset, seed = System.nanoTime().toInt(), parallel = true)
        if (dateStamp) DateStamp.draw(px, w, h)

        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val uri = save(context, out)
        val ts = THUMB_SIZE.toFloat() / max(w, h)
        val thumb = Bitmap.createScaledBitmap(out, (w * ts).roundToInt(), (h * ts).roundToInt(), true)
        out.recycle()
        return VintageCamera.Shot(uri, thumb)
    }

    private fun save(context: Context, bmp: Bitmap): Uri {
        val name = "VC_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/VintageCam")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri).use { os ->
                requireNotNull(os) { "Cannot open output stream" }
                check(bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, os)) { "JPEG encode failed" }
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
