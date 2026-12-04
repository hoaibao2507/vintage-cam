package com.vintagecam.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure helpers behind the camera screen: icon turning. */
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
}
