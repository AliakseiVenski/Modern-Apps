package com.vayunmathur.camera.domain

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Glide between two zoom ratios for a zoom stop tap: the ratio moves along a smoothstep curve in log
 * space (equal ratios per unit of time, so 0.5x to 1x and 1x to 2x feel the same), and the duration
 * grows with the distance. The camera's own zoom handling then crosses the lens switch points while
 * the ratio changes, instead of jumping between lenses.
 */
object ZoomGlide {
    /** Below this log-ratio distance a change is applied at once (a release at the current ratio). */
    const val MIN_LOG_DISTANCE = 0.01f

    private const val BASE_DURATION_MS = 300f
    private const val PER_OCTAVE_MS = 250f
    private const val MAX_DURATION_MS = 800L

    fun shouldGlide(from: Float, to: Float): Boolean =
        from > 0f && to > 0f && abs(ln(to / from)) >= MIN_LOG_DISTANCE

    fun durationMs(from: Float, to: Float): Long {
        val octaves = abs(ln(to / from)) / ln(2f)
        return (BASE_DURATION_MS + PER_OCTAVE_MS * octaves).toLong().coerceAtMost(MAX_DURATION_MS)
    }

    /** Ratio after [progress] (0..1) of the glide; ends exactly on [to]. */
    fun ratioAt(from: Float, to: Float, progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        if (t >= 1f) return to
        val eased = t * t * (3f - 2f * t)
        return from * exp(ln(to / from) * eased)
    }
}
