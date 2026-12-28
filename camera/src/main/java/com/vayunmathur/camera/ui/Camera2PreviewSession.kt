package com.vayunmathur.camera.ui

import android.content.Context
import android.hardware.camera2.CameraManager
import android.view.TextureView
import com.vayunmathur.camera.domain.LensFacing
import com.vayunmathur.camera.platform.camera2.AndroidCamera2Driver
import com.vayunmathur.camera.platform.camera2.Camera2Executor
import com.vayunmathur.camera.platform.camera2.Camera2IdResolution
import com.vayunmathur.camera.platform.camera2.Camera2IdResolver
import com.vayunmathur.camera.platform.camera2.Camera2Session
import com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
import com.vayunmathur.camera.platform.camera2.FrameSize
import com.vayunmathur.camera.platform.camera2.LensCharacteristicsSnapshot
import com.vayunmathur.camera.platform.camera2.OnceErrorReporter
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceBridge
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceEvent
import com.vayunmathur.camera.platform.camera2.RawRingConfig
import com.vayunmathur.camera.platform.camera2.RawRingGate
import com.vayunmathur.camera.platform.camera2.ReprocessRingConfig
import com.vayunmathur.camera.platform.camera2.ReprocessRingGate
import com.vayunmathur.camera.platform.camera2.setRecordingSurface
import com.vayunmathur.library.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Executor + bridge + session for one resolved Camera2 id; built once via
 * [build] (off the main thread), closed once. Build never throws: a facing
 * with no `cameraIdList` match, or a guarded characteristics read that
 * fails, leaves [session] null and records the reason for
 * [deliverPendingError] (one-shot through [OnceErrorReporter], shared with
 * the session listener, so init and runtime errors together signal the
 * fallback latch at most once per holder).
 */
internal class Camera2PreviewSession(
    private val context: Context,
    private val lensFacing: LensFacing?,
    onError: (String) -> Unit = {},
    private val analysisConsumer: com.vayunmathur.camera.platform.camera2.AnalysisConsumer? = null,
    /** The encoder surface a new session starts out with (video mode), read at build time. */
    private val recordingSurface: () -> android.view.Surface? = { null },
    private val recordingIdleTarget: () -> Boolean = { false },
) {
    val executor = Camera2Executor("Camera2Preview-${lensFacing?.name ?: "unknown"}")

    @Volatile
    var session: Camera2Session? = null
        private set

    @Volatile
    internal var resolvedCameraId: String? = null
        private set

    @Volatile
    internal var closed = false

    /** Invoked (on the session executor) when a pre-streaming failure should rebuild degraded. */
    @Volatile
    var rebuildHandler: (() -> Unit)? = null

    val reconfiguring = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Output-profile rung; advances only on pre-streaming failures. */
    @Volatile
    private var profileIndex = 0

    /** True once the current session has streamed a frame (failures after this are real errors). */
    @Volatile
    private var streamed = false

    /** One rebuild at a time: a dying session reports several errors for one failure. */
    private val rebuildInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /** One auto-reconnect at a time after a device-level error (HAL crash / provider restart). */
    internal val reconnectPending = java.util.concurrent.atomic.AtomicBoolean(false)
    internal val reconnectAttempts = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    internal var lastError: String? = null

    private var facadeSnapshot: com.vayunmathur.camera.platform.camera2.LensCharacteristicsSnapshot? = null

    val bridge: PreviewSurfaceBridge = PreviewSurfaceBridge { event ->
        val liveSession = session
        val liveCameraId = resolvedCameraId
        com.vayunmathur.library.log.Log.status(
            "Camera2PreviewEvent",
            "event=${event::class.simpleName} session=${liveSession != null} cameraId=$liveCameraId",
        )
        if (liveSession == null || liveCameraId == null) return@PreviewSurfaceBridge
        when (event) {
            is PreviewSurfaceEvent.Available -> {
                pinPreviewStream(FrameSize(event.width, event.height))
                openedStreamSize = selectPreviewFor(event.width, event.height)
                liveSession.open(
                    cameraId = liveCameraId,
                    surface = event.surface,
                    requestedSize = FrameSize(event.width, event.height),
                )
            }
            is PreviewSurfaceEvent.SizeChanged -> {
                val selected = selectPreviewFor(event.width, event.height)
                if (selected != null && selected == openedStreamSize) {
                    // Same stream size: only the view geometry changed, so keep the session.
                    bridge.applyPreviewTransform()
                    return@PreviewSurfaceBridge
                }
                // No resize API on the Phase-2 session: reopen at the new
                // size so the stream is re-validated up front.
                pinPreviewStream(FrameSize(event.width, event.height))
                openedStreamSize = selected
                liveSession.close()
                liveSession.open(
                    cameraId = liveCameraId,
                    surface = event.surface,
                    requestedSize = FrameSize(event.width, event.height),
                )
            }
            is PreviewSurfaceEvent.Destroyed -> {
                openedStreamSize = null
                liveSession.close()
            }
        }
    }

    /**
     * Pins the bridge's buffer to the size the session will select for
     * [requested] and installs its fill transform. Must run before
     * `open`: the HAL reads the buffer size at configure time, so pinning
     * after streaming starts would leave the stream at the view size and
     * the transform describing a different buffer than the one streaming.
     */
    private var openedStreamSize: FrameSize? = null

    private fun selectPreviewFor(width: Int, height: Int): FrameSize? {
        val snapshot = facadeSnapshot ?: return null
        return com.vayunmathur.camera.platform.camera2.StreamSelection
            .selectSessionPreviewSize(FrameSize(width, height), snapshot, bridge.displayRotationDegrees)
    }

    internal fun pinPreviewStream(requested: FrameSize) {
        val snapshot = facadeSnapshot ?: return
        val selected = com.vayunmathur.camera.platform.camera2.StreamSelection
            .selectSessionPreviewSize(requested, snapshot, bridge.displayRotationDegrees)
            ?: return
        bridge.setPreviewStream(selected, snapshot.sensorOrientationDegrees, lensFacing)
    }

    internal val errorGate = OnceErrorReporter(onError)

    @Volatile
    internal var pendingInitError: String? = null

    /**
     * Resolves the Camera2 id from [lensFacing] over `CameraManager` and
     * reads the characteristics snapshot — all HAL binder work, so it runs
     * on `Dispatchers.Default`, never on the composition/main thread, and
     * never awaits CameraX initialisation. Safe to call once; a close that
     * raced the build closes the freshly built session immediately.
     */
    suspend fun build() {
        if (session != null || closed) return
        val buildStart = android.os.SystemClock.elapsedRealtime()
        var built: Camera2Session? = null
        try {
            withContext(Dispatchers.Default) {
                val manager = context.getSystemService(CameraManager::class.java)
                if (manager == null) {
                    pendingInitError = "Camera2 preview init failed for facing $lensFacing: no CameraManager"
                    return@withContext
                }
                when (
                    val resolution = Camera2IdResolver.resolve(
                        lensFacing,
                        CharacteristicsFacade.cameraIdFacings(manager),
                    )
                ) {
                    is Camera2IdResolution.Unavailable -> pendingInitError = resolution.reason
                    is Camera2IdResolution.Resolved -> {
                        resolvedCameraId = resolution.cameraId
                        val facade = CharacteristicsFacade.tryFromCameraManager(
                            manager, resolution.cameraId,
                        )
                        if (facade == null) {
                            pendingInitError =
                                "Camera2 preview init failed for facing $lensFacing: " +
                                    "getCameraCharacteristics failed for Camera2 id ${resolution.cameraId}"
                            return@withContext
                        }
                        facadeSnapshot = facade.snapshot
                        built = buildSessionForProfile(facade.snapshot, manager)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            pendingInitError = "Camera2 preview init failed for facing $lensFacing: ${e.message}"
        } catch (e: IllegalArgumentException) {
            pendingInitError = "Camera2 preview init failed for facing $lensFacing: ${e.message}"
        } catch (e: SecurityException) {
            pendingInitError = "Camera2 preview init failed for facing $lensFacing: ${e.message}"
        }
        Log.status(
            "CameraInitTiming",
            "holder $lensFacing: id resolve + characteristics ${android.os.SystemClock.elapsedRealtime() - buildStart}ms " +
                "id=$resolvedCameraId ok=${built != null}",
        )
        if (closed) {
            built?.close()
            return
        }
        session = built
    }

    /**
     * Builds one session for the current output profile. Optional
     * outputs are shed rung by rung (JPEG_R + RAW ring, then the YUV
     * ring, then analysis): some HALs refuse the full combination at
     * configure time (a max-res JPEG_R or RAW stream beside the max-res
     * JPEG), and a degraded live preview beats a dead one — the still
     * routes re-check what the session actually configured.
     */
    private fun buildSessionForProfile(
        snapshot: com.vayunmathur.camera.platform.camera2.LensCharacteristicsSnapshot,
        manager: CameraManager,
    ): Camera2Session {
        streamed = false
        val driver = AndroidCamera2Driver(
            manager,
            android.os.Handler(executor.looper),
        )
        return Camera2Session(
            driver = driver,
            executor = executor,
            snapshot = snapshot,
            ringConfig = ReprocessRingConfig(enabled = profileIndex < 2 && ReprocessRingGate.ENABLED),
            rawRingConfig = RawRingConfig(enabled = profileIndex < 1 && RawRingGate.ENABLED),
            analysisConsumer = if (profileIndex < 3) analysisConsumer else null,
            ultraHdrEnabled = profileIndex < 1,
            highResolutionStillEnabled = profileIndex < 4,
            listener = object : Camera2Session.Listener {
                override fun onStreaming(previewSize: com.vayunmathur.camera.platform.camera2.FrameSize) {
                    streamed = true
                    reconnectAttempts.set(0)
                    reconnectPending.set(false)
                    reconfiguring.value = false
                    // Re-assert the streamed size: same size as pinned, so
                    // this only (re)applies the transform for it.
                    facadeSnapshot?.let { snapshot ->
                        bridge.setPreviewStream(
                            previewSize, snapshot.sensorOrientationDegrees, lensFacing,
                        )
                    }
                }

                override fun onError(message: String) {
                    Log.status("Camera2Preview", message)
                    lastError = message
                    // Device-level open errors (camera open error, CAMERA_DISABLED,
                    // openCamera failed) affect the camera device itself, not the
                    // output profile combo — degrading the ladder won't help, every
                    // rung will fail the same way. Report immediately and let the
                    // user retry once the camera service recovers.
                    val isDeviceLevelError =
                        message.contains("camera open error") ||
                        message.contains("openCamera failed") ||
                        message.contains("camera disconnected") ||
                        message.contains("CAMERA_DISABLED")
                    if (isDeviceLevelError) {
                        if (!closed && reconnectPending.compareAndSet(false, true)) {
                            scheduleReconnect()
                        }
                    } else if (!closed && profileIndex < MAX_PROFILE_INDEX &&
                        rebuildInFlight.compareAndSet(false, true)
                    ) {
                        // A fatal configure/streaming error rebuilds one rung
                        // down instead of surfacing: a HAL can even report
                        // configure success and then die before the first
                        // frame, so "streaming" is not proof of health.
                        // Only exhausting the ladder reports through.
                        rebuildHandler?.invoke()
                    } else if (profileIndex >= MAX_PROFILE_INDEX) {
                        errorGate.report(message)
                    }
                }
            },
        ).also { it.setRecordingSurface(recordingSurface(), recordingIdleTarget()) }
    }

    /** Closes the failed session and builds the next profile rung; null when exhausted/closed. */
    suspend fun rebuildNext(): Camera2Session? {
        if (closed || profileIndex >= MAX_PROFILE_INDEX) {
            rebuildInFlight.set(false)
            return null
        }
        profileIndex++
        val snapshot = facadeSnapshot ?: return null
        session?.close()
        session = null
        val built = withContext(Dispatchers.Default) {
            val manager = context.getSystemService(CameraManager::class.java) ?: return@withContext null
            buildSessionForProfile(snapshot, manager)
        }
        if (closed) {
            built?.close()
            rebuildInFlight.set(false)
            return null
        }
        if (built == null && !closed) {
            errorGate.report(lastError ?: "Camera2 preview failed to build")
        }
        rebuildInFlight.set(false)
        session = built
        // The bridge will not re-fire Available for the existing
        // texture, so open the rebuilt session on the live surface.
        val liveSurface = bridge.state.surface
        val cameraId = resolvedCameraId
        if (built != null && liveSurface != null && cameraId != null) {
            pinPreviewStream(
                com.vayunmathur.camera.platform.camera2.FrameSize(
                    bridge.state.width, bridge.state.height,
                ),
            )
            built.open(
                cameraId = cameraId,
                surface = liveSurface,
                requestedSize = com.vayunmathur.camera.platform.camera2.FrameSize(
                    bridge.state.width, bridge.state.height,
                ),
            )
        }
        return built
    }

    fun close() {
        closed = true
        session?.close()
        session = null
        executor.shutdown()
    }

    private companion object {
        /** Last degrade rung (preview + standard-rate JPEG only). */
        const val MAX_PROFILE_INDEX = 4
    }
}
