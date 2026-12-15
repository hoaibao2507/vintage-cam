package com.vintagecam.app.camera

import com.vintagecam.filter.SubjectMask
import org.junit.Assert.assertEquals
import org.junit.Test

class SubjectFinderTest {

    @Test
    fun unrotateMaskRestoresOriginalCoordinates() {
        // Original 3x2 mask with a single 1 at (x=2, y=0)
        val w = 3; val h = 2
        val orig = FloatArray(w * h)
        orig[0 * w + 2] = 1f

        // 90° clockwise: (x=2, y=0) -> (x'=1, y'=2) in a 2x3 mask
        val r90 = FloatArray(2 * 3).apply { this[2 * 2 + 1] = 1f }
        val u90 = SubjectFinder.unrotateMask(SubjectMask(2, 3, r90), 90)
        assertEquals(w, u90.w); assertEquals(h, u90.h)
        assertEquals(1f, u90.data[0 * w + 2], 0f)
        assertEquals(1f, u90.data.sum(), 0f)

        // 270° clockwise: (x=2, y=0) -> (x'=0, y'=0) in a 2x3 mask
        val r270 = FloatArray(2 * 3).apply { this[0 * 2 + 0] = 1f }
        val u270 = SubjectFinder.unrotateMask(SubjectMask(2, 3, r270), 270)
        assertEquals(w, u270.w); assertEquals(h, u270.h)
        assertEquals(1f, u270.data[0 * w + 2], 0f)
        assertEquals(1f, u270.data.sum(), 0f)

        // 180° clockwise: (x=2, y=0) -> (x'=0, y'=1) in a 3x2 mask
        val r180 = FloatArray(3 * 2).apply { this[1 * 3 + 0] = 1f }
        val u180 = SubjectFinder.unrotateMask(SubjectMask(3, 2, r180), 180)
        assertEquals(w, u180.w); assertEquals(h, u180.h)
        assertEquals(1f, u180.data[0 * w + 2], 0f)
        assertEquals(1f, u180.data.sum(), 0f)
    }
}
