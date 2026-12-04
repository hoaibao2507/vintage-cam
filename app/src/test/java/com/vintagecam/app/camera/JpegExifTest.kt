package com.vintagecam.app.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Moving the EXIF block of the stand-in JPEG into the photo as it is written. */
class JpegExifTest {

    private fun seg(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xff.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    private val soi = byteArrayOf(0xff.toByte(), 0xd8.toByte())
    private val jfif = seg(0xe0, "JFIF\u0000\u0001\u0001".toByteArray())
    private val exif = seg(0xe1, "Exif\u0000\u0000MM\u0000*".toByteArray())
    private val xmp = seg(0xe1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray())
    private val scan = seg(0xda, byteArrayOf(1, 2, 3)) + byteArrayOf(9, 9, 0xff.toByte(), 0xd9.toByte())

    @Test
    fun findsTheExifSegmentAmongOthers() {
        assertArrayEquals(exif, JpegExif.app1(soi + jfif + xmp + exif + scan))
    }

    @Test
    fun noExifSegment() {
        assertNull(JpegExif.app1(soi + jfif + xmp + scan))
        assertNull(JpegExif.app1(byteArrayOf(1, 2, 3, 4)))
        // a segment that claims to run past the end
        assertNull(JpegExif.app1(soi + byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0x7f, 0)))
    }

    @Test
    fun splicesRightAfterTheStartMarker() {
        val photo = soi + jfif + scan
        // only the first `size` bytes of the encoder's buffer are the photo
        val buffer = photo + ByteArray(16)
        val out = ByteArrayOutputStream()
        JpegExif.writeWith(buffer, photo.size, exif, out)
        assertArrayEquals(soi + exif + jfif + scan, out.toByteArray())
        assertArrayEquals(exif, JpegExif.app1(out.toByteArray()))
    }

    @Test
    fun withoutASegmentTheBytesGoOutUnchanged() {
        val photo = soi + jfif + scan
        val out = ByteArrayOutputStream()
        JpegExif.writeWith(photo, photo.size, null, out)
        assertArrayEquals(photo, out.toByteArray())
    }
}
