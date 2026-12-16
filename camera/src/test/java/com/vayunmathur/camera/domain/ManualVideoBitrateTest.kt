package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManualVideoBitrateTest {

    @Test
    fun ranges_match_slider_spec() {
        assertEquals(10..50, ManualVideoBitrate.rangeMbps(VideoQualityTier.UHD))
        assertEquals(5..30, ManualVideoBitrate.rangeMbps(VideoQualityTier.FHD))
        assertNull(ManualVideoBitrate.rangeMbps(VideoQualityTier.HD))
    }

    @Test
    fun stop_zero_is_auto_and_stops_cover_every_mbps() {
        assertEquals(42, ManualVideoBitrate.stopCount(VideoQualityTier.UHD))
        assertEquals(27, ManualVideoBitrate.stopCount(VideoQualityTier.FHD))
        assertNull(ManualVideoBitrate.mbpsAt(VideoQualityTier.UHD, 0))
        assertEquals(10, ManualVideoBitrate.mbpsAt(VideoQualityTier.UHD, 1))
        assertEquals(50, ManualVideoBitrate.mbpsAt(VideoQualityTier.UHD, 41))
        assertEquals(30, ManualVideoBitrate.mbpsAt(VideoQualityTier.FHD, 26))
    }

    @Test
    fun stop_round_trips_and_clamps_out_of_range_values() {
        assertEquals(0, ManualVideoBitrate.stopFor(VideoQualityTier.UHD, null))
        assertEquals(1, ManualVideoBitrate.stopFor(VideoQualityTier.UHD, 10))
        assertEquals(41, ManualVideoBitrate.stopFor(VideoQualityTier.UHD, 50))
        assertEquals(41, ManualVideoBitrate.stopFor(VideoQualityTier.UHD, 99))
        assertEquals(1, ManualVideoBitrate.stopFor(VideoQualityTier.FHD, 1))
        assertEquals(50, ManualVideoBitrate.mbpsAt(VideoQualityTier.UHD, 999))
    }

    @Test
    fun manual_value_replaces_auto_bitrate_when_nothing_forced() {
        val auto = AdaptiveVideoBitratePolicy.decide(
            AdaptiveBitrateInput(
                VideoQualityTier.UHD, SceneMotion.STATIC, Long.MAX_VALUE, ThermalPressure.NORMAL, false,
            )
        )
        val manual = ManualVideoBitrate.applyTo(auto, 20)
        assertEquals(20_000_000, manual.bitrateBps)
        assertFalse(manual.boosted)
    }

    @Test
    fun storage_or_thermal_reduction_still_caps_manual_value() {
        val auto = AdaptiveVideoBitratePolicy.decide(
            AdaptiveBitrateInput(
                VideoQualityTier.UHD, SceneMotion.HIGH_MOTION, Long.MAX_VALUE, ThermalPressure.SEVERE, false,
            )
        )
        assertTrue(auto.reductions.isNotEmpty())
        val manual = ManualVideoBitrate.applyTo(auto, 50)
        assertEquals(minOf(50_000_000, auto.bitrateBps), manual.bitrateBps)
    }
}
