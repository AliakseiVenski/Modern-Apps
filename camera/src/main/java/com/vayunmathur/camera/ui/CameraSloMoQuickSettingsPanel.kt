package com.vayunmathur.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.library.ui.Text

/**
 * Slo-Mo quick settings: resolution plus the 120/240 fps switch. 4K is fixed
 * at 120 fps (the fps pill is disabled while 4K is selected); FHD lets the
 * user pick 120 or 240 and keeps that choice for the next FHD visit.
 */
@Composable
internal fun SloMoQuickSettingsPanel(
    resolution: VideoQualityTier,
    fps: Int,
    onResolutionChange: (VideoQualityTier) -> Unit,
    onFpsChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fpsEnabled = resolution == VideoQualityTier.FHD
    Column(
        modifier = modifier
            .widthIn(max = 300.dp)
            .width(IntrinsicSize.Max)
            .background(Color(0xFF101010), RoundedCornerShape(20.dp))
            // The label's line leading makes the top gap read wider than
            // plain padding; the extra bottom padding balances the four
            // inner gaps visually.
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(20.dp))
            .padding(start = 17.dp, top = 9.dp, end = 17.dp, bottom = 18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_resolution),
                    fontSize = 11.sp,
                    color = Color(0x99FFFFFF),
                )
                QuickPill(
                    options = listOf(VideoQualityTier.UHD, VideoQualityTier.FHD),
                    selected = resolution,
                    label = { tier ->
                        stringResource(
                            if (tier == VideoQualityTier.UHD) R.string.video_resolution_uhd
                            else R.string.video_resolution_fhd,
                        )
                    },
                    onSelect = onResolutionChange,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_frame_rate),
                    fontSize = 11.sp,
                    color = Color(0x99FFFFFF),
                )
                QuickPill(
                    options = listOf(120, 240),
                    selected = if (fpsEnabled) fps else 120,
                    enabled = fpsEnabled,
                    label = { it.toString() },
                    onSelect = onFpsChange,
                )
            }
        }
    }
}