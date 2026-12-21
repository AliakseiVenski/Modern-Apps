package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CustomZoomStopsTest {

    @Test
    fun parse_accepts_decimals_commas_and_an_x_suffix() {
        assertEquals(2.5f, CustomZoomStops.parse("2.5"))
        assertEquals(2.5f, CustomZoomStops.parse(" 2,5x "))
        assertEquals(0.7f, CustomZoomStops.parse("0.7X"))
        assertEquals(2.3f, CustomZoomStops.parse("2.26"))
    }

    @Test
    fun parse_rejects_junk_and_out_of_range() {
        assertNull(CustomZoomStops.parse(""))
        assertNull(CustomZoomStops.parse("abc"))
        assertNull(CustomZoomStops.parse("0"))
        assertNull(CustomZoomStops.parse("-2"))
        assertNull(CustomZoomStops.parse("99"))
        assertNull(CustomZoomStops.parse("NaN"))
    }

    @Test
    fun normalize_sorts_dedups_and_caps() {
        assertEquals(listOf(0.7f, 2f, 5f), CustomZoomStops.normalize(listOf(5f, 2f, 2.02f, 0.7f, 0f, 99f)))
        val many = (1..10).map { it.toFloat() }
        assertEquals(CustomZoomStops.MAX_COUNT, CustomZoomStops.normalize(many).size)
    }

    @Test
    fun add_and_remove_keep_the_list_normalized() {
        assertEquals(listOf(2f, 5f), CustomZoomStops.add(listOf(5f), 2f))
        assertEquals(listOf(5f), CustomZoomStops.remove(listOf(2f, 5f), 2f))
    }

    @Test
    fun storage_form_round_trips_and_survives_junk() {
        val stops = listOf(0.7f, 2.5f, 8f)
        assertEquals(stops, CustomZoomStops.decode(CustomZoomStops.encode(stops)))
        assertEquals(listOf(2f), CustomZoomStops.decode("junk,2,,x"))
        assertEquals(emptyList(), CustomZoomStops.decode(""))
    }

    @Test
    fun custom_levels_join_the_lens_stops_inside_the_lens_range_only() {
        val levels = LensSelectionLogic.buildZoomLevels(0.5f, 8f, listOf(2f, 5f, 20f, 0.2f, 1.02f))
        assertEquals(listOf(0.5f, 1f, 2f, 3f, 5f), levels.map { it.second })
        assertEquals(listOf("1x" to 1f), LensSelectionLogic.buildZoomLevels(1f, 1f, listOf(2f)))
    }
}
