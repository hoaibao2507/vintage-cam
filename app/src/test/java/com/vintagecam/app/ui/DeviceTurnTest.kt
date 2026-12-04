package com.vintagecam.app.ui

import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.JpegQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure helpers behind the camera screen: icon turning and the photo-count estimate. */
class DeviceTurnTest {

    @Test
    fun turnChangesOnlyWellPastTheDiagonal() {
        assertEquals(0, DeviceTurn.next(0, 10))
        assertEquals(0, DeviceTurn.next(0, 50)) // just past 45°: not yet
        assertEquals(90, DeviceTurn.next(0, 65))
        assertEquals(90, DeviceTurn.next(90, 40)) // and back the same way
        assertEquals(0, DeviceTurn.next(90, 25))
        assertEquals(270, DeviceTurn.next(0, 290))
        assertEquals(0, DeviceTurn.next(270, 350))
        assertEquals(180, DeviceTurn.next(90, 185))
    }

    @Test
    fun iconsTurnTheShortWay() {
        // phone turned clockwise: icons turn counter-clockwise to stay upright
        assertEquals(-90f, DeviceTurn.iconAngle(0f, 90), 0f)
        assertEquals(90f, DeviceTurn.iconAngle(0f, 270), 0f)
        // 270° → 0°: a quarter turn back, not three quarters
        assertEquals(0f, DeviceTurn.iconAngle(90f, 0), 0f)
        assertEquals(-180f, DeviceTurn.iconAngle(-90f, 180), 0f)
        assertEquals(-270f, DeviceTurn.iconAngle(-180f, 270), 0f)
    }

    @Test
    fun photoSizesFollowTheCrop() {
        assertEquals(2592 to 1944, ShotEstimate.pixels(2592, AspectRatio.R4_3))
        assertEquals(2592 to 1728, ShotEstimate.pixels(2592, AspectRatio.R3_2))
        assertEquals(1944 to 1944, ShotEstimate.pixels(2592, AspectRatio.R1_1))
        assertEquals(4000 to 2250, ShotEstimate.pixels(4000, AspectRatio.R16_9))
    }

    @Test
    fun shotEstimateIsPlausible() {
        val gb = 1_000_000_000L
        val fine = ShotEstimate.shotsLeft(10 * gb, 2592, AspectRatio.R4_3, JpegQuality.HIGH)
        // a 5 MP photo at high quality is a few MB: a few thousand in 10 GB
        assertTrue("$fine", fine in 2_000..6_000)
        assertTrue(ShotEstimate.shotsLeft(10 * gb, 2592, AspectRatio.R4_3, JpegQuality.OLD) > fine)
        assertEquals(0, ShotEstimate.shotsLeft(100_000_000L, 4000, AspectRatio.R4_3, JpegQuality.HIGH))
    }
}
