package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConstantFpsControllerTest {

    private val fps = 60
    private val frame = 1_000_000_000L / fps
    private val long = 1_000_000_000L / 33
    private val mainRange = 71..12800
    private val teleRange = 143..6400

    private fun controller(): ConstantFpsController =
        ConstantFpsController(fps) { id -> if (id == "5") teleRange else mainRange }

    private fun ConstantFpsController.results(times: Int, exposureNs: Long, iso: Int, phys: String = "2"): Boolean =
        (1..times).map { onResult(exposureNs, iso, phys) }.any { it }

    private fun ConstantFpsController.lumas(times: Int, luma: Double): Boolean =
        (1..times).map { onLuma(luma) }.any { it }

    /** AE stretching the shutter at [iso] with the scene at [luma]; ends inside hold. */
    private fun held(iso: Int = 6400, luma: Double = 60.0, phys: String = "2"): ConstantFpsController =
        controller().also {
            it.lumas(5, luma)
            assertTrue(it.results(ConstantFpsController.ENTER_FRAMES, long, iso, phys))
        }

    @Test
    fun exposures_within_one_frame_never_hold() {
        val controller = controller()
        controller.lumas(5, 60.0)
        assertFalse(controller.results(100, frame, 6400))
        assertNull(controller.hold)
    }

    @Test
    fun sustained_long_exposure_with_a_known_luma_holds_the_shutter_at_one_frame() {
        val controller = controller()
        controller.lumas(5, 60.0)
        assertFalse(controller.results(ConstantFpsController.ENTER_FRAMES - 1, long, 6400))
        assertTrue(controller.onResult(long, 6400, "2"))
        val hold = assertNotNull(controller.hold)
        assertEquals(frame, hold.exposureNs)
        assertEquals(frame, hold.frameDurationNs)
    }

    @Test
    fun hold_starts_at_the_iso_that_keeps_ae_brightness() {
        val controller = controller()
        controller.lumas(5, 60.0)
        // 1/30 s at ISO 3000 is the same exposure product as 1/60 s at ISO 6000.
        controller.results(ConstantFpsController.ENTER_FRAMES, 1_000_000_000L / 30, 3000)
        val iso = assertNotNull(controller.hold).iso
        assertEquals(6000, iso)
    }

    @Test
    fun start_iso_is_clamped_to_the_active_sensors_ceiling() {
        val controller = controller()
        controller.lumas(5, 60.0)
        // Needs ISO 11520 but this is the 6400-ceiling tele sensor: darker, never above range.
        controller.results(ConstantFpsController.ENTER_FRAMES, long, 6400, phys = "5")
        assertEquals(teleRange.last, assertNotNull(controller.hold).iso)
    }

    @Test
    fun without_a_luma_there_is_nothing_to_hold_against() {
        val controller = controller()
        assertFalse(controller.results(20, long, 6400))
        assertNull(controller.hold)
    }

    @Test
    fun a_single_long_frame_does_not_engage_hold() {
        val controller = controller()
        controller.lumas(5, 60.0)
        repeat(10) {
            controller.onResult(long, 6400, "2")
            controller.onResult(frame, 6400, "2")
        }
        assertNull(controller.hold)
    }

    @Test
    fun a_darker_scene_raises_iso_in_bounded_steps() {
        val controller = held(iso = 3000, luma = 60.0)
        val start = controller.hold!!.iso
        assertTrue(controller.onLuma(30.0))
        val next = controller.hold!!.iso
        assertTrue(next > start)
        assertTrue(next <= start * ConstantFpsController.MAX_STEP + 1)
    }

    @Test
    fun a_brighter_scene_lowers_iso() {
        val controller = held(iso = 3000, luma = 60.0)
        val start = controller.hold!!.iso
        assertTrue(controller.onLuma(120.0))
        assertTrue(controller.hold!!.iso < start)
    }

    @Test
    fun luma_near_the_target_leaves_iso_alone() {
        val controller = held(luma = 60.0)
        assertFalse(controller.lumas(20, 60.5))
    }

    @Test
    fun iso_never_leaves_the_sensor_range() {
        val controller = held(iso = 12800, luma = 60.0)
        controller.lumas(200, 5.0)
        assertEquals(mainRange.last, controller.hold!!.iso)
    }

    @Test
    fun sustained_low_iso_returns_to_ae() {
        val controller = held(iso = 3000, luma = 60.0)
        // Bright scene drives ISO down to the exit threshold (max(2 * floor, ceiling / 8)).
        repeat(200) { controller.onLuma(200.0) }
        assertNull(controller.hold)
    }

    @Test
    fun a_brief_dip_does_not_return_to_ae() {
        val controller = held(iso = 3000, luma = 60.0)
        // One sample far brighter than the target pulls ISO down once; nothing sustained.
        controller.onLuma(200.0)
        assertNotNull(controller.hold)
    }

    @Test
    fun switching_physical_camera_returns_to_ae() {
        val controller = held()
        assertTrue(controller.onResult(frame, 6400, "3"))
        assertNull(controller.hold)
    }

    @Test
    fun the_new_sensor_re_enters_after_a_fresh_luma_and_long_frames() {
        val controller = held()
        controller.onResult(frame, 6400, "3")
        controller.lumas(5, 40.0)
        assertTrue(controller.results(ConstantFpsController.ENTER_FRAMES, long, 6400, phys = "3"))
        assertNotNull(controller.hold)
    }
}
