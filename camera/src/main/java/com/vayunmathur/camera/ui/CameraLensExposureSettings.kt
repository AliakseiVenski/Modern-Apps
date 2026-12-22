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
import com.vayunmathur.camera.domain.LensEvOffsets
import com.vayunmathur.library.ui.Slider
import com.vayunmathur.library.ui.Text
import kotlin.math.roundToInt

/** Per-lens exposure offsets (EV) that stack on the viewfinder exposure slider. */
@Composable
internal fun CameraLensExposureSettings(
    offsets: LensEvOffsets,
    onOffsetsChange: (LensEvOffsets) -> Unit,
) {
    SettingsItem(title = stringResource(R.string.settings_lens_exposure)) {
        OffsetRow(R.string.lens_exposure_wide, offsets.wide) { onOffsetsChange(offsets.copy(wide = it)) }
        OffsetRow(R.string.lens_exposure_main, offsets.main) { onOffsetsChange(offsets.copy(main = it)) }
        OffsetRow(R.string.lens_exposure_tele, offsets.tele) { onOffsetsChange(offsets.copy(tele = it)) }
    }
}

@Composable
private fun OffsetRow(@StringRes labelRes: Int, value: Float, onChange: (Float) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(labelRes), modifier = Modifier.widthIn(min = LABEL_WIDTH.dp), maxLines = 1)
        Slider(
            value = value,
            onValueChange = { onChange((it * TENTHS).roundToInt() / TENTHS) },
            valueRange = -LensEvOffsets.RANGE..LensEvOffsets.RANGE,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${if (value > 0f) "+" else ""}${(value * TENTHS).roundToInt() / TENTHS}",
            modifier = Modifier.widthIn(min = VALUE_WIDTH.dp),
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

private const val TENTHS = 10f
private const val LABEL_WIDTH = 96
private const val VALUE_WIDTH = 40
