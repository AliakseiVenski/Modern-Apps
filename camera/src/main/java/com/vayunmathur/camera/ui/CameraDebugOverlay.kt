package com.vayunmathur.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.VideoQualityTier
import com.vayunmathur.camera.platform.CameraViewModel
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
)

/** Debug overlay over the viewfinder, shown only when the Settings toggle is on. */
@Composable
fun CameraDebugOverlay(viewModel: CameraViewModel, modifier: Modifier = Modifier) {
    val enabled by viewModel.debugOverlayEnabled.collectAsState()
    if (!enabled) return
    val info by produceState(DebugInfo(null, 0, null, null, null, null, null, null)) {
        while (true) {
            value = DebugInfo(
                measuredFps = viewModel.frameRateMeter.fps.value.takeIf { it > 0 },
                targetFps = viewModel.videoFrameRateMutable.value,
                exposureNanos = viewModel.lastAeExposureNanos,
                iso = viewModel.lastAeIso,
                focalLengthMm = viewModel.lastFocalLengthMm,
                resolution = viewModel.boundVideoQualityTier,
                codec = viewModel.videoCodecMutable.value.name,
                bitrateMbps = viewModel.boundVideoBitrateBps?.let { it / 1_000_000 },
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
    Column(
        modifier = modifier
            .widthIn(max = 200.dp)
            .background(Color(0xB3000000))
            .padding(4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            stringResource(
                R.string.debug_overlay_info,
                info.measuredFps?.toString() ?: none,
                info.targetFps,
                shutter,
                info.iso?.toString() ?: none,
                info.focalLengthMm?.let { "%.1f".format(it) } ?: none,
                info.resolution?.let { stringResource(videoResolutionLabel(it)) } ?: none,
                info.codec ?: none,
                info.bitrateMbps?.toString() ?: none,
            ),
            color = Color.White,
            fontSize = 9.sp,
        )
    }
}

private fun videoResolutionLabel(tier: VideoQualityTier): Int = when (tier) {
    VideoQualityTier.UHD -> R.string.video_resolution_uhd
    else -> R.string.video_resolution_fhd
}
