package com.vayunmathur.camera.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Constant frame rate for video: the shutter must never be longer than one
 * frame (1/fps), so the frame rate holds in the dark and the image gets
 * darker/noisier instead.
 *
 * A fixed `CONTROL_AE_TARGET_FPS_RANGE` alone is not enough: Pixel HALs still
 * lengthen the exposure once ISO is exhausted (while recording, and on the
 * ultrawide/tele sensors whose ISO tops out lower), and none of them
 * advertises exposure-time-priority AE. So the controller takes over
 * exposure itself while that happens:
 *
 * - AE: the HAL meters. [onResult] counts consecutive results with an
 *   exposure longer than one frame, [onLuma] keeps a smoothed mean luma of
 *   the frames AE produced. After [ENTER_FRAMES] long results (and a known
 *   luma) the controller enters [hold]: manual exposure at exactly one
 *   frame, with the ISO that gives AE's brightness (`iso * exposure / frame`,
 *   clamped to the active physical camera's range; a lower ceiling simply
 *   means a darker image). The luma AE produced becomes the target.
 * - Hold: every luma sample nudges ISO toward the target luma
 *   (multiplicative, small steps, dead band) so scene changes are followed
 *   without AE. The HAL stretches the shutter even at modest ISO (about
 *   1/50 s at ISO 150-850 while recording), so low ISO alone never ends a
 *   hold. It ends only when ISO is at the sensor's floor and the scene is
 *   still more than [EXIT_MARGIN] brighter than the target for
 *   [EXIT_SAMPLES] samples: nothing darker is possible at 1/fps, so AE has
 *   to shorten the shutter itself and will not re-enter.
 * - A change of active physical camera (logical multi-camera zoom crossing a
 *   lens) returns to AE: ISO limits and luma of one sensor say nothing about
 *   another; a still-dark scene re-enters within [ENTER_FRAMES].
 *
 * Pure: no Android types, one instance per session, fed from one thread.
 * [isoRangeFor] gives the sensitivity range of a physical camera id (null id
 * or unknown = the logical camera's range); null when no range is known, in
 * which case the controller never enters hold.
 */
class ConstantFpsController(
    val fps: Int,
    private val isoRangeFor: (physicalId: String?) -> IntRange?,
) {
    /** Manual exposure to request while holding the frame rate. */
    data class Hold(val exposureNs: Long, val frameDurationNs: Long, val iso: Int)

    val frameDurationNs: Long = NANOS_PER_SECOND / fps

    /** The manual exposure to request, or null while the HAL's AE runs. */
    var hold: Hold? = null
        private set

    private var activePhysicalId: String? = null
    private var longFrames = 0
    private var aeLuma: Double? = null
    private var targetLuma = 0.0
    private var darkSamples = 0
    private var brightSamples = 0

    private val tolerance: Long get() = frameDurationNs / 20

    /**
     * Feeds one capture result. Returns true when [hold] changed, i.e. the
     * repeating request must be rebuilt.
     */
    fun onResult(exposureNs: Long?, iso: Int?, activePhysicalId: String?): Boolean {
        var changed = false
        if (activePhysicalId != null && activePhysicalId != this.activePhysicalId) {
            val switched = this.activePhysicalId != null
            this.activePhysicalId = activePhysicalId
            if (switched) changed = reset()
        }
        if (hold != null || exposureNs == null || iso == null) return changed
        longFrames = if (exposureNs > frameDurationNs + tolerance) longFrames + 1 else 0
        if (longFrames >= ENTER_FRAMES && enter(exposureNs, iso)) changed = true
        return changed
    }

    /**
     * Feeds the mean luma (0..255) of one analysis frame. Returns true when
     * [hold] changed.
     */
    fun onLuma(luma: Double): Boolean {
        val current = hold
        if (current == null) {
            aeLuma = aeLuma?.let { it + LUMA_SMOOTHING * (luma - it) } ?: luma
            return false
        }
        val range = isoRangeFor(activePhysicalId) ?: return false
        val ratio = targetLuma / max(luma, 1.0)
        if (current.iso <= range.first && ratio < 1.0 - EXIT_MARGIN) {
            if (++brightSamples >= EXIT_SAMPLES) {
                reset()
                aeLuma = luma
                return true
            }
        } else {
            brightSamples = 0
        }
        if (abs(ratio - 1.0) < DEAD_BAND) return false
        val step = ratio.pow(STEP_EXPONENT).coerceIn(1.0 / MAX_STEP, MAX_STEP)
        val next = (current.iso * step).roundToInt().coerceIn(range.first, range.last)
        if (abs(next - current.iso) < max(1.0, current.iso * MIN_CHANGE)) return false
        hold = current.copy(iso = next)
        return true
    }

    private fun enter(exposureNs: Long, iso: Int): Boolean {
        val luma = aeLuma ?: return false
        val range = isoRangeFor(activePhysicalId) ?: return false
        val startIso = (iso.toDouble() * exposureNs / frameDurationNs).roundToInt()
            .coerceIn(range.first, range.last)
        hold = Hold(exposureNs = frameDurationNs, frameDurationNs = frameDurationNs, iso = startIso)
        targetLuma = luma
        longFrames = 0
        brightSamples = 0
        return true
    }

    /** Back to AE with fresh counters; true when a hold was active. */
    private fun reset(): Boolean {
        val wasHolding = hold != null
        hold = null
        longFrames = 0
        brightSamples = 0
        aeLuma = null
        return wasHolding
    }

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000L

        /** Consecutive over-long exposures before hold engages (~50-100 ms at 30-60 fps). */
        const val ENTER_FRAMES = 3

        /** Luma samples at the ISO floor, still too bright, before AE takes over again (~1 s at 15 Hz). */
        const val EXIT_SAMPLES = 15

        /** How much brighter than the target (as 1 - target/luma) the scene must be at the ISO floor to exit. */
        const val EXIT_MARGIN = 0.1

        /** Minimum gap between luma samples fed by the callers. */
        const val LUMA_SAMPLE_INTERVAL_MS = 66L

        /** Weight of a new luma sample in the AE-phase average. */
        const val LUMA_SMOOTHING = 0.2

        /** Luma error ratio (target / measured) inside which ISO is left alone. */
        const val DEAD_BAND = 0.04

        /**
         * ISO step = ratio^exponent. Luma follows roughly ISO^0.45, so 0.6
         * closes about a quarter of the error per sample: settles in ~0.3 s
         * at 15 Hz without ringing through the 1-2 sample pipeline delay.
         */
        const val STEP_EXPONENT = 0.6

        /** Largest ISO change factor per sample. */
        const val MAX_STEP = 1.15

        /** ISO changes smaller than this fraction are not worth a new request. */
        const val MIN_CHANGE = 0.015
    }
}
