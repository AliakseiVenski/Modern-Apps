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
        constantFpsVendorKeys = ConstantFpsVendorKeys.ALL,
    ).snapshot

    private val plain = CharacteristicsFacade.fromFakeMap(cameraId = "0").snapshot

    @Test fun keysAreWrittenOnlyWhenOnAndTheLensListsThem() {
        val values = assertNotNull(ConstantFpsVendorKeys.valuesFor(true, 60, motorola))
        assertEquals(60, values.fps)
        assertEquals(ConstantFpsVendorKeys.ALL, values.keys)
        assertNull(ConstantFpsVendorKeys.valuesFor(false, 60, motorola))
        assertNull(ConstantFpsVendorKeys.valuesFor(true, null, motorola))
        assertNull(ConstantFpsVendorKeys.valuesFor(true, 60, plain))
    }

    @Test fun stabilizationFollowsWhatTheLensSupports() {
        val withEis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            videoStabilizationModes = listOf(0, 1, 2),
        ).snapshot
        for (option in listOf(ConstantFpsStabilization.EIS, ConstantFpsStabilization.EIS_PLUS)) {
            assertEquals(true, option.requestFor(withEis).eis, "$option")
            // The lens does not list video stabilization: nothing to turn on.
            assertEquals(false, option.requestFor(plain).eis, "$option")
        }
        // Only the EIS options turn video stabilization on.
        for (option in listOf(ConstantFpsStabilization.OFF, ConstantFpsStabilization.NO_OIS)) {
            assertEquals(false, option.requestFor(withEis).eis, "$option")
        }
    }

    @Test fun opticalStabilizationIsOnlyTurnedOffByTheNoOisOption() {
        val withOis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            opticalStabilizationModes = listOf(0, 1),
        ).snapshot
        assertEquals(true, ConstantFpsStabilization.NO_OIS.requestFor(withOis).noOis)
        for (option in
            listOf(ConstantFpsStabilization.OFF, ConstantFpsStabilization.EIS, ConstantFpsStabilization.EIS_PLUS)) {
            assertEquals(false, option.requestFor(withOis).noOis, "$option")
        }
        // A lens that cannot switch OIS off (no OFF mode listed) keeps it as is.
        assertEquals(false, ConstantFpsStabilization.NO_OIS.requestFor(plain).noOis)
    }

    @Test fun smartEisFollowsTheStabilizationChoice() {
        val key = ConstantFpsVendorKeys.VSTAB_SMART_EIS_ENABLE
        assertEquals(1, ConstantFpsStabilization.EIS_PLUS.requestFor(motorola).smartEis)
        assertEquals(0, ConstantFpsStabilization.EIS.requestFor(motorola).smartEis)
        assertEquals(0, ConstantFpsStabilization.OFF.requestFor(motorola).smartEis)
        assertEquals(0, ConstantFpsStabilization.NO_OIS.requestFor(motorola).smartEis)
        // The smart EIS key is controlled by the stabilization choice, never a Settings key row.
        assertEquals(null, ConstantFpsVendorKeys.TUNABLE.firstOrNull { it.first == key })
        assertEquals(emptyMap(), ConstantFpsVendorKeys.decodeModes("$key=FLIPPED"))
        // A lens that does not list the key never gets it.
        assertNull(ConstantFpsStabilization.EIS_PLUS.requestFor(plain).smartEis)
    }

    @Test fun faceDetectionIsOnlyAskedForWhenTheLensHasFullMode() {
        val withFaces = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.ALL,
            faceDetectModes = listOf(0, 1, 2),
        ).snapshot
        assertEquals(true, ConstantFpsVendorKeys.valuesFor(true, 60, withFaces)?.faceDetect)
        assertEquals(false, ConstantFpsVendorKeys.valuesFor(true, 60, motorola)?.faceDetect)
    }

    @Test fun noStabilizationIsTheDefault() {
        // The recording log with None held 1/60 s in the dark with no crop or lens-motor chirp.
        val withEis = CharacteristicsFacade.fromFakeMap(
            cameraId = "0",
            constantFpsVendorKeys = ConstantFpsVendorKeys.ALL,
            videoStabilizationModes = listOf(0, 1, 2),
        ).snapshot
        val values = assertNotNull(ConstantFpsVendorKeys.valuesFor(true, 60, withEis))
        assertEquals(ConstantFpsStabilization.OFF, values.stabilization)
        assertEquals(false, values.stabilization.requestFor(withEis).eis)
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
            ConstantFpsVendorKeys.EXTENDED_MAX_ZOOM to VendorKeyMode.NOT_SENT,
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
