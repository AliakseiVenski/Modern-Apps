package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CameraMetadata
import android.util.Range
import com.vayunmathur.camera.platform.toCustomRecordingConfig
import android.util.Size
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Phase-5 planner tests over fake characteristics: size/range selection,
 * the fixed-FPS request resolution, and the encoder/timestamp contract.
 */
@RunWith(RobolectricTestRunner::class)
class HighSpeedCaptureTest {

    private fun snapshot(
        capabilities: Set<Int> = setOf(
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO,
        ),
        sizes: List<Size> = listOf(Size(1920, 1080), Size(1280, 720)),
        ranges: Map<Size, List<Range<Int>>> = mapOf(
            Size(1920, 1080) to listOf(Range(120, 120), Range(60, 60)),
            Size(1280, 720) to listOf(Range(240, 240), Range(120, 120)),
        ),
    ): LensCharacteristicsSnapshot = CharacteristicsFacade.fromFakeMap(
        cameraId = "0",
        lensFacingRaw = CameraMetadata.LENS_FACING_BACK,
        availableCapabilities = capabilities,
        highSpeedVideoSizes = sizes,
        highSpeedFpsRangesBySize = ranges,
    ).snapshot

    @Test fun facadeSnapshotCarriesHighSpeedTables() {
        val s = snapshot()
        assertTrue(s.supportsConstrainedHighSpeedVideo)
        assertEquals(listOf(Size(1920, 1080), Size(1280, 720)), s.highSpeedVideoSizes)
        assertEquals(
            listOf(Range(240, 240), Range(120, 120)),
            s.highSpeedFpsRangesBySize[Size(1280, 720)],
        )
    }

    @Test fun selectsHighestFpsThenLargestSize() {
        // The 240 point exceeds MAX_CAPTURE_FPS and is skipped; among the
        // remaining fixed rates the largest area wins (1080p over 720p).
        val selected = HighSpeedPlanner.select(snapshot())
        assertEquals(120, selected?.captureFps)
        assertEquals(FrameSize(1920, 1080), selected?.size)

        // Without a 240 point, 120 at the larger size wins over 120 small.
        val no240 = snapshot(
            ranges = mapOf(
                Size(1920, 1080) to listOf(Range(120, 120)),
                Size(1280, 720) to listOf(Range(120, 120), Range(60, 60)),
            ),
        )
        val selected120 = HighSpeedPlanner.select(no240)
        assertEquals(120, selected120?.captureFps)
        assertEquals(FrameSize(1920, 1080), selected120?.size)
    }

    @Test fun selectionIsDeterministicRegardlessOfAdvertisedOrder() {
        val shuffled = snapshot(
            sizes = listOf(Size(1280, 720), Size(1920, 1080)),
            ranges = mapOf(
                Size(1280, 720) to listOf(Range(120, 120), Range(240, 240)),
                Size(1920, 1080) to listOf(Range(60, 60), Range(120, 120)),
            ),
        )
        assertEquals(HighSpeedPlanner.select(snapshot()), HighSpeedPlanner.select(shuffled))
    }

    @Test fun noCapabilityOrNoFixedRangeMeansNoSelection() {
        assertNull(
            HighSpeedPlanner.select(snapshot(capabilities = emptySet())),
            "without CONSTRAINED_HIGH_SPEED_VIDEO there is no slo-mo point",
        )
        assertNull(
            HighSpeedPlanner.select(
                snapshot(ranges = mapOf(Size(1920, 1080) to listOf(Range(30, 120)))),
            ),
            "a variable range must not be normalised into a pinned one",
        )
        assertNull(
            HighSpeedPlanner.select(
                snapshot(ranges = mapOf(Size(1920, 1080) to listOf(Range(30, 30)))),
            ),
            "30 fps is not slo-mo",
        )
        assertNull(HighSpeedPlanner.select(snapshot(sizes = emptyList(), ranges = emptyMap())))
    }

    @Test fun requestIsTemplateRecordShapedAndFixedRange() {
        val selection = HighSpeedPlanner.select(snapshot())!!
        val params = HighSpeedPlanner.resolveRequest(selection)
        // Exact fixed range: lower == upper == capture fps, no AE wandering.
        assertEquals(Range(120, 120), params.aeTargetFpsRange)
        assertEquals(params.aeTargetFpsRange.lower, params.aeTargetFpsRange.upper)
        assertEquals(120, params.captureFps)
        assertEquals(HighSpeedPlanner.PLAYBACK_FPS, params.playbackFps)
        assertEquals(CameraMetadata.CONTROL_AE_MODE_ON, params.aeMode)
        assertEquals(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO, params.afMode)
        assertEquals(CameraMetadata.FLASH_MODE_OFF, params.flashMode)
    }

    @Test fun encoderPlanAndTimestampStretchMatchPlaybackContract() {
        val selection = HighSpeedPlanner.select(snapshot())!!
        assertEquals(HighSpeedOutput.ENCODER_SURFACE, selection.output)
        val plan = selection.encoderPlan
        assertEquals(1920, plan.width)
        assertEquals(1080, plan.height)
        // Captured at 120, played at 30: KEY_CAPTURE_RATE vs KEY_FRAME_RATE.
        assertEquals(120, plan.captureRateFps)
        assertEquals(30, plan.frameRateFps)
        assertEquals(4f, selection.slowdownFactor)
        // Two realtime seconds become eight seconds of playback.
        assertEquals(8_000_000L, selection.stretchedPtsUs(2_000_000L))
        assertEquals(0L, selection.stretchedPtsUs(0L))
    }

    @Test fun selectionMapsOntoPhase1EncoderConfig() {
        val selection = HighSpeedPlanner.select(snapshot())!!
        val config = selection.toCustomRecordingConfig()
        assertEquals(1920, config.width)
        assertEquals(1080, config.height)
        assertEquals(30, config.fps)
        assertEquals(120, config.captureFps)
        assertEquals(android.media.MediaFormat.MIMETYPE_VIDEO_AVC, config.videoMime)
        // Slo-mo stays no-audio under the Opus-only regime (piece 5).
        assertFalse(config.audioEnabled)
    }

    @Test fun fhdAllows240WhileUhdStaysAt120() {
        val all = snapshot(
            sizes = listOf(Size(3840, 2160), Size(1920, 1080)),
            ranges = mapOf(
                Size(3840, 2160) to listOf(Range(120, 120), Range(60, 60)),
                Size(1920, 1080) to listOf(Range(240, 240), Range(120, 120)),
            ),
        )
        val uhd = HighSpeedPlanner.select(all, com.vayunmathur.camera.domain.VideoQualityTier.UHD)
        assertEquals(120, uhd?.captureFps)
        assertEquals(FrameSize(3840, 2160), uhd?.size)
        val fhd = HighSpeedPlanner.select(all, com.vayunmathur.camera.domain.VideoQualityTier.FHD)
        assertEquals(240, fhd?.captureFps)
        assertEquals(FrameSize(1920, 1080), fhd?.size)
        assertEquals(8f, fhd?.slowdownFactor)
    }

    @Test fun preferredCaptureFpsPicksRequestedPoint() {
        val all = snapshot(
            ranges = mapOf(
                Size(1920, 1080) to listOf(Range(240, 240), Range(120, 120)),
            ),
        )
        val as240 = HighSpeedPlanner.select(
            all, com.vayunmathur.camera.domain.VideoQualityTier.FHD, preferredCaptureFps = 240,
        )
        assertEquals(240, as240?.captureFps)
        val as120 = HighSpeedPlanner.select(
            all, com.vayunmathur.camera.domain.VideoQualityTier.FHD, preferredCaptureFps = 120,
        )
        assertEquals(120, as120?.captureFps)
    }

    @Test fun fasterThanCeilingLensFallsBackToItsBestPoint() {
        val only240 = snapshot(
            ranges = mapOf(Size(1920, 1080) to listOf(Range(240, 240))),
        )
        val selection = HighSpeedPlanner.select(only240)
        assertEquals(240, selection?.captureFps)
        assertEquals(FrameSize(1920, 1080), selection?.size)
    }

    @Test fun hundredTwentyFpsIsTheSlowestHonestPoint() {
        val only120 = snapshot(
            ranges = mapOf(Size(1280, 720) to listOf(Range(120, 120))),
        )
        val selection = HighSpeedPlanner.select(only120)
        assertEquals(120, selection?.captureFps)
        assertEquals(4f, selection?.slowdownFactor)
        assertNull(
            HighSpeedPlanner.select(snapshot(ranges = mapOf(Size(1280, 720) to listOf(Range(60, 60))))),
            "60 fps is not slo-mo",
        )
    }
}
