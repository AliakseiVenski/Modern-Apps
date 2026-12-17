package com.vayunmathur.camera.platform.camera2

import android.util.Range
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LensIsoRangeTest {

    private val logical = CharacteristicsFacade.fromFakeMap(
        cameraId = "0",
        sensitivityRange = Range(71, 12800),
        physicalSensitivityRanges = mapOf("3" to Range(100, 6400), "5" to Range(143, 6400)),
    ).snapshot

    @Test fun physicalCameraUsesItsOwnCeiling() {
        assertEquals(100..6400, logical.isoRangeFor("3"))
        assertEquals(143..6400, logical.isoRangeFor("5"))
    }

    @Test fun mainSensorAndUnknownIdsFallBackToTheLogicalRange() {
        assertEquals(71..12800, logical.isoRangeFor(null))
        assertEquals(71..12800, logical.isoRangeFor("2"))
    }

    @Test fun noRangeAtAllIsNull() {
        assertNull(CharacteristicsFacade.fromFakeMap(cameraId = "0").snapshot.isoRangeFor("3"))
    }
}
