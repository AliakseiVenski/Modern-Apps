package com.vayunmathur.camera.domain

import kotlin.math.abs

/**
 * Constant frame rate for video: the camera must never stretch the shutter
 * past one frame (1/fps), so the frame rate holds in the dark and the image
 * gets darker/noisier instead.
 *
 * A fixed `CONTROL_AE_TARGET_FPS_RANGE` alone is not enough: some HALs (Pixel
 * while recording, and on the ultrawide/tele sensors whose ISO ceiling is
 * lower) still lengthen the exposure once ISO is exhausted. This controller
 * watches capture results and switches the request between plain AE and
 * exposure-time-priority AE (Android 16 hybrid AE: the shutter is held at
 * [priorityExposureNs], AE adjusts only ISO):
 *
 * - Plain AE: [ENTER_FRAMES] consecutive results with an exposure longer than
 *   one frame enter priority. The ISO AE used at that moment, halved
 *   (floored at [MIN_EXIT_ISO]), becomes the exit threshold.
 * - Priority: after [fps] results (about one second), half a second of
 *   results whose ISO at the held shutter stays under the exit threshold
 *   means the scene is several times brighter than when AE stretched the
 *   shutter (the held-shutter ISO is always above the entry ISO for that
 *   same scene), so plain AE returns. Only results that actually carry the
 *   held shutter count, so pipeline lag after the switch is ignored.
 * - A change of active physical camera (logical multi-camera zoom crossing a
 *   lens) returns to plain AE: ISO levels of one sensor say nothing about
 *   another, and a still-dark scene re-enters within [ENTER_FRAMES].
 *
 * Pure: no Android types, one instance per session, fed from one thread.
 */
class ConstantFpsController(val fps: Int) {
    val frameDurationNs: Long = NANOS_PER_SECOND / fps

    /** Exposure time to hold with exposure-time-priority AE, or null for plain AE. */
    var priorityExposureNs: Long? = null
        private set

    private var activePhysicalId: String? = null
    private var longFrames = 0
    private var priorityFrames = 0
    private var brightFrames = 0
    private var exitIso = 0

    /**
     * Feeds one capture result. Returns true when [priorityExposureNs]
     * changed, i.e. the repeating request must be rebuilt.
     */
    fun onResult(exposureNs: Long?, iso: Int?, activePhysicalId: String?): Boolean {
        if (activePhysicalId != null && activePhysicalId != this.activePhysicalId) {
            val switched = this.activePhysicalId != null
            this.activePhysicalId = activePhysicalId
            if (switched) {
                longFrames = 0
                if (priorityExposureNs != null) {
                    priorityExposureNs = null
                    return true
                }
            }
        }
        if (exposureNs == null || iso == null) return false
        return if (priorityExposureNs == null) checkEnter(exposureNs, iso) else checkExit(exposureNs, iso)
    }

    private fun checkEnter(exposureNs: Long, iso: Int): Boolean {
        longFrames = if (exposureNs > frameDurationNs + tolerance) longFrames + 1 else 0
        if (longFrames < ENTER_FRAMES) return false
        priorityExposureNs = frameDurationNs
        exitIso = maxOf(iso / 2, MIN_EXIT_ISO)
        longFrames = 0
        priorityFrames = 0
        brightFrames = 0
        return true
    }

    private fun checkExit(exposureNs: Long, iso: Int): Boolean {
        priorityFrames++
        val held = abs(exposureNs - frameDurationNs) <= tolerance
        brightFrames = if (held && priorityFrames > fps && iso < exitIso) brightFrames + 1 else 0
        if (brightFrames < fps / 2) return false
        priorityExposureNs = null
        brightFrames = 0
        return true
    }

    private val tolerance: Long get() = frameDurationNs / 20

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000L

        /** Consecutive over-long exposures before priority engages (~50-100 ms at 30-60 fps). */
        const val ENTER_FRAMES = 3

        /**
         * Lowest exit threshold: at 1/30-1/60 s an ISO this low is bright
         * light where plain AE never needs a longer shutter. Without it a
         * low entry ISO could pin priority on and overexpose bright scenes.
         */
        const val MIN_EXIT_ISO = 200
    }
}
