package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.ManualVideoBitrate
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.library.ui.CompactTouchTargets
import com.vayunmathur.library.ui.FilterChip
import com.vayunmathur.library.ui.MaterialTheme
import com.vayunmathur.library.ui.Slider
import com.vayunmathur.library.ui.Text
import kotlin.math.roundToInt

/**
 * Frame rate, resolution, manual bitrate, stabilization and the Constant FPS switch. Slider stop 0
 * is Auto; each resolution keeps its own manual value. Stabilization applies to every video
 * request; Constant FPS only adds the stock camera's frame-rate request keys.
 */
@Composable
fun CameraVideoSettings(
    videoResolution: VideoQualityTier,
    manualBitrateMbps: Map<VideoQualityTier, Int>,
    onVideoResolutionChange: (VideoQualityTier) -> Unit,
    onManualBitrateChange: (VideoQualityTier, Int?) -> Unit,
    openGate: Boolean = false,
    onOpenGateChange: (Boolean) -> Unit = {},
    videoFrameRate: Int,
    onVideoFrameRateChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    constantFps: Boolean = false,
    onConstantFpsChange: (Boolean) -> Unit = {},
    awbLock: Boolean = false,
    onAwbLockChange: (Boolean) -> Unit = {},
    constantFpsStabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
    onConstantFpsStabilizationChange: (ConstantFpsStabilization) -> Unit = {},
) {
    Column(modifier = modifier) {
        // One line: the frame-rate chips on the left, the resolution ones on the right
        // (both settings have only two options, so the row had spare space).
        Column {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 11.dp, bottom = 2.dp)
                    .semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.settings_video_frame_rate),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    " · ",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.settings_video_resolution),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            CompactTouchTargets(size = 40.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(60, 30).forEach { fps ->
                        FilterChip(
                            selected = fps == videoFrameRate,
                            onClick = { onVideoFrameRateChange(fps) },
                            shape = SettingsChipShape,
                            label = { Text(stringResource(R.string.video_frame_rate_fps, fps)) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    listOf(VideoQualityTier.UHD, VideoQualityTier.FHD).forEach { tier ->
                        FilterChip(
                            selected = tier == videoResolution,
                            onClick = { onVideoResolutionChange(tier) },
                            shape = SettingsChipShape,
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
        }
        val openGateEnabled = !constantFps && videoFrameRate != 60
        SettingsToggleRow(
            title = stringResource(R.string.settings_open_gate_ratio),
            description = stringResource(R.string.settings_open_gate_ratio_description),
            checked = openGate && openGateEnabled,
            onCheckedChange = onOpenGateChange,
            enabled = openGateEnabled,
        )
        SettingsItem(title = stringResource(R.string.settings_video_bitrate)) {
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
        SettingsItem(title = stringResource(R.string.settings_constant_fps_stabilization)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ConstantFpsStabilization.entries.forEach { option ->
                    FilterChip(
                        selected = option == constantFpsStabilization,
                        onClick = { onConstantFpsStabilizationChange(option) },
                        shape = SettingsChipShape,
                        label = {
                            Text(
                                stringResource(
                                    when (option) {
                                        ConstantFpsStabilization.NO_OIS -> R.string.constant_fps_stabilization_none
                                        ConstantFpsStabilization.OFF -> R.string.constant_fps_stabilization_off
                                        ConstantFpsStabilization.EIS -> R.string.constant_fps_stabilization_eis
                                        ConstantFpsStabilization.EIS_PLUS ->
                                            R.string.constant_fps_stabilization_eis_plus
                                    }
                                )
                            )
                        },
                    )
                }
            }
        }
        SettingsToggleRow(
            title = stringResource(R.string.settings_constant_fps),
            description = stringResource(R.string.settings_constant_fps_description),
            checked = constantFps,
            onCheckedChange = onConstantFpsChange,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_awb_lock),
            description = stringResource(R.string.settings_awb_lock_description),
            checked = awbLock,
            onCheckedChange = onAwbLockChange,
        )
    }
}
