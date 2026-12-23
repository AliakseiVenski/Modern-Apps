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
import com.vayunmathur.library.ui.Text

/** Timelapse quick settings: the playback speed multiplier (5x/10x/30x/60x). */
@Composable
internal fun TimelapseQuickSettingsPanel(
    speed: Int,
    onSpeedChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(max = 300.dp)
            .width(IntrinsicSize.Max)
            .background(Color(0xFF101010), RoundedCornerShape(20.dp))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(20.dp))
            .padding(start = 17.dp, top = 9.dp, end = 17.dp, bottom = 18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.mode_timelapse),
                fontSize = 11.sp,
                color = Color(0x99FFFFFF),
            )
            QuickPill(
                options = listOf(5, 10, 30, 60),
                selected = speed,
                label = { "${it}x" },
                onSelect = onSpeedChange,
            )
        }
    }
}
