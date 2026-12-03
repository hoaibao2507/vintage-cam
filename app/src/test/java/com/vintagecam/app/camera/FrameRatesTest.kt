package com.vintagecam.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRatesTest {

    /** A typical rear camera's list. */
    private val ranges = listOf(15 to 15, 7 to 15, 7 to 24, 24 to 24, 15 to 30, 7 to 30, 30 to 30, 30 to 60)

    @Test
    fun takesTheHighestTopUnderTheCap() {
        assertEquals(24, FrameRates.pick(ranges, 24)!!.second)
        assertEquals(15, FrameRates.pick(ranges, 15)!!.second)
        assertEquals(15, FrameRates.pick(ranges, 20)!!.second)
    }

    @Test
    fun prefersAFloorNearHalfTheTop() {
        // 15 is half of 30: AE may slow down in the dark, but not to a crawl
        assertEquals(15 to 30, FrameRates.pick(ranges, FrameRates.NORMAL_MAX))
        assertEquals(7 to 24, FrameRates.pick(ranges, 24))
        assertEquals(7 to 15, FrameRates.pick(ranges, 15))
    }

    @Test
    fun fixedRangeWhenThatIsAllThereIs() {
        assertEquals(30 to 30, FrameRates.pick(listOf(30 to 30, 60 to 60), 30))
    }

    @Test
    fun nothingFitsUnderTheCap() {
        assertNull(FrameRates.pick(listOf(30 to 30), 24))
        assertNull(FrameRates.pick(emptyList(), 30))
    }

    @Test
    fun ignoresMalformedRanges() {
        assertEquals(10 to 20, FrameRates.pick(listOf(25 to 20, 10 to 20), 24))
    }
}
