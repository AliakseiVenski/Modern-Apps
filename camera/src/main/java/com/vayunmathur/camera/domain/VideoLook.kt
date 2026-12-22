package com.vayunmathur.camera.domain

import kotlin.math.pow

/**
 * The look applied to recorded video by the GL stage: exposure in EV, the other adjustments in
 * -1..1 (vignette 0..1), all neutral at zero. [NONE] bypasses the GL stage entirely.
 */
data class VideoLook(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val vignette: Float = 0f,
) {
    val isIdentity: Boolean get() = this == NONE

    val exposureGain: Float get() = 2f.pow(exposure)
    val contrastFactor: Float get() = 1f + CONTRAST_SPAN * contrast
    val saturationFactor: Float get() = 1f + saturation

    /** Per-channel gains: warm raises red and lowers blue, a positive tint lowers green (magenta). */
    val channelGains: FloatArray
        get() = floatArrayOf(1f + BALANCE_SPAN * temperature, 1f - BALANCE_SPAN * tint, 1f - BALANCE_SPAN * temperature)

    fun encode(): String = listOf(exposure, contrast, saturation, temperature, tint, vignette).joinToString(",")

    companion object {
        val NONE = VideoLook()
        const val EXPOSURE_RANGE = 2f
        private const val CONTRAST_SPAN = 0.5f
        private const val BALANCE_SPAN = 0.25f
        private const val FIELDS = 6

        fun decode(text: String?): VideoLook {
            val v = text?.split(",")?.mapNotNull { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) }
            if (v == null || v.size != FIELDS) return NONE
            return VideoLook(
                v[0].coerceIn(-EXPOSURE_RANGE, EXPOSURE_RANGE),
                v[1].coerceIn(-1f, 1f),
                v[2].coerceIn(-1f, 1f),
                v[3].coerceIn(-1f, 1f),
                v[4].coerceIn(-1f, 1f),
                v[5].coerceIn(0f, 1f),
            )
        }
    }
}
