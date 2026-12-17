package com.vayunmathur.camera.platform.camera2

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConstantFpsVendorKeysTest {

    private val motorola = CharacteristicsFacade.fromFakeMap(
        cameraId = "0",
        constantFpsVendorKeys = ConstantFpsVendorKeys.NAMES,
    ).snapshot

    private val plain = CharacteristicsFacade.fromFakeMap(cameraId = "0").snapshot

    @Test fun keysAreWrittenOnlyWhenOnAndTheLensListsThem() {
        val values = assertNotNull(ConstantFpsVendorKeys.valuesFor(true, 60, motorola))
        assertEquals(60, values.fps)
        assertEquals(ConstantFpsVendorKeys.NAMES, values.keys)
        assertNull(ConstantFpsVendorKeys.valuesFor(false, 60, motorola))
        assertNull(ConstantFpsVendorKeys.valuesFor(true, null, motorola))
        assertNull(ConstantFpsVendorKeys.valuesFor(true, 60, plain))
    }

    @Test fun stabilizationFollowsWhatTheLensSupports() {
        val withEis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.NAMES,
            videoStabilizationModes = listOf(0, 1, 2),
        ).snapshot
        val eis = ConstantFpsStabilization.EIS
        assertEquals(true, ConstantFpsVendorKeys.valuesFor(true, 60, withEis, eis)?.eis)
        // The lens does not list video stabilization: nothing to turn on.
        assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, motorola, eis)?.eis)
        // Only the EIS option turns video stabilization on.
        for (option in listOf(ConstantFpsStabilization.OFF, ConstantFpsStabilization.NO_OIS)) {
            assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, withEis, option)?.eis, "$option")
        }
    }

    @Test fun opticalStabilizationIsOnlyTurnedOffByTheNoOisOption() {
        val withOis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.NAMES,
            opticalStabilizationModes = listOf(0, 1),
        ).snapshot
        assertEquals(true, ConstantFpsVendorKeys.valuesFor(true, 60, withOis, ConstantFpsStabilization.NO_OIS)?.noOis)
        for (option in listOf(ConstantFpsStabilization.OFF, ConstantFpsStabilization.EIS)) {
            assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, withOis, option)?.noOis, "$option")
        }
        // A lens that cannot switch OIS off (no OFF mode listed) keeps it as is.
        assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, motorola, ConstantFpsStabilization.NO_OIS)?.noOis)
    }

    @Test fun faceDetectionIsOnlyAskedForWhenTheLensHasFullMode() {
        val withFaces = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.NAMES,
            faceDetectModes = listOf(0, 1, 2),
        ).snapshot
        assertEquals(true, ConstantFpsVendorKeys.valuesFor(true, 60, withFaces)?.faceDetect)
        assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, motorola)?.faceDetect)
    }

    @Test fun noStabilizationIsTheDefault() {
        // The recording log with None held 1/60 s in the dark with no crop or lens-motor chirp.
        val withEis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.NAMES,
            videoStabilizationModes = listOf(0, 1, 2),
        ).snapshot
        val values = assertNotNull(ConstantFpsVendorKeys.valuesFor(true, 60, withEis))
        assertEquals(ConstantFpsStabilization.OFF, values.stabilization)
        assertEquals(false, values.eis)
    }

    @Test fun onlyTheListedKeysAreKept() {
        val oneKey = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = setOf(ConstantFpsVendorKeys.IQ_DYNAMIC_FPS_ENABLE),
        ).snapshot
        assertEquals(
            setOf(ConstantFpsVendorKeys.IQ_DYNAMIC_FPS_ENABLE),
            ConstantFpsVendorKeys.valuesFor(true, 60, oneKey)?.keys,
        )
    }

    @Test fun dynamicFpsConfigMatchesTheStockAppAt60AndScalesBelow() {
        // The stock Motorola camera sends [2, 30, 60] at 60 fps.
        assertContentEquals(floatArrayOf(2f, 30f, 60f), ConstantFpsVendorKeys.dynamicFpsConfig(60))
        assertContentEquals(floatArrayOf(2f, 30f, 30f), ConstantFpsVendorKeys.dynamicFpsConfig(30))
    }

    @Test fun keyModesSurviveStorageAndStockIsNotStored() {
        val modes = mapOf(
            ConstantFpsVendorKeys.SUPER_ZOOM to VendorKeyMode.FLIPPED,
            ConstantFpsVendorKeys.CURRENT_MODE to VendorKeyMode.NOT_SENT,
            ConstantFpsVendorKeys.IS_MOTCAMERA2 to VendorKeyMode.STOCK,
        )
        val stored = ConstantFpsVendorKeys.encodeModes(modes)
        assertEquals(modes.filterValues { it != VendorKeyMode.STOCK }, ConstantFpsVendorKeys.decodeModes(stored))
    }

    @Test fun malformedStoredModesAreDropped() {
        assertEquals(emptyMap(), ConstantFpsVendorKeys.decodeModes("junk;a=B;${ConstantFpsVendorKeys.SUPER_ZOOM}=NOPE"))
        assertEquals(emptyMap(), ConstantFpsVendorKeys.decodeModes(""))
    }
}
