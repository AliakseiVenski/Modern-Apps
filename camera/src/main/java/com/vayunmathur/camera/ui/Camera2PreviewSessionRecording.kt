package com.vayunmathur.camera.ui

import android.view.Surface
import com.vayunmathur.camera.platform.camera2.setRecordingSurface

/**
 * Makes [surface] (or none) an output of the live session. The output list is fixed at configure, so
 * a change reopens the session on the viewfinder's own surface; before the view has a surface the
 * normal open picks it up.
 */
internal fun Camera2PreviewSession.applyRecordingSurface(surface: Surface?): Boolean {
    val live = session ?: return false
    if (resolvedCameraId == null || live.recordingDropped || live.recordingSurface === surface) return false
    live.setRecordingSurface(surface)
    reopen()
    return true
}
