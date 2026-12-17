package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.ManualVideoBitrate
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.library.ui.FilterChip
import com.vayunmathur.library.ui.SettingsSection
import com.vayunmathur.library.ui.SettingsSwitchRow
import com.vayunmathur.library.ui.Slider
import com.vayunmathur.library.ui.Text
import kotlin.math.roundToInt

/**
 * Resolution chips and the manual bitrate slider for the selected resolution.
 * Slider stop 0 is Auto; each resolution keeps its own manual value.
 */
@Composable
fun CameraVideoSettings(
    videoResolution: VideoQualityTier,
    manualBitrateMbps: Map<VideoQualityTier, Int>,
    onVideoResolutionChange: (VideoQualityTier) -> Unit,
    onManualBitrateChange: (VideoQualityTier, Int?) -> Unit,
    videoFrameRate: Int,
    onVideoFrameRateChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    constantFps: Boolean = false,
    onConstantFpsChange: (Boolean) -> Unit = {},
    constantFpsStabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
    onConstantFpsStabilizationChange: (ConstantFpsStabilization) -> Unit = {},
) {
    Column(modifier = modifier) {
        SettingsSection(title = stringResource(R.string.settings_video_frame_rate)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(60, 30).forEach { fps ->
                    FilterChip(
                        selected = fps == videoFrameRate,
                        onClick = { onVideoFrameRateChange(fps) },
                        label = { Text(stringResource(R.string.video_frame_rate_fps, fps)) },
                    )
                }
            }
        }

        SettingsSection(title = stringResource(R.string.settings_constant_fps)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_constant_fps_description),
                checked = constantFps,
                onCheckedChange = onConstantFpsChange,
            )
            if (constantFps) {
                Text(
                    stringResource(R.string.settings_constant_fps_stabilization),
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConstantFpsStabilization.entries.forEach { option ->
                        FilterChip(
                            selected = option == constantFpsStabilization,
                            onClick = { onConstantFpsStabilizationChange(option) },
                            label = {
                                Text(
                                    stringResource(
                                        when (option) {
                                            ConstantFpsStabilization.NO_OIS -> R.string.constant_fps_stabilization_none
                                            ConstantFpsStabilization.OFF -> R.string.constant_fps_stabilization_off
                                            ConstantFpsStabilization.SMART_EIS ->
                                                R.string.constant_fps_stabilization_smart
                                            ConstantFpsStabilization.EIS -> R.string.constant_fps_stabilization_eis
                                        }
                                    )
                                )
                            },
                        )
                    }
                }
            }
        }

        SettingsSection(title = stringResource(R.string.settings_video_resolution)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(VideoQualityTier.UHD, VideoQualityTier.FHD).forEach { tier ->
                    FilterChip(
                        selected = tier == videoResolution,
                        onClick = { onVideoResolutionChange(tier) },
                        label = {
                            Text(
                                stringResource(
                                    if (tier == VideoQualityTier.UHD) R.string.video_resolution_uhd
                                    else R.string.video_resolution_fhd
                                )
                            )
                        },
                    )
                }
            }
        }

        SettingsSection(title = stringResource(R.string.settings_video_bitrate)) {
            val stops = ManualVideoBitrate.stopCount(videoResolution)
            val stop = ManualVideoBitrate.stopFor(videoResolution, manualBitrateMbps[videoResolution])
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Slider(
                    value = stop.toFloat(),
                    onValueChange = {
                        onManualBitrateChange(
                            videoResolution,
                            ManualVideoBitrate.mbpsAt(videoResolution, it.roundToInt()),
                        )
                    },
                    valueRange = 0f..(stops - 1).toFloat(),
                    steps = stops - 2,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = ManualVideoBitrate.mbpsAt(videoResolution, stop)
                        ?.let { stringResource(R.string.video_bitrate_mbps, it) }
                        ?: stringResource(R.string.auto),
                    modifier = Modifier.padding(start = 12.dp).widthIn(min = 72.dp),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
        }
    }
}
