package com.vayunmathur.camera.domain

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The user's own zoom levels (ratios relative to the 1x lens) that join the zoom bar next to the
 * lens stops. Pure: parsing user text, storage form and normalization live here so they can be
 * tested; the zoom bar merges them in `LensSelectionLogic.buildZoomLevels`.
 */
object CustomZoomStops {
    const val MAX_COUNT = 6
    const val MIN_RATIO = 0.1f
    const val MAX_RATIO = 30f

    /** Two levels closer than this are one pill (the label shows one decimal). */
    const val MERGE_TOLERANCE = 0.05f

    /** A ratio typed by the user ("2.5", "2,5", "2.5x"), rounded to one decimal; null when invalid. */
    fun parse(text: String): Float? {
        val cleaned = text.trim().removeSuffix("x").removeSuffix("X").trim().replace(',', '.')
        val value = cleaned.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val rounded = (value * 10f).roundToInt() / 10f
        return rounded.takeIf { it in MIN_RATIO..MAX_RATIO }
    }

    /** Valid ratios only, sorted, without near duplicates, at most [MAX_COUNT]. */
    fun normalize(stops: List<Float>): List<Float> {
        val result = mutableListOf<Float>()
        for (stop in stops.filter { it in MIN_RATIO..MAX_RATIO }.sorted()) {
            if (result.none { abs(it - stop) < MERGE_TOLERANCE }) result.add(stop)
        }
        return result.take(MAX_COUNT)
    }

    fun add(stops: List<Float>, ratio: Float): List<Float> = normalize(stops + ratio)

    fun remove(stops: List<Float>, ratio: Float): List<Float> = stops.filterNot { it == ratio }

    fun encode(stops: List<Float>): String = stops.joinToString(",")

    /** Stored form back to a list; junk entries are dropped, never thrown on. */
    fun decode(text: String): List<Float> = normalize(text.split(',').mapNotNull { it.trim().toFloatOrNull() })
}
