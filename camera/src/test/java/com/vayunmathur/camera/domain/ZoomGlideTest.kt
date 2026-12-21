package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZoomGlideTest {

    @Test
    fun release_at_the_current_ratio_does_not_glide() {
        assertFalse(ZoomGlide.shouldGlide(1f, 1f))
        assertFalse(ZoomGlide.shouldGlide(1f, 1.005f))
        assertTrue(ZoomGlide.shouldGlide(1f, 3f))
        assertFalse(ZoomGlide.shouldGlide(0f, 3f))
    }

    @Test
    fun glide_starts_and_ends_exactly_on_the_endpoints() {
        assertEquals(0.5f, ZoomGlide.ratioAt(0.5f, 3f, 0f), 1e-5f)
        assertEquals(3f, ZoomGlide.ratioAt(0.5f, 3f, 1f))
        assertEquals(3f, ZoomGlide.ratioAt(0.5f, 3f, 1.5f))
    }

    @Test
    fun glide_is_monotonic_and_symmetric_in_log_space() {
        val up = (0..10).map { ZoomGlide.ratioAt(1f, 4f, it / 10f) }
        assertTrue(up.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(2f, ZoomGlide.ratioAt(1f, 4f, 0.5f), 1e-4f)
        val down = (0..10).map { ZoomGlide.ratioAt(4f, 1f, it / 10f) }
        assertTrue(down.zipWithNext().all { (a, b) -> b <= a })
    }

    @Test
    fun longer_hops_take_longer_but_never_past_the_cap() {
        val short = ZoomGlide.durationMs(1f, 2f)
        val long = ZoomGlide.durationMs(0.5f, 3f)
        assertTrue(long > short)
        assertEquals(800L, ZoomGlide.durationMs(0.5f, 1000f))
    }
}
