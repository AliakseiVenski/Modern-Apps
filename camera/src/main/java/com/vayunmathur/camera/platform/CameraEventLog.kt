package com.vayunmathur.camera.platform

import android.hardware.camera2.CaptureResult
import com.vayunmathur.library.log.Log

/**
 * Diagnostic: logs (`CameraEvents` tag) every change of the capture-result fields that can make
 * the image hitch or the lens motor click: the active physical camera of a logical multi-camera,
 * autofocus state, lens state, AE state, and the stabilization modes the HAL actually applied.
 * Each line carries the exposure and ISO of that frame so a hitch seen in a recording can be
 * matched to what the camera did at that moment. Fed one result at a time from one thread.
 */
internal class CameraEventLog {
    private var physicalId: String? = null
    private var afState: Int? = null
    private var lensState: Int? = null
    private var aeState: Int? = null
    private var videoStabilization: Int? = null
    private var opticalStabilization: Int? = null

    fun onResult(result: CaptureResult) {
        val changes = mutableListOf<String>()
        fun <T> track(name: String, now: T?, previous: T?, store: (T?) -> Unit) {
            if (now == null || now == previous) return
            changes += if (previous == null) "$name=$now" else "$name $previous->$now"
            store(now)
        }
        track("physicalId", result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID), physicalId) {
            physicalId = it
        }
        track("afState", result.get(CaptureResult.CONTROL_AF_STATE), afState) { afState = it }
        track("lensState", result.get(CaptureResult.LENS_STATE), lensState) { lensState = it }
        track("aeState", result.get(CaptureResult.CONTROL_AE_STATE), aeState) { aeState = it }
        track(
            "videoStabilization", result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE), videoStabilization,
        ) { videoStabilization = it }
        track(
            "ois", result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE), opticalStabilization,
        ) { opticalStabilization = it }
        if (changes.isEmpty()) return
        val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        Log.status(
            "CameraEvents",
            "${changes.joinToString(", ")} | shutter=1/${exposureNs?.let { 1_000_000_000L / it }} " +
                "iso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} " +
                "focusDistance=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}",
        )
    }
}
