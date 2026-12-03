package com.vintagecam.app.ui

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.vintagecam.app.camera.Gallery

/** One photo in the in-app film strip: just taken (maybe still saving) or read back from the gallery. */
@Immutable
data class Photo(
    /** Stable identity: a session counter for new shots, a negative number for stored photos. */
    val key: Long,
    /** null while the photo is still being developed and saved. */
    val uri: Uri?,
    /** Developed copy kept in memory for instant display; null = load it from [uri]. */
    val preview: ImageBitmap?,
) {
    val mediaId: Long? get() = uri?.let { Gallery.idOf(it) }
}

/** In-memory previews kept for this many of the newest photos; older ones load from the gallery. */
private const val KEEP_PREVIEWS = 4

/**
 * Combines the session's photos with what the gallery holds ([stored], newest first):
 * shots still saving come first, previews already in memory are kept, and photos deleted
 * outside the app drop out.
 */
fun mergePhotos(current: List<Photo>, stored: List<Uri>): List<Photo> {
    val known = HashMap<Long, Photo>()
    current.forEach { p -> p.mediaId?.let { known[it] = p } }
    val storedIds = stored.mapNotNull { Gallery.idOf(it) }.toHashSet()
    // Still saving, or saved by this session after the gallery was read: keep them on top.
    val fresh = current.filter { p -> p.uri == null || (p.key > 0 && p.mediaId !in storedIds) }
    val fromGallery = stored.map { u ->
        val id = Gallery.idOf(u)
        id?.let { known[it] } ?: Photo(key = -1L - (id ?: u.hashCode().toLong().and(0x7fffffff)), uri = u, preview = null)
    }
    return trimPreviews(fresh + fromGallery)
}

/**
 * Shows [picture] for the new shot [key]. If the shot is already listed its picture is replaced,
 * unless [replace] is false (a postview snapshot must not cover the developed preview that
 * beat it there); otherwise the shot is added on top.
 */
fun withShotPicture(photos: List<Photo>, key: Long, picture: ImageBitmap, replace: Boolean): List<Photo> {
    val i = photos.indexOfFirst { it.key == key }
    if (i < 0) return trimPreviews(listOf(Photo(key, null, picture)) + photos)
    if (!replace) return photos
    return photos.toMutableList().also { it[i] = it[i].copy(preview = picture) }
}

/** Drops in-memory previews beyond the newest few, once those photos can load from the gallery. */
fun trimPreviews(photos: List<Photo>): List<Photo> =
    photos.mapIndexed { i, p -> if (i >= KEEP_PREVIEWS && p.preview != null && p.uri != null) p.copy(preview = null) else p }
