package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConstantFpsControllerTest {

    private val fps = 60
    private val frame = 1_000_000_000L / fps
    private val long = 1_000_000_000L / 33

    private fun ConstantFpsController.feed(times: Int, exposureNs: Long, iso: Int, phys: String = "2"): Boolean =
        (1..times).map { onResult(exposureNs, iso, phys) }.any { it }

    private fun enteredController(entryIso: Int = 6400): ConstantFpsController =
        ConstantFpsController(fps).also {
            assertTrue(it.feed(ConstantFpsController.ENTER_FRAMES, long, entryIso))
        }

    @Test
    fun exposures_within_one_frame_stay_in_plain_ae() {
        val controller = ConstantFpsController(fps)
        assertFalse(controller.feed(100, frame, 6400))
        assertNull(controller.priorityExposureNs)
    }

    @Test
    fun sustained_long_exposure_holds_the_shutter_at_one_frame() {
        val controller = ConstantFpsController(fps)
        assertFalse(controller.feed(ConstantFpsController.ENTER_FRAMES - 1, long, 6400))
        assertTrue(controller.onResult(long, 6400, "2"))
        assertEquals(frame, controller.priorityExposureNs)
    }

    @Test
    fun a_single_long_frame_does_not_engage_priority() {
        val controller = ConstantFpsController(fps)
        repeat(10) {
            controller.onResult(long, 6400, "2")
            controller.onResult(frame, 6400, "2")
        }
        assertNull(controller.priorityExposureNs)
    }

    @Test
    fun results_still_carrying_the_old_long_shutter_never_exit() {
        val controller = enteredController()
        // Pipeline lag: bright-looking ISO but the held shutter is not applied yet.
        assertFalse(controller.feed(10 * fps, long, 100))
        assertEquals(frame, controller.priorityExposureNs)
    }

    @Test
    fun priority_exits_only_after_a_second_plus_half_a_second_of_a_brighter_scene() {
        val controller = enteredController(entryIso = 6400)
        // Still dark: ISO at the held shutter stays above 6400 / 2.
        assertFalse(controller.feed(5 * fps, frame, 5000))
        // Brighter by 2x+: exits once the bright run reaches half a second.
        assertFalse(controller.feed(fps / 2 - 1, frame, 3000))
        assertTrue(controller.onResult(frame, 3000, "2"))
        assertNull(controller.priorityExposureNs)
    }

    @Test
    fun bright_results_inside_the_first_second_do_not_exit() {
        val controller = enteredController(entryIso = 6400)
        assertFalse(controller.feed(fps, frame, 100))
        assertEquals(frame, controller.priorityExposureNs)
    }

    @Test
    fun exit_threshold_never_drops_below_the_floor() {
        val controller = enteredController(entryIso = 100)
        // Entry ISO 100 would halve to 50; the floor keeps exits reachable.
        assertTrue(controller.feed(2 * fps, frame, ConstantFpsController.MIN_EXIT_ISO - 1))
        assertNull(controller.priorityExposureNs)
    }

    @Test
    fun switching_physical_camera_returns_to_plain_ae() {
        val controller = enteredController()
        assertTrue(controller.onResult(frame, 6400, "3"))
        assertNull(controller.priorityExposureNs)
        // The new sensor re-enters on its own long exposures.
        assertTrue(controller.feed(ConstantFpsController.ENTER_FRAMES, long, 6400, phys = "3"))
        assertEquals(frame, controller.priorityExposureNs)
    }
}
