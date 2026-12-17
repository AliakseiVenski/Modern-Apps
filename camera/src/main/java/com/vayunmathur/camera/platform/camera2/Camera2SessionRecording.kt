package com.vayunmathur.camera.platform.camera2

import android.view.Surface

/**
 * Recording through the viewfinder session: the encoder's input surface is a configured output of
 * this session from the open, so a take only adds it to the repeating request (no device or
 * session restart at the record press). The session, not an engine, owns the camera device.
 */

/** Takes effect on the next [Camera2Session.open]; the caller reopens the session to apply it. */
fun Camera2Session.setRecordingSurface(surface: Surface?) {
    if (!recordingDropped) recordingSurface = surface
}

/**
 * Adds ([active]) or removes the recording surface from the repeating request; [onApplied] runs on
 * the executor right after the new request is issued, so a stop can signal end of stream knowing no
 * further frames are requested for the encoder.
 */
fun Camera2Session.setEncoderActive(active: Boolean, onApplied: () -> Unit = {}) {
    try {
        executor.execute {
            controls = controls.copy(encoderActive = active && recordingSurface != null)
            issueRepeatingRequest()
            onApplied()
        }
    } catch (e: java.util.concurrent.RejectedExecutionException) {
        onApplied()
    }
}
