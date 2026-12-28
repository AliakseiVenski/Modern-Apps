package com.vayunmathur.camera.ui

import com.vayunmathur.camera.platform.camera2.FrameSize
import com.vayunmathur.library.log.Log

/**
 * Schedules an automatic reopen after a device-level failure (HAL crash or camera provider
 * restart). Backs off across attempts because the camera service needs a few seconds to
 * come back; exhausts into the normal retryable bind-error latch.
 */
internal fun Camera2PreviewSession.scheduleReconnect() {
    val attempt = reconnectAttempts.incrementAndGet()
    if (closed || attempt > MAX_RECONNECT_ATTEMPTS) {
        reconnectPending.set(false)
        if (!closed) {
            reconfiguring.value = false
            errorGate.report(lastError ?: "Camera2 preview failed to reopen")
        }
        return
    }
    reconfiguring.value = true
    val delayMs = RECONNECT_DELAYS_MS.getOrElse(attempt - 1) { RECONNECT_DELAYS_MS.last() }
    Log.status("Camera2Preview", "auto-reconnect attempt $attempt in ${delayMs}ms: $lastError")
    executor.postDelayed(delayMs) { reopenAfterFailure() }
}

private fun Camera2PreviewSession.reopenAfterFailure() {
    if (closed) {
        reconnectPending.set(false)
        return
    }
    val live = session
    val cameraId = resolvedCameraId
    val state = bridge.state
    val surface = state.surface
    if (live == null || cameraId == null || surface == null) {
        // No live surface yet: the bridge's Available event opens the session when it arrives.
        reconnectPending.set(false)
        return
    }
    // Allow the next error callback to schedule a further attempt before issuing the open.
    reconnectPending.set(false)
    val size = FrameSize(state.width, state.height)
    pinPreviewStream(size)
    live.close()
    live.open(cameraId, surface, size)
}

/** Delivers a recorded init failure to onError, at most once. */
internal fun Camera2PreviewSession.deliverPendingError() {
    val message = pendingInitError ?: return
    pendingInitError = null
    Log.status("Camera2Preview", message)
    errorGate.report(message)
}

/** True after [close]; pending rebuilds must not run. */
internal fun Camera2PreviewSession.isClosedForRebuild(): Boolean = closed

/** Auto-reconnect delays after device-level errors; the HAL service restarts in ~3 s. */
private val RECONNECT_DELAYS_MS = longArrayOf(1_500L, 2_000L, 3_000L, 4_000L, 5_000L)
private const val MAX_RECONNECT_ATTEMPTS = 5
