package com.vayunmathur.camera.domain

/**
 * Manual video bitrate slider for the resolutions the user can pick (4K and FHD).
 * Stop 0 is Auto; stop k >= 1 is `range.first + (k - 1)` Mbps, one stop per whole Mbps.
 */
object ManualVideoBitrate {
    const val BITS_PER_MBPS: Int = 1_000_000

    fun rangeMbps(tier: VideoQualityTier): IntRange? = when (tier) {
        VideoQualityTier.UHD -> 10..50
        VideoQualityTier.FHD -> 5..30
        VideoQualityTier.HD, VideoQualityTier.SD -> null
    }

    /** Auto plus every whole Mbps in the tier's range; 0 when the tier has no manual range. */
    fun stopCount(tier: VideoQualityTier): Int = rangeMbps(tier)?.let { it.last - it.first + 2 } ?: 0

    /** Stop index for [mbps]; null (Auto) maps to 0. Out-of-range values clamp to the range. */
    fun stopFor(tier: VideoQualityTier, mbps: Int?): Int {
        val range = rangeMbps(tier) ?: return 0
        if (mbps == null) return 0
        return mbps.coerceIn(range) - range.first + 1
    }

    /** Mbps at [stop]; null for Auto (stop 0). Out-of-range stops clamp to the last stop. */
    fun mbpsAt(tier: VideoQualityTier, stop: Int): Int? {
        val range = rangeMbps(tier) ?: return null
        if (stop <= 0) return null
        return (range.first + stop - 1).coerceAtMost(range.last)
    }

    /**
     * Applies a manual bitrate over [auto]. Storage or thermal step-downs still cap it,
     * and the live motion controller is not used for a manual value (see [LiveBitrateController]).
     */
    fun applyTo(auto: AdaptiveBitrateDecision, mbps: Int): AdaptiveBitrateDecision {
        val manualBps = mbps * BITS_PER_MBPS
        val bitrate = if (auto.reductions.isEmpty()) manualBps else minOf(manualBps, auto.bitrateBps)
        return auto.copy(bitrateBps = bitrate, boosted = false)
    }
}
