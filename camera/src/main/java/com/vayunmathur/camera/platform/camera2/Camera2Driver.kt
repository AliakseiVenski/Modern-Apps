package com.vayunmathur.camera.platform.camera2
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.view.Surface
import com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys.applyConstantFps
/** Driver seam between [Camera2Session] and `android.hardware.camera2`. Session logic
 * (state machine, stream validation, control resolution) is written against these
 * interfaces and unit-tested with a fake driver; [AndroidCamera2Driver] alone touches
 * `CameraDevice`/`CameraCaptureSession`. Callbacks fire on the executor thread and are
 * generation-checked by the session. */
fun interface SessionErrorListener {
    fun onError(message: String)
}
/** Callbacks for one [Camera2Driver.openCamera] call. */
interface DeviceCallback {
    fun onOpened(device: DeviceHandle)
    fun onClosed()
    fun onDisconnected()
    fun onError(errorCode: Int)
}
/** Callbacks for preview `CaptureResult`s (ring metadata pairing). */
fun interface PreviewResultCallback {
    fun onPreviewResult(metadata: RawStillMetadata)
}
/** Input stream config for a reprocessable session (the ring format). */
data class ReprocessInputConfig(val width: Int, val height: Int, val format: Int)
/** Callbacks for one [DeviceHandle.createCaptureSession] call. */
interface CaptureSessionCallback {
    fun onConfigured(session: CaptureSessionHandle)
    fun onConfigureFailed()
    fun onClosed()
}
/** Testable handle over a `CameraDevice`. */
interface DeviceHandle {
    val cameraId: String
    fun createCaptureSession(surfaces: List<Surface>, callback: CaptureSessionCallback)
    /** [createCaptureSession] with [sessionParameters] applied to a [template] request, read by
     * HAL at configure time (vendor keys such as [ConstantFpsVendorKeys]). Default ignores them
     * and configures plainly. */
    fun createCaptureSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
        template: Int,
        sessionParameters: CaptureRequest.Builder.() -> Unit,
    ) = createCaptureSession(surfaces, callback)
    /** Creates a constrained high-speed session (Phase 5) over [surfaces] — a HAL-advertised
     * high-speed combination. Default fails configure: silently substituting a regular session
     * would record realtime video and call it slo-mo. */
    fun createConstrainedHighSpeedCaptureSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        callback.onConfigureFailed()
    }
    /** Creates an extension session (Phase 6) for [extensionMode] (`EXTENSION_*`) over
     * [surfaces] (preview first, JPEG still second). Default fails configure: silently
     * substituting a regular session would take a plain still and call it a vendor night shot. */
    fun createExtensionCaptureSession(
        extensionMode: Int,
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        callback.onConfigureFailed()
    }
    /** Creates a reprocessable session whose input is [input] (the ring reader). Default fails
     * configure: silently substituting a regular session would let a "reprocess" request consume
     * nothing. */
    fun createReprocessableCaptureSession(
        input: ReprocessInputConfig,
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        callback.onConfigureFailed()
    }
    fun close()
}
/** Callbacks for one [CaptureSessionHandle.captureStill] call. */
interface StillResultCallback {
    fun onCompleted(metadata: RawStillMetadata)
    fun onFailed(message: String)
}
/** Testable handle over a `CameraCaptureSession`. */
interface CaptureSessionHandle {
    /** Issues [params] as the TEMPLATE_PREVIEW repeating request on [target]. */
    fun setRepeatingPreview(params: ResolvedRequestParams, target: Surface)
    /** Issues [params] as one TEMPLATE_STILL_CAPTURE on [stillTarget] (preview target stays in
     * session). JPEG bytes arrive via [StillOutput]; [callback] carries `CaptureResult` metadata. */
    fun captureStill(params: ResolvedStillParams, stillTarget: Surface, callback: StillResultCallback)
    /** Streaming request over [targets] (preview first, ring second) with per-frame results for
     * ring metadata pairing. Default keeps single-target behaviour and drops results. */
    fun setRepeatingStreaming(
        params: ResolvedRequestParams,
        targets: List<Surface>,
        callback: PreviewResultCallback?,
    ) {
        if (targets.isNotEmpty()) setRepeatingPreview(params, targets.first())
    }
    /** True when this session was created as reprocessable. */
    val isReprocessable: Boolean get() = false
    /** Reprocesses [frame] (a held ring image) into [stillTarget] via `ImageWriter` TEMPLATE_STILL_CAPTURE
     * reprocess. Returns false when this session cannot reprocess — caller falls back to direct encode. */
    fun captureReprocess(
        params: ResolvedStillParams,
        stillTarget: Surface,
        frame: RingHeldFrame,
        callback: StillResultCallback,
    ): Boolean = false
    /** Issues [params] as TEMPLATE_RECORD repeating burst on [targets] (encoder surface first,
     * preview second) of a constrained high-speed session. Valid only on a session created via
     * [DeviceHandle.createConstrainedHighSpeedCaptureSession]; default throws rather than issuing
     * a regular repeating request at HFR. */
    fun setRepeatingHighSpeed(params: ResolvedHighSpeedParams, targets: List<Surface>) {
        throw IllegalStateException("not a constrained high-speed session")
    }
    /**
     * Stops the repeating/burst request without closing the session, so a
     * recording boundary can signal encoder EOS before teardown. The
     * default is a no-op for handles that never stream a repeating request.
     */
    fun stopRepeating() {}
    fun close()
}
/** Opens cameras; the session owns the returned handles' lifecycle. */
interface Camera2Driver {
    fun openCamera(cameraId: String, callback: DeviceCallback)
    /** Creates the JPEG still output for [size], or null when unavailable. */
    fun createStillOutput(size: FrameSize): StillOutput?
    /** Creates the JPEG_R (Ultra HDR) still output for [size], or null when unavailable
     * (pre-API 34, unsupported size, reader failure). Default null: driver without Ultra HDR
     * degrades still capture to plain JPEG, never to a failed capture. */
    fun createUltraHdrStillOutput(size: FrameSize): StillOutput? = null
    /** Creates the YUV ring output for [size]; null when unavailable. */
    fun createRingOutput(size: FrameSize): RingOutput? = null
    /** Creates the YUV ring output sized for [maxImages] acquired images. */
    fun createRingOutput(size: FrameSize, maxImages: Int): RingOutput? = createRingOutput(size)
    /** Creates the RAW ring output for [size]/[format]; null when unavailable. */
    fun createRawRingOutput(size: FrameSize, format: RingFormat): RawRingOutput? = null
    /** Creates the RAW ring output sized for [maxImages] acquired images. */
    fun createRawRingOutput(size: FrameSize, format: RingFormat, maxImages: Int): RawRingOutput? =
        createRawRingOutput(size, format)
    /** Creates the YUV analysis output for [size] feeding [consumer]; null when unavailable.
     * Default null: driver without analysis degrades to no analysis stream, never failed preview. */
    fun createAnalysisOutput(
        size: FrameSize,
        consumer: AnalysisConsumer,
        metadata: AnalysisFrameMetadata = AnalysisFrameMetadata(),
    ): AnalysisOutput? = null
}
/** Converts a pure [SensorRect] into the HAL's `Rect`. */
internal fun SensorRect.toRect(): Rect = Rect(left, top, right, bottom)
internal fun MeteringRegion.toMeteringRectangle(): MeteringRectangle =
    MeteringRectangle(rect.toRect(), weight)
/** Applies resolved preview controls onto a TEMPLATE_PREVIEW builder. */
internal fun CaptureRequest.Builder.applyPreviewParams(
    params: ResolvedRequestParams,
    target: Surface,
    includeTriggers: Boolean = false,
) {
    addTarget(target)
    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
    val lockedFocus = params.afLockDistance
    if (lockedFocus != null) {
        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        set(CaptureRequest.LENS_FOCUS_DISTANCE, lockedFocus)
    } else if (params.afTapScan) {
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
    } else if (params.videoTemplate) {
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
    } else {
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }
    if (params.manualExposureTimeNs != null || params.manualSensitivityIso != null) {
        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        params.manualExposureTimeNs?.let { set(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        params.manualSensitivityIso?.let { set(CaptureRequest.SENSOR_SENSITIVITY, it) }
    } else {
        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
    }
    if (params.zoomRatio != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            set(CaptureRequest.CONTROL_ZOOM_RATIO, params.zoomRatio)
        } else if (params.cropRegion != null) {
            set(CaptureRequest.SCALER_CROP_REGION, params.cropRegion.toRect())
        }
    } else if (params.cropRegion != null) {
        set(CaptureRequest.SCALER_CROP_REGION, params.cropRegion.toRect())
    }
    set(CaptureRequest.FLASH_MODE, params.flashMode)
    set(
        CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
        params.aeExposureCompensationSteps,
    )
    if (!params.videoTemplate) {
        set(CaptureRequest.NOISE_REDUCTION_MODE, params.noiseReductionMode)
        set(CaptureRequest.EDGE_MODE, params.edgeMode)
        params.tonemapMode?.let { set(CaptureRequest.TONEMAP_MODE, it) }
    }
    params.aeTargetFpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
    params.constantFpsVendor?.let { applyConstantFps(it) }
    params.stabilization?.applyTo(this)
    if (params.awbLock) {
        set(CaptureRequest.CONTROL_AWB_LOCK, true)
    } else if (params.videoTemplate) {
        set(CaptureRequest.CONTROL_AWB_LOCK, false)
    }
        if (params.afRegions.isNotEmpty()) {
            set(CaptureRequest.CONTROL_AF_REGIONS, params.afRegions.map { it.toMeteringRectangle() }.toTypedArray())
        }
        if (includeTriggers) {
            // START belongs to the AUTO scan of a tap (it runs one scan, then holds); in a continuous
            // mode it would lock focus until a CANCEL, which also ends the tap scan.
            val trigger = if (params.afTapScan) {
                CaptureRequest.CONTROL_AF_TRIGGER_START
            } else {
                CaptureRequest.CONTROL_AF_TRIGGER_CANCEL
            }
            set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
        }
        if (params.aeRegions.isNotEmpty()) {
            set(CaptureRequest.CONTROL_AE_REGIONS, params.aeRegions.map { it.toMeteringRectangle() }.toTypedArray())
            // No precapture trigger: on this HAL a precapture sequence (aeState 5) stalled the preview
            // for 2-6 s, and the AE region alone meters the tap in the repeating request.
        }
}
/** Applies resolved still controls onto a TEMPLATE_STILL_CAPTURE builder. */
internal fun CaptureRequest.Builder.applyStillParams(
    params: ResolvedStillParams,
    target: Surface,
) {
    addTarget(target)
    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    set(CaptureRequest.CONTROL_AE_MODE, params.aeMode)
    if (params.zoomRatio != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            set(CaptureRequest.CONTROL_ZOOM_RATIO, params.zoomRatio)
        } else if (params.cropRegion != null) {
            set(CaptureRequest.SCALER_CROP_REGION, params.cropRegion.toRect())
        }
    } else if (params.cropRegion != null) {
        set(CaptureRequest.SCALER_CROP_REGION, params.cropRegion.toRect())
    }
    set(CaptureRequest.FLASH_MODE, params.flashMode)
    set(
        CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
        params.aeExposureCompensationSteps,
    )
    params.manualExposureTimeNs?.let { set(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
    params.manualSensitivityIso?.let { set(CaptureRequest.SENSOR_SENSITIVITY, it) }
    set(CaptureRequest.NOISE_REDUCTION_MODE, params.noiseReductionMode)
    set(CaptureRequest.EDGE_MODE, params.edgeMode)
    params.tonemapMode?.let { set(CaptureRequest.TONEMAP_MODE, it) }
    set(CaptureRequest.JPEG_ORIENTATION, params.jpegOrientationDegrees)
    set(CaptureRequest.JPEG_QUALITY, params.jpegQuality.coerceIn(1, 100).toByte())
    if (params.afRegions.isNotEmpty()) {
        set(
            CaptureRequest.CONTROL_AF_REGIONS,
            params.afRegions.map { it.toMeteringRectangle() }.toTypedArray(),
        )
    }
    if (params.aeRegions.isNotEmpty()) {
        set(
            CaptureRequest.CONTROL_AE_REGIONS,
            params.aeRegions.map { it.toMeteringRectangle() }.toTypedArray(),
        )
    }
}
/** Applies resolved high-speed fields onto a TEMPLATE_RECORD builder. */
internal fun CaptureRequest.Builder.applyHighSpeedParams(
    params: ResolvedHighSpeedParams,
    targets: List<Surface>,
) {
    targets.forEach { addTarget(it) }
    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
    set(CaptureRequest.CONTROL_AF_MODE, params.afMode)
    set(CaptureRequest.CONTROL_AE_MODE, params.aeMode)
    // Exact fixed range: no AE wandering to a lower rate mid-recording.
    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, params.aeTargetFpsRange)
    set(CaptureRequest.FLASH_MODE, params.flashMode)
    // Stock slo-mo clears the template's full-sensor AE/AF regions and enables
    // face detection for the template's FACE_PRIORITY scene mode; without it
    // contrast AF hunts across the whole frame. A tapped point sends explicit
    // weighted regions instead and lets contrast AF work on that region.
    val noRegion = arrayOf(MeteringRectangle(android.graphics.Rect(), 0))
    if (params.afRegions.isNotEmpty()) {
        set(
            CaptureRequest.CONTROL_AF_REGIONS,
            params.afRegions.map { it.toMeteringRectangle() }.toTypedArray(),
        )
    } else {
        set(CaptureRequest.CONTROL_AF_REGIONS, noRegion)
    }
    if (params.aeRegions.isNotEmpty()) {
        set(
            CaptureRequest.CONTROL_AE_REGIONS,
            params.aeRegions.map { it.toMeteringRectangle() }.toTypedArray(),
        )
    } else {
        set(CaptureRequest.CONTROL_AE_REGIONS, noRegion)
    }
    set(
        CaptureRequest.STATISTICS_FACE_DETECT_MODE,
        if (params.afRegions.isNotEmpty() || params.aeRegions.isNotEmpty()) {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
        } else {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
        },
    )
}
/** Extracts the pure metadata shape from a completed capture result. */
internal fun TotalCaptureResult.toRawStillMetadata(): RawStillMetadata = RawStillMetadata(
    sensorTimestampNs = get(CaptureResult.SENSOR_TIMESTAMP),
    exposureTimeNs = get(CaptureResult.SENSOR_EXPOSURE_TIME),
    iso = get(CaptureResult.SENSOR_SENSITIVITY),
    focalLengthMm = get(CaptureResult.LENS_FOCAL_LENGTH),
    frameNumber = frameNumber,
    aeState = get(CaptureResult.CONTROL_AE_STATE),
    afState = get(CaptureResult.CONTROL_AF_STATE),
    flashState = get(CaptureResult.FLASH_STATE),
    colorCorrectionGains = runCatching {
        get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { gains ->
            listOf(gains.red, gains.greenEven, gains.greenOdd, gains.blue)
        }
    }.getOrNull(),
)
/** Receives every preview capture result, so UI telemetry works outside recording. */
object CameraPreviewTap {
    @Volatile
    var listener: CameraCaptureSession.CaptureCallback? = null
}
/** Real driver over [CameraManager]. Constructed with the session executor's handler so every
 * HAL callback lands on the camera thread. */
class AndroidCamera2Driver(
    private val manager: CameraManager,
    private val handler: Handler,
) : Camera2Driver {
    constructor(context: Context, handler: Handler) : this(
        context.getSystemService(CameraManager::class.java),
        handler,
    )
    override fun createStillOutput(size: FrameSize): StillOutput? =
        runCatching { JpegStillOutput(size.width, size.height, handler = handler) }.getOrNull()
    override fun createUltraHdrStillOutput(size: FrameSize): StillOutput? {
        // JPEG_R exists only from API 34; older releases keep plain JPEG.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return runCatching {
            JpegStillOutput(
                size.width, size.height, handler = handler,
                format = android.graphics.ImageFormat.JPEG_R,
            )
        }.getOrNull()
    }
    override fun createRingOutput(size: FrameSize): RingOutput? =
        createRingOutput(size, ReprocessRingConfig.DEFAULT_CAPACITY + YuvRingOutput.ACQUIRE_HEADROOM)
    override fun createRingOutput(size: FrameSize, maxImages: Int): RingOutput? =
        runCatching { YuvRingOutput(size.width, size.height, maxImages = maxImages, handler = handler) }.getOrNull()
    override fun createRawRingOutput(size: FrameSize, format: RingFormat): RawRingOutput? =
        createRawRingOutput(size, format, RawRingConfig.DEFAULT_CAPACITY + YuvRingOutput.ACQUIRE_HEADROOM)
    override fun createRawRingOutput(size: FrameSize, format: RingFormat, maxImages: Int): RawRingOutput? =
        runCatching {
            RawImageReaderOutput(size.width, size.height, format, maxImages = maxImages, handler = handler)
        }.getOrNull()
    override fun createAnalysisOutput(
        size: FrameSize,
        consumer: AnalysisConsumer,
        metadata: AnalysisFrameMetadata,
    ): AnalysisOutput? {
        val analysisExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "Camera2Analysis").apply { isDaemon = true }
        }
        return runCatching {
            AnalysisImageSource(
                size.width, size.height, handler = handler,
                executor = analysisExecutor,
                consumer = consumer,
                metadata = metadata,
                ownedExecutor = analysisExecutor,
            )
        }.onFailure { analysisExecutor.shutdown() }.getOrNull()
    }
    @SuppressLint("MissingPermission")
    override fun openCamera(cameraId: String, callback: DeviceCallback) {
        manager.openCamera(
            cameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) =
                    callback.onOpened(AndroidDeviceHandle(camera, handler))
                override fun onClosed(camera: CameraDevice) = callback.onClosed()
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    callback.onDisconnected()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    callback.onError(error)
                }
            },
            handler,
        )
    }
}
private class AndroidDeviceHandle(
    private val device: CameraDevice,
    private val handler: Handler,
) : DeviceHandle {
    override val cameraId: String get() = device.id
    override fun createCaptureSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) = createRegularSession(surfaces, callback, sessionParameters = null)
    override fun createCaptureSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
        template: Int,
        sessionParameters: CaptureRequest.Builder.() -> Unit,
    ) = createRegularSession(
        surfaces,
        callback,
        // A HAL that rejects the parameters still gets a plain configure.
        sessionParameters = runCatching {
            device.createCaptureRequest(template).apply(sessionParameters).build()
        }.getOrNull(),
    )
    private fun createRegularSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
        sessionParameters: CaptureRequest?,
    ) {
        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) =
                callback.onConfigured(AndroidCaptureSessionHandle(device, session, handler))
            override fun onConfigureFailed(session: CameraCaptureSession) =
                callback.onConfigureFailed()
            override fun onClosed(session: CameraCaptureSession) = callback.onClosed()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val outputs = surfaces.map { OutputConfiguration(it) }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                { command -> handler.post(command) },
                stateCallback,
            )
            sessionParameters?.let { config.sessionParameters = it }
            device.createCaptureSession(config)
        } else {
            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, stateCallback, handler)
        }
    }
    override fun createReprocessableCaptureSession(
        input: ReprocessInputConfig,
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) =
                callback.onConfigured(
                    AndroidCaptureSessionHandle(
                        device, session, handler,
                        inputSurface = runCatching { session.inputSurface }.getOrNull(),
                    ),
                )
            override fun onConfigureFailed(session: CameraCaptureSession) =
                callback.onConfigureFailed()
            override fun onClosed(session: CameraCaptureSession) = callback.onClosed()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val outputs = surfaces.map { OutputConfiguration(it) }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                { command -> handler.post(command) },
                stateCallback,
            )
            config.inputConfiguration =
                android.hardware.camera2.params.InputConfiguration(
                    input.width, input.height, input.format,
                )
            runCatching { device.createCaptureSession(config) }
                .onFailure { callback.onConfigureFailed() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                device.createReprocessableCaptureSession(
                    android.hardware.camera2.params.InputConfiguration(
                        input.width, input.height, input.format,
                    ),
                    surfaces, stateCallback, handler,
                )
            }.onFailure { callback.onConfigureFailed() }
        }
    }
    override fun createConstrainedHighSpeedCaptureSession(
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) =
                callback.onConfigured(AndroidCaptureSessionHandle(device, session, handler))
            override fun onConfigureFailed(session: CameraCaptureSession) =
                callback.onConfigureFailed()
            override fun onClosed(session: CameraCaptureSession) = callback.onClosed()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val outputs = surfaces.map { OutputConfiguration(it) }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_HIGH_SPEED,
                outputs,
                { command -> handler.post(command) },
                stateCallback,
            )
            device.createCaptureSession(config)
        } else {
            @Suppress("DEPRECATION")
            device.createConstrainedHighSpeedCaptureSession(surfaces, stateCallback, handler)
        }
    }
    override fun createExtensionCaptureSession(
        extensionMode: Int,
        surfaces: List<Surface>,
        callback: CaptureSessionCallback,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            callback.onConfigureFailed()
            return
        }
        val stateCallback = object : CameraExtensionSession.StateCallback() {
            override fun onConfigured(session: CameraExtensionSession) =
                callback.onConfigured(AndroidExtensionSessionHandle(device, session, handler))
            override fun onConfigureFailed(session: CameraExtensionSession) =
                callback.onConfigureFailed()
            override fun onClosed(session: CameraExtensionSession) = callback.onClosed()
        }
        val outputs = surfaces.map { OutputConfiguration(it) }
        val config = ExtensionSessionConfiguration(
            extensionMode,
            outputs,
            { command -> handler.post(command) },
            stateCallback,
        )
        runCatching { device.createExtensionSession(config) }
            .onFailure { callback.onConfigureFailed() }
    }
    override fun close() = device.close()
}
/** Real extension-session handle over a `CameraExtensionSession` (API 31+). */
private class AndroidExtensionSessionHandle(
    private val device: CameraDevice,
    private val session: CameraExtensionSession,
    private val handler: Handler,
) : CaptureSessionHandle {
    private val executor = java.util.concurrent.Executor { command -> handler.post(command) }
    override fun setRepeatingPreview(params: ResolvedRequestParams, target: Surface) {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        builder.applyPreviewParams(params, target)
        session.setRepeatingRequest(builder.build(), executor, NoOpExtensionCallback)
    }
    override fun captureStill(
        params: ResolvedStillParams,
        stillTarget: Surface,
        callback: StillResultCallback,
    ) {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        builder.applyStillParams(params, stillTarget)
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        session.capture(
            builder.build(),
            executor,
            object : CameraExtensionSession.ExtensionCaptureCallback() {
                override fun onCaptureResultAvailable(
                    session: CameraExtensionSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    if (completed.compareAndSet(false, true)) callback.onCompleted(result.toRawStillMetadata())
                }
                override fun onCaptureSequenceCompleted(session: CameraExtensionSession, sequenceId: Int) {
                    // API 31/32 and OEMs without extension results never call onCaptureResultAvailable.
                    if (completed.compareAndSet(false, true)) callback.onCompleted(RawStillMetadata())
                }
                override fun onCaptureSequenceAborted(session: CameraExtensionSession, sequenceId: Int) {
                    if (completed.compareAndSet(false, true)) callback.onFailed("extension capture aborted")
                }
                override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) {
                    if (completed.compareAndSet(false, true)) callback.onFailed("extension capture failed")
                }
            },
        )
    }
    override fun close() {
        runCatching { session.close() }
    }
    private object NoOpExtensionCallback : CameraExtensionSession.ExtensionCaptureCallback()
}
private class AndroidCaptureSessionHandle(
    private val device: CameraDevice,
    private val session: CameraCaptureSession,
    private val handler: Handler,
    private val inputSurface: Surface? = null,
) : CaptureSessionHandle {
    private var imageWriter: android.media.ImageWriter? = null
    // Reprocess requests are built from a frame's TotalCaptureResult
    // (createReprocessCaptureRequest), so preview results are retained
    // by sensor timestamp until their ring image is consumed/evicted.
    private val previewResults = LinkedHashMap<Long, TotalCaptureResult>()
    override val isReprocessable: Boolean get() = inputSurface != null
    override fun setRepeatingPreview(params: ResolvedRequestParams, target: Surface) {
        setRepeatingStreaming(params, listOf(target), null)
    }
    private var lastAfRegions: List<MeteringRegion> = emptyList()
    private var lastAeRegions: List<MeteringRegion> = emptyList()
    private var lastAfLocked = false
    private var lastAfTapScan = false
    override fun setRepeatingStreaming(
        params: ResolvedRequestParams,
        targets: List<Surface>,
        callback: PreviewResultCallback?,
    ) {
        val template = if (params.videoTemplate) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        val builder = device.createCaptureRequest(template)
        builder.applyPreviewParams(params, targets.first(), includeTriggers = false)
        targets.drop(1).forEach { builder.addTarget(it) }
        val captureCallback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                CameraPreviewTap.listener?.onCaptureCompleted(session, request, result)
                callback ?: return
                result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->
                    previewResults[ts] = result
                    while (previewResults.size > 16) {
                        previewResults.remove(previewResults.keys.first())
                    }
                }
                callback.onPreviewResult(result.toRawStillMetadata())
            }
        }
        session.setRepeatingRequest(builder.build(), captureCallback, handler)
        // Fire AF/AE triggers as a one-shot capture only when metering regions are newly set/changed
        // (putting START triggers in a repeating request restarts AF/AE on every frame).
        val lockLifted = lastAfLocked && params.afLockDistance == null
        val triggerNeeded = lockLifted || params.afTapScan != lastAfTapScan ||
            (params.afRegions.isNotEmpty() && params.afRegions != lastAfRegions) ||
            (params.aeRegions.isNotEmpty() && params.aeRegions != lastAeRegions)
        lastAfRegions = params.afRegions
        lastAeRegions = params.aeRegions
        lastAfLocked = params.afLockDistance != null
        lastAfTapScan = params.afTapScan
        if (triggerNeeded) {
            runCatching {
                val triggerBuilder = device.createCaptureRequest(template)
                triggerBuilder.applyPreviewParams(params, targets.first(), includeTriggers = true)
                session.capture(triggerBuilder.build(), null, handler)
            }
        }
    }
    override fun captureReprocess(
        params: ResolvedStillParams,
        stillTarget: Surface,
        frame: RingHeldFrame,
        callback: StillResultCallback,
    ): Boolean {
        val input = inputSurface ?: return false
        val image = frame.nativeImageForReprocess as? android.media.Image ?: return false
        val inputResult = previewResults.remove(frame.meta.sensorTimestampNs) ?: return false
        return runCatching {
            val writer = imageWriter ?: android.media.ImageWriter.newInstance(input, 2).also {
                imageWriter = it
            }
            val builder = device.createReprocessCaptureRequest(inputResult)
            builder.applyStillParams(params, stillTarget)
            val request = builder.build()
            writer.queueInputImage(image)
            session.capture(
                request,
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        callback.onCompleted(result.toRawStillMetadata())
                    }
                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: android.hardware.camera2.CaptureFailure,
                    ) {
                        callback.onFailed("reprocess capture failed (reason ${failure.reason})")
                    }
                },
                handler,
            )
            true
        }.getOrDefault(false)
    }
    override fun setRepeatingHighSpeed(params: ResolvedHighSpeedParams, targets: List<Surface>) {
        val highSpeed = session as? CameraConstrainedHighSpeedCaptureSession
            ?: throw IllegalStateException("not a constrained high-speed session")
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        builder.applyHighSpeedParams(params, targets)
        SlomoVendorKeys.applyTo(builder)
        // High-speed sessions only accept requests batched via the
        // high-speed request list, issued as a repeating burst.
        val requests = highSpeed.createHighSpeedRequestList(builder.build())
        val captureCallback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                CameraPreviewTap.listener?.onCaptureCompleted(session, request, result)
            }
        }
        highSpeed.setRepeatingBurst(requests, captureCallback, handler)
    }
    override fun captureStill(
        params: ResolvedStillParams,
        stillTarget: Surface,
        callback: StillResultCallback,
    ) {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        builder.applyStillParams(params, stillTarget)
        session.capture(
            builder.build(),
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    callback.onCompleted(result.toRawStillMetadata())
                }
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure,
                ) {
                    callback.onFailed("capture failed (reason ${failure.reason})")
                }
            },
            handler,
        )
    }
    override fun stopRepeating() {
        runCatching { session.stopRepeating() }
    }
    override fun close() {
        runCatching { imageWriter?.close() }
        imageWriter = null
        session.close()
    }
}
