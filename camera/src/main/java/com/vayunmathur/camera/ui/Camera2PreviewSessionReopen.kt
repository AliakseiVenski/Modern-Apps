package com.vayunmathur.camera.ui

import com.vayunmathur.camera.platform.camera2.FrameSize

/**
 * Closes and reopens the live session on the viewfinder's own surface so the next configure reads the
 * current session parameters and output list. No-op before the session and the view surface exist.
 */
internal fun Camera2PreviewSession.reopen() {
    val live = session ?: return
    val cameraId = resolvedCameraId ?: return
    val view = bridge.state
    val viewSurface = view.surface ?: return
    val size = FrameSize(view.width, view.height)
    pinPreviewStream(size)
    reconfiguring.value = true
    live.close()
    live.open(cameraId = cameraId, surface = viewSurface, requestedSize = size)
}
