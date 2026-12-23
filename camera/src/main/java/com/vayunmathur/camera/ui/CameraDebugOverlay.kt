package com.vayunmathur.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.CameraMode
import com.vayunmathur.camera.platform.CameraViewModel
import com.vayunmathur.camera.platform.SessionRecordingEngine
import com.vayunmathur.camera.platform.VideoCodec
import com.vayunmathur.library.ui.Text
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** One frozen reading of the live camera values shown by the debug overlay. */
internal data class DebugInfo(
    val measuredFps: Int?,
    val targetFps: Int,
    val exposureNanos: Long?,
    val iso: Int?,
    val focalLengthMm: Float?,
    val resolution: VideoQualityTier?,
    val codec: String?,
    val bitrateMbps: Int?,
    val focusDiopters: Float? = null,
    /** Bytes of the take written so far; null outside a recording. */
    val recordedBytes: Long? = null,
    /** Approximate AWB colour temperature in K; shown always, locked or not. */
    val awbKelvin: Int? = null,
)

/** Debug overlay over the viewfinder, shown only when the Settings toggle is on. */
@Composable
fun CameraDebugOverlay(viewModel: CameraViewModel, modifier: Modifier = Modifier) {
    val enabled by viewModel.debugOverlayEnabled.collectAsState()
    if (!enabled) return
    val info by produceState(DebugInfo(null, 0, null, null, null, null, null, null)) {
        while (true) {
            val sloMo = viewModel.cameraModeMutable.value == CameraMode.SLOW_MO
            val sloMoQuality = viewModel.sloMoQualityMutable.value
            value = DebugInfo(
                measuredFps = viewModel.frameRateMeter.fps.value.takeIf { it > 0 },
                targetFps = viewModel.videoFrameRateMutable.value,
                exposureNanos = viewModel.lastAeExposureNanos,
                iso = viewModel.lastAeIso,
                focalLengthMm = viewModel.lastFocalLengthMm,
                resolution = if (sloMo) sloMoQuality else viewModel.boundVideoQualityTier,
                codec = if (sloMo) {
                    (viewModel.sloMoEncoderCodecMutable.value ?: VideoCodec.AVC).name
                } else {
                    viewModel.videoCodecMutable.value.name
                },
                bitrateMbps = if (sloMo) {
                    sloMoOutputBitrateMbps(
                        sloMoQuality,
                        viewModel.manualVideoBitrateMutable.value[sloMoQuality],
                    )
                } else {
                    val recording = viewModel.isRecording.value
                    val live = if (recording) {
                        viewModel.boundVideoBitrateBps ?: viewModel.plannedVideoBitrateBps
                    } else {
                        viewModel.plannedVideoBitrateBps ?: viewModel.boundVideoBitrateBps
                    }
                    live?.let { it / 1_000_000 }
                },
                focusDiopters = viewModel.lastLensFocusDistance,
                awbKelvin = viewModel.lastAwbKelvin,
                recordedBytes = if (viewModel.isRecording.value) {
                    (viewModel.camera2RecordingState.engine as? SessionRecordingEngine)?.core?.recordedBytes
                } else {
                    null
                },
            )
            delay(500)
        }
    }
    DebugOverlayText(info, modifier.padding(4.dp))
}

/** Stateless overlay text: the values only, so screenshots can render fixture readings. */
@Composable
internal fun DebugOverlayText(info: DebugInfo, modifier: Modifier = Modifier) {
    val none = "-"
    val shutter = info.exposureNanos?.let {
        if (it >= 1_000_000_000L) "%.1fs".format(it / 1e9) else "1/${(1e9 / it).roundToInt()}s"
    } ?: none
    // Row 1: frame rate, exposure, ISO. Row 2: output. Row 3: lens.
    val exposure = listOfNotNull(
        info.measuredFps?.let { "$it fps" },
        shutter,
        info.iso?.let { "ISO $it" },
        info.awbKelvin?.let { "AWB ${it}K" },
    ).joinToString(" · ")
    val output = listOfNotNull(
        info.codec,
        info.resolution?.let { stringResource(videoResolutionLabel(it)) },
        info.bitrateMbps?.let { "$it Mbps" },
        info.recordedBytes?.let { "%.1f MB".format(it / 1_000_000.0) },
    ).joinToString(" · ")
    val focal = info.focalLengthMm?.let { "Focal ${"%.1f".format(it)} mm" }
    // Focus is reported in diopters; 0 means focused at infinity.
    val focus = info.focusDiopters?.let {
        "Focus " + if (it <= 0f) "∞" else "%.2f m".format(1f / it)
    }
    val lens = listOfNotNull(focal, focus).joinToString(" · ")
    val text = listOfNotNull(exposure, output, lens).filter { it.isNotEmpty() }.joinToString("\n")
    Column(
        modifier = modifier
            .widthIn(max = 200.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0xB3000000))
            .padding(4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text,
            color = Color.White,
            fontSize = 9.sp,
        )
    }
}

private fun videoResolutionLabel(tier: VideoQualityTier): Int = when (tier) {
    VideoQualityTier.UHD -> R.string.video_resolution_uhd
    else -> R.string.video_resolution_fhd
}
