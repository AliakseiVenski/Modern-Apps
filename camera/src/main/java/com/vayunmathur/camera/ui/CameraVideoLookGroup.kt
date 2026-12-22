package com.vayunmathur.camera.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import com.vayunmathur.camera.domain.VideoLook
import com.vayunmathur.library.ui.OutlinedButton
import com.vayunmathur.library.ui.Slider
import com.vayunmathur.library.ui.Text
import kotlin.math.roundToInt

/** The "Video look" group: the GL look pipeline switch and the adjustments it bakes into recordings. */
@Composable
internal fun CameraVideoLookGroup(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    look: VideoLook,
    onLookChange: (VideoLook) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.settings_video_look)) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_video_look_enabled),
            description = stringResource(R.string.settings_video_look_enabled_description),
            checked = enabled,
            onCheckedChange = onEnabledChange,
        )
        LookSlider(R.string.look_exposure, look.exposure, VideoLook.EXPOSURE_RANGE, enabled, signed = true) {
            onLookChange(look.copy(exposure = it))
        }
        LookSlider(R.string.look_contrast, look.contrast, 1f, enabled) { onLookChange(look.copy(contrast = it)) }
        LookSlider(R.string.look_saturation, look.saturation, 1f, enabled) {
            onLookChange(look.copy(saturation = it))
        }
        LookSlider(R.string.look_temperature, look.temperature, 1f, enabled) {
            onLookChange(look.copy(temperature = it))
        }
        LookSlider(R.string.look_tint, look.tint, 1f, enabled) { onLookChange(look.copy(tint = it)) }
        LookSlider(R.string.look_vignette, look.vignette, 1f, enabled, centered = false) {
            onLookChange(look.copy(vignette = it))
        }
        OutlinedButton(
            onClick = { onLookChange(VideoLook.NONE) },
            enabled = enabled && !look.isIdentity,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(stringResource(R.string.look_reset))
        }
    }
}

/** One adjustment: [range] is the span either side of zero, or 0..[range] when not [centered]. */
@Composable
private fun LookSlider(
    @StringRes titleRes: Int,
    value: Float,
    range: Float,
    enabled: Boolean,
    signed: Boolean = false,
    centered: Boolean = true,
    onChange: (Float) -> Unit,
) {
    SettingsItem(title = stringResource(titleRes)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Slider(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                valueRange = (if (centered) -range else 0f)..range,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (signed) {
                    "${if (value > 0f) "+" else ""}${(value * TENTHS).roundToInt() / TENTHS}"
                } else {
                    "${(value * PERCENT).roundToInt()}"
                },
                modifier = Modifier.widthIn(min = 48.dp),
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
    }
}

private const val PERCENT = 100
private const val TENTHS = 10f
