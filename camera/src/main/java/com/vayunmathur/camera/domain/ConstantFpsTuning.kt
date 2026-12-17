package com.vayunmathur.camera.domain

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The user-tunable knobs of [ConstantFpsController], in the units the
 * Settings sliders show. Every value is clamped to its range on construction
 * paths that read external data ([decode], [clamped]).
 */
data class ConstantFpsTuning(
    /** Consecutive over-long AE exposures before the controller takes over. */
    val enterFrames: Int = 3,
    /** Fastest brightness change the loop makes, in EV per second. */
    val evPerSecond: Float = 3f,
    /** Brightness error (percent) the loop ignores. */
    val deadBandPercent: Int = 4,
    /**
     * How much more light than at the take-over point (where AE started stretching the
     * shutter) hands exposure back to AE. Lower = released sooner, more re-entries.
     */
    val releaseBrightnessFactor: Float = 1.5f,
    /** How long the light must stay bright before AE takes over again, in seconds. */
    val releaseDelaySeconds: Float = 1f,
) {
    /** Largest exposure factor per luma sample. */
    val maxStep: Double get() = 2.0.pow(evPerSecond / SAMPLES_PER_SECOND)

    val deadBand: Double get() = deadBandPercent / 100.0

    /** Luma samples the light must stay bright for before release. */
    val exitSamples: Int get() = (releaseDelaySeconds * SAMPLES_PER_SECOND).roundToInt().coerceAtLeast(1)

    fun clamped(): ConstantFpsTuning = ConstantFpsTuning(
        enterFrames = enterFrames.coerceIn(ENTER_FRAMES_RANGE),
        evPerSecond = evPerSecond.coerceIn(EV_PER_SECOND_RANGE),
        deadBandPercent = deadBandPercent.coerceIn(DEAD_BAND_PERCENT_RANGE),
        releaseBrightnessFactor = releaseBrightnessFactor.coerceIn(RELEASE_BRIGHTNESS_FACTOR_RANGE),
        releaseDelaySeconds = releaseDelaySeconds.coerceIn(RELEASE_DELAY_SECONDS_RANGE),
    )

    /** Persisted form, read back by [decode]. */
    fun encode(): String =
        "$enterFrames,$evPerSecond,$deadBandPercent,$releaseBrightnessFactor,$releaseDelaySeconds"

    companion object {
        val DEFAULT = ConstantFpsTuning()

        val ENTER_FRAMES_RANGE = 1..10
        val EV_PER_SECOND_RANGE = 0.5f..6f
        const val EV_PER_SECOND_STEP = 0.5f
        val DEAD_BAND_PERCENT_RANGE = 1..10
        val RELEASE_BRIGHTNESS_FACTOR_RANGE = 1f..4f
        const val RELEASE_BRIGHTNESS_FACTOR_STEP = 0.1f
        val RELEASE_DELAY_SECONDS_RANGE = 0.2f..3f
        const val RELEASE_DELAY_SECONDS_STEP = 0.2f

        /** Luma samples per second the callers feed (see [ConstantFpsController.LUMA_SAMPLE_INTERVAL_MS]). */
        private val SAMPLES_PER_SECOND = 1000.0 / ConstantFpsController.LUMA_SAMPLE_INTERVAL_MS

        /** [encode]'s output back, clamped; [DEFAULT] for null or anything malformed. Never throws. */
        fun decode(text: String?): ConstantFpsTuning {
            val parts = text?.split(',') ?: return DEFAULT
            if (parts.size != 5) return DEFAULT
            return ConstantFpsTuning(
                enterFrames = parts[0].toIntOrNull() ?: return DEFAULT,
                evPerSecond = parts[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return DEFAULT,
                deadBandPercent = parts[2].toIntOrNull() ?: return DEFAULT,
                releaseBrightnessFactor =
                    parts[3].toFloatOrNull()?.takeIf { it.isFinite() } ?: return DEFAULT,
                releaseDelaySeconds = parts[4].toFloatOrNull()?.takeIf { it.isFinite() } ?: return DEFAULT,
            ).clamped()
        }
    }
}
