package com.vintagecam.app.camera

import kotlin.math.abs

/** Choosing the sensor's frame-rate range (plain pairs, so it can be unit-tested off the phone). */
object FrameRates {

    /** The top of the range used when nothing is capped: a normal viewfinder rate. */
    const val NORMAL_MAX = 30

    /**
     * From the camera's [supported] (lower, upper) ranges, the one with the highest top that is
     * still ≤ [cap]. Among those, the floor nearest half the top: low enough that auto exposure
     * may lengthen the shutter in the dark, high enough that the picture doesn't crawl.
     * Null if no range fits under the cap.
     */
    fun pick(supported: List<Pair<Int, Int>>, cap: Int): Pair<Int, Int>? {
        val fitting = supported.filter { it.second <= cap && it.first <= it.second }
        val top = fitting.maxOfOrNull { it.second } ?: return null
        return fitting.filter { it.second == top }
            .minWith(compareBy<Pair<Int, Int>> { abs(it.first * 2 - top) }.thenBy { it.first })
    }
}
