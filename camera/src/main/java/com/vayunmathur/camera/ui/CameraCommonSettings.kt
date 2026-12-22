package com.vayunmathur.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.camera.data.SaveTarget
import com.vayunmathur.camera.domain.LensEvOffsets

/** The "Common" group: where files are saved plus the options that apply to every mode. */
@Composable
internal fun CameraCommonSettings(
    saveTarget: SaveTarget,
    onChooseFolder: () -> Unit,
    onResetSaveLocation: () -> Unit,
    mirrorFront: Boolean,
    onMirrorFrontChange: (Boolean) -> Unit,
    locationEnabled: Boolean,
    onLocationEnabledChange: (Boolean) -> Unit,
    customZoomStops: List<Float>,
    onCustomZoomStopsChange: (List<Float>) -> Unit,
    lensEvOffsets: LensEvOffsets,
    onLensEvOffsetsChange: (LensEvOffsets) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.settings_group_common)) {
        SaveLocationSection(
            saveTarget = saveTarget,
            onChooseFolder = onChooseFolder,
            onReset = onResetSaveLocation,
        )
        CameraZoomLevelSettings(stops = customZoomStops, onStopsChange = onCustomZoomStopsChange)
        CameraLensExposureSettings(offsets = lensEvOffsets, onOffsetsChange = onLensEvOffsetsChange)
        SettingsToggleRow(
            title = stringResource(R.string.settings_mirror_front),
            description = stringResource(R.string.settings_mirror_front_description),
            checked = mirrorFront,
            onCheckedChange = onMirrorFrontChange,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_location),
            description = stringResource(R.string.settings_location_description),
            checked = locationEnabled,
            onCheckedChange = onLocationEnabledChange,
        )
    }
}
