package com.vayunmathur.camera.ui

import android.view.Surface
import com.vayunmathur.camera.platform.camera2.FrameSize
import com.vayunmathur.camera.platform.camera2.setRecordingSurface

/**
 * Makes [surface] (or none) an output of the live session. The output list is fixed at configure, so
 * a change reopens the session on the viewfinder's own surface; before the view has a surface the
 * normal open picks it up.
 */
internal fun Camera2PreviewSession.applyRecordingSurface(surface: Surface?) {
    val live = session ?: return
    val cameraId = resolvedCameraId ?: return
    if (live.recordingDropped || live.recordingSurface === surface) return
    live.setRecordingSurface(surface)
    val view = bridge.state
    val viewSurface = view.surface ?: return
    val size = FrameSize(view.width, view.height)
    pinPreviewStream(size)
    live.close()
    live.open(cameraId = cameraId, surface = viewSurface, requestedSize = size)
}
