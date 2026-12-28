package com.vayunmathur.camera.data

import android.content.Context
import android.location.LocationManager
import android.net.Uri
import com.vayunmathur.library.log.Log
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.vayunmathur.camera.platform.AspectRatioOption
import com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection
import com.vayunmathur.camera.domain.CustomZoomStops
import com.vayunmathur.camera.domain.ManualVideoBitrate
import com.vayunmathur.camera.domain.LensEvOffsets
import com.vayunmathur.camera.domain.VideoLook
import com.vayunmathur.camera.platform.updateZoomLevels
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys
import com.vayunmathur.camera.platform.camera2.VendorKeyMode
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.CameraMode
import com.vayunmathur.camera.platform.CameraViewModel
import com.vayunmathur.camera.platform.isBackCameraOnly
import com.vayunmathur.camera.platform.CodecSupport
import com.vayunmathur.camera.platform.FlashMode
import com.vayunmathur.camera.platform.MotionPhotoDuration
import com.vayunmathur.camera.platform.PhotoFormat
import com.vayunmathur.camera.platform.TimerDuration
import com.vayunmathur.camera.platform.AudioCodec
import com.vayunmathur.camera.platform.AudioRecordingSettings
import com.vayunmathur.camera.platform.VideoCodec
import com.vayunmathur.camera.platform.applyManualControls
import com.vayunmathur.camera.platform.clearMotionFrames
import com.vayunmathur.camera.platform.currentCropAspectRatio
import com.vayunmathur.camera.platform.registerLevelSensor
import com.vayunmathur.camera.platform.syncOpenGateForMode
import com.vayunmathur.camera.platform.unregisterLevelSensor

internal fun CameraViewModel.loadSettings() {
    loadCaptureSettings()
    loadPreferenceToggles()
    syncOpenGateForMode()
    if (levelEnabledMutable.value) registerLevelSensor()
}

/** Flash/timer/aspect/codec/audio-device/save-target/last-capture restores. */
private fun CameraViewModel.loadCaptureSettings() {
    ds.getString("camera_flash")?.let {
        runCatching { flashModeMutable.value = FlashMode.valueOf(it) }
    }
    ds.getString("camera_timer")?.let {
        runCatching { timerDurationMutable.value = TimerDuration.valueOf(it) }
    }
    ds.getString("camera_aspect_ratio")?.let {
        runCatching { aspectRatioMutable.value = AspectRatioOption.valueOf(it) }
    }
    ds.getString("camera_video_codec")?.let {
        videoCodecMutable.value = try { VideoCodec.valueOf(it) } catch (_: Exception) {
            CodecSupport.defaultVideoCodec
        }
    }
    val storedCodec = ds.getString("camera_audio_codec")?.let { runCatching { AudioCodec.valueOf(it) }.getOrNull() }
    audioRecordingMutable.value = AudioRecordingSettings(
        storedCodec ?: AudioCodec.AAC,
        ds.getString("camera_audio_stereo")?.toBoolean() ?: false,
    )
    ds.getString("camera_video_resolution")?.let {
        runCatching { videoResolutionMutable.value = VideoQualityTier.valueOf(it) }
    }
    ds.getString("camera_slomo_quality")?.let {
        runCatching { sloMoQualityMutable.value = VideoQualityTier.valueOf(it) }
    }
    ds.getString("camera_slomo_fhd_fps")?.toIntOrNull()?.let {
        if (it == 120 || it == 240) sloMoFhdFpsMutable.value = it
    }
    ds.getString("camera_timelapse_speed")?.toIntOrNull()?.let {
        if (it in listOf(5, 10, 30, 60)) timelapseSpeedMutable.value = it
    }
    val legacyOpenGate = ds.getString("camera_open_gate")?.toBooleanStrictOrNull()
    openGateByModeMutable.value = listOf(
        CameraMode.VIDEO, CameraMode.CINEMATIC, CameraMode.TIMELAPSE,
    ).associateWith { mode ->
        ds.getString(openGateKey(mode))?.toBooleanStrictOrNull()
            ?: when (mode) {
                CameraMode.VIDEO -> legacyOpenGate ?: false
                else -> true
            }
    }
    ds.getString("camera_video_look_enabled")?.let { videoLookEnabledMutable.value = it.toBoolean() }
    videoLookMutable.value = VideoLook.decode(ds.getString("camera_video_look"))
    lensEvOffsetsMutable.value = LensEvOffsets.decode(ds.getString("camera_lens_ev_offsets"))
    ds.getString("camera_video_fps")?.toIntOrNull()?.takeIf { it == 30 || it == 60 }?.let {
        videoFrameRateMutable.value = it
    }
    ds.getString("camera_constant_fps")?.let { constantFpsMutable.value = it.toBoolean() }
    ds.getString("camera_constant_fps_stabilization")?.let { name ->
        runCatching { ConstantFpsStabilization.valueOf(name) }.getOrNull()
            ?.let { constantFpsStabilizationMutable.value = it }
    }
    ds.getString("camera_constant_fps_key_modes")?.let {
        constantFpsKeyModesMutable.value = ConstantFpsVendorKeys.decodeModes(it)
    }
    manualVideoBitrateMutable.value = listOf(VideoQualityTier.UHD, VideoQualityTier.FHD).mapNotNull { tier ->
        ds.getString(manualBitrateKey(tier))?.toIntOrNull()?.let { mbps ->
            ManualVideoBitrate.rangeMbps(tier)?.let { tier to mbps.coerceIn(it) }
        }
    }.toMap()
    ds.getString("camera_photo_format")?.let {
        runCatching { photoFormatMutable.value = PhotoFormat.valueOf(it) }
    }
    loadMotionPhotoSetting()
    // Physical input device (id+type), not an AudioSource type. A stale
    // or malformed stored value parses to no explicit choice, never crashes.
    ds.getString("camera_audio_input_device")?.let {
        audioInputDeviceMutable.value = AudioInputDeviceSelection.parse(it)
    }
    // Retired settings are never read again: the AudioSource-type choice
    // (camera_audio_source, e.g. a stale "CAMCORDER"/"MIC" value) and the
    // audio-codec choice (camera_audio_codec; Opus-only). Drop any stored
    // values so they cannot linger or be misread later; they are simply
    // deleted, never parsed.
    viewModelScope.launch { ds.removeKeys(listOf("camera_audio_codec", "camera_audio_source")) }
    loadSaveTarget()
    // Guard against a blank persisted value: Uri.parse("") yields a non-null
    ds.getString("camera_last_capture")?.takeIf { it.isNotBlank() }?.let { lastCaptureUriMutable.value = it.toUri() }
}

/** Boolean/float preference restores (location, grid, level, mic, zoom, mirror, NR/edge). */
private fun CameraViewModel.loadPreferenceToggles() {
    ds.getString("camera_location")?.let { locationEnabledMutable.value = it.toBoolean() }
    ds.getString("camera_grid")?.let { gridEnabledMutable.value = it.toBoolean() }
    ds.getString("camera_level")?.let { levelEnabledMutable.value = it.toBoolean() }
    ds.getString("camera_debug_overlay")?.let { debugOverlayMutable.value = it.toBoolean() }
    ds.getString("camera_awb_lock")?.let { awbLockMutable.value = it.toBoolean() }
    ds.getString("camera_last_mode")?.let { name ->
        runCatching { CameraMode.valueOf(name) }.getOrNull()
            ?.takeUnless { it.isBackCameraOnly() }
            ?.let { cameraModeMutable.value = it }
    }
    ds.getString("camera_mic_muted")?.let { micMutedMutable.value = it.toBoolean() }
    ds.getString("camera_zoom_ratio")?.toFloatOrNull()?.let { zoomRatioMutable.value = it }
    ds.getString("camera_custom_zoom_stops")?.let { customZoomStopsMutable.value = CustomZoomStops.decode(it) }
    ds.getString("camera_mirror_front")?.let { mirrorFrontMutable.value = it.toBoolean() }
    ds.getString("camera_noise_reduction")?.let { noiseReductionEnabledMutable.value = it.toBoolean() }
    ds.getString("camera_edge_sharpening")?.let { edgeSharpeningEnabledMutable.value = it.toBoolean() }
}

/**
 * Resolves the single Motion Photo setting from stored values. The current
 * key wins; otherwise the retired toggle+length pair migrates: toggle off
 * -> [MotionPhotoDuration.OFF], toggle on (or absent) -> the stored length.
 * No stored value at all keeps the default (on at 3s), so fresh installs
 * and pre-setting users see no change. Malformed values fall back the same
 * way instead of crashing.
 */
internal fun migratedMotionPhotoDuration(
    stored: String?,
    legacyEnabled: String?,
    legacyDuration: String?,
): MotionPhotoDuration {
    if (stored != null) {
        return runCatching { MotionPhotoDuration.valueOf(stored) }
            .getOrDefault(MotionPhotoDuration.THREE)
    }
    if (legacyEnabled != null && !legacyEnabled.toBoolean()) return MotionPhotoDuration.OFF
    if (legacyDuration != null) {
        return runCatching { MotionPhotoDuration.valueOf(legacyDuration) }
            .getOrDefault(MotionPhotoDuration.THREE)
    }
    return MotionPhotoDuration.THREE
}

private fun CameraViewModel.loadMotionPhotoSetting() {
    val stored = ds.getString("camera_motion_photo")
    val legacyEnabled = ds.getString("camera_motion_photo_enabled")
    val legacyDuration = ds.getString("camera_motion_duration")
    motionPhotoDurationMutable.value =
        migratedMotionPhotoDuration(stored, legacyEnabled, legacyDuration)
    if (stored == null && (legacyEnabled != null || legacyDuration != null)) {
        // Persist the migrated value under the single key and retire the pair.
        val migrated = motionPhotoDurationMutable.value
        viewModelScope.launch {
            ds.setString("camera_motion_photo", migrated.name)
            ds.removeKeys(listOf("camera_motion_photo_enabled", "camera_motion_duration"))
        }
    }
}

fun CameraViewModel.setFlashMode(mode: FlashMode) {
    flashModeMutable.value = mode
    viewModelScope.launch { ds.setString("camera_flash", mode.name) }
}

/**
 * Toggle horizontal mirroring of the front-camera preview and saved photo/video (issue #632).
 * Takes effect on the next capture; the preview updates immediately via the UI layer.
 * Mid-recording the value persists but the bound session keeps the old MirrorMode
 * (bindTimeSettings) until the recording stops — it never rebinds under a take.
 */
fun CameraViewModel.setMirrorFront(enabled: Boolean) {
    mirrorFrontMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_mirror_front", enabled.toString()) }
}

/**
 * Noise-reduction toggle (issue #662). Takes effect live via the capture path and
 * persists for the next session.
 */
fun CameraViewModel.setNoiseReductionEnabled(enabled: Boolean) {
    noiseReductionEnabledMutable.value = enabled
    applyManualControls()
    viewModelScope.launch { ds.setString("camera_noise_reduction", enabled.toString()) }
}

/**
 * Edge-sharpening toggle (issue #662). Takes effect live via the capture path and
 * persists for the next session.
 */
fun CameraViewModel.setEdgeSharpeningEnabled(enabled: Boolean) {
    edgeSharpeningEnabledMutable.value = enabled
    applyManualControls()
    viewModelScope.launch { ds.setString("camera_edge_sharpening", enabled.toString()) }
}

fun CameraViewModel.toggleTorch() {
    torchEnabledMutable.value = !torchEnabledMutable.value
}

fun CameraViewModel.setTimerDuration(duration: TimerDuration) {
    timerDurationMutable.value = duration
    viewModelScope.launch { ds.setString("camera_timer", duration.name) }
}

fun CameraViewModel.setAspectRatio(ratio: AspectRatioOption) {
    aspectRatioMutable.value = ratio
    // The Camera2 still size/crop follows this flow at capture time.
    viewModelScope.launch { ds.setString("camera_aspect_ratio", ratio.name) }
}

/** Cycles the aspect ratio 4:3 → 3:2 → 16:9 → 1:1 → 4:3 (top-bar icon). */
fun CameraViewModel.cycleAspectRatio() {
    val order = listOf(
        AspectRatioOption.RATIO_4_3,
        AspectRatioOption.RATIO_3_2,
        AspectRatioOption.RATIO_16_9,
        AspectRatioOption.RATIO_1_1
    )
    val next = order[(order.indexOf(aspectRatioMutable.value) + 1) % order.size]
    setAspectRatio(next)
}

fun CameraViewModel.setLocationEnabled(enabled: Boolean) {
    locationEnabledMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_location", enabled.toString()) }
}

fun CameraViewModel.setPhotoFormat(format: PhotoFormat) {
    photoFormatMutable.value = format
    viewModelScope.launch { ds.setString("camera_photo_format", format.name) }
}

fun CameraViewModel.setAudioRecording(settings: AudioRecordingSettings) {
    audioRecordingMutable.value = settings
    viewModelScope.launch {
        ds.setString("camera_audio_codec", settings.codec.name)
        ds.setString("camera_audio_stereo", settings.stereo.toString())
    }
}

fun CameraViewModel.setVideoLookEnabled(enabled: Boolean) {
    videoLookEnabledMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_video_look_enabled", enabled.toString()) }
}

fun CameraViewModel.setVideoLook(look: VideoLook) {
    videoLookMutable.value = look
    viewModelScope.launch { ds.setString("camera_video_look", look.encode()) }
}

fun CameraViewModel.setLensEvOffsets(offsets: LensEvOffsets) {
    lensEvOffsetsMutable.value = offsets
    viewModelScope.launch { ds.setString("camera_lens_ev_offsets", offsets.encode()) }
}

fun CameraViewModel.setVideoCodec(codec: VideoCodec) {
    videoCodecMutable.value = codec
    viewModelScope.launch { ds.setString("camera_video_codec", codec.name) }
}

fun CameraViewModel.setDebugOverlayEnabled(enabled: Boolean) {
    debugOverlayMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_debug_overlay", enabled.toString()) }
}

fun CameraViewModel.setVideoFrameRate(fps: Int) {
    videoFrameRateMutable.value = fps
    viewModelScope.launch { ds.setString("camera_video_fps", fps.toString()) }
    clearOpenGateIfForbidden()
}

fun CameraViewModel.setCustomZoomStops(stops: List<Float>) {
    val normalized = CustomZoomStops.normalize(stops)
    customZoomStopsMutable.value = normalized
    updateZoomLevels(lastZoomMin, lastZoomMax)
    viewModelScope.launch { ds.setString("camera_custom_zoom_stops", CustomZoomStops.encode(normalized)) }
}

fun CameraViewModel.setConstantFps(enabled: Boolean) {
    constantFpsMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_constant_fps", enabled.toString()) }
    clearOpenGateIfForbidden()
}

fun CameraViewModel.setAwbLock(enabled: Boolean) {
    awbLockMutable.value = enabled
    viewModelScope.launch { ds.setString("camera_awb_lock", enabled.toString()) }
}

fun CameraViewModel.setConstantFpsStabilization(stabilization: ConstantFpsStabilization) {
    constantFpsStabilizationMutable.value = stabilization
    viewModelScope.launch { ds.setString("camera_constant_fps_stabilization", stabilization.name) }
}

fun CameraViewModel.setConstantFpsKeyMode(key: String, mode: VendorKeyMode) {
    val modes = constantFpsKeyModesMutable.value + (key to mode)
    constantFpsKeyModesMutable.value = modes
    viewModelScope.launch { ds.setString("camera_constant_fps_key_modes", ConstantFpsVendorKeys.encodeModes(modes)) }
}

fun CameraViewModel.setVideoResolution(tier: VideoQualityTier) {
    videoResolutionMutable.value = tier
    viewModelScope.launch { ds.setString("camera_video_resolution", tier.name) }
}

fun CameraViewModel.setSlomoQuality(tier: VideoQualityTier) {
    sloMoQualityMutable.value = tier
    viewModelScope.launch { ds.setString("camera_slomo_quality", tier.name) }
}

fun CameraViewModel.setSlomoFhdFps(fps: Int) {
    val clamped = if (fps == 120) 120 else 240
    sloMoFhdFpsMutable.value = clamped
    viewModelScope.launch { ds.setString("camera_slomo_fhd_fps", clamped.toString()) }
}

fun CameraViewModel.setTimelapseSpeed(speed: Int) {
    val clamped = if (speed in listOf(5, 10, 30, 60)) speed else 10
    timelapseSpeedMutable.value = clamped
    viewModelScope.launch { ds.setString("camera_timelapse_speed", clamped.toString()) }
}

private fun CameraViewModel.openGateForbidden(): Boolean =
    constantFpsMutable.value || videoFrameRateMutable.value == 60

internal fun CameraViewModel.clearOpenGateIfForbidden() {
    if (openGateForbidden() && openGateMutable.value) setOpenGate(false)
}

fun CameraViewModel.setOpenGate(enabled: Boolean) {
    if (enabled && openGateForbidden()) return
    val owner = com.vayunmathur.camera.platform.openGateOwnerMode(cameraModeMutable.value)
    openGateByModeMutable.value = openGateByModeMutable.value + (owner to enabled)
    openGateMutable.value = enabled
    viewModelScope.launch { ds.setString(openGateKey(owner), enabled.toString()) }
}

private fun openGateKey(mode: CameraMode) = "camera_open_gate_${mode.name}"

/** [mbps] null restores Auto for [tier]. */
fun CameraViewModel.setManualVideoBitrate(tier: VideoQualityTier, mbps: Int?) {
    val key = manualBitrateKey(tier)
    manualVideoBitrateMutable.value = manualVideoBitrateMutable.value.toMutableMap().apply {
        if (mbps == null) remove(tier) else put(tier, mbps)
    }
    viewModelScope.launch {
        if (mbps == null) ds.removeKeys(listOf(key)) else ds.setString(key, mbps.toString())
    }
}

private fun manualBitrateKey(tier: VideoQualityTier) = "camera_video_bitrate_${tier.name}"

/**
 * The single Motion Photo setting (issue #712): [MotionPhotoDuration.OFF]
 * or a clip length, persisted under one key. Off takes plain stills always:
 * no capture diversion and no ring-buffer accumulation, whatever the
 * ratio/format. Switching to Off drops any frames buffered while it was on
 * so a later re-enable cannot attach a clip from before the off period.
 * A length applies to the next capture's ring buffer.
 */
fun CameraViewModel.setMotionPhotoDuration(duration: MotionPhotoDuration) {
    motionPhotoDurationMutable.value = duration
    if (!duration.isEnabled) clearMotionFrames()
    viewModelScope.launch { ds.setString("camera_motion_photo", duration.name) }
}

fun CameraViewModel.setAudioInputDevice(selection: AudioInputDeviceSelection) {
    audioInputDeviceMutable.value = selection
    viewModelScope.launch { ds.setString("camera_audio_input_device", selection.encode()) }
}

fun CameraViewModel.toggleGrid() {
    gridEnabledMutable.value = !gridEnabledMutable.value
    viewModelScope.launch { ds.setString("camera_grid", gridEnabledMutable.value.toString()) }
}

fun CameraViewModel.toggleLevel() {
    levelEnabledMutable.value = !levelEnabledMutable.value
    if (levelEnabledMutable.value) registerLevelSensor() else unregisterLevelSensor()
    viewModelScope.launch { ds.setString("camera_level", levelEnabledMutable.value.toString()) }
}

/** Maps the 0..1 blur-strength UI value to the bokeh shader's blurScale multiplier. */
fun CameraViewModel.setBlurStrength(value: Float) {
    blurStrengthMutable.value = value.coerceIn(0f, 1f)
}

fun CameraViewModel.setExposureCompensation(value: Float) {
    exposureCompensationMutable.value = value
}

fun CameraViewModel.setWarmth(value: Float) {
    warmthMutable.value = value
}

fun CameraViewModel.setShadows(value: Float) {
    shadowsMutable.value = value
}

internal fun CameraViewModel.setLastCaptureUri(uri: Uri?) {
    lastCaptureUriMutable.value = uri
    viewModelScope.launch { ds.setString("camera_last_capture", uri?.toString() ?: "") }
}

@android.annotation.SuppressLint("MissingPermission")
fun CameraViewModel.updateLocation() {
    if (!locationEnabledMutable.value) return
    try {
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lastLocation = lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
    } catch (e: SecurityException) {
        Log.status("CameraViewModel", "Failed to read last known location", e)
    }
}
