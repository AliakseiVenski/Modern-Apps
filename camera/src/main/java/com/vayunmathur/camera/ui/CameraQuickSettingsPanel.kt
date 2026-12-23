package com.vayunmathur.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.camera2.ConstantFpsStabilization
import com.vayunmathur.library.ui.Switch
import com.vayunmathur.library.ui.Text

@Composable
internal fun CameraQuickSettingsPanel(
    videoFrameRate: Int,
    onVideoFrameRateChange: (Int) -> Unit,
    videoResolution: VideoQualityTier,
    onVideoResolutionChange: (VideoQualityTier) -> Unit,
    constantFpsStabilization: ConstantFpsStabilization,
    onConstantFpsStabilizationChange: (ConstantFpsStabilization) -> Unit,
    constantFps: Boolean,
    onConstantFpsChange: (Boolean) -> Unit,
    awbLock: Boolean,
    onAwbLockChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelColor = Color(0x99FFFFFF)
    Column(
        modifier = modifier
            .widthIn(max = 300.dp)
            .width(IntrinsicSize.Max)
            .background(Color(0xFF101010), RoundedCornerShape(20.dp))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(20.dp))
            .padding(horizontal = 17.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Line 1: Frame rate + Resolution
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_frame_rate),
                    fontSize = 11.sp,
                    color = labelColor,
                )
                QuickPill(
                    options = listOf(60, 30),
                    selected = videoFrameRate,
                    label = { fps -> fps.toString() },
                    onSelect = onVideoFrameRateChange,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_resolution),
                    fontSize = 11.sp,
                    color = labelColor,
                )
                QuickPill(
                    options = listOf(VideoQualityTier.UHD, VideoQualityTier.FHD),
                    selected = videoResolution,
                    label = { tier ->
                        stringResource(
                            if (tier == VideoQualityTier.UHD) R.string.video_resolution_uhd
                            else R.string.video_resolution_fhd
                        )
                    },
                    onSelect = onVideoResolutionChange,
                )
            }
        }

        // Line 2: Stabilization
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.settings_constant_fps_stabilization),
                fontSize = 11.sp,
                color = labelColor,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                QuickPill(
                    options = ConstantFpsStabilization.entries,
                    selected = constantFpsStabilization,
                    equalOptionWidth = true,
                    label = { option ->
                        stringResource(
                            when (option) {
                                ConstantFpsStabilization.NO_OIS -> R.string.constant_fps_stabilization_none
                                ConstantFpsStabilization.OFF -> R.string.constant_fps_stabilization_off
                                ConstantFpsStabilization.EIS -> R.string.constant_fps_stabilization_eis
                                ConstantFpsStabilization.EIS_PLUS ->
                                    R.string.constant_fps_stabilization_eis_plus
                            }
                        )
                    },
                    onSelect = onConstantFpsStabilizationChange,
                )
            }
        }

        // Line 3: Constant FPS (simplified, no description)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_constant_fps),
                fontSize = 11.sp,
                color = labelColor,
            )
            Switch(
                checked = constantFps,
                onCheckedChange = onConstantFpsChange,
            )
        }

        // Line 4: AWB lock (simplified, no description)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_awb_lock),
                fontSize = 11.sp,
                color = labelColor,
            )
            Switch(
                checked = awbLock,
                onCheckedChange = onAwbLockChange,
            )
        }
    }
}

@Composable
internal fun <T> QuickPill(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    equalOptionWidth: Boolean = false,
    enabled: Boolean = true,
) {
    val labels = options.map { it to label(it) }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val measuredStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium))
    val optionWidth = if (equalOptionWidth) {
        val widest = labels.maxOf { (_, text) ->
            with(density) { textMeasurer.measure(text, measuredStyle).size.width.toDp() } + 16.dp
        }
        maxOf(widest, 38.dp)
    } else {
        null
    }
    Row(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .border(0.75.dp, Color(0xFF707070), CircleShape)
            .padding(2.dp),
    ) {
        labels.forEach { (option, text) ->
            val isSelected = option == selected
            Box(
                modifier = (if (optionWidth != null) Modifier.width(optionWidth) else Modifier.widthIn(min = 38.dp))
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                        else Color.Transparent,
                        CircleShape,
                    )
                    .clickable(enabled = enabled) { onSelect(option) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

