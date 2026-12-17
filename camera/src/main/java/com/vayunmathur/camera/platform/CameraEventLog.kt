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
    private var lastTimestampNs: Long? = null
    private var typicalIntervalNs = 0.0

    fun onResult(result: CaptureResult) {
        logFrameGap(result)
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
        Log.status("CameraEvents", "${changes.joinToString(", ")} | ${exposureSummary(result)}")
    }

    /**
     * Logs `frame gap` when a frame arrives much later than the running typical interval: a
     * dropped or delayed frame, as opposed to an exposure step. The interval is tracked from
     * sensor timestamps (an average that a single gap barely moves).
     */
    private fun logFrameGap(result: CaptureResult) {
        val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val previous = lastTimestampNs
        lastTimestampNs = timestamp
        if (previous == null) return
        val interval = (timestamp - previous).toDouble()
        if (typicalIntervalNs > 0.0 && interval > typicalIntervalNs * GAP_FACTOR && interval > MIN_GAP_NS) {
            Log.status(
                "CameraEvents",
                "frame gap ${"%.1f".format(interval / 1_000_000.0)} ms " +
                    "(typical ${"%.1f".format(typicalIntervalNs / 1_000_000.0)} ms) | ${exposureSummary(result)}",
            )
        } else {
            typicalIntervalNs = if (typicalIntervalNs == 0.0) interval else typicalIntervalNs * 0.95 + interval * 0.05
        }
    }

    private fun exposureSummary(result: CaptureResult): String {
        val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        return "shutter=1/${exposureNs?.let { 1_000_000_000L / it }} " +
            "iso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} " +
            "focusDistance=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}"
    }

    private companion object {
        /** A frame this many times later than typical counts as a gap. */
        const val GAP_FACTOR = 1.5

        /** Ignore gaps under 20 ms: normal jitter of a 30-60 fps stream. */
        const val MIN_GAP_NS = 20_000_000.0
    }
}
