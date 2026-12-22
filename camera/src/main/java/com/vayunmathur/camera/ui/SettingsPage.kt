package com.vayunmathur.camera.ui

import android.Manifest
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import com.vayunmathur.library.ui.AppScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.platform.CameraViewModel
import com.vayunmathur.camera.platform.MotionPhotoDuration
import com.vayunmathur.camera.platform.PhotoFormat
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.data.setAudioRecording
import com.vayunmathur.camera.data.setCustomZoomStops
import com.vayunmathur.camera.platform.AudioRecordingSettings
import com.vayunmathur.camera.platform.VideoCodec
import com.vayunmathur.camera.platform.camera2.AudioInputDeviceOption
import com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection
import com.vayunmathur.camera.data.SaveTarget
import com.vayunmathur.camera.data.clearSaveTreeUri
import com.vayunmathur.camera.data.setAudioInputDevice
import com.vayunmathur.camera.data.setEdgeSharpeningEnabled
import com.vayunmathur.camera.data.setLocationEnabled
import com.vayunmathur.camera.data.setMirrorFront
import com.vayunmathur.camera.data.setMotionPhotoDuration
import com.vayunmathur.camera.data.setNoiseReductionEnabled
import com.vayunmathur.camera.data.setPhotoFormat
import com.vayunmathur.camera.data.setVideoCodec
import com.vayunmathur.camera.data.setAwbLock
import com.vayunmathur.camera.data.setConstantFps
import com.vayunmathur.camera.data.setConstantFpsKeyMode
import com.vayunmathur.camera.data.setConstantFpsStabilization
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.camera.platform.camera2.VendorKeyMode
import com.vayunmathur.camera.data.setDebugOverlayEnabled
import com.vayunmathur.camera.data.setVideoFrameRate
import com.vayunmathur.camera.data.setVideoResolution
import com.vayunmathur.camera.data.setManualVideoBitrate
import com.vayunmathur.camera.data.setOpenGate
import com.vayunmathur.camera.data.setLensEvOffsets
import com.vayunmathur.camera.data.setVideoLook
import com.vayunmathur.camera.data.setVideoLookEnabled
import com.vayunmathur.camera.domain.LensEvOffsets
import com.vayunmathur.camera.domain.VideoLook
import com.vayunmathur.camera.data.updateLocation
import com.vayunmathur.library.ui.DesktopMaxWidthContainer
import com.vayunmathur.library.ui.rememberMessenger
import com.vayunmathur.library.ui.rememberPermissionRequest
import com.vayunmathur.library.util.NavBackStack
import com.vayunmathur.library.util.NavKey

@Composable
fun <T : NavKey> SettingsPage(backStack: NavBackStack<T>, viewModel: CameraViewModel) {
    val locationEnabled by viewModel.locationEnabled.collectAsState()
    val videoCodec by viewModel.videoCodec.collectAsState()
    val audio by viewModel.audioRecording.collectAsState()
    val videoResolution by viewModel.videoResolution.collectAsState()
    val openGate by viewModel.openGate.collectAsState()
    val videoFrameRate by viewModel.videoFrameRate.collectAsState()
    val debugOverlayEnabled by viewModel.debugOverlayEnabled.collectAsState()
    val constantFps by viewModel.constantFps.collectAsState()
    val awbLock by viewModel.awbLock.collectAsState()
    val constantFpsStabilization by viewModel.constantFpsStabilization.collectAsState()
    val vendorKeyModes by viewModel.constantFpsKeyModes.collectAsState()
    val manualVideoBitrate by viewModel.manualVideoBitrate.collectAsState()
    val photoFormat by viewModel.photoFormat.collectAsState()
    val audioInputDevice by viewModel.audioInputDevice.collectAsState()
    val mirrorFront by viewModel.mirrorFront.collectAsState()
    val noiseReductionEnabled by viewModel.noiseReductionEnabled.collectAsState()
    val edgeSharpeningEnabled by viewModel.edgeSharpeningEnabled.collectAsState()
    val motionPhotoDuration by viewModel.motionPhotoDuration.collectAsState()
    val saveTarget by viewModel.saveTarget.collectAsState()
    val customZoomStops by viewModel.customZoomStops.collectAsState()
    val videoLookEnabled by viewModel.videoLookEnabled.collectAsState()
    val videoLook by viewModel.videoLook.collectAsState()
    val lensEvOffsets by viewModel.lensEvOffsets.collectAsState()
    val context = LocalContext.current
    val audioDeviceOptions = rememberAudioDeviceOptions(context)
    // Effective picker selection: a disconnected chosen device selects no row.
    val effectiveAudioDevice = remember(audioDeviceOptions, audioInputDevice) {
        com.vayunmathur.camera.platform.camera2.AudioInputDevicePolicy.resolve(
            audioInputDevice,
            com.vayunmathur.camera.platform.camera2.AudioInputDevices.enumerate(context),
        )
    }
    val messenger = rememberMessenger()
    // Bind-time settings (codec/audio/mirror) changed mid-recording are persisted
    // by their setters but deferred by the ViewModel until the recording stops;
    // say so instead of letting the user believe the take switched — or died.
    val deferredNote = stringResource(R.string.setting_applies_after_recording)
    val noteIfDeferred: () -> Unit = {
        if (viewModel.isRecording.value) messenger.show(deferredNote)
    }

    val requestLocation = rememberPermissionRequest(
        Manifest.permission.ACCESS_FINE_LOCATION
    ) { granted ->
        viewModel.setLocationEnabled(granted)
        if (granted) viewModel.updateLocation()
    }

    // Publish the foreground route so MainActivity's hardware shutter only fires on camera.
    // onDispose restores "camera" (not null): popping Settings always returns to Camera, and
    // CameraScreen's entry effect won't re-run if NavDisplay kept it composed underneath.
    androidx.compose.runtime.DisposableEffect(Unit) {
        viewModel.foregroundRoute = "settings"
        onDispose { viewModel.foregroundRoute = "camera" }
    }

    val chooseFolder = rememberSaveFolderPicker(viewModel)

    AppScaffold(
        title = stringResource(R.string.settings),
        backStack = backStack,
        containerColor = SettingsBackground,
        topBarColor = SettingsBackground,
    ) { padding ->
        // Cap the form at a readable measure when the detail pane is wide
        // (large tablet beside the viewfinder); narrower panes pass through.
        DesktopMaxWidthContainer(modifier = Modifier.padding(padding)) {
            CameraSettingsContent(
                saveTarget = saveTarget,
                videoCodec = videoCodec,
                videoResolution = videoResolution,
                manualVideoBitrate = manualVideoBitrate,
                onVideoResolutionChange = { viewModel.setVideoResolution(it) },
                onManualVideoBitrateChange = { tier, mbps -> viewModel.setManualVideoBitrate(tier, mbps) },
                openGate = openGate,
                onOpenGateChange = { viewModel.setOpenGate(it) },
                videoFrameRate = videoFrameRate,
                onVideoFrameRateChange = { viewModel.setVideoFrameRate(it) },
                constantFps = constantFps,
                onConstantFpsChange = { viewModel.setConstantFps(it) },
                awbLock = awbLock,
                onAwbLockChange = { viewModel.setAwbLock(it) },
                constantFpsStabilization = constantFpsStabilization,
                onConstantFpsStabilizationChange = { viewModel.setConstantFpsStabilization(it) },
                vendorKeyModes = vendorKeyModes,
                onVendorKeyModeChange = { key, mode -> viewModel.setConstantFpsKeyMode(key, mode) },
                debugOverlayEnabled = debugOverlayEnabled,
                onDebugOverlayChange = { viewModel.setDebugOverlayEnabled(it) },
                audioInputDevice = effectiveAudioDevice,
                audioInputDeviceOptions = audioDeviceOptions,
                mirrorFront = mirrorFront,
                photoFormat = photoFormat,
                noiseReductionEnabled = noiseReductionEnabled,
                edgeSharpeningEnabled = edgeSharpeningEnabled,
                motionPhotoDuration = motionPhotoDuration,
                locationEnabled = locationEnabled,
                onChooseFolder = chooseFolder,
                onResetSaveLocation = { viewModel.clearSaveTreeUri() },
                customZoomStops = customZoomStops,
                onCustomZoomStopsChange = { viewModel.setCustomZoomStops(it) },
                videoLookEnabled = videoLookEnabled,
                onVideoLookEnabledChange = { viewModel.setVideoLookEnabled(it) },
                videoLook = videoLook,
                onVideoLookChange = { viewModel.setVideoLook(it) },
                lensEvOffsets = lensEvOffsets,
                onLensEvOffsetsChange = { viewModel.setLensEvOffsets(it) },
                onVideoCodecChange = { viewModel.setVideoCodec(it); noteIfDeferred() },
                audio = audio,
                onAudioChange = { viewModel.setAudioRecording(it) },
                onAudioInputDeviceChange = { viewModel.setAudioInputDevice(it); noteIfDeferred() },
                onMirrorFrontChange = { viewModel.setMirrorFront(it); noteIfDeferred() },
                onPhotoFormatChange = { viewModel.setPhotoFormat(it); noteIfDeferred() },
                onNoiseReductionChange = { viewModel.setNoiseReductionEnabled(it) },
                onEdgeSharpeningChange = { viewModel.setEdgeSharpeningEnabled(it) },
                onMotionDurationChange = { viewModel.setMotionPhotoDuration(it) },
                onLocationEnabledChange = { enabled ->
                    if (enabled) {
                        requestLocation()
                    } else {
                        viewModel.setLocationEnabled(false)
                    }
                },
            )
        }
    }
}

/**
 * The settings form itself, stateless: every value is passed in and every
 * change is reported through a callback, so the screen renders identically
 * from the ViewModel (in [SettingsPage]) or from literal fixtures (the
 * `src/screenshotTest` capture for `Route.Settings`). All side-effectful
 * plumbing — the location-permission request, the folder picker, the
 * audio-device callback, the deferred-recording note and the foreground
 * route — stays in [SettingsPage]; this composable only lays out the rows.
 */
@Composable
internal fun CameraSettingsContent(
    saveTarget: SaveTarget,
    videoCodec: VideoCodec,
    audioInputDevice: AudioInputDeviceSelection,
    audioInputDeviceOptions: List<AudioInputDeviceOption>,
    mirrorFront: Boolean,
    photoFormat: PhotoFormat,
    noiseReductionEnabled: Boolean,
    edgeSharpeningEnabled: Boolean,
    motionPhotoDuration: MotionPhotoDuration,
    locationEnabled: Boolean,
    onChooseFolder: () -> Unit,
    onResetSaveLocation: () -> Unit,
    onVideoCodecChange: (VideoCodec) -> Unit,
    audio: AudioRecordingSettings = AudioRecordingSettings(),
    onAudioChange: (AudioRecordingSettings) -> Unit = {},
    videoResolution: VideoQualityTier = VideoQualityTier.UHD,
    manualVideoBitrate: Map<VideoQualityTier, Int> = emptyMap(),
    onVideoResolutionChange: (VideoQualityTier) -> Unit = {},
    onManualVideoBitrateChange: (VideoQualityTier, Int?) -> Unit = { _, _ -> },
    openGate: Boolean = false,
    onOpenGateChange: (Boolean) -> Unit = {},
    videoFrameRate: Int = 30,
    onVideoFrameRateChange: (Int) -> Unit = {},
    constantFps: Boolean = false,
    onConstantFpsChange: (Boolean) -> Unit = {},
    awbLock: Boolean = false,
    onAwbLockChange: (Boolean) -> Unit = {},
    constantFpsStabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
    onConstantFpsStabilizationChange: (ConstantFpsStabilization) -> Unit = {},
    vendorKeyModes: Map<String, VendorKeyMode> = emptyMap(),
    onVendorKeyModeChange: (String, VendorKeyMode) -> Unit = { _, _ -> },
    debugOverlayEnabled: Boolean = false,
    onDebugOverlayChange: (Boolean) -> Unit = {},
    onAudioInputDeviceChange: (AudioInputDeviceSelection) -> Unit,
    onMirrorFrontChange: (Boolean) -> Unit,
    onPhotoFormatChange: (PhotoFormat) -> Unit,
    onNoiseReductionChange: (Boolean) -> Unit,
    onEdgeSharpeningChange: (Boolean) -> Unit,
    onMotionDurationChange: (MotionPhotoDuration) -> Unit,
    onLocationEnabledChange: (Boolean) -> Unit,
    customZoomStops: List<Float> = emptyList(),
    onCustomZoomStopsChange: (List<Float>) -> Unit = {},
    videoLookEnabled: Boolean = false,
    onVideoLookEnabledChange: (Boolean) -> Unit = {},
    videoLook: VideoLook = VideoLook.NONE,
    onVideoLookChange: (VideoLook) -> Unit = {},
    lensEvOffsets: LensEvOffsets = LensEvOffsets.NONE,
    onLensEvOffsetsChange: (LensEvOffsets) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        CameraVideoGroup(
            videoResolution = videoResolution,
            manualVideoBitrate = manualVideoBitrate,
            onVideoResolutionChange = onVideoResolutionChange,
            onManualVideoBitrateChange = onManualVideoBitrateChange,
            openGate = openGate,
            onOpenGateChange = onOpenGateChange,
            videoFrameRate = videoFrameRate,
            onVideoFrameRateChange = onVideoFrameRateChange,
            constantFps = constantFps,
            onConstantFpsChange = onConstantFpsChange,
            awbLock = awbLock,
            onAwbLockChange = onAwbLockChange,
            stabilization = constantFpsStabilization,
            onStabilizationChange = onConstantFpsStabilizationChange,
            videoCodec = videoCodec,
            onVideoCodecChange = onVideoCodecChange,
            audioInputDevice = audioInputDevice,
            audioInputDeviceOptions = audioInputDeviceOptions,
            onAudioInputDeviceChange = onAudioInputDeviceChange,
            audio = audio,
            onAudioChange = onAudioChange,
        )
        CameraVideoLookGroup(
            enabled = videoLookEnabled,
            onEnabledChange = onVideoLookEnabledChange,
            look = videoLook,
            onLookChange = onVideoLookChange,
        )
        CameraPhotoGroup(
            photoFormat = photoFormat,
            onPhotoFormatChange = onPhotoFormatChange,
            noiseReductionEnabled = noiseReductionEnabled,
            onNoiseReductionChange = onNoiseReductionChange,
            edgeSharpeningEnabled = edgeSharpeningEnabled,
            onEdgeSharpeningChange = onEdgeSharpeningChange,
            motionPhotoDuration = motionPhotoDuration,
            onMotionDurationChange = onMotionDurationChange,
        )
        CameraCommonSettings(
            saveTarget = saveTarget,
            onChooseFolder = onChooseFolder,
            onResetSaveLocation = onResetSaveLocation,
            mirrorFront = mirrorFront,
            onMirrorFrontChange = onMirrorFrontChange,
            locationEnabled = locationEnabled,
            onLocationEnabledChange = onLocationEnabledChange,
            customZoomStops = customZoomStops,
            onCustomZoomStopsChange = onCustomZoomStopsChange,
            lensEvOffsets = lensEvOffsets,
            onLensEvOffsetsChange = onLensEvOffsetsChange,
        )
        CameraSystemGroup(
            debugOverlayEnabled = debugOverlayEnabled,
            onDebugOverlayChange = onDebugOverlayChange,
            vendorKeyModes = vendorKeyModes,
            onVendorKeyModeChange = onVendorKeyModeChange,
        )
    }
}
