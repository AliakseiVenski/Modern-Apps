package com.vayunmathur.camera.platform.camera2

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FocusLockParamsTest {

    private val snapshot = CharacteristicsFacade.fromFakeMap(cameraId = "0").snapshot

    @Test fun aLockedFocusDistanceReachesTheRequestParams() {
        val locked = Camera2ControlState(afLockDistance = 1.25f)
        assertEquals(1.25f, Camera2Controls.resolve(locked, snapshot).afLockDistance)
    }

    @Test fun noLockKeepsContinuousAutofocus() {
        assertNull(Camera2Controls.resolve(Camera2ControlState.DEFAULT, snapshot).afLockDistance)
    }
}
