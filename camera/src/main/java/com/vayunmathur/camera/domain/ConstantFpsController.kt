package com.vayunmathur.camera.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Constant frame rate for video: the shutter must never be longer than one
 * frame (1/fps), so the frame rate holds in the dark and the image gets
 * darker/noisier instead. A shorter shutter in bright light is fine.
 *
 * A fixed `CONTROL_AE_TARGET_FPS_RANGE` alone is not enough: Pixel HALs still
 * lengthen the exposure (about 1/50 s at ISO 150-850 while recording, long
 * before ISO runs out), and none of them advertises exposure-time-priority
 * AE. So the controller takes over exposure itself while that happens:
 *
 * - AE: the HAL meters. [onResult] counts consecutive results with an
 *   exposure longer than one frame, [onLuma] keeps a smoothed mean luma of
 *   the frames AE produced. After [ConstantFpsTuning.enterFrames] long results
 *   (and a known luma) the controller enters [hold], keeping the exposure
 *   product AE had (ISO * exposure) and that luma as the target.
 * - Hold: the loop steers the exposure product so the mean luma follows the
 *   target (multiplicative steps capped by [ConstantFpsTuning.maxStep],
 *   [ConstantFpsTuning.deadBand]), and every product maps to the
 *   AE-like pair [holdFor]: shutter exactly one frame with ISO = product /
 *   frame while that fits the active physical camera's ISO range; below the
 *   floor ISO stays at the floor and the shutter shortens instead (a fallback
 *   for sudden bright light before the exit below); above the ceiling the
 *   image just gets darker.
 *   The hold also carries AE's last post-RAW digital gain
 *   (`CONTROL_POST_RAW_SENSITIVITY_BOOST`): with AE off the HAL drops it, and
 *   manual frames rendered ~35% darker than AE's at the same ISO and shutter.
 * - Exit: the take-over point is where AE started stretching the shutter: the
 *   exposure it used then, scaled to a one-frame shutter. Once the exposure the
 *   loop needs is [ConstantFpsTuning.releaseBrightnessFactor] times below that
 *   for [ConstantFpsTuning.exitSamples] samples, the light is past the point
 *   where AE needs a long shutter, so AE takes over again and trades shutter
 *   and ISO as usual. The point is re-measured in the loop's own units when it
 *   first settles after entry (raised only), so a remaining gap between AE's
 *   and manual rendering cannot push the release out of reach.
 * - A change of active physical camera (logical multi-camera zoom crossing a
 *   lens) returns to AE: ISO limits and luma of one sensor say nothing about
 *   another; a still-dark scene re-enters within [ConstantFpsTuning.enterFrames].
 *
 * Pure: no Android types, one instance per session, fed from one thread.
 * [isoRangeFor] gives the sensitivity range of a physical camera id (null id
 * or unknown = the logical camera's range); null when no range is known, in
 * which case the controller never enters hold.
 */
class ConstantFpsController(
    val fps: Int,
    private val isoRangeFor: (physicalId: String?) -> IntRange?,
    val tuning: ConstantFpsTuning = ConstantFpsTuning.DEFAULT,
) {
    /** Manual exposure to request while holding the frame rate. */
    data class Hold(
        val exposureNs: Long,
        val frameDurationNs: Long,
        val iso: Int,
        /** AE's `CONTROL_POST_RAW_SENSITIVITY_BOOST` at entry (100 = none); null when not reported. */
        val postRawBoost: Int? = null,
    ) {
        /** Log form, e.g. `hold iso=71 shutter=1/120 boost=100`. */
        fun describe(): String = "hold iso=$iso shutter=1/${1_000_000_000L / exposureNs} boost=$postRawBoost"
    }

    val frameDurationNs: Long = NANOS_PER_SECOND / fps

    /** The manual exposure to request, or null while the HAL's AE runs. */
    var hold: Hold? = null
        private set

    private var activePhysicalId: String? = null
    private var longFrames = 0
    private var aeLuma: Double? = null
    private var targetLuma = 0.0

    /** ISO * exposure (ns) the loop currently aims for; meaningful while holding. */
    private var product = 0.0

    /** Exposure product under which AE takes over again; set at entry, raised at the first settle. */
    private var releaseProduct = 0.0

    /** One frame / AE's stretched shutter at entry: maps a product at that shutter to a one-frame one. */
    private var entryStretch = 1.0
    private var settledOnce = false
    private var brightSamples = 0
    private var aeBoost: Int? = null
    private var holdBoost: Int? = null

    private val tolerance: Long get() = frameDurationNs / 20

    /**
     * Feeds one capture result. Returns true when [hold] changed, i.e. the
     * repeating request must be rebuilt.
     */
    fun onResult(
        exposureNs: Long?,
        iso: Int?,
        activePhysicalId: String?,
        postRawBoost: Int? = null,
    ): Boolean {
        var changed = false
        if (activePhysicalId != null && activePhysicalId != this.activePhysicalId) {
            val switched = this.activePhysicalId != null
            this.activePhysicalId = activePhysicalId
            if (switched) changed = reset()
        }
        if (hold != null || exposureNs == null || iso == null) return changed
        if (postRawBoost != null) aeBoost = postRawBoost
        longFrames = if (exposureNs > frameDurationNs + tolerance) longFrames + 1 else 0
        if (longFrames >= tuning.enterFrames && enter(exposureNs, iso)) changed = true
        return changed
    }

    /**
     * Feeds the mean luma (0..255) of one analysis frame. Returns true when
     * [hold] changed.
     */
    fun onLuma(luma: Double): Boolean {
        if (hold == null) {
            aeLuma = aeLuma?.let { it + LUMA_SMOOTHING * (luma - it) } ?: luma
            return false
        }
        val range = isoRangeFor(activePhysicalId) ?: return false
        val ratio = targetLuma / max(luma, 1.0)
        val settled = abs(ratio - 1.0) < tuning.deadBand
        if (settled && !settledOnce) {
            settledOnce = true
            releaseProduct = max(releaseProduct, product * entryStretch / tuning.releaseBrightnessFactor)
        }
        val step = if (settled) {
            1.0
        } else {
            ratio.pow(STEP_EXPONENT).coerceIn(1.0 / tuning.maxStep, tuning.maxStep)
        }
        val next = (product * step).coerceIn(minProduct(range), maxProduct(range))
        if (next < releaseProduct) {
            if (++brightSamples >= tuning.exitSamples) {
                reset()
                aeLuma = luma
                return true
            }
        } else {
            brightSamples = 0
        }
        if (abs(next - product) < product * MIN_CHANGE) return false
        product = next
        hold = holdFor(product, range)
        return true
    }

    private fun enter(exposureNs: Long, iso: Int): Boolean {
        val luma = aeLuma ?: return false
        val range = isoRangeFor(activePhysicalId) ?: return false
        product = (iso.toDouble() * exposureNs).coerceIn(minProduct(range), maxProduct(range))
        entryStretch = frameDurationNs.toDouble() / exposureNs
        releaseProduct = iso.toDouble() * frameDurationNs / tuning.releaseBrightnessFactor
        settledOnce = false
        holdBoost = aeBoost
        hold = holdFor(product, range)
        targetLuma = luma
        longFrames = 0
        brightSamples = 0
        return true
    }

    /** The AE-like manual pair for [product]: one-frame shutter, or a shorter one at the ISO floor. */
    private fun holdFor(product: Double, range: IntRange): Hold {
        val rawIso = product / frameDurationNs
        val iso = rawIso.coerceIn(range.first.toDouble(), range.last.toDouble())
        val exposureNs = if (rawIso >= iso) {
            frameDurationNs
        } else {
            (product / iso).toLong().coerceIn(MIN_EXPOSURE_NS, frameDurationNs)
        }
        return Hold(exposureNs, frameDurationNs, iso.roundToInt(), holdBoost)
    }

    private fun minProduct(range: IntRange): Double = range.first.toDouble() * MIN_EXPOSURE_NS

    /** At the ISO ceiling with a one-frame shutter: beyond this the image just gets darker. */
    private fun maxProduct(range: IntRange): Double = range.last.toDouble() * frameDurationNs

    /** Back to AE with fresh counters; true when a hold was active. */
    private fun reset(): Boolean {
        val wasHolding = hold != null
        hold = null
        longFrames = 0
        brightSamples = 0
        aeLuma = null
        aeBoost = null
        return wasHolding
    }

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000L

        /** Shortest shutter the loop requests (1/10000 s); exit comes long before a scene needs less. */
        const val MIN_EXPOSURE_NS = 100_000L

        /** Weight of a new luma sample in the AE-phase average. */
        const val LUMA_SMOOTHING = 0.2

        /**
         * Product step = ratio^exponent. Luma follows roughly exposure^0.45, so 0.6
         * closes about a quarter of the error per sample: settles in ~0.3 s
         * at the default 15 samples/s without ringing through the 1-2 sample pipeline delay.
         */
        const val STEP_EXPONENT = 0.6

        /** Exposure changes smaller than this fraction are not worth a new request. */
        const val MIN_CHANGE = 0.015
    }
}
