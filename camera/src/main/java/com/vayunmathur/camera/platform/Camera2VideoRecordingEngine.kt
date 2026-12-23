package com.vayunmathur.camera.platform

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.vayunmathur.camera.domain.LiveBitrateController
import com.vayunmathur.camera.domain.SceneMotion
import com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys.applyConstantFps
import com.vayunmathur.camera.platform.camera2.requestFor
import com.vayunmathur.camera.platform.camera2.RecordingSessionOwnership
import com.vayunmathur.camera.platform.camera2.toRect
import com.vayunmathur.library.log.Log
import java.io.File

/** Configuration for one custom-path recording. AVC/HEVC/AV1 video + Opus audio only. */
data class CustomRecordingConfig(
    val width: Int,
    val height: Int,
    val fps: Int = 30,
    /**
     * Rate frames are captured at, when it differs from the playback
     * [fps] (Phase-5 slo-mo: 120/240 captured, 30 played back). Equal to
     * [fps] for normal recording; the encoder is then configured with
     * `KEY_CAPTURE_RATE = captureFps`, `KEY_FRAME_RATE = fps`.
     */
    val captureFps: Int = fps,
    val videoMime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    // Opus follows AudioEncoderPolicy (a device without an Opus encoder records video-only). AAC is the
    // user's explicit Settings choice and bypasses that policy.
    val audioCodec: AudioCodec = AudioCodec.OPUS,
    /** Two-channel audio from the built-in microphones; falls back to mono when stereo input is unavailable. */
    val audioStereo: Boolean = false,
    val audioSampleRate: Int = 48_000,
    val audioBitrateBps: Int = 128_000,
    val iFrameIntervalSec: Int = 1,
    /**
     * False records video only (slo-mo's contract, SloMoEnginePolicy
     * piece 5): no AudioRecord/Opus codec is created and the muxer starts
     * on the video track alone ([MuxerStartPolicy]). Also the effective
     * state when no Opus encoder exists (see [AudioEncoderPolicy]).
     */
    val audioEnabled: Boolean = true,
    /**
     * Physical microphone to prefer (no explicit choice = system routing). Applied to
     * the AudioRecord via `setPreferredDevice` in the recording core; the
     * internal AudioSource stays CAMCORDER regardless of this choice.
     */
    val audioInputDevice: com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection =
        com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection.AUTO,
    /**
     * Muxer orientation hint for the sensor-oriented encoder frames:
     * the [com.vayunmathur.camera.domain.CaptureRotation] decision at
     * record start. Without it every recording saved with a 0 hint and
     * played sideways/upside-down outside portrait back-lens use.
     */
    val orientationDegrees: Int = 0,
    /**
     * Zoom ratio the user framed with at the record press (the preview
     * session's ratio, persisted in the ViewModel). The engine owns a
     * different session than the preview, so without this field its
     * `TEMPLATE_RECORD` request ran at the HAL default 1x and the saved
     * video did not match the viewfinder. Resolved/clamped against the
     * lens snapshot at session configure (see RecordingZoomPolicy);
     * live changes during the take go through
     * [Camera2VideoRecordingEngine.setZoomRatio].
     */
    val zoomRatio: Float = 1f,
    /**
     * Hold [captureFps] in the dark: the session and every request carry
     * [com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys] where
     * the lens lists them, so the HAL's AE stops lowering the frame rate.
     */
    val constantFps: Boolean = false,
    /** Stabilization the constant-fps request asks for, fixed for the take. */
    val constantFpsStabilization: com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization =
        com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization.OFF,
    /** Per-key test overrides of the constant-fps request keys, fixed for the take. */
    val constantFpsKeyModes: Map<String, com.vayunmathur.camera.platform.camera2.VendorKeyMode> = emptyMap(),
    /**
     * Lens focus distance (diopters) to hold for the whole take: autofocus off, the lens parked
     * there. Null keeps continuous AF. Set when the user locked focus in the viewfinder.
     */
    val lockFocusDistance: Float? = null,
    /** AE exposure compensation in EV stops from the viewfinder's slider; 0 = none. */
    val exposureCompEv: Float = 0f,
    /** Freeze auto white balance for the whole take (Settings toggle, read at record start). */
    val awbLock: Boolean = false,
)

/** Read-back summary of a finished file (see [Camera2VideoRecordingEngine.validateOutput]). */
data class CustomRecordingValidation(
    val readable: Boolean,
    val trackCount: Int,
    val hasVideoTrack: Boolean,
    val durationUs: Long,
)

/**
 * Custom recording path: Camera2 capture session feeding a MediaCodec encoder
 * input surface (plus the caller's preview surface), AudioRecord feeding an
 * audio MediaCodec, and a MediaMuxer writing the MP4. It exists for the one
 * thing the CameraX Recorder cannot do: re-targeting the encoder mid-recording
 * via `MediaCodec.setParameters(KEY_BITRATE)`, driven here by a
 * [LiveBitrateController] over the same motion estimator as the CameraX path.
 *
 * Ownership contract: this recorder opens the camera device itself, so the
 * CameraX session must be torn down before [start] and rebuilt after [stop].
 * It supports SDR AVC/HEVC + Opus only — no HLG, no vendor stabilization/EIS
 * semantics, no AV1; [RecordingPathPolicy] keeps those recordings on CameraX.
 *
 * VERIFICATION STATUS: compile-checked and unit-tested at the policy/controller
 * level only. It has NOT been device-verified: before [CustomRecordingGate] is
 * ever flipped, a device run must record on this path and validate the output
 * with [validateOutput] (plus external ffprobe) — an unverified muxer/encoder
 * path must never be the only copy of a user's recording.
 */
class Camera2VideoRecordingEngine(
    private val context: Context,
    private val config: CustomRecordingConfig,
    private val controller: LiveBitrateController,
    private val motionSupplier: () -> SceneMotion?,
    private val onMotionSample: (com.vayunmathur.camera.domain.FrameDiffSample) -> Unit,
    private val onError: (Exception) -> Unit,
    private val displayRotationDegrees: () -> Int = { 0 },
    private val wearPreviewTapProvider: () -> ((com.vayunmathur.camera.platform.camera2.AnalysisFrame) -> Unit)? = { null },
    private val resultCallback: CameraCaptureSession.CaptureCallback? = null,
    private val look: (() -> com.vayunmathur.camera.domain.VideoLook)? = null,
) : VideoRecordingEngine {
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var analysisReader: android.media.ImageReader? = null
    private var outcomeCallback: ((VideoRecordingOutcome) -> Unit)? = null
    private var previousGrid: FloatArray? = null
    private var previousGridWidth = 0
    private var lastAnalysisAtMs = 0L

    override fun start(request: VideoRecordingRequest, onFinalized: (VideoRecordingOutcome) -> Unit) {
        val cameraId = request.cameraId
        if (cameraId == null) {
            onFinalized(
                VideoRecordingOutcome(
                    request.outputFile,
                    IllegalArgumentException("Camera2 engine requires a cameraId")
                )
            )
            return
        }
        outcomeCallback = onFinalized
        start(request.outputFile, cameraId, request.previewSurface)
    }

    /** Shared codec/muxer/drain core (piece 2); this engine owns the session, the core does not. */
    private val core = Camera2RecordingCore(
        config,
        initialBitrateBps = { controller.currentBitrateBps },
        ownership = RecordingSessionOwnership.ENGINE_OWNED,
        audioInputDevices = {
            com.vayunmathur.camera.platform.camera2.AudioInputDevices.enumerateInfos(context)
        },
        look = look,
    )

    @Volatile private var running = false
    @Volatile private var stopped = false
    private var adaptationThread: Thread? = null
    private var outputFile: File? = null

    /** Lens snapshot read at camera open; zoom is resolved against it. */
    @Volatile private var lensSnapshot: com.vayunmathur.camera.platform.camera2.LensCharacteristicsSnapshot? = null

    /** Live zoom ratio for the recording request; starts at the config's record-press ratio. */
    @Volatile private var currentZoomRatio: Float = config.zoomRatio

    /** Constant-fps vendor keys for this take, resolved at configure; null when off or unlisted. */
    @Volatile
    private var constantFpsVendor: com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys.Values? = null

    /** Camera id to open instead when the hidden sibling tried first fails; null once a device opened. */
    @Volatile private var fallbackCameraId: String? = null

    /**
     * An unlisted logical camera with [cameraId]'s facing and physical sub-cameras (Motorola's
     * stock app records on one: id 4 beside the listed 0). Null when there is none or this is no
     * logical camera.
     */
    private fun hiddenSiblingId(manager: CameraManager, cameraId: String): String? {
        val own = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull() ?: return null
        val physical = own.physicalCameraIds.ifEmpty { return null }
        val listed = com.vayunmathur.camera.platform.camera2.CharacteristicsFacade.cameraIds(manager).toSet()
        return (0..HIDDEN_ID_PROBE_MAX).map { it.toString() }.firstOrNull { id ->
            id !in listed && runCatching {
                val c = manager.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.LENS_FACING) == own.get(CameraCharacteristics.LENS_FACING) &&
                    c.physicalCameraIds == physical
            }.getOrDefault(false)
        }
    }

    /** Device/session/targets of the live recording request, for live zoom re-issue. */
    private var recordingDevice: CameraDevice? = null
    private var repeatingSurfaces: List<Surface> = emptyList()

    /** Opens the camera + encoders and starts recording into [outputFile]. */
    @SuppressLint("MissingPermission")
    fun start(outputFile: File, cameraId: String, previewSurface: Surface?) {
        check(!running) { "Camera2VideoRecordingEngine already running" }
        this.outputFile = outputFile
        stopped = false
        try {
            core.setupMuxerAndAudio(outputFile)
            running = true
            openCamera(cameraId, previewSurface)
            core.startDrain()
            core.startAudio()
            startAdaptationThread()
        } catch (e: Exception) {
            running = false
            stopped = true
            releaseAll()
            throw e
        }
    }

    /** Stops capture, drains the encoders, and finishes the muxed file. */
    override fun stop() {
        if (!running) return
        running = false
        stopped = true
        try {
            captureSession?.stopRepeating()
            captureSession?.close()
            cameraDevice?.close()
            core.signalVideoEos()
            core.stopAudio()
            core.joinDrainAndAudio()
            adaptationThread?.interrupt()
            core.finishMuxer()
        } catch (e: IllegalStateException) {
            Log.error("Camera2Recorder", "stop() failed", e)
        } finally {
            releaseAll()
            // Never hand back a corrupt file: read it back, and on failure
            // delete it and report an error outcome instead of an output.
            val file = outputFile
            val callback = outcomeCallback
            outcomeCallback = null
            if (file != null && callback != null) {
                val validation = validateOutput(file)
                if (validation.readable) {
                    callback(VideoRecordingOutcome(file))
                } else {
                    file.delete()
                    callback(
                        VideoRecordingOutcome(
                            file,
                            IllegalStateException(
                                "Custom-path output failed read-back validation: $validation"
                            )
                        )
                    )
                }
            }
        }
    }

    /**
     * Codec-first split (SloMoEnginePolicy piece 1), delegated to the
     * shared core: configures the video codec and exposes its input
     * surface *before* any camera is opened, so a caller-owned session
     * (e.g. the constrained high-speed session) can list the surface as a
     * configure-time target. Idempotent; [start] reuses the prepared
     * surface instead of creating one in `openCamera`.
     */
    fun prepareEncoderSurface(): Surface? = core.prepareEncoderSurface()

    /** The surface exposed by [prepareEncoderSurface], or null before it. */
    fun preparedEncoderSurface(): Surface? = core.preparedEncoderSurface()

    @SuppressLint("MissingPermission")
    private fun openCamera(cameraId: String, previewSurface: Surface?) {
        val thread = HandlerThread("Camera2RecorderCamera").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
        val manager = context.getSystemService(CameraManager::class.java)
        val encoderSurface = core.preparedEncoderSurface() ?: prepareEncoderSurface()
            ?: throw IllegalStateException("encoder input surface unavailable")
        core.startVideoCodec()
        // Preview surface: the caller's — the recording viewfinder's own
        // TextureView surface, published by the UI before the engine
        // starts. There is deliberately no engine-owned fallback texture:
        // a SurfaceTexture created here and adopted by a TextureView via
        // setSurfaceTexture is not the view's own surface, and that
        // wiring rendered a black viewfinder for the whole recording.
        // A null caller surface records encoder-only (no preview target).
        val effectivePreview = previewSurface
        // Analysis surface: same motion signal as the CameraX path, from an
        // ImageReader feeding the shared estimator through onMotionSample.
        val reader = android.media.ImageReader.newInstance(
            ANALYSIS_WIDTH, ANALYSIS_HEIGHT, android.graphics.ImageFormat.YUV_420_888, ANALYSIS_MAX_IMAGES
        )
        analysisReader = reader
        reader.setOnImageAvailableListener({ r ->
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val needMotion = nowMs - lastAnalysisAtMs >= VIDEO_MOTION_SAMPLE_INTERVAL_MS
            val wearTap = wearPreviewTapProvider()
            if (!needMotion && wearTap == null) {
                runCatching { r.acquireLatestImage()?.close() }
                return@setOnImageAvailableListener
            }
            val image = try {
                r.acquireLatestImage()
            } catch (_: IllegalStateException) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                if (needMotion) {
                    lastAnalysisAtMs = nowMs
                    val plane = image.planes.firstOrNull()
                    if (plane != null) {
                        val sampled = sampleYPlaneGrid(
                            plane.buffer, plane.rowStride, plane.pixelStride, image.width, image.height
                        )
                        if (sampled != null) {
                            val (grid, gridWidth) = sampled
                            val previous = previousGrid
                            previousGrid = grid
                            if (previous != null && previous.size == grid.size && previousGridWidth == gridWidth) {
                                com.vayunmathur.camera.domain.SceneMotionMath
                                    .sample(previous, grid, gridWidth)
                                    ?.let { onMotionSample(it) }
                            }
                            previousGridWidth = gridWidth
                        }
                    }
                }
                if (wearTap != null && image.planes.size >= 3) {
                    val snap = lensSnapshot
                    val rotation = if (snap != null) {
                        com.vayunmathur.camera.domain.AnalysisRotation.rotationDegrees(
                            snap.sensorOrientationDegrees,
                            displayRotationDegrees(),
                            snap.lensFacing,
                        )
                    } else {
                        config.orientationDegrees
                    }
                    forwardRecordingImageToWear(image, rotation, wearTap)
                }
            } finally {
                image.close()
            }
        }, cameraHandler)
        val stateCallback = object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                fallbackCameraId = null
                if (stopped) {
                    runCatching { device.close() }
                    return
                }
                cameraDevice = device
                try {
                    // Configure-time and repeating targets come from the
                    // same pure composition: encoder + preview (when the
                    // viewfinder supplied its surface) + analysis, for
                    // the whole recording — the preview target is never
                    // dropped or swapped at record start.
                    val surfacesByRole = buildMap {
                        put(
                            com.vayunmathur.camera.platform.camera2.RecordingTargetRole.ENCODER,
                            encoderSurface,
                        )
                        if (effectivePreview != null) {
                            put(
                                com.vayunmathur.camera.platform.camera2.RecordingTargetRole.PREVIEW,
                                effectivePreview,
                            )
                        }
                        put(
                            com.vayunmathur.camera.platform.camera2.RecordingTargetRole.ANALYSIS,
                            reader.surface,
                        )
                    }
                    val configureSurfaces =
                        com.vayunmathur.camera.platform.camera2.RecordingSessionTargets
                            .configureTargets(
                                hasPreviewSurface = effectivePreview != null,
                                hasAnalysisSurface = true,
                            ).map { surfacesByRole.getValue(it) }
                    // Lens snapshot for zoom resolution: same facade the
                    // preview/start path reads, so the recording request
                    // clamps/falls back exactly as the viewfinder did.
                    lensSnapshot = com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
                        .tryFromCameraManager(manager, device.id)?.snapshot
                    val vendor = lensSnapshot?.let {
                        com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys
                            .valuesFor(
                                config.constantFps, config.captureFps, it, config.constantFpsStabilization,
                                config.constantFpsKeyModes,
                            )
                    }
                    constantFpsVendor = vendor
                    Log.status(
                        "ConstantFps",
                        "recording constantFps=${config.constantFps} fps=${config.captureFps} " +
                            "stabilization=${config.constantFpsStabilization} " +
                            "lockedFocus=${config.lockFocusDistance} ev=${config.exposureCompEv} " +
                            "vendorKeys=${lensSnapshot?.constantFpsVendorKeys}",
                    )
                    val stateCallback = object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (stopped) {
                                runCatching { session.close() }
                                return
                            }
                            captureSession = session
                            recordingDevice = device
                            repeatingSurfaces =
                                com.vayunmathur.camera.platform.camera2.RecordingSessionTargets
                                    .repeatingTargets(
                                        hasPreviewSurface = effectivePreview != null,
                                        hasAnalysisSurface = true,
                                    ).map { surfacesByRole.getValue(it) }
                            core.markSessionStreaming()
                            try {
                                issueRecordingRequest()
                            } catch (e: IllegalStateException) {
                                // Device closed under us (a competing
                                // session took the camera): surface as an
                                // engine error, never an uncaught crash.
                                onError(e)
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            onError(IllegalStateException("Custom recorder capture session failed to configure"))
                        }
                    }
                    val stabilization = lensSnapshot?.let {
                        config.constantFpsStabilization.requestFor(it)
                    }?.takeIf { it.isNotEmpty }
                    if (vendor != null || stabilization != null) {
                        // The vendor keys are session keys: read only at configure.
                        val handler = cameraHandler ?: throw IllegalStateException("camera thread gone")
                        val sessionConfig = android.hardware.camera2.params.SessionConfiguration(
                            android.hardware.camera2.params.SessionConfiguration.SESSION_REGULAR,
                            configureSurfaces.map { android.hardware.camera2.params.OutputConfiguration(it) },
                            { command -> handler.post(command) },
                            stateCallback,
                        )
                        runCatching {
                            device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                .apply {
                                    vendor?.let { applyConstantFps(it) }
                                    stabilization?.applyTo(this)
                                }.build()
                        }.getOrNull()?.let { sessionConfig.sessionParameters = it }
                        device.createCaptureSession(sessionConfig)
                    } else {
                        @Suppress("DEPRECATION")
                        device.createCaptureSession(configureSurfaces, stateCallback, cameraHandler)
                    }
                } catch (e: IllegalStateException) {
                    onError(e)
                } catch (e: IllegalArgumentException) {
                    onError(e)
                }
            }

            override fun onDisconnected(device: CameraDevice) {
                device.close()
                cameraDevice = null
                // A disconnect is an engine failure like onError: without
                // surfacing it the ViewModel stayed in "recording" with
                // a dead device and a frozen recording preview forever.
                onError(IllegalStateException("Custom recorder camera disconnected"))
            }

            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                cameraDevice = null
                val fallback = fallbackCameraId
                if (fallback != null && !stopped) {
                    fallbackCameraId = null
                    Log.status("ConstantFps", "camera ${device.id} failed to open (error $error); using $fallback")
                    manager.openCamera(fallback, this, cameraHandler)
                    return
                }
                onError(IllegalStateException("Custom recorder camera error $error"))
            }
        }
        // The hidden recording sibling has no ultra-wide viewing path: its
        // 0.5x request crops the main sensor, so sub-1x zooms record on the
        // normal logical camera to keep the wide FOV.
        val hidden = if (config.constantFps && config.zoomRatio >= 1f) {
            hiddenSiblingId(manager, cameraId)
        } else {
            null
        }
        if (hidden == null) {
            manager.openCamera(cameraId, stateCallback, cameraHandler)
        } else {
            fallbackCameraId = cameraId
            Log.status("ConstantFps", "recording on hidden camera $hidden (sibling of $cameraId)")
            runCatching { manager.openCamera(hidden, stateCallback, cameraHandler) }.onFailure {
                fallbackCameraId = null
                Log.status("ConstantFps", "camera $hidden rejected ($it); using $cameraId")
                manager.openCamera(cameraId, stateCallback, cameraHandler)
            }
        }
        // Facing check kept explicit: callers pick the id, but a front camera
        // would need mirroring this path does not do.
        val facing = com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
            .characteristics(manager, cameraId)
            .get(CameraCharacteristics.LENS_FACING)
        Log.debug("Camera2Recorder", "opening camera $cameraId facing=$facing")
    }

    /**
     * Applies a live zoom change during the take (pinch / zoom bar / watch
     * SET_ZOOM, all routed through `CameraViewModel.setZoomRatio`). Before
     * the session configures this only updates the ratio the first request
     * will carry; afterwards it re-issues the repeating request on the
     * camera thread. Without this, zoom gestures during a recording updated
     * only the ViewModel flow and the encoder kept the record-press framing.
     */
    override fun setZoomRatio(ratio: Float) {
        currentZoomRatio = com.vayunmathur.camera.platform.camera2.RecordingZoomPolicy
            .clampedRatio(ratio, lensSnapshot)
        val handler = cameraHandler ?: return
        handler.post {
            try {
                issueRecordingRequest()
            } catch (e: IllegalStateException) {
                onError(e)
            }
        }
    }

    /** The clamped zoom ratio the live (or next) recording request carries. */
    fun currentRecordingZoomRatio(): Float = currentZoomRatio

    /** Builds and issues the `TEMPLATE_RECORD` repeating request at the current zoom. */
    private fun issueRecordingRequest() {
        val session = captureSession ?: return
        val device = recordingDevice ?: return
        val surfaces = repeatingSurfaces
        if (surfaces.isEmpty()) return
        val zoomParams = com.vayunmathur.camera.platform.camera2.RecordingZoomPolicy
            .resolve(currentZoomRatio, lensSnapshot)
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            surfaces.forEach { addTarget(it) }
            set(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                android.util.Range(config.captureFps, config.captureFps)
            )
            constantFpsVendor?.let { applyConstantFps(it) }
            lensSnapshot?.let {
                config.constantFpsStabilization.requestFor(it).applyTo(this)
            }
            lensSnapshot?.let { snapshot ->
                set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    com.vayunmathur.camera.platform.camera2.Camera2Controls.evToSteps(config.exposureCompEv, snapshot),
                )
            }
            config.lockFocusDistance?.let { distance ->
                set(CaptureRequest.CONTROL_AF_MODE, android.hardware.camera2.CameraMetadata.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
            }
            if (config.awbLock) {
                set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }
            // Zoom: same resolution as the preview (CONTROL_ZOOM_RATIO
            // when honoured, centred crop region otherwise). The ratio
            // key is API 30+ and minSdk is 31, so it is set directly.
            if (zoomParams.zoomRatio != null) {
                set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomParams.zoomRatio)
            } else if (zoomParams.cropRegion != null) {
                set(CaptureRequest.SCALER_CROP_REGION, zoomParams.cropRegion.toRect())
            }
        }.build()
        session.setRepeatingRequest(request, resultCallback, cameraHandler)
    }

    /** Every 2 s: ask the controller, apply via encoder parameters when it moves. */
    private fun startAdaptationThread() {
        adaptationThread = Thread({
            var tickMs = 0L
            while (running) {
                try {
                    Thread.sleep(LiveBitrateController.DEFAULT_EVALUATE_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    // stop() interrupts to end the loop: exit quietly,
                    // never as an uncaught exception.
                    break
                }
                tickMs += LiveBitrateController.DEFAULT_EVALUATE_INTERVAL_MS
                val target = controller.evaluate(motionSupplier(), tickMs) ?: continue
                try {
                    core.setVideoBitrate(target)
                    Log.debug("Camera2Recorder", "live bitrate -> $target")
                } catch (e: IllegalStateException) {
                    Log.error("Camera2Recorder", "setParameters(KEY_BITRATE) failed", e)
                }
            }
        }, "Camera2RecorderAdapt").apply { start() }
    }

    private fun releaseAll() {
        stopped = true
        running = false
        adaptationThread?.interrupt()
        if (adaptationThread != null && adaptationThread !== Thread.currentThread()) {
            try {
                adaptationThread?.join(Camera2RecordingCore.DRAIN_JOIN_TIMEOUT_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                Log.dev("Camera2Recorder", "adaptationThread.join interrupted on release", e)
            }
        }
        adaptationThread = null
        // Close the session/device here too, not only in stop(): the
        // start-failure and engine-error paths reach releaseAll without
        // a clean stop, and a leaked device is the classic cause of
        // the NEXT open failing with camera-in-use.
        try {
            captureSession?.close()
        } catch (e: IllegalStateException) {
            Log.dev("Camera2Recorder", "captureSession.close failed on release", e)
        }
        try {
            cameraDevice?.close()
        } catch (e: IllegalStateException) {
            Log.dev("Camera2Recorder", "cameraDevice.close failed on release", e)
        }
        cameraDevice = null
        try {
            analysisReader?.close()
        } catch (e: IllegalStateException) {
            Log.dev("Camera2Recorder", "analysisReader.close failed on release", e)
        }
        // The preview surface is owned by the recording viewfinder's
        // TextureView (via its bridge), never released here.
        analysisReader = null
        previousGrid = null
        recordingDevice = null
        captureSession = null
        repeatingSurfaces = emptyList()
        core.release()
        try {
            cameraThread?.quitSafely()
        } catch (e: IllegalStateException) {
            Log.dev("Camera2Recorder", "cameraThread.quitSafely failed on release", e)
        }
    }

    companion object {
        private const val ANALYSIS_WIDTH = 640
        private const val ANALYSIS_HEIGHT = 480
        private const val ANALYSIS_MAX_IMAGES = 3
        private const val HIDDEN_ID_PROBE_MAX = 5

        /**
         * Read-back validation for a finished custom-path file: the extractor
         * must open it, find a video track, and report a positive duration.
         * Device-only (android.media is stubbed in unit tests) — callers run
         * this after [stop] before treating the file as the user's recording.
         */
        fun validateOutput(file: File): CustomRecordingValidation {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                var hasVideo = false
                var durationUs = 0L
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) hasVideo = true
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                    }
                }
                CustomRecordingValidation(
                    readable = extractor.trackCount > 0 && hasVideo && durationUs > 0,
                    trackCount = extractor.trackCount,
                    hasVideoTrack = hasVideo,
                    durationUs = durationUs,
                )
            } catch (e: Exception) {
                Log.error("Camera2Recorder", "validateOutput failed for ${file.name}", e)
                CustomRecordingValidation(false, 0, false, 0L)
            } finally {
                extractor.release()
            }
        }
    }
}
