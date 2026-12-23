package com.vayunmathur.camera.ui

import android.content.Context
import android.hardware.camera2.CameraManager
import com.vayunmathur.camera.domain.LensFacing
import com.vayunmathur.camera.platform.Camera2RecordingCore
import com.vayunmathur.camera.platform.camera2.AndroidCamera2Driver
import com.vayunmathur.camera.platform.camera2.Camera2Executor
import com.vayunmathur.camera.platform.camera2.Camera2HighSpeedSession
import com.vayunmathur.camera.platform.camera2.HighSpeedCameraResolution
import com.vayunmathur.camera.platform.camera2.HighSpeedPlanner
import com.vayunmathur.camera.platform.camera2.resolveHighSpeedCamera
import com.vayunmathur.camera.platform.camera2.OnceErrorReporter
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceBridge
import com.vayunmathur.camera.platform.camera2.PreviewSurfaceEvent
import com.vayunmathur.camera.platform.camera2.RecordingSessionOwnership
import com.vayunmathur.camera.platform.camera2.sloMoOutputIsStretched
import com.vayunmathur.camera.platform.toCustomRecordingConfig
import com.vayunmathur.library.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class Camera2SloMoPreviewSession(
    private val context: Context,
    private val lensFacing: LensFacing?,
    private val sloMoQuality: com.vayunmathur.camera.domain.VideoQualityTier =
        com.vayunmathur.camera.domain.VideoQualityTier.UHD,
    private val sloMoBitrateMbps: Int? = null,
    private val sloMoFps: Int = 240,
    private val videoCodec: com.vayunmathur.camera.platform.VideoCodec =
        com.vayunmathur.camera.platform.CodecSupport.defaultVideoCodec,
    private val onEncoderCodec: (com.vayunmathur.camera.platform.VideoCodec) -> Unit = {},
    onError: (String) -> Unit = {},
) {
    val executor = Camera2Executor("Camera2SloMoPreview-${lensFacing?.name ?: "unknown"}")

    @Volatile var session: Camera2HighSpeedSession? = null
        private set
    @Volatile private var core: Camera2RecordingCore? = null
    @Volatile private var resolvedCameraId: String? = null
    @Volatile private var selection: com.vayunmathur.camera.platform.camera2.HighSpeedSelection? = null
    @Volatile private var encoderMime: String = android.media.MediaFormat.MIMETYPE_VIDEO_AVC
    @Volatile private var sensorOrientationDegrees: Int = 0
    /** Muxer orientation hint for the next recording, set at record press. */
    @Volatile private var orientationDegrees: Int = 0
    @Volatile private var lastPreviewSurface: android.view.Surface? = null
    @Volatile private var recordingFile: java.io.File? = null
    @Volatile private var recordCallback: ((java.io.File, Boolean) -> Unit)? = null
    @Volatile private var recordStartedAtMs: Long = 0L
    @Volatile private var closed = false
    private val errorGate = OnceErrorReporter(onError)
    @Volatile private var pendingInitError: String? = null

    private fun openWithEncoderSurface(
        liveSession: Camera2HighSpeedSession,
        liveCore: Camera2RecordingCore,
        cameraId: String,
        surface: android.view.Surface,
    ) {
        // Constrained high-speed sessions reject outputs outside the HFR size list.
        // The viewfinder stream stays at 1080p even when recording 4K (the stock
        // camera pairs a 1080p preview with its 4K encoder stream too).
        selection?.let { sel ->
            val preview =
                if (sel.size.area > PREVIEW_MAX_SIZE.area) PREVIEW_MAX_SIZE else sel.size
            bridge.setPreviewStream(preview, sensorOrientationDegrees, lensFacing)
        }
        val encoderSurface = liveCore.prepareEncoderSurface()
        if (encoderSurface == null) {
            errorGate.report("slo-mo encoder surface unavailable")
        } else {
            liveSession.open(cameraId, encoderSurface, surface, selection)
        }
    }

    val bridge: PreviewSurfaceBridge = PreviewSurfaceBridge { event ->
        val liveSession = session
        val liveCameraId = resolvedCameraId
        val liveCore = core
        if (liveSession == null || liveCameraId == null || liveCore == null) {
            return@PreviewSurfaceBridge
        }
        when (event) {
            is PreviewSurfaceEvent.Available -> {
                lastPreviewSurface = event.surface
                openWithEncoderSurface(liveSession, liveCore, liveCameraId, event.surface)
            }
            is PreviewSurfaceEvent.SizeChanged -> {
                liveSession.close()
                openWithEncoderSurface(liveSession, liveCore, liveCameraId, event.surface)
            }
            is PreviewSurfaceEvent.Destroyed -> {
                lastPreviewSurface = null
                liveSession.close()
            }
        }
    }

    suspend fun build() {
        if (session != null || closed) return
        var built: Camera2HighSpeedSession? = null
        var builtCore: Camera2RecordingCore? = null
        try {
            withContext(Dispatchers.Default) {
                val manager = context.getSystemService(CameraManager::class.java)
                if (manager == null) {
                    pendingInitError = "Camera2 slo-mo preview init failed for facing $lensFacing: no CameraManager"
                    return@withContext
                }
                when (val resolution = resolveHighSpeedCamera(manager, lensFacing)) {
                    is HighSpeedCameraResolution.Unavailable -> pendingInitError = resolution.reason
                    is HighSpeedCameraResolution.Resolved -> {
                        resolvedCameraId = resolution.cameraId
                        sensorOrientationDegrees = resolution.snapshot.sensorOrientationDegrees
                        val selection = HighSpeedPlanner.select(resolution.snapshot, sloMoQuality, sloMoFps)
                        if (selection == null) {
                            pendingInitError = "no constrained high-speed slo-mo point " +
                                "(id=${resolution.cameraId} facing=$lensFacing " +
                                "snapshotFacing=${resolution.snapshot.lensFacing} " +
                                "constrained=${resolution.snapshot.supportsConstrainedHighSpeedVideo})"
                            return@withContext
                        }
                        this@Camera2SloMoPreviewSession.selection = selection
                        val mime = com.vayunmathur.camera.platform.resolveSloMoMime(videoCodec, selection)
                        encoderMime = mime
                        onEncoderCodec(com.vayunmathur.camera.platform.videoCodecForMime(mime))
                        Log.status("Camera2SloMoPreview", "slo-mo encoder mime=$mime (setting=${videoCodec.name})")
                        val driver = AndroidCamera2Driver(
                            manager,
                            android.os.Handler(executor.looper),
                        )
                        builtCore = Camera2RecordingCore(
                            config = selection.toCustomRecordingConfig(mime)
                                .copy(audioEnabled = false),
                            initialBitrateBps = { resolvedBitrateBps() },
                            ownership = RecordingSessionOwnership.EXTERNALLY_OWNED,
                        )
                        built = Camera2HighSpeedSession(
                            driver = driver,
                            executor = executor,
                            snapshot = resolution.snapshot,
                            listener = object : Camera2HighSpeedSession.Listener {
                                override fun onError(message: String) {
                                    Log.status("Camera2SloMoPreview", message)
                                    errorGate.report(message)
                                }
                            },
                        )
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            pendingInitError = "Camera2 slo-mo preview init failed for facing $lensFacing: ${e.message}"
        } catch (e: IllegalArgumentException) {
            pendingInitError = "Camera2 slo-mo preview init failed for facing $lensFacing: ${e.message}"
        } catch (e: SecurityException) {
            pendingInitError = "Camera2 slo-mo preview init failed for facing $lensFacing: ${e.message}"
        }
        if (closed) {
            built?.close()
            builtCore?.release()
            return
        }
        session = built
        core = builtCore
    }

    /** The record control the ViewModel drives; session/core stay owned here. */
    fun recordingControl(): com.vayunmathur.camera.platform.SloMoRecordingControl =
        com.vayunmathur.camera.platform.SloMoRecordingControl(
            start = { file, callback -> startRecording(file, callback) },
            stop = { stopRecording() },
            setOrientationDegrees = { orientationDegrees = it },
        )

    private fun startRecording(
        file: java.io.File,
        callback: (java.io.File, Boolean) -> Unit,
    ) {
        val liveSession = session
        val liveCore = core
        if (liveSession == null || liveCore == null || closed) {
            callback(file, false)
            return
        }
        recordingFile = file
        recordCallback = callback
        recordStartedAtMs = android.os.SystemClock.elapsedRealtime()
        try {
            liveCore.setupMuxerAndAudio(file, orientationDegrees)
            liveCore.startVideoCodec()
            liveSession.startRecording()
            liveCore.markSessionStreaming()
            liveCore.startDrain()
        } catch (e: Exception) {
            Log.error("Camera2SloMoPreview", "slo-mo recording failed to start", e)
            recordingFile = null
            recordCallback = null
            callback(file, false)
        }
    }

    private fun stopRecording() {
        val liveSession = session
        val liveCore = core
        val file = recordingFile
        val callback = recordCallback
        val wallMs = android.os.SystemClock.elapsedRealtime() - recordStartedAtMs
        recordingFile = null
        recordCallback = null
        if (liveSession == null || liveCore == null || file == null || callback == null) return
        // Drain/muxer finalization blocks; run it off every UI/executor thread.
        Thread({
            var ok = false
            try {
                // Wait for the camera executor to stop repeating and signal EOS
                // before joining drain threads; fall back if the session already closed.
                val eosLatch = java.util.concurrent.CountDownLatch(1)
                val posted = runCatching {
                    liveSession.stopRecording {
                        liveCore.signalVideoEos()
                        eosLatch.countDown()
                    }
                    true
                }.getOrDefault(false)
                if (!posted || !eosLatch.await(EOS_STOP_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    liveCore.signalVideoEos()
                }
                liveCore.joinDrainAndAudio()
                liveCore.finishMuxer()
                val validation =
                    com.vayunmathur.camera.platform.Camera2VideoRecordingEngine.validateOutput(file)
                ok = validation.readable && sloMoOutputIsStretched(file, selection, wallMs)
                Log.debug(
                    "Camera2SloMoPreview",
                    "slo-mo finalized readable=${validation.readable} stretchedOk=$ok wallMs=$wallMs",
                )
            } catch (e: Exception) {
                Log.error("Camera2SloMoPreview", "slo-mo finalize failed", e)
            } finally {
                rebuildCoreForNextRecording()
                callback(file, ok)
            }
        }, "Camera2SloMoFinalize").start()
    }

    /**
     * The shared core is spent after one recording (its lifecycle is
     * terminal at FINALIZED): release it, build a fresh one for the
     * same selection, and reopen the session onto the last preview
     * surface so the viewfinder and the next recording work.
     */
    private fun rebuildCoreForNextRecording() {
        val sel = selection ?: return
        val liveSession = session
        // Close the high-speed session BEFORE releasing the old encoder surface
        // so the HAL is no longer targeting a freed surface.
        if (liveSession != null) {
            runCatching { liveSession.close() }
        }
        try {
            core?.release()
        } catch (e: IllegalStateException) {
            Log.debug("Camera2SloMoPreview", "core.release failed during rebuild", e)
        }
        if (closed) {
            core = null
            return
        }
        val fresh = Camera2RecordingCore(
            config = sel.toCustomRecordingConfig(encoderMime).copy(audioEnabled = false),
            initialBitrateBps = { resolvedBitrateBps() },
            ownership = RecordingSessionOwnership.EXTERNALLY_OWNED,
        )
        core = fresh
        val cameraId = resolvedCameraId
        val previewSurface = lastPreviewSurface
        if (liveSession != null && cameraId != null && previewSurface != null && previewSurface.isValid && !closed) {
            val encoderSurface = fresh.prepareEncoderSurface()
            if (encoderSurface != null) {
                runCatching { liveSession.open(cameraId, encoderSurface, previewSurface, sel) }
            }
        }
    }

    fun deliverPendingError() {
        val message = pendingInitError ?: return
        pendingInitError = null
        Log.status("Camera2SloMoPreview", message)
        errorGate.report(message)
    }

    fun close() {
        closed = true
        session?.close()
        session = null
        core?.release()
        core = null
        executor.shutdown()
    }

    /**
     * Manual slider value wins; Auto falls back to a per-tier constant.
     * KEY_BIT_RATE is in the playback timeline: the encoder's
     * KEY_CAPTURE_RATE / KEY_FRAME_RATE contract stretches the output
     * timeline by captureFps/playbackFps, so the saved file's average
     * bitrate matches this value directly.
     */
    private fun resolvedBitrateBps(): Int =
        sloMoOutputBitrateMbps(sloMoQuality, sloMoBitrateMbps) *
            com.vayunmathur.camera.domain.ManualVideoBitrate.BITS_PER_MBPS

    private companion object {
        const val EOS_STOP_WAIT_MS = 500L
        val PREVIEW_MAX_SIZE = com.vayunmathur.camera.platform.camera2.FrameSize(1920, 1080)
    }
}

/**
 * Saved-file target average bitrate for a slo-mo take: the manual slider value
 * for the tier, or the per-tier Auto fallback (4K frames need far more than
 * the 1080p-era 20 Mbps; FHD keeps that budget).
 */
internal fun sloMoOutputBitrateMbps(
    quality: com.vayunmathur.camera.domain.VideoQualityTier,
    manualMbps: Int?,
): Int = manualMbps ?: when (quality) {
    com.vayunmathur.camera.domain.VideoQualityTier.FHD -> 20
    else -> 40
}
