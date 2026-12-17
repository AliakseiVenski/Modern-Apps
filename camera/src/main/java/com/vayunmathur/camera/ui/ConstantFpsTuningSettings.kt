package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.ConstantFpsTuning
import com.vayunmathur.library.ui.Slider
import com.vayunmathur.library.ui.Text
import com.vayunmathur.library.ui.TextButton
import kotlin.math.roundToInt

/**
 * Sliders for the constant-frame-rate loop, shown under its toggle while it is on:
 * take-over speed, brightness adjust speed and tolerance, and when to hand back to AE.
 */
@Composable
fun ConstantFpsTuningSettings(
    tuning: ConstantFpsTuning,
    onTuningChange: (ConstantFpsTuning) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        TuningSlider(
            label = pluralStringResource(
                R.plurals.constant_fps_enter_frames, tuning.enterFrames, tuning.enterFrames,
            ),
            value = tuning.enterFrames.toFloat(),
            range = ConstantFpsTuning.ENTER_FRAMES_RANGE.let { it.first.toFloat()..it.last.toFloat() },
            step = 1f,
            onChange = { onTuningChange(tuning.copy(enterFrames = it.roundToInt())) },
        )
        TuningSlider(
            label = stringResource(R.string.constant_fps_speed, "%.1f".format(tuning.evPerSecond)),
            value = tuning.evPerSecond,
            range = ConstantFpsTuning.EV_PER_SECOND_RANGE,
            step = ConstantFpsTuning.EV_PER_SECOND_STEP,
            onChange = { onTuningChange(tuning.copy(evPerSecond = it)) },
        )
        TuningSlider(
            label = stringResource(R.string.constant_fps_samples_per_second, tuning.samplesPerSecond),
            value = tuning.samplesPerSecond.toFloat(),
            range = ConstantFpsTuning.SAMPLES_PER_SECOND_RANGE.let { it.first.toFloat()..it.last.toFloat() },
            step = 1f,
            onChange = { onTuningChange(tuning.copy(samplesPerSecond = it.roundToInt())) },
        )
        TuningSlider(
            label = stringResource(R.string.constant_fps_dead_band, tuning.deadBandPercent),
            value = tuning.deadBandPercent.toFloat(),
            range = ConstantFpsTuning.DEAD_BAND_PERCENT_RANGE.let { it.first.toFloat()..it.last.toFloat() },
            step = 1f,
            onChange = { onTuningChange(tuning.copy(deadBandPercent = it.roundToInt())) },
        )
        TuningSlider(
            label = stringResource(
                R.string.constant_fps_release_brightness,
                "%.1f".format(tuning.releaseBrightnessFactor),
            ),
            value = tuning.releaseBrightnessFactor,
            range = ConstantFpsTuning.RELEASE_BRIGHTNESS_FACTOR_RANGE,
            step = ConstantFpsTuning.RELEASE_BRIGHTNESS_FACTOR_STEP,
            onChange = { onTuningChange(tuning.copy(releaseBrightnessFactor = it)) },
        )
        TuningSlider(
            label = stringResource(R.string.constant_fps_release_delay, "%.1f".format(tuning.releaseDelaySeconds)),
            value = tuning.releaseDelaySeconds,
            range = ConstantFpsTuning.RELEASE_DELAY_SECONDS_RANGE,
            step = ConstantFpsTuning.RELEASE_DELAY_SECONDS_STEP,
            onChange = { onTuningChange(tuning.copy(releaseDelaySeconds = it)) },
        )
        TextButton(
            onClick = { onTuningChange(ConstantFpsTuning.DEFAULT) },
            enabled = tuning != ConstantFpsTuning.DEFAULT,
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.constant_fps_reset_tuning))
        }
    }
}

/** One labelled slider snapping to [step] inside [range]. */
@Composable
private fun TuningSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    onChange: (Float) -> Unit,
) {
    val stops = ((range.endInclusive - range.start) / step).roundToInt()
    Text(label, modifier = Modifier.padding(top = 8.dp))
    Slider(
        value = value,
        onValueChange = { raw ->
            val snapped = range.start + ((raw - range.start) / step).roundToInt() * step
            // Float steps (0.2, 0.5) drift; round to the step's single decimal.
            onChange((snapped * 10f).roundToInt() / 10f)
        },
        valueRange = range,
        steps = (stops - 1).coerceAtLeast(0),
        modifier = Modifier.fillMaxWidth(),
    )
}
