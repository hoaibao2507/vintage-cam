package com.vintagecam.app.camera

import java.io.OutputStream

/**
 * Moves an EXIF block between JPEG byte streams, so a photo gets its EXIF while it is written
 * instead of being read and written a second time to add it afterwards. Pure byte work.
 */
object JpegExif {

    /**
     * The whole APP1 "Exif" segment of [jpeg] (marker, length and payload), or null if it has
     * none. Only the header segments before the image data are searched.
     */
    fun app1(jpeg: ByteArray): ByteArray? {
        if (!isJpeg(jpeg)) return null
        var pos = 2
        while (pos + 4 <= jpeg.size && jpeg[pos] == MARK) {
            val marker = jpeg[pos + 1].toInt() and 0xff
            // start of scan: the header is over
            if (marker == SOS) return null
            val len = ((jpeg[pos + 2].toInt() and 0xff) shl 8) or (jpeg[pos + 3].toInt() and 0xff)
            val end = pos + 2 + len
            if (len < 2 || end > jpeg.size) return null
            if (marker == APP1 && hasExifHeader(jpeg, pos + 4, end)) return jpeg.copyOfRange(pos, end)
            pos = end
        }
        return null
    }

    /**
     * Writes the JPEG in [jpeg] (its first [size] bytes) to [out] with [segment] (from [app1])
     * right after the start-of-image marker, where EXIF readers expect it. Without a segment, or
     * if [jpeg] is not a JPEG, the bytes go out unchanged.
     */
    fun writeWith(jpeg: ByteArray, size: Int, segment: ByteArray?, out: OutputStream) {
        if (segment == null || size < 2 || !isJpeg(jpeg)) {
            out.write(jpeg, 0, size)
            return
        }
        out.write(jpeg, 0, 2)
        out.write(segment)
        out.write(jpeg, 2, size - 2)
    }

    private fun isJpeg(b: ByteArray) = b.size >= 4 && b[0] == MARK && (b[1].toInt() and 0xff) == SOI

    private fun hasExifHeader(b: ByteArray, from: Int, end: Int): Boolean {
        if (from + EXIF_HEADER.size > end) return false
        for (i in EXIF_HEADER.indices) if (b[from + i] != EXIF_HEADER[i]) return false
        return true
    }

    private const val MARK: Byte = 0xff.toByte()
    private const val SOI = 0xd8
    private const val APP1 = 0xe1
    private const val SOS = 0xda
    private val EXIF_HEADER = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
}
