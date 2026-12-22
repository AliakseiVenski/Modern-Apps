package com.vayunmathur.camera.ui

import android.content.Context
import android.hardware.camera2.CameraManager
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.vayunmathur.camera.domain.LensFacing
import com.vayunmathur.camera.platform.camera2.AndroidCamera2Driver
import com.vayunmathur.camera.platform.camera2.Camera2Executor
import com.vayunmathur.camera.platform.camera2.Camera2IdResolution
import com.vayunmathur.camera.platform.camera2.Camera2IdResolver
import com.vayunmathur.camera.platform.camera2.Camera2Session
import com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.camera.platform.camera2.FrameSize
import com.vayunmathur.camera.platform.camera2.OnceErrorReporter
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceBridge
import com.vayunmathur.camera.platform.camera2.VendorKeyMode
import com.vayunmathur.camera.platform.camera2.RawRingConfig
import com.vayunmathur.camera.platform.camera2.RawRingGate
import com.vayunmathur.camera.platform.camera2.ReprocessRingConfig
import com.vayunmathur.camera.platform.camera2.ReprocessRingGate
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceEvent
import com.vayunmathur.library.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Camera2 (Phase 2) viewfinder: a TextureView whose surface feeds a
 * [Camera2Session]. Rendered only when the preview-engine gate selects
 * Camera2 (PHOTO + gate on — see `PreviewEnginePolicy`); the CameraX
 * viewfinder path is untouched otherwise.
 *
 * The [modifier] carries the same graphicsLayer RenderEffects / clipping as
 * the CameraX preview, so warmth/bokeh grading composites identically over
 * this TextureView (EMBEDDED-style texture rendering under the overlay tree).
 *
 * Ownership: this composition owns the executor and the session; both are
 * torn down when it leaves composition (mode switch, lens flip, gate off).
 *
 * [cameraId] is the bind identity only (the selected lens's id, used for
 * the fallback-latch key). It is NEVER handed to CameraManager: the session
 * is opened with the id [Camera2IdResolver] maps from [lensFacing] over
 * `CameraManager.cameraIdList`. A mapping or characteristics failure is an
 * error path (one [onError] via the holder's one-shot gate, delivered after
 * composition), never an exception escaping composition.
 *
 * Startup ordering: the holder is keyed on [lensFacing] only, so the
 * background lens enumeration reconciling the startup-seeded lens (same
 * facing, corrected id) does NOT rebuild the session. The session itself is
 * built off the main thread ([Camera2PreviewSession.build] on
 * `Dispatchers.Default`): `cameraIdList`, per-id `LENS_FACING` reads and the
 * full characteristics snapshot are HAL binder calls and must not run
 * during composition on main, and nothing here waits on CameraX
 * (`ProcessCameraProvider`) initialisation at all.
 */
@Composable
internal fun Camera2Preview(
    cameraId: String,
    lensFacing: LensFacing?,
    zoomRatio: Float,
    torchOn: Boolean,
    exposureCompEv: Float,
    flashSetting: com.vayunmathur.camera.domain.FlashSetting =
        com.vayunmathur.camera.domain.FlashSetting.OFF,
    previewFps: Int? = null,
    constantFps: Boolean = false,
    constantFpsStabilization: com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization =
        com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization.OFF,
    constantFpsKeyModes: Map<String, VendorKeyMode> = emptyMap(),
    onSessionChanged: (Camera2Session?) -> Unit = {},
    onError: (String) -> Unit = {},
    /** Called once when the bind is first requested (startup ordering log). */
    onBindRequested: () -> Unit = {},
    /** Plane consumer for the analysis stream; null = no analysis output. */
    analysisConsumer: com.vayunmathur.camera.platform.camera2.AnalysisConsumer? = null,
    /** Encoder input surface the session records into (video mode); null = a viewfinder-only session. */
    recordingSurface: android.view.Surface? = null,
    /** Keep [recordingSurface] in idle requests too (the look ImageReader drops idle frames). */
    recordingIdleTarget: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val latestRecordingSurface = rememberUpdatedState(recordingSurface)
    val latestRecordingIdleTarget = rememberUpdatedState(recordingIdleTarget)
    val sessionHolder = remember(lensFacing) {
        Camera2PreviewSession(
            context, lensFacing, onError, analysisConsumer,
            recordingSurface = { latestRecordingSurface.value },
            recordingIdleTarget = { latestRecordingIdleTarget.value },
        )
    }
    var session by remember(sessionHolder) { mutableStateOf<Camera2Session?>(null) }
    val rebuildScope = androidx.compose.runtime.rememberCoroutineScope()
    // A configure/device failure before the first frame rebuilds the
    // session with the next, smaller output profile (the holder owns
    // the ladder); only exhausting it reports through onError.
    sessionHolder.rebuildHandler = {
        rebuildScope.launch {
            // The HAL unregisters the device for a moment after a
            // configure death; give it time to come back before reopening.
            kotlinx.coroutines.delay(4000)
            if (sessionHolder.isClosedForRebuild()) return@launch
            val rebuilt = sessionHolder.rebuildNext()
            session = rebuilt
            if (rebuilt != null) onSessionChanged(rebuilt)
        }
    }

    DisposableEffect(sessionHolder) {
        onDispose {
            onSessionChanged(null)
            sessionHolder.close()
        }
    }
    // Build the session off-main, then publish it. Init/mapping failures are
    // delivered here, after composition, exactly once: reporting them from
    // remember{} would mutate ViewModel state mid-composition and re-enter
    // this composable in the same pass.
    LaunchedEffect(sessionHolder) {
        onBindRequested()
        sessionHolder.build()
        session = sessionHolder.session
        if (session != null) onSessionChanged(session)
        sessionHolder.deliverPendingError()
    }
    LaunchedEffect(session, zoomRatio) { session?.setZoomRatio(zoomRatio) }
    LaunchedEffect(session, torchOn) { session?.setTorch(torchOn) }
    LaunchedEffect(session, exposureCompEv) {
        session?.setExposureCompEv(exposureCompEv)
    }
    var appliedTuning by remember(session) {
        mutableStateOf<PreviewTuning?>(null)
    }
    LaunchedEffect(
        session,
        previewFps,
        constantFps,
        constantFpsStabilization,
        constantFpsKeyModes,
        recordingSurface,
        recordingIdleTarget,
    ) {
        val live = session ?: return@LaunchedEffect
        // Session parameters are read at configure: the constant-fps fps, stabilization and the
        // vendor keys, plus the recording surface output list. Applying one in flight can hang the
        // HAL, so changes go through a clean reconfigure instead.
        val tuning = PreviewTuning(
            fps = previewFps.takeIf { constantFps },
            constantFps = constantFps,
            stabilization = constantFpsStabilization,
            keyModes = constantFpsKeyModes,
        )
        val previous = appliedTuning
        if (previous != null && previous != tuning) {
            // Coalesce rapid changes: reopening per tap races the previous close and the HAL
            // answers with CAMERA_ERROR (serious error), degrading the profile ladder to an error.
            kotlinx.coroutines.delay(300)
        }
        // Controls first, then the reopen: its configure reads what this effect just set.
        live.setPreviewFps(previewFps, constantFps, constantFpsStabilization, constantFpsKeyModes)
        appliedTuning = tuning
        val surfaceReopened = sessionHolder.applyRecordingSurface(recordingSurface, recordingIdleTarget)
        if (previous != null && previous != tuning && previewFps != null && !surfaceReopened) {
            sessionHolder.reopen()
        }
    }
    LaunchedEffect(session, flashSetting) {
        session?.setFlashSetting(flashSetting)
    }

    val liveSession = session
    if (liveSession == null) {
        // Building (one frame) or failed bind: on failure the fallback latch
        // (signalled via onError) switches this bind to CameraX; until that
        // recomposition lands, black-fill instead of constructing another
        // Camera2PreviewSession.
        Box(modifier = modifier.background(Color.Black))
        return
    }
    val reconfiguring by sessionHolder.reconfiguring.collectAsState()

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).also { view ->
                    liveSession.setDisplayRotationDegrees(
                        (view.display?.rotation ?: 0) * 90,
                    )
                    sessionHolder.bridge.attachTo(view)
                }
            },
            modifier = Modifier.matchParentSize(),
        )
        if (reconfiguring) {
            // The reopen's device-close cooldown freezes the last frame; a dark tint marks it as applying.
            Box(Modifier.matchParentSize().background(Color(0x80000000)))
        }
    }
}

/** Session parameters that are read at configure; a change needs a clean reopen. */
private data class PreviewTuning(
    val fps: Int?,
    val constantFps: Boolean,
    val stabilization: ConstantFpsStabilization,
    val keyModes: Map<String, VendorKeyMode>,
)
