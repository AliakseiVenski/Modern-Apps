package com.vayunmathur.camera.domain

import kotlin.math.ln

/**
 * Exposure compensation (EV) added on top of the viewfinder EV slider at the three lens stops: the
 * ultra-wide floor, 1x and 3x. Between stops the offset blends linearly in log zoom, so a glide or
 * scrub crosses lenses without a brightness jump; beyond the outer stops it holds the nearest value.
 */
data class LensEvOffsets(val wide: Float = 0f, val main: Float = 0f, val tele: Float = 0f) {
    val isNeutral: Boolean get() = this == NONE

    /** The offset at [zoom]; the wide stop only exists when the lens zooms out past 1x ([wideZoom] below it). */
    fun evAt(zoom: Float, wideZoom: Float): Float {
        val stops = buildList {
            if (wideZoom < WIDE_MAX_ZOOM) add(wideZoom to wide)
            add(1f to main)
            add(TELE_ZOOM to tele)
        }
        if (zoom <= stops.first().first) return stops.first().second
        if (zoom >= stops.last().first) return stops.last().second
        val upper = stops.indexOfFirst { it.first >= zoom }
        val (z0, ev0) = stops[upper - 1]
        val (z1, ev1) = stops[upper]
        return ev0 + (ev1 - ev0) * (ln(zoom / z0) / ln(z1 / z0))
    }

    /** [sliderEv] plus the offset at [zoom], held inside the lens's [range] when it is known. */
    fun totalEv(sliderEv: Float, zoom: Float, wideZoom: Float, range: ClosedFloatingPointRange<Float>?): Float {
        val sum = sliderEv + evAt(zoom, wideZoom)
        return if (range != null) sum.coerceIn(range) else sum
    }

    fun encode(): String = listOf(wide, main, tele).joinToString(",")

    companion object {
        val NONE = LensEvOffsets()
        const val RANGE = 1f
        const val TELE_ZOOM = 3f
        private const val WIDE_MAX_ZOOM = 0.95f
        private const val FIELDS = 3

        fun decode(text: String?): LensEvOffsets {
            val v = text?.split(",")?.mapNotNull { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) }
            if (v == null || v.size != FIELDS) return NONE
            val (wide, main, tele) = v.map { it.coerceIn(-RANGE, RANGE) }
            return LensEvOffsets(wide, main, tele)
        }
    }
}
