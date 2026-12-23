package com.vayunmathur.camera.platform

import com.vayunmathur.camera.domain.LensEvOffsets
import com.vayunmathur.camera.domain.ZoomGlide
import com.vayunmathur.camera.platform.camera2.Camera2Session
import com.vayunmathur.library.log.Log
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

fun CameraViewModel.setQrResult(text: String?) {
    qrResultMutable.value = text
}

/**
 * Syncs an already-applied [ratio] to the displayed value (used by the zoom
 * bar). Kept for callers that applied zoom themselves; the preview pinch
 * path goes through [setZoomRatio], which applies to the session itself.
 */
fun CameraViewModel.onViewfinderZoomRatio(ratio: Float) {
    // Zoom-locked modes (PANORAMA/PHOTOSPHERE): a pinch that already
    // reached the camera is forced straight back to 1x, and the stored
    // ratio is left alone so leaving the mode restores it.
    if (cameraModeMutable.value.isZoomLockedTo1x()) {
        activeCamera2Session?.setZoomRatio(ZOOM_LOCK_RATIO)
        return
    }
    zoomRatioMutable.value = ratio
    // While a recording owns the camera the preview session is gone, so
    // the ratio must also reach the recording engine or the gesture only
    // updates the stored/displayed value.
    camera2RecordingState.engine?.setZoomRatio(ratio)
    viewModelScope.launch { ds.setString("camera_zoom_ratio", ratio.toString()) }
    syncSelectedLensToZoomStop(ratio)
}

/** Live device zoom range from the active session's characteristics; 1x-only when no session. */
fun CameraViewModel.currentZoomRange(): Pair<Float, Float> {
    val range = activeCamera2Session?.characteristics?.zoomRatioRange
    return if (range != null) range.lower to range.upper else 1f to 1f
}

/**
 * Applies a zoom change to the live session (and recording engine) and
 * the displayed ratio, clamped to the session range. Shared by the live
 * and committed paths; committed-only side effects (persistence,
 * lens-stop sync) are the caller's, in [setZoomRatio].
 */
private fun CameraViewModel.applyZoomRatio(ratio: Float): Float? {
    // Zoom-locked modes ignore the request entirely (the zoom bar is
    // hidden there; this is the backstop for any other caller): apply
    // 1x to the session, never to the stored/persisted ratio.
    if (cameraModeMutable.value.isZoomLockedTo1x()) {
        activeCamera2Session?.setZoomRatio(ZOOM_LOCK_RATIO)
        return null
    }
    val session = activeCamera2Session
    val range = session?.characteristics?.zoomRatioRange
    val clamped = if (range != null) ratio.coerceIn(range.lower, range.upper) else ratio
    zoomRatioMutable.value = clamped
    session?.setZoomRatio(clamped)
    // While recording, the preview session above is torn down and the
    // recording engine owns the camera: forward the change there (it
    // clamps against its own lens snapshot), otherwise a pinch/zoom-bar
    // change mid-take silently left the encoder at the record-press
    // framing while the UI showed the new ratio.
    camera2RecordingState.engine?.setZoomRatio(clamped)
    return clamped
}

/**
 * Live (in-gesture) zoom: a ZoomBar scrub or preview pinch move. Applies
 * the ratio continuously, but runs NO committed side effects — no
 * DataStore persist per move and no lens-stop sync. Syncing the lens
 * mid-scrub changes `selectedLens`, which the session bind is keyed on,
 * so crossing a stop (0.5x/1x/2x/5x) rebound the session and fought
 * the gesture at exactly those ratios (the scrub jitter). The gesture's
 * final ratio is committed through [setZoomRatio] on release.
 */
fun CameraViewModel.setZoomRatioLive(ratio: Float) {
    zoomGlideJob?.cancel()
    zoomGlideTargetMutable.value = null
    applyZoomRatio(ratio)
}

/**
 * Committed zoom (chip tap, scrub/pinch release, lens/Wear selection). A change of more than a
 * hair glides there ([ZoomGlide]) so the camera crosses its lens switch points smoothly, in the
 * preview and during a take; persistence and the lens-stop sync run once the glide has landed.
 */
fun CameraViewModel.setZoomRatio(ratio: Float) {
    zoomGlideJob?.cancel()
    zoomGlideTargetMutable.value = null
    val from = zoomRatioMutable.value
    val range = activeCamera2Session?.characteristics?.zoomRatioRange
    val target = if (range != null) ratio.coerceIn(range.lower, range.upper) else ratio
    if (cameraModeMutable.value.isZoomLockedTo1x() || !ZoomGlide.shouldGlide(from, target)) {
        commitZoomRatio(ratio)
        return
    }
    zoomGlideTargetMutable.value = target
    zoomGlideJob = viewModelScope.launch {
        val durationMs = ZoomGlide.durationMs(from, target)
        val startMs = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val progress = (android.os.SystemClock.elapsedRealtime() - startMs).toFloat() / durationMs
            if (progress >= 1f) break
            applyZoomRatio(ZoomGlide.ratioAt(from, target, progress))
            delay(ZOOM_GLIDE_TICK_MS)
        }
        commitZoomRatio(target)
        zoomGlideTargetMutable.value = null
    }
}

private const val ZOOM_GLIDE_TICK_MS = 16L

private fun CameraViewModel.commitZoomRatio(ratio: Float) {
    val clamped = applyZoomRatio(ratio) ?: return
    viewModelScope.launch { ds.setString("camera_zoom_ratio", clamped.toString()) }
    // A committed zoom landing on a lens stop commits that lens too
    // (selectedLens + startup persistence + night reset); between stops
    // the selection is left alone. See syncSelectedLensToZoomStop.
    syncSelectedLensToZoomStop(clamped)
}

/**
 * Restore the previously selected zoom after a (re)bind instead of snapping back to the
 * hardware default. [zoomRatioMutable] holds the last value the user picked (kept in memory across
 * teardown/rebind and loaded from DataStore on process restart); clamp it to the new lens'
 * supported range and re-apply it to the camera. Fixes issue #631 (zoom reset on resume).
 */
internal fun CameraViewModel.restoreZoom(minZoom: Float, maxZoom: Float) {
    // Zoom-locked modes (PANORAMA/PHOTOSPHERE) bind at 1x regardless of
    // the stored ratio. The stored value is deliberately NOT clamped
    // into zoomRatioMutable here: it belongs to the non-locked modes
    // and must come back untouched when the user leaves the mode.
    if (cameraModeMutable.value.isZoomLockedTo1x()) {
        activeCamera2Session?.setZoomRatio(ZOOM_LOCK_RATIO)
        return
    }
    val desired = zoomRatioMutable.value.coerceIn(minZoom, maxZoom)
    zoomRatioMutable.value = desired
    activeCamera2Session?.setZoomRatio(desired)
}

fun CameraViewModel.updateZoomLevels(minZoom: Float, maxZoom: Float) {
    Log.dev(
        "NightPreview",
        "updateZoomLevels() min=$minZoom max=$maxZoom " +
            "nightPreviewActive=${nightPreviewActiveMutable.value} " +
            "photoActive=${photoSessionActiveMutable.value} currentRatio=${zoomRatioMutable.value} " +
            "thread=${Thread.currentThread().name}"
    )
    lastZoomMin = minZoom
    lastZoomMax = maxZoom
    val levels = com.vayunmathur.camera.domain.LensSelectionLogic
        .buildZoomLevels(minZoom, maxZoom, customZoomStopsMutable.value)
    Log.dev(
        "NightPreview",
        "updateZoomLevels() emitting levels=$levels – if min=1f max=1f, only [1x] will show, " +
            "explaining 'all zoom levels also disappear'"
    )
    availableZoomLevelsMutable.value = levels
}

/**
 * Tap-to-focus entry for the overlay gesture layer: routes the tap to
 * the live Camera2 session's metering transform. Returns false when no
 * session is live (the tap is dropped, as before). [locked] keeps the
 * metered point until the next tap (the session holds AF/AE regions
 * until cleared or replaced — there is no auto-cancel timer on this
 * path, so a plain tap also persists; the focus ring UI reflects it).
 */
fun CameraViewModel.tapToFocusAt(xFraction: Float, yFraction: Float, locked: Boolean): Boolean {
    if (cameraModeMutable.value == CameraMode.SLOW_MO) {
        val highSpeed = activeCamera2HighSpeedSession ?: run {
            Log.status("TapToFocus", "slo-mo focus requested with no live high-speed session (locked=$locked); tap dropped")
            return false
        }
        highSpeed.tapToFocus(
            xFraction,
            yFraction,
            mirrored = currentLensFacing() == com.vayunmathur.camera.domain.LensFacing.FRONT,
        )
        focusLockedMutable.value = locked
        // Release the tap region after the hold so continuous AF returns to
        // stock full-frame metering instead of staying stuck on the tap point.
        val generation = ++focusTapGeneration
        viewModelScope.launch {
            delay(TAP_FOCUS_HOLD_MS)
            if (generation == focusTapGeneration && activeCamera2HighSpeedSession === highSpeed) {
                highSpeed.clearMetering()
            }
        }
        return true
    }
    val session = activeCamera2Session ?: run {
        Log.status("TapToFocus", "focus requested with no live Camera2 session (locked=$locked); tap dropped")
        return false
    }
    session.tapToFocus(
        xFraction,
        yFraction,
        mirrored = currentLensFacing() == com.vayunmathur.camera.domain.LensFacing.FRONT,
    )
    focusLockedMutable.value = locked
    val generation = ++focusTapGeneration
    if (locked) lockFocusOnceSettled(session, generation) else releaseTapScanLater(session, generation)
    return true
}

/**
 * A plain tap holds its one AF scan for [TAP_FOCUS_HOLD_MS], then continuous AF takes over again.
 * The HAL sometimes stalls the preview mid-scan until the scan is cancelled, so a frame gap over
 * [TAP_FOCUS_STALL_MS] releases it early.
 */
private fun CameraViewModel.releaseTapScanLater(session: Camera2Session, generation: Int) {
    viewModelScope.launch {
        val end = android.os.SystemClock.elapsedRealtime() + TAP_FOCUS_HOLD_MS
        while (android.os.SystemClock.elapsedRealtime() < end) {
            delay(TAP_FOCUS_POLL_MS)
            if (session !== activeCamera2Session) return@launch
            if (generation != focusTapGeneration || focusLockedMutable.value) return@launch
            if (android.os.SystemClock.elapsedRealtime() - lastFrameMs > TAP_FOCUS_STALL_MS) break
        }
        if (session === activeCamera2Session && generation == focusTapGeneration && !focusLockedMutable.value) {
            session.releaseTapScan()
        }
    }
}

private const val TAP_FOCUS_HOLD_MS = 3_000L
private const val TAP_FOCUS_POLL_MS = 50L
private const val TAP_FOCUS_STALL_MS = 100L

/**
 * A locked tap first lets AF focus at the tapped point, then parks the lens at the distance of the
 * first settled frame after it (waits up to [FOCUS_LOCK_WAIT_MS]; locks at the last known distance
 * if AF never settles). AF stays off after that, so moving the camera cannot refocus.
 */
private fun CameraViewModel.lockFocusOnceSettled(session: Camera2Session, generation: Int) {
    val tappedAt = android.os.SystemClock.elapsedRealtime()
    viewModelScope.launch {
        while (android.os.SystemClock.elapsedRealtime() - tappedAt < FOCUS_LOCK_WAIT_MS &&
            lastFocusedAtMs < tappedAt + FOCUS_LOCK_SETTLE_AFTER_TAP_MS
        ) {
            delay(FOCUS_LOCK_POLL_MS)
            if (session !== activeCamera2Session) return@launch
        }
        if (session !== activeCamera2Session) return@launch
        if (generation != focusTapGeneration || !focusLockedMutable.value) return@launch
        lastFocusedDistance?.let { session.lockFocusDistance(it) }
    }
}

private const val FOCUS_LOCK_WAIT_MS = 3_000L
private const val FOCUS_LOCK_SETTLE_AFTER_TAP_MS = 300L
private const val FOCUS_LOCK_POLL_MS = 100L

fun CameraViewModel.startFocusAndMeteringAt(xFraction: Float, yFraction: Float): Boolean {
    focusLockedMutable.value = false
    return tapToFocusAt(xFraction, yFraction, locked = false)
}

fun CameraViewModel.lockFocusAndMeteringAt(xFraction: Float, yFraction: Float): Boolean =
    tapToFocusAt(xFraction, yFraction, locked = true)

/** Returns metering to the session's default continuous AF/AE. */
internal fun CameraViewModel.fallbackToDefaultMetering() {
    activeCamera2Session?.clearMetering()
    activeCamera2HighSpeedSession?.clearMetering()
}

fun CameraViewModel.clearFocusLock() {
    activeCamera2Session?.clearMetering()
    activeCamera2HighSpeedSession?.clearMetering()
    focusLockedMutable.value = false
}

fun CameraViewModel.enableTorch(enabled: Boolean) {
    activeCamera2Session?.setTorch(enabled)
}

fun CameraViewModel.applyExposureCompensation(value: Float) {
    val session = activeCamera2Session ?: return
    val range = session.characteristics.exposureCompensationEvRange?.let { it.lower..it.upper }
    session.setExposureCompEv(totalExposureEv(value, zoomRatioMutable.value, range = range))
}

/**
 * The EV sent to the HAL: the slider (normalized to -1..1; each half scales against its own end of
 * the lens's EV range, as the CameraX index path did) plus the per-lens offset at [zoom], held in range.
 */
internal fun CameraViewModel.totalExposureEv(
    slider: Float,
    zoom: Float,
    offsets: LensEvOffsets = lensEvOffsetsMutable.value,
    range: ClosedFloatingPointRange<Float>? = exposureCompRangeMutable.value?.let { it.start..it.endInclusive },
): Float {
    val sliderEv = if (range != null) {
        if (slider >= 0f) slider * range.endInclusive else -slider * range.start
    } else {
        slider * 2f
    }
    return offsets.totalEv(sliderEv, zoom, lastZoomMin, range)
}

/**
 * Pushes the current flash mode onto the bound ImageCapture (runtime-mutable, no rebind).
 * The ScreenFlash is attached first (and cleared on hardware lenses) so a
 * FLASH_MODE_SCREEN capture never fires without its UI mechanism in place.
 */
/**
 * Flash mode is pushed onto the Camera2 session by the preview
 * composable (flashSetting parameter) and resolved per still by
 * StillCapturePlanner; this no-op keeps the legacy effect call sites
 * compiling until they are removed with the session layer.
 */
fun CameraViewModel.applyImageCaptureFlashMode() {
    activeCamera2Session?.setFlashSetting(
        when (flashModeMutable.value) {
            FlashMode.ON -> com.vayunmathur.camera.domain.FlashSetting.ON
            FlashMode.AUTO -> com.vayunmathur.camera.domain.FlashSetting.AUTO
            FlashMode.OFF -> com.vayunmathur.camera.domain.FlashSetting.OFF
        }
    )
}

/** Recording-timer tick (1s). */
private const val RECORDING_TIMER_TICK_MS = 1000L

/** Publishes whether the live session carries an analysis stream. */
internal fun CameraViewModel.onSessionBound() {
    analysisStreamActiveMutable.value = analysisSink != null
}

internal fun CameraViewModel.startRecordingTimer() {
    recordingTimerJob?.cancel()
    isRecordingMutable.value = true
    recordingPausedMutable.value = false
    recordingDurationSecMutable.value = 0
    recordingTimerJob = viewModelScope.launch {
        while (true) {
            delay(RECORDING_TIMER_TICK_MS)
            if (!recordingPausedMutable.value) recordingDurationSecMutable.value += 1
        }
    }
}

internal fun CameraViewModel.stopRecordingTimer() {
    isRecordingMutable.value = false
    recordingPausedMutable.value = false
    recordingTimerJob?.cancel()
    recordingDurationSecMutable.value = 0
}
