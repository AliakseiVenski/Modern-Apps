package com.vayunmathur.camera.platform.camera2

import android.graphics.ImageFormat
import android.view.Surface

/**
 * Session-configuration plumbing for [Camera2Session]: creating the
 * still/ring/analysis outputs for one open and creating the capture
 * session over them (with the analysis-combo fallback). Moved verbatim
 * from the session as extensions, following
 * `Camera2SessionStillDelivery.kt`; all state is touched only on the
 * session executor, as before.
 */

internal fun Camera2Session.configureSession(opened: DeviceHandle, gen: Long, reuseOutputs: Boolean = false) {
    val surface = previewSurface ?: return
    if (transition(SessionEvent.CONFIGURE_REQUESTED) !is TransitionResult.Applied) return
    if (reuseOutputs) {
        // Retry after a stream-combo failure dropped analysis: every
        // other output already exists; only the capture session is new.
        createCaptureSessionWithAnalysisFallback(opened, gen)
        return
    }
    // Outputs are chosen analytically from the guaranteed stream
    // combination table for this lens's hardware level (see
    // StreamSelection.planSessionStreams): a LIMITED lens gets
    // preview(<=1080p) + JPEG(MAX) + one YUV(<=1080p) and no JPEG_R/RAW/
    // second-YUV stream, so the first configure is legal by construction.
    // The profile ladder in Camera2PreviewSession remains only as a
    // safety net for HALs that reject even guaranteed combinations.
    val consumer = analysisConsumer
    // A recording-capable session is preview + JPEG + encoder only, like the stock video session:
    // no analysis or Ultra HDR stream next to the encoder.
    val recordable = recordingSurface != null
    val plan = StreamSelection.planSessionStreams(
        snapshot = snapshot,
        ringEnabled = ringConfig.enabled,
        rawEnabled = rawRingConfig.enabled,
        ultraHdrEnabled = ultraHdrEnabled && !recordable,
        hasAnalysisConsumer = consumer != null && !analysisComboDropped && !recordable,
        allowHighResolutionStill = highResolutionStillEnabled,
    )
    // Still output reader: exactly one JPEG-class output per session. JPEG_R (Ultra HDR) when
    // the lens advertises it; otherwise plain JPEG. Configuring JPEG and JPEG_R together makes
    // this HAL write a corrupt primary image (green vertical stripes); JPEG_R is also the
    // fallback for plain JPEG requests, so no second reader is needed.
    val jpegRSize = plan.jpegR
    val createdUltraHdr = jpegRSize?.let { size ->
        runCatching { driver.createUltraHdrStillOutput(size) }.getOrNull()?.also { created ->
            created.setListener(JpegImageListener { bytes, width, height, _ ->
                onUltraHdrJpegAvailable(bytes, width, height)
            })
        }
    }
    ultraHdrOutput = createdUltraHdr
    ultraHdrSize = if (createdUltraHdr != null) jpegRSize else null
    // Plain JPEG reader, when no JPEG_R output was configured/created. Failure degrades to
    // preview-only (capture() then fails cleanly, policy excludes it).
    val jpegSize = if (createdUltraHdr != null) null else plan.jpeg
    val output = jpegSize?.let { size ->
        runCatching { driver.createStillOutput(size) }.getOrNull()?.also { created ->
            created.setListener(JpegImageListener { bytes, width, height, _ ->
                onJpegAvailable(bytes, width, height)
            })
        }
    }
    stillOutput = output
    stillSize = if (output != null) jpegSize else null
    // Third output: the YUV ring, only when this session was built
    // with the ring enabled. Failure degrades to no-ring (the
    // policy then excludes the ring path, capture stays Phase 4a).
    val selectedRingSize = plan.ring
    val createdRing = selectedRingSize?.let { size ->
        runCatching {
            driver.createRingOutput(size, ringConfig.capacity + YuvRingOutput.ACQUIRE_HEADROOM)
        }.getOrNull()?.also { created ->
            created.setListener(RingFrameListener { frame -> onRingFrame(frame) })
        }
    }
    ringOutput = createdRing
    ringSize = if (createdRing != null) selectedRingSize else null
    // Fourth output: the RAW ring, only when built with it enabled and
    // the facade proves RAW. RAW stream combos vary wildly per HAL, so
    // failure degrades to no RAW ring (policy excludes the RAW path).
    val selectedRawSize = plan.raw
    val selectedRawFormat = if (selectedRawSize != null) snapshot.rawRingFormat else null
    val createdRawRing = if (selectedRawSize != null && selectedRawFormat != null) {
        runCatching {
            driver.createRawRingOutput(
                selectedRawSize,
                selectedRawFormat,
                rawRingConfig.capacity + YuvRingOutput.ACQUIRE_HEADROOM,
            )
        }.getOrNull()?.also { created ->
            created.setListener(RawRingFrameListener { frame -> onRawRingFrame(frame) })
        }
    } else {
        null
    }
    rawRingOutput = createdRawRing
    rawRingSize = if (createdRawRing != null) selectedRawSize else null
    rawRingFormat = if (createdRawRing != null) selectedRawFormat else null
    // Optional analysis output: only when a consumer was supplied.
    // Failure degrades to no analysis (preview/still unaffected).
    val selectedAnalysisSize = plan.analysis
    val createdAnalysis = if (selectedAnalysisSize != null && consumer != null) {
        runCatching {
            driver.createAnalysisOutput(
                selectedAnalysisSize,
                consumer,
                AnalysisFrameMetadata(
                    sensorOrientationDegrees = snapshot.sensorOrientationDegrees,
                    lensFacing = snapshot.lensFacing,
                    // Physical rotation, not the locked window's: analysis
                    // frames (QR, bokeh, pano, Motion Photo) must orient
                    // like the still taken at the same moment.
                    displayRotationDegrees = { captureDisplayRotationDegrees },
                ),
            )
        }.getOrNull()
    } else {
        null
    }
    analysisOutput = createdAnalysis
    analysisSize = if (createdAnalysis != null) selectedAnalysisSize else null
    com.vayunmathur.library.log.Log.status(
        "Camera2Session",
        "configure attempt gen=$gen reuse=$reuseOutputs hw=${snapshot.hardwareLevel} " +
            "preview=${previewSurface?.let { "set" }} jpeg=$jpegSize jpegR=$jpegRSize " +
            "ring=$selectedRingSize raw=$selectedRawSize/${selectedRawFormat} analysis=$selectedAnalysisSize " +
            "caps=${snapshot.availableCapabilities} maxJpeg=${StreamSelection.supportedJpegSizes(snapshot).maxByOrNull { it.area }} " +
            "maxYuv=${StreamSelection.supportedYuvSizes(snapshot).maxByOrNull { it.area }}",
    )
    createCaptureSessionWithAnalysisFallback(opened, gen)
}

/** Surfaces for one configure attempt: preview + every live output. */
internal fun Camera2Session.configuredSurfaces(): List<Surface> = listOfNotNull(
    previewSurface, stillOutput?.surface, ultraHdrOutput?.surface,
    ringOutput?.surface, rawRingOutput?.surface, analysisOutput?.surface, recordingSurface,
)

/**
 * Creates the capture session over [configuredSurfaces]. A synchronous
 * create failure with analysis present drops analysis and retries once
 * without it; an asynchronous configure failure takes the same path in
 * [SessionCallbackImpl.onConfigureFailed]. Analysis never costs preview.
 */
internal fun Camera2Session.createCaptureSessionWithAnalysisFallback(opened: DeviceHandle, gen: Long) {
    val callback = SessionCallbackImpl(gen)
    val ringSize = ringSize
    runCatching {
        if (ringOutput != null && ringSize != null && snapshot.supportsYuvRingReprocess) {
            opened.createReprocessableCaptureSession(
                ReprocessInputConfig(ringSize.width, ringSize.height, ImageFormat.YUV_420_888),
                configuredSurfaces(),
                callback,
            )
        } else {
            val vendor = ConstantFpsVendorKeys.valuesFor(
                controls.constantFps, controls.previewFps, snapshot, controls.constantFpsStabilization,
                controls.constantFpsKeyModes,
            )
            val stabilization = controls.previewFps?.let {
                controls.constantFpsStabilization.requestFor(snapshot)
            }?.takeIf { it.isNotEmpty }
            if (vendor != null || stabilization != null) {
                // Session keys are read only at configure; the repeating request repeats them.
                val template = if (recordingSurface != null) {
                    android.hardware.camera2.CameraDevice.TEMPLATE_RECORD
                } else {
                    android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW
                }
                opened.createCaptureSession(configuredSurfaces(), callback, template) {
                    vendor?.let { with(ConstantFpsVendorKeys) { applyConstantFps(it, sessionConfigure = true) } }
                    stabilization?.applyTo(this)
                }
            } else {
                opened.createCaptureSession(configuredSurfaces(), callback)
            }
        }
    }.onFailure {
        if (recordingSurface != null && !recordingDropped) {
            dropRecordingSurface()
            createCaptureSessionWithAnalysisFallback(opened, gen)
        } else if (analysisOutput != null && !analysisComboDropped) {
            dropAnalysisOutput()
            createCaptureSessionWithAnalysisFallback(opened, gen)
        } else {
            dispatch(gen, SessionEvent.CONFIGURE_FAILED)
            reportError("createCaptureSession failed: ${it.message}")
            teardownNow()
        }
    }
}

/** Drops the recording surface (combo degrade); the viewfinder keeps serving and takes use the old path. */
internal fun Camera2Session.dropRecordingSurface() {
    recordingDropped = true
    recordingSurface = null
    recordingIdleTarget = false
}

/** Drops the analysis output (combo degrade); preview/still keep serving. */
internal fun Camera2Session.dropAnalysisOutput() {
    analysisComboDropped = true
    runCatching { analysisOutput?.close() }
    analysisOutput = null
    analysisSize = null
}
