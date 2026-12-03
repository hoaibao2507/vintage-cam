package com.vintagecam.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PhotoDeveloper.cropSize]: the saved photo's frame for each aspect ratio. */
class CropSizeTest {

    @Test
    fun sameRatioIsLeftAlone() {
        assertEquals(4000 to 3000, PhotoDeveloper.cropSize(4000, 3000, 4, 3))
        assertEquals(3000 to 4000, PhotoDeveloper.cropSize(3000, 4000, 4, 3))
    }

    @Test
    fun widerRatioCutsTheShortSide() {
        assertEquals(4000 to 2250, PhotoDeveloper.cropSize(4000, 3000, 16, 9))
        // portrait keeps portrait
        assertEquals(2250 to 4000, PhotoDeveloper.cropSize(3000, 4000, 16, 9))
    }

    @Test
    fun squareCutsTheLongSide() {
        assertEquals(3000 to 3000, PhotoDeveloper.cropSize(4000, 3000, 1, 1))
        assertEquals(3000 to 3000, PhotoDeveloper.cropSize(3000, 4000, 1, 1))
    }

    @Test
    fun narrowerSourceCutsTheLongSide() {
        // a 16:9 sensor frame asked for 4:3
        assertEquals(2560 to 1920, PhotoDeveloper.cropSize(3413, 1920, 4, 3))
    }

    @Test
    fun cropNeverExceedsThePicture() {
        for (w in listOf(1, 2, 7, 640, 4000)) for (h in listOf(1, 3, 480, 3000)) {
            for ((l, s) in listOf(4 to 3, 16 to 9, 1 to 1, 3 to 2)) {
                val (cw, ch) = PhotoDeveloper.cropSize(w, h, l, s)
                assertTrue("$w×$h at $l:$s gave $cw×$ch", cw in 1..w && ch in 1..h)
            }
        }
    }
}
