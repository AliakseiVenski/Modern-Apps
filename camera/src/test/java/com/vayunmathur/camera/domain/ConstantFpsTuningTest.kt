package com.vayunmathur.camera.domain

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConstantFpsTuningTest {

    @Test
    fun defaults_keep_the_original_loop_behaviour() {
        val tuning = ConstantFpsTuning.DEFAULT
        assertEquals(3, tuning.enterFrames)
        assertEquals(0.04, tuning.deadBand)
        assertEquals(1.5f, tuning.releaseBrightnessFactor)
        // ~15 luma samples per second: 3 EV/s is ~15% per sample, 1 s is 15 samples.
        assertTrue(tuning.maxStep in 1.14..1.16, "maxStep ${tuning.maxStep}")
        assertEquals(15, tuning.exitSamples)
    }

    @Test
    fun encode_round_trips() {
        val tuning = ConstantFpsTuning(
            enterFrames = 5, evPerSecond = 1.5f, deadBandPercent = 7,
            releaseBrightnessFactor = 2.3f, releaseDelaySeconds = 2.4f, samplesPerSecond = 24,
        )
        assertEquals(tuning, ConstantFpsTuning.decode(tuning.encode()))
    }

    @Test
    fun a_value_saved_before_the_rate_existed_keeps_its_knobs() {
        val tuning = ConstantFpsTuning.decode("5,1.5,7,2.3,2.4")
        assertEquals(5, tuning.enterFrames)
        assertEquals(2.3f, tuning.releaseBrightnessFactor)
        assertEquals(ConstantFpsTuning.DEFAULT.samplesPerSecond, tuning.samplesPerSecond)
    }

    @Test
    fun speed_and_delay_keep_their_per_second_meaning_at_any_rate() {
        val fast = ConstantFpsTuning(samplesPerSecond = 30)
        val slow = ConstantFpsTuning(samplesPerSecond = 5)
        // 3 EV per second either way: 30 small steps or 5 big ones.
        assertEquals(8.0, fast.maxStep.pow(30), 1e-6)
        assertEquals(8.0, slow.maxStep.pow(5), 1e-6)
        // 1 s of bright light either way.
        assertEquals(30, fast.exitSamples)
        assertEquals(5, slow.exitSamples)
        assertEquals(33L, fast.sampleIntervalMs)
        assertEquals(200L, slow.sampleIntervalMs)
    }

    @Test
    fun missing_or_malformed_text_falls_back_to_defaults() {
        assertEquals(ConstantFpsTuning.DEFAULT, ConstantFpsTuning.decode(null))
        assertEquals(ConstantFpsTuning.DEFAULT, ConstantFpsTuning.decode(""))
        assertEquals(ConstantFpsTuning.DEFAULT, ConstantFpsTuning.decode("3,3.0,4,50"))
        assertEquals(ConstantFpsTuning.DEFAULT, ConstantFpsTuning.decode("3,fast,4,50,1.0"))
        assertEquals(ConstantFpsTuning.DEFAULT, ConstantFpsTuning.decode("3,NaN,4,50,1.0"))
    }

    @Test
    fun out_of_range_values_are_clamped() {
        val tuning = ConstantFpsTuning.decode("0,99,0,100,-1,500")
        assertEquals(ConstantFpsTuning.SAMPLES_PER_SECOND_RANGE.last, tuning.samplesPerSecond)
        assertEquals(ConstantFpsTuning.ENTER_FRAMES_RANGE.first, tuning.enterFrames)
        assertEquals(ConstantFpsTuning.EV_PER_SECOND_RANGE.endInclusive, tuning.evPerSecond)
        assertEquals(ConstantFpsTuning.DEAD_BAND_PERCENT_RANGE.first, tuning.deadBandPercent)
        assertEquals(
            ConstantFpsTuning.RELEASE_BRIGHTNESS_FACTOR_RANGE.endInclusive,
            tuning.releaseBrightnessFactor,
        )
        assertEquals(ConstantFpsTuning.RELEASE_DELAY_SECONDS_RANGE.start, tuning.releaseDelaySeconds)
    }

    @Test
    fun the_controller_uses_the_tuned_take_over_count() {
        val fast = ConstantFpsController(60, { 71..12800 }, ConstantFpsTuning(enterFrames = 1))
        fast.onLuma(60.0)
        assertTrue(fast.onResult(1_000_000_000L / 33, 400, "2"))
        assertNotNull(fast.hold)

        val slow = ConstantFpsController(60, { 71..12800 }, ConstantFpsTuning(enterFrames = 5))
        slow.onLuma(60.0)
        repeat(4) { slow.onResult(1_000_000_000L / 33, 400, "2") }
        assertNull(slow.hold)
        assertTrue(slow.onResult(1_000_000_000L / 33, 400, "2"))
    }
}
