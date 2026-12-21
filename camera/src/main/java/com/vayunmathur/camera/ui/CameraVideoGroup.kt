package com.vayunmathur.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.AudioRecordingSettings
import com.vayunmathur.camera.platform.VideoCodec
import com.vayunmathur.camera.platform.camera2.AudioInputDeviceOption
import com.vayunmathur.camera.platform.camera2.AudioInputDeviceSelection
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization

/** The "Video" group: capture quality, stabilization, Constant FPS, then the video and audio encoders. */
@Composable
internal fun CameraVideoGroup(
    videoResolution: VideoQualityTier,
    manualVideoBitrate: Map<VideoQualityTier, Int>,
    onVideoResolutionChange: (VideoQualityTier) -> Unit,
    onManualVideoBitrateChange: (VideoQualityTier, Int?) -> Unit,
    openGate: Boolean,
    onOpenGateChange: (Boolean) -> Unit,
    videoFrameRate: Int,
    onVideoFrameRateChange: (Int) -> Unit,
    constantFps: Boolean,
    onConstantFpsChange: (Boolean) -> Unit,
    awbLock: Boolean,
    onAwbLockChange: (Boolean) -> Unit,
    stabilization: ConstantFpsStabilization,
    onStabilizationChange: (ConstantFpsStabilization) -> Unit,
    videoCodec: VideoCodec,
    onVideoCodecChange: (VideoCodec) -> Unit,
    audioInputDevice: AudioInputDeviceSelection,
    audioInputDeviceOptions: List<AudioInputDeviceOption>,
    onAudioInputDeviceChange: (AudioInputDeviceSelection) -> Unit,
    audio: AudioRecordingSettings,
    onAudioChange: (AudioRecordingSettings) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.mode_video)) {
        CameraVideoSettings(
            videoResolution = videoResolution,
            manualBitrateMbps = manualVideoBitrate,
            onVideoResolutionChange = onVideoResolutionChange,
            onManualBitrateChange = onManualVideoBitrateChange,
            openGate = openGate,
            onOpenGateChange = onOpenGateChange,
            videoFrameRate = videoFrameRate,
            onVideoFrameRateChange = onVideoFrameRateChange,
            constantFps = constantFps,
            onConstantFpsChange = onConstantFpsChange,
            awbLock = awbLock,
            onAwbLockChange = onAwbLockChange,
            constantFpsStabilization = stabilization,
            onConstantFpsStabilizationChange = onStabilizationChange,
        )
        CameraCodecSettings(
            videoCodec = videoCodec,
            audioInputDevice = audioInputDevice,
            audioInputDeviceOptions = audioInputDeviceOptions,
            onVideoCodecChange = onVideoCodecChange,
            onAudioInputDeviceChange = onAudioInputDeviceChange,
            audio = audio,
            onAudioChange = onAudioChange,
        )
    }
}
