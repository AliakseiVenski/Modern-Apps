package com.vayunmathur.camera.platform

import kotlinx.coroutines.flow.MutableStateFlow

/** Counts preview frames per full second for the debug overlay's measured fps. */
internal class FrameRateMeter {
    val fps = MutableStateFlow(0)
    private var windowStartNs = 0L
    private var framesInWindow = 0

    fun onFrame(nowNs: Long) {
        if (windowStartNs == 0L) windowStartNs = nowNs
        framesInWindow++
        if (nowNs - windowStartNs >= 1_000_000_000L) {
            fps.value = framesInWindow
            framesInWindow = 0
            windowStartNs = nowNs
        }
    }
}
