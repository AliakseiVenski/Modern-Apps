package com.vayunmathur.camera.platform

import androidx.lifecycle.viewModelScope
import com.vayunmathur.camera.domain.AdaptiveBitrateDecision
import com.vayunmathur.camera.domain.LensFacing
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.camera2.FrameSize
import com.vayunmathur.camera.platform.camera2.LensCharacteristicsSnapshot
import com.vayunmathur.camera.platform.camera2.RecordingSessionOwnership
import com.vayunmathur.camera.platform.camera2.StreamSelection
import com.vayunmathur.library.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Recording through the viewfinder session (video mode with constant frame rate on). While that mode
 * is up, a [Camera2RecordingCore] keeps a configured encoder whose input surface is published as
 * [Camera2RecordingState.sessionRecordingSurface]; the viewfinder composable makes it an output of its
 * session. A record press then starts the codec and adds the surface to the repeating request: no
 * second camera open, no session restart. A core is good for one take, so a new one is prepared
 * (and the viewfinder session reopened with it) after each take.
 */

/** What one record press resolves from the settings: codec, tier, rate, bitrate and the lens. */
internal class VideoPlan(
    val mime: String,
    val useAv1: Boolean,
    val useHevc: Boolean,
    val tier: VideoQualityTier,
    val recordSize: FrameSize,
    val fps: Int,
    val manualMbps: Int?,
    val decision: AdaptiveBitrateDecision,
    val facing: LensFacing,
    val cameraId: String?,
    val snapshot: LensCharacteristicsSnapshot?,
) {
    /** The part of the settings a prepared encoder depends on. */
    fun coreConfig(
        audioInput: com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection,
        audio: AudioRecordingSettings,
    ) = CustomRecordingConfig(
        width = recordSize.width,
        height = recordSize.height,
        fps = fps,
        videoMime = mime,
        audioCodec = audio.codec,
        audioStereo = audio.stereo,
        audioInputDevice = audioInput,
    )
}

/** The settings a prepared core was built for; a change prepares a new core. */
internal data class SessionRecordingKey(
    val config: CustomRecordingConfig,
    val bitrateBps: Int,
    val lookEnabled: Boolean,
)

internal fun CameraViewModel.resolveVideoPlan(): VideoPlan {
    // Codec choice from the bind-time settings snapshot, probed against the
    // platform encoder registry (the Camera2 engine configures MediaCodec
    // directly; an encoder that cannot take the size/rate rejects the tier).
    val selectedCodec = bindTimeSettings.value.videoCodec
    val useAv1 = selectedCodec == VideoCodec.AV1 && CodecSupport.isHardwareAv1EncoderAvailable
    val useHevc = !useAv1 && selectedCodec != VideoCodec.AVC && CodecSupport.isHevcEncoderAvailable
    val mime = when {
        useAv1 -> android.media.MediaFormat.MIMETYPE_VIDEO_AV1
        useHevc -> android.media.MediaFormat.MIMETYPE_VIDEO_HEVC
        else -> android.media.MediaFormat.MIMETYPE_VIDEO_AVC
    }
    // Tier must also be a stream size this lens advertises (PRIVATE is the
    // honest proxy for the encoder surface): a tier the HAL cannot stream
    // fails the capture-session configure, as UHD on a 1080p front lens does.
    val manager = app.getSystemService(android.hardware.camera2.CameraManager::class.java)
    val facing = selectedLensMutable.value?.facing ?: currentLensFacing()
    val logicalCameraId = manager?.let {
        com.vayunmathur.camera.platform.camera2.CharacteristicsFacade.resolveCamera2Id(it, facing)
    }
    val logicalSnapshot = if (manager != null && logicalCameraId != null) {
        com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
            .tryFromCameraManager(manager, logicalCameraId)?.snapshot
    } else {
        null
    }
    // At sub-1x zoom record directly on the widest physical lens: the logical
    // camera's 0.5x path crops the preview/encoder stream combination on the
    // HAL (viewfinder FOV lost), while the physical ultra-wide sensor is the
    // source of that 0.5x field of view and stays uncropped at its native
    // zoom 1x.
    val widest = if (
        effectiveZoomRatioForMode(cameraModeMutable.value, zoomRatioMutable.value) < 1f &&
        manager != null && logicalSnapshot != null && logicalSnapshot.physicalCameraIds.isNotEmpty()
    ) {
        logicalSnapshot.physicalCameraIds.mapNotNull { id ->
            com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
                .tryFromCameraManager(manager, id)?.snapshot
        }.minByOrNull { it.focalLengthsMm.firstOrNull() ?: Float.MAX_VALUE }
    } else {
        null
    }
    val cameraId = widest?.cameraId ?: logicalCameraId
    val snapshot = widest ?: logicalSnapshot
    val privateSizes = snapshot?.streamConfig
        ?.sizesFor(android.graphics.ImageFormat.PRIVATE).orEmpty()
    val privateFrameSizes = privateSizes.map { FrameSize.from(it) }
    val ladder = listOf(VideoQualityTier.UHD, VideoQualityTier.FHD, VideoQualityTier.HD, VideoQualityTier.SD)
    // 60 fps only when the lens pins that exact AE range and the encoder takes it at this size.
    // Timelapse always records at 30 fps (60 fps is cropped by the HAL sensor mode and
    // constant-fps vendor keys are a Video-mode contract).
    val lensTakes60 = snapshot?.aeTargetFpsRanges?.contains(android.util.Range(60, 60)) == true
    val timelapseMode = cameraModeMutable.value == CameraMode.TIMELAPSE
    fun fpsFor(size: FrameSize) =
        if (!timelapseMode && videoFrameRateMutable.value == 60 && lensTakes60 &&
            CodecSupport.supportsVideoFrameRate(mime, size.width, size.height, 60)
        ) 60 else 30
    fun encoderAccepts(tier: VideoQualityTier, size: FrameSize): Boolean =
        CodecSupport.supportsVideoBitrate(
            mime, size.width, size.height, fpsFor(size), tier.baseBitrateBps
        )
    fun recordSizeFor(tier: VideoQualityTier): FrameSize? {
        if (openGateMutable.value && snapshot != null) {
            StreamSelection.selectOpenGateVideoSize(
                tier = tier,
                snapshot = snapshot,
                sizes = privateFrameSizes,
                encoderSupports = { encoderAccepts(tier, it) },
            )?.let { return it }
        }
        val standard = FrameSize(tier.width, tier.height)
        val lensTakes = privateSizes.isEmpty() || privateFrameSizes.any {
            it.width == standard.width && it.height == standard.height
        }
        return standard.takeIf { lensTakes && encoderAccepts(tier, standard) }
    }
    val resolved = ladder.drop(ladder.indexOf(videoResolutionMutable.value)).firstNotNullOfOrNull { t ->
        recordSizeFor(t)?.let { t to it }
    } ?: (VideoQualityTier.FHD to FrameSize(VideoQualityTier.FHD.width, VideoQualityTier.FHD.height))
    val tier = resolved.first
    val recordSize = resolved.second
    val fps = fpsFor(recordSize)
    val manualMbps = manualVideoBitrateMutable.value[tier]
    val autoDecision = computeAdaptiveBitrateDecision(tier, useAv1 = useAv1, useHevc = useHevc, fps = fps)
    val decision = manualMbps?.let {
        com.vayunmathur.camera.domain.ManualVideoBitrate.applyTo(autoDecision, it)
    } ?: autoDecision
    return VideoPlan(
        mime, useAv1, useHevc, tier, recordSize, fps, manualMbps, decision, facing, cameraId, snapshot,
    )
}

/** Keeps a prepared core matching the settings while video mode with constant fps is up. */
internal fun CameraViewModel.startSessionRecordingSync() {
    viewModelScope.launch {
        merge(
            cameraModeMutable.map { }, constantFpsMutable.map { }, videoResolutionMutable.map { },
            videoFrameRateMutable.map { }, bindTimeSettings.map { }, camera2RecordingMutable.map { },
            selectedLensMutable.map { }, manualVideoBitrateMutable.map { }, audioRecordingMutable.map { },
            openGateMutable.map { }, videoLookEnabledMutable.map { },
        ).collect { reconcileSessionRecording() }
    }
}

/** Publishes the resolved video record dimensions, which drive the video viewfinder aspect. */
internal fun CameraViewModel.startVideoRecordSizeSync() {
    viewModelScope.launch {
        merge(
            videoResolutionMutable.map { }, openGateMutable.map { },
            videoFrameRateMutable.map { }, bindTimeSettings.map { },
            selectedLensMutable.map { }, lensFacingMutable.map { },
            manualVideoBitrateMutable.map { },
        ).collect {
            val plan = withContext(Dispatchers.Default) { resolveVideoPlan() }
            boundVideoQualityTier = plan.tier
            plannedVideoBitrateBps = plan.decision.bitrateBps
            videoRecordSizeMutable.value = plan.recordSize
        }
    }
}

private suspend fun CameraViewModel.reconcileSessionRecording() {
    val state = camera2RecordingState
    if (camera2RecordingMutable.value || isRecordingMutable.value) return
    val wanted = cameraModeMutable.value == CameraMode.VIDEO && constantFpsMutable.value
    val audioInput = bindTimeSettings.value.audioInputDevice
    val plan = if (wanted) withContext(Dispatchers.Default) { resolveVideoPlan() } else null
    val key = plan?.takeIf { it.cameraId != null }
        ?.let {
            SessionRecordingKey(
                it.coreConfig(audioInput, audioRecordingMutable.value),
                it.decision.bitrateBps,
                videoLookEnabledMutable.value,
            )
        }
    if (key == state.sessionKey && (key == null || state.sessionCore != null)) return
    val previous = state.sessionCore
    val fresh = key?.let {
        withContext(Dispatchers.Default) {
            Camera2RecordingCore(
                it.config,
                { it.bitrateBps },
                RecordingSessionOwnership.EXTERNALLY_OWNED,
                { com.vayunmathur.camera.platform.camera2.AudioInputDevices.enumerateInfos(app) },
                videoLookSource(it.lookEnabled),
            ).also { core -> if (core.prepareEncoderSurface() == null) core.release() }
        }
    }?.takeIf { it.preparedEncoderSurface() != null }
    state.sessionCore = fresh
    state.sessionKey = key
    state.sessionRecordingSurface.value = fresh?.preparedEncoderSurface()
    state.sessionRecordingIdleTarget.value = fresh?.hasLookRenderer == true
    Log.status("SessionRecording", "prepared=${fresh != null} for $key")
    previous?.let { releaseCoreLater(it) }
}

/**
 * Releases a spent or replaced core after the viewfinder session had time to reopen without its
 * surface: releasing the codec abandons the surface the old session is still configured with.
 */
private fun CameraViewModel.releaseCoreLater(core: Camera2RecordingCore) {
    viewModelScope.launch {
        delay(RELEASE_DELAY_MS)
        runCatching { core.release() }
    }
}

private const val RELEASE_DELAY_MS = 3_000L

/** The live look for a new core, or null (no GL stage) while the look switch is off. */
internal fun CameraViewModel.videoLookSource(enabled: Boolean): (() -> com.vayunmathur.camera.domain.VideoLook)? =
    if (enabled) ({ videoLookMutable.value }) else null

/**
 * Starts a take on the viewfinder session when it was configured with the prepared core's encoder
 * surface for these exact settings. False leaves everything untouched and the caller uses the
 * engine that opens its own camera.
 */
internal fun CameraViewModel.startSessionRecording(
    plan: VideoPlan,
    file: java.io.File,
    displayName: String,
    timestamp: String,
    mode: CameraMode,
    audioEnabled: Boolean,
): Boolean {
    val state = camera2RecordingState
    val session = activeCamera2Session ?: return false
    val core = state.sessionCore ?: return false
    val surface = core.preparedEncoderSurface() ?: return false
    if (session.recordingSurface !== surface ||
        state.sessionKey?.config !=
        plan.coreConfig(bindTimeSettings.value.audioInputDevice, audioRecordingMutable.value)
    ) {
        return false
    }
    state.sessionCore = null
    val orientation = plan.snapshot?.let { captureRotationDegrees(it.sensorOrientationDegrees, it.lensFacing) } ?: 0
    val engine = SessionRecordingEngine(
        core = core,
        session = session,
        orientationDegrees = orientation,
        audioEnabled = audioEnabled,
        awbLock = awbLockMutable.value,
        onSpent = { releaseCoreLater(core) },
    )
    state.engine = engine
    state.outputFile = file
    state.displayName = displayName
    state.mode = mode
    state.timestamp = timestamp
    state.sessionRecordingActive.value = true
    camera2RecordingMutable.value = true
    try {
        engine.start(VideoRecordingRequest(file, plan.cameraId, null, audioEnabled)) { outcome ->
            onCamera2RecordingFinalized(outcome)
        }
        isRecordingMutable.value = true
        startRecordingTimer()
    } catch (e: Exception) {
        Log.error("SessionRecording", "recording failed to start", e)
        releaseCoreLater(core)
        onCamera2RecordingFinalized(VideoRecordingOutcome(file, e))
    }
    return true
}
