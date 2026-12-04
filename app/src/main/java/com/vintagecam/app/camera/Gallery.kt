package com.vintagecam.app.camera

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The photos Vintage Cam has saved, read back from MediaStore for the in-app viewer.
 * An app may always read (and delete) the media it created itself, so no permission is needed.
 */
object Gallery {

    private const val TAG = "Gallery"

    /** Photos this app saved (shots and re-coloured imports), newest first. */
    fun recent(context: Context, limit: Int = 500): List<Uri> {
        val byOwner = runCatching {
            query(context, "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?", arrayOf(context.packageName), limit)
        }.onFailure { Log.w(TAG, "owner query failed", it) }.getOrNull()
        if (!byOwner.isNullOrEmpty()) return byOwner
        // Fallback for media providers that won't filter by owner: our own file names.
        return runCatching {
            query(context, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("VC%"), limit)
        }.onFailure { Log.w(TAG, "name query failed", it) }.getOrDefault(emptyList())
    }

    private fun query(context: Context, selection: String, args: Array<String>, limit: Int): List<Uri> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val out = ArrayList<Uri>()
        context.contentResolver.query(
            collection,
            arrayOf(BaseColumns._ID),
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${BaseColumns._ID} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(BaseColumns._ID)
            while (out.size < limit && c.moveToNext()) {
                out += ContentUris.withAppendedId(collection, c.getLong(idCol))
            }
        }
        return out
    }

    /** MediaStore row id of [uri], the same whichever volume name the uri carries. */
    fun idOf(uri: Uri): Long? = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 }

    /** A small square-ish thumbnail, cached by the system. */
    fun thumbnail(context: Context, uri: Uri, px: Int): Bitmap =
        context.contentResolver.loadThumbnail(uri, Size(px, px), null)

    /** Decodes [uri] for full-screen viewing, long side at most [maxSide]. */
    fun load(context: Context, uri: Uri, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val s = maxSide.toFloat() / max(w, h)
            if (s < 1f) decoder.setTargetSize(max(1, (w * s).roundToInt()), max(1, (h * s).roundToInt()))
        }

    /** What the viewer's info panel shows about one photo. */
    data class Info(
        /** The look it was made with, from its EXIF ImageDescription (null for older photos). */
        val look: String?,
        /** When it was taken, epoch milliseconds. */
        val taken: Long?,
        val width: Int,
        val height: Int,
        val bytes: Long,
        /** MediaStore relative path, e.g. "DCIM/Camera/". */
        val folder: String?,
        /** Re-coloured from a photo in the gallery rather than shot. */
        val imported: Boolean,
    )

    /** Reads [Info] for [uri]; null if the photo can't be read. */
    fun info(context: Context, uri: Uri): Info? = runCatching {
        val cols = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val row = context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun long(i: Int) = if (c.isNull(i)) null else c.getLong(i)
            arrayOf<Any?>(c.getString(0), long(1), long(2), long(3), long(4), c.getString(5))
        } ?: return@runCatching null
        val description = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
        val name = row[0] as String?
        Info(
            look = description,
            taken = row[4] as Long?,
            width = (row[2] as Long?)?.toInt() ?: 0,
            height = (row[3] as Long?)?.toInt() ?: 0,
            bytes = row[1] as Long? ?: 0L,
            folder = row[5] as String?,
            imported = name?.startsWith(PhotoDeveloper.IMPORT_PREFIX) == true,
        )
    }.onFailure { Log.w(TAG, "info failed", it) }.getOrNull()

    /** Deletes one of our photos; throws SecurityException if the system must ask the user. */
    fun delete(context: Context, uri: Uri): Int = context.contentResolver.delete(uri, null, null)
}
