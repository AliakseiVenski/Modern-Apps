package com.vayunmathur.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.camera.platform.MotionPhotoDuration
import com.vayunmathur.camera.platform.PhotoFormat
import com.vayunmathur.library.ui.SettingsDivider

/** The "Photo" group: still format, post-processing and Motion Photo. */
@Composable
internal fun CameraPhotoGroup(
    photoFormat: PhotoFormat,
    onPhotoFormatChange: (PhotoFormat) -> Unit,
    noiseReductionEnabled: Boolean,
    onNoiseReductionChange: (Boolean) -> Unit,
    edgeSharpeningEnabled: Boolean,
    onEdgeSharpeningChange: (Boolean) -> Unit,
    motionPhotoDuration: MotionPhotoDuration,
    onMotionDurationChange: (MotionPhotoDuration) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.mode_photo)) {
        CameraPhotoFormatSettings(
            photoFormat = photoFormat,
            onPhotoFormatChange = onPhotoFormatChange,
        )
        SettingsDivider()
        CameraPostProcessingSettings(
            noiseReductionEnabled = noiseReductionEnabled,
            edgeSharpeningEnabled = edgeSharpeningEnabled,
            motionPhotoDuration = motionPhotoDuration,
            onNoiseReductionChange = onNoiseReductionChange,
            onEdgeSharpeningChange = onEdgeSharpeningChange,
            onMotionDurationChange = onMotionDurationChange,
        )
    }
}
