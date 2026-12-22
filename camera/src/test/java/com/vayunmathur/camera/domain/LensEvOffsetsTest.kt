package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class LensEvOffsetsTest {
    private val offsets = LensEvOffsets(wide = 0.5f, main = -0.3f, tele = 0.2f)

    @Test
    fun stopsReturnTheirOwnOffset() {
        assertEquals(0.5f, offsets.evAt(0.5f, 0.5f), 1e-5f)
        assertEquals(-0.3f, offsets.evAt(1f, 0.5f), 1e-5f)
        assertEquals(0.2f, offsets.evAt(3f, 0.5f), 1e-5f)
    }

    @Test
    fun holdsOutsideTheOuterStops() {
        assertEquals(0.5f, offsets.evAt(0.3f, 0.5f), 1e-5f)
        assertEquals(0.2f, offsets.evAt(10f, 0.5f), 1e-5f)
    }

    @Test
    fun blendsInLogZoomBetweenStops() {
        // sqrt(3) is the log-midpoint of 1x and 3x
        assertEquals(-0.05f, offsets.evAt(1.7320508f, 0.5f), 1e-4f)
    }

    @Test
    fun lensWithoutWideStopStartsAtMain() {
        assertEquals(-0.3f, offsets.evAt(1f, 1f), 1e-5f)
        assertEquals(-0.3f, offsets.evAt(0.8f, 1f), 1e-5f)
    }

    @Test
    fun totalIsClampedToTheLensRange() {
        assertEquals(1f, offsets.totalEv(0.9f, 0.5f, 0.5f, -2f..1f), 1e-5f)
        assertEquals(0.6f, offsets.totalEv(0.9f, 1f, 0.5f, null), 1e-5f)
    }

    @Test
    fun encodeDecodeRoundTripsAndMalformedIsNeutral() {
        assertEquals(offsets, LensEvOffsets.decode(offsets.encode()))
        assertEquals(LensEvOffsets.NONE, LensEvOffsets.decode("1,2"))
        assertEquals(LensEvOffsets.NONE, LensEvOffsets.decode(null))
        assertEquals(LensEvOffsets(1f, -1f, 0f), LensEvOffsets.decode("5,-5,0"))
    }
}
