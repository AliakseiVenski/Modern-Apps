package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CameraManager
import com.vayunmathur.camera.domain.LensFacing

sealed interface HighSpeedCameraResolution {
    data class Resolved(val cameraId: String, val snapshot: LensCharacteristicsSnapshot) : HighSpeedCameraResolution
    data class Unavailable(val reason: String) : HighSpeedCameraResolution
}

/**
 * Resolves [lensFacing] to the camera id and snapshot used by a constrained high-speed slow-motion
 * session. A logical multi-camera is resolved to its main physical sub-camera
 * ([HighSpeedPlanner.resolveHighSpeedCameraId]); an unavailable facing or unreadable camera
 * characteristics returns an error reason.
 */
fun resolveHighSpeedCamera(manager: CameraManager, lensFacing: LensFacing?): HighSpeedCameraResolution {
    val resolution = Camera2IdResolver.resolve(lensFacing, CharacteristicsFacade.cameraIdFacings(manager))
    if (resolution !is Camera2IdResolution.Resolved) {
        return HighSpeedCameraResolution.Unavailable((resolution as Camera2IdResolution.Unavailable).reason)
    }
    val logicalId = resolution.cameraId
    val logicalFacade = CharacteristicsFacade.tryFromCameraManager(manager, logicalId)
        ?: return HighSpeedCameraResolution.Unavailable(
            "Camera2 slo-mo preview init failed for facing $lensFacing: " +
                "getCameraCharacteristics failed for Camera2 id $logicalId",
        )
    val highSpeedId = HighSpeedPlanner.resolveHighSpeedCameraId(logicalFacade.snapshot) {
        CharacteristicsFacade.tryFromCameraManager(manager, it)?.snapshot
    }
    if (highSpeedId == logicalId) {
        return HighSpeedCameraResolution.Resolved(logicalId, logicalFacade.snapshot)
    }
    val facade = CharacteristicsFacade.tryFromCameraManager(manager, highSpeedId)
        ?: return HighSpeedCameraResolution.Unavailable(
            "Camera2 slo-mo preview init failed for facing $lensFacing: " +
                "getCameraCharacteristics failed for Camera2 id $highSpeedId",
        )
    return HighSpeedCameraResolution.Resolved(highSpeedId, facade.snapshot)
}
