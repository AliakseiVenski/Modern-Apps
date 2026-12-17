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

    /** AE stretching the shutter to 1/33 s at [iso] with the scene at [luma]; ends inside hold. */
    private fun held(iso: Int = 6400, luma: Double = 60.0, phys: String = "2"): ConstantFpsController =
        controller().also {
            it.lumas(5, luma)
            assertTrue(it.results(ConstantFpsTuning.DEFAULT.enterFrames, long, iso, phys))
        }

    /**
     * Feeds [samples] lumas of a scene [brightness] times as bright as at entry: luma is linear
     * in the requested exposure product and clips at 255, like a real frame.
     */
    private fun ConstantFpsController.scene(samples: Int, brightness: Double, entryProduct: Double): Boolean =
        (1..samples).map {
            val h = hold
            val luma = if (h == null) {
                60.0 * brightness
            } else {
                60.0 * brightness * h.iso * h.exposureNs / entryProduct
            }
            onLuma(luma.coerceAtMost(255.0))
        }.any { it }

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
        assertFalse(controller.results(ConstantFpsTuning.DEFAULT.enterFrames - 1, long, 6400))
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
        controller.results(ConstantFpsTuning.DEFAULT.enterFrames, 1_000_000_000L / 30, 3000)
        assertEquals(6000, assertNotNull(controller.hold).iso)
    }

    @Test
    fun start_iso_is_clamped_to_the_active_sensors_ceiling() {
        val controller = controller()
        controller.lumas(5, 60.0)
        // Needs ISO 11636 but this is the 6400-ceiling tele sensor: darker, never above range.
        controller.results(ConstantFpsTuning.DEFAULT.enterFrames, long, 6400, phys = "5")
        val hold = assertNotNull(controller.hold)
        assertEquals(teleRange.last, hold.iso)
        assertEquals(frame, hold.exposureNs)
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
        assertTrue(next <= start * ConstantFpsTuning.DEFAULT.maxStep + 1)
    }

    @Test
    fun a_brighter_scene_lowers_iso_first() {
        val controller = held(iso = 3000, luma = 60.0)
        val start = controller.hold!!.iso
        assertTrue(controller.onLuma(120.0))
        assertTrue(controller.hold!!.iso < start)
        assertEquals(frame, controller.hold!!.exposureNs)
    }

    @Test
    fun luma_near_the_target_leaves_the_exposure_alone() {
        val controller = held(luma = 60.0)
        assertFalse(controller.lumas(20, 60.5))
    }

    @Test
    fun iso_never_goes_above_the_sensor_range() {
        val controller = held(iso = 12800, luma = 60.0)
        controller.lumas(200, 5.0)
        assertEquals(mainRange.last, controller.hold!!.iso)
        assertEquals(frame, controller.hold!!.exposureNs)
    }

    @Test
    fun moderate_iso_never_returns_to_ae() {
        // Recording logs showed the HAL at 1/50 s with ISO only 150-850: a long shutter at a
        // modest ISO is exactly what must stay held, or hold and AE alternate every ~1.5 s.
        val controller = held(iso = 668, luma = 60.0)
        assertFalse(controller.lumas(300, 60.0))
        assertNotNull(controller.hold)
    }

    // Entry at ISO 323 with a 1/33 s shutter: the take-over point is ISO 323 at 1/60 s, so the
    // default 1.5x release needs the scene ~2.7x brighter than at entry (323 * long / release).

    @Test
    fun light_past_the_release_factor_hands_back_to_ae() {
        // Pointing from a room at a window: AE takes over and trades shutter and ISO itself,
        // long before ISO would have to reach the sensor floor.
        val controller = held(iso = 323, luma = 60.0)
        assertTrue(controller.scene(200, 3.0, 323.0 * long))
        assertNull(controller.hold)
    }

    @Test
    fun light_short_of_the_release_factor_stays_held() {
        val controller = held(iso = 323, luma = 60.0)
        controller.scene(200, 2.0, 323.0 * long)
        val hold = assertNotNull(controller.hold)
        assertEquals(frame, hold.exposureNs)
    }

    @Test
    fun the_iso_floor_shortens_the_shutter_before_a_late_release() {
        // A high release factor keeps the hold into light where ISO is already at the floor:
        // the shutter gets faster there instead of overexposing at one frame.
        val controller =
            ConstantFpsController(fps, { mainRange }, ConstantFpsTuning(releaseBrightnessFactor = 4f))
        controller.lumas(5, 60.0)
        assertTrue(controller.results(ConstantFpsTuning.DEFAULT.enterFrames, long, 100))
        controller.scene(200, 5.0, 100.0 * long)
        val hold = assertNotNull(controller.hold)
        assertEquals(mainRange.first, hold.iso)
        // Needs ~1/118 s at ISO 71; the loop settles inside its 4% dead band.
        assertTrue(hold.exposureNs < frame * 0.65, "exposure ${hold.exposureNs}")
        assertTrue(hold.exposureNs > frame * 0.4, "exposure ${hold.exposureNs}")
    }

    @Test
    fun the_hold_carries_aes_digital_gain() {
        val controller = controller()
        controller.lumas(5, 60.0)
        repeat(ConstantFpsTuning.DEFAULT.enterFrames) { controller.onResult(long, 400, "2", postRawBoost = 180) }
        assertEquals(180, assertNotNull(controller.hold).postRawBoost)
    }

    @Test
    fun release_is_measured_after_the_loop_corrects_a_darker_manual_rendering() {
        // Manual frames 1.5x darker than AE's at the same ISO/shutter (no digital gain): the loop
        // settles at 1.5x the entry exposure, and a window 3x brighter still hands back to AE.
        val controller = held(iso = 323, luma = 60.0)
        val darkerEntry = 323.0 * long * 1.5
        controller.scene(100, 1.0, darkerEntry)
        assertNotNull(controller.hold)
        assertTrue(controller.scene(200, 3.0, darkerEntry))
        assertNull(controller.hold)
    }

    @Test
    fun a_much_brighter_scene_returns_to_ae() {
        val controller = held(iso = 323, luma = 60.0)
        assertTrue(controller.scene(200, 50.0, 323.0 * long))
        assertNull(controller.hold)
    }

    @Test
    fun a_brief_bright_spell_does_not_return_to_ae() {
        val controller = held(iso = 323, luma = 60.0)
        val entryProduct = 323.0 * long
        // The exposure walks past the release point on sample 8, so 10 bright samples and the
        // few needed to climb back count well under the 15-sample release delay.
        controller.scene(10, 50.0, entryProduct)
        controller.scene(100, 1.0, entryProduct)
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
        assertTrue(controller.results(ConstantFpsTuning.DEFAULT.enterFrames, long, 6400, phys = "3"))
        assertNotNull(controller.hold)
    }
}
