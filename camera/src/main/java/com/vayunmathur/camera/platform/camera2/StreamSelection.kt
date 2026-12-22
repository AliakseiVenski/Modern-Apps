package com.vayunmathur.camera.platform.camera2

import android.graphics.ImageFormat
import android.util.Size
import com.vayunmathur.camera.domain.VideoQualityTier
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Camera2 migration Phase 2: deterministic preview stream selection from the
 * [CharacteristicsFacade] snapshot. The requested preview size is validated
 * against the `StreamConfigurationMap` summary *before* any device is opened —
 * an unsupported size fails fast with a typed reason instead of surfacing as
 * a HAL configure failure after a trial bind.
 *
 * Selection is a pure function of the supported list: same input, same output
 * on every device and in every test. No HAL iteration order leaks in — ties
 * break on width, then height.
 */

/** Plain width/height pair so selection math needs no Android types. */
data class FrameSize(val width: Int, val height: Int) {
    val area: Int get() = width * height
    /** width / height as a float; 0 for a degenerate height. */
    val aspect: Float get() = if (height == 0) 0f else width.toFloat() / height

    fun toSize(): Size = Size(width, height)

    companion object {
        fun from(size: Size): FrameSize = FrameSize(size.width, size.height)
    }
}

/** Why a preview-size request cannot be honoured. */
sealed interface PreviewSizeRejection {
    /** The HAL reported no preview-capable sizes at all. */
    data object NoSupportedSizes : PreviewSizeRejection

    /** [requested] is not in the supported list and no close substitute exists. */
    data class Unsupported(val requested: FrameSize) : PreviewSizeRejection
}

object StreamSelection {

    /** Aspect ratios within this absolute tolerance count as the same shape. */
    const val ASPECT_TOLERANCE = 0.02f

    /** Fallback native still aspect ratio (4:3) when active array is unavailable. */
    const val NATIVE_STILL_ASPECT = 4f / 3f

    /** Aspect-ratio tolerance for matching a still size to the sensor's native shape. */
    const val STILL_ASPECT_TOLERANCE = 0.03f

    /** Pixel cap for the RAW ring stream (see [selectRawRingSize]). */
    const val MAX_RAW_RING_PIXELS: Long = 12_000_000L

    /**
     * Pixel cap for the YUV ring stream (see [selectRingSize]). A
     * full-sensor YUV stream beside the full-sensor JPEG (and any
     * JPEG_R/RAW outputs) exceeds what many HALs will configure — the
     * device can die at configure time — while the ring only needs
     * enough resolution for a ZSL reprocess/direct-encode still.
     */
    const val MAX_RING_PIXELS: Long = 4_000_000L

    /**
     * Supported preview sizes for a TextureView surface, in facade order:
     * the explicit `SurfaceTexture` list when the HAL reported one, else the
     * PRIVATE list (what a preview surface consumes), else YUV.
     */
    fun supportedPreviewSizes(snapshot: LensCharacteristicsSnapshot): List<FrameSize> {
        val config = snapshot.streamConfig
        val sizes = when {
            config.surfaceTextureSizes.isNotEmpty() -> config.surfaceTextureSizes
            config.sizesFor(ImageFormat.PRIVATE).isNotEmpty() -> config.sizesFor(ImageFormat.PRIVATE)
            else -> config.sizesFor(ImageFormat.YUV_420_888)
        }
        return sizes.map { FrameSize.from(it) }.distinct()
    }

    /** True only when [requested] is exactly one of the supported sizes. */
    fun isSupported(requested: FrameSize, supported: List<FrameSize>): Boolean =
        requested in supported

    /**
     * Picks the preview size for [requested]:
     * 1. An exact match wins.
     * 2. Else, among sizes sharing the requested aspect (within
     *    [ASPECT_TOLERANCE]), the smallest that still covers the request,
     *    or the largest available when none covers it.
     * 3. Else (no same-aspect size), the closest aspect, then closest area.
     *
     * Returns null only when [supported] is empty — the caller must not open
     * the device in that case.
     */
    fun selectPreviewSize(requested: FrameSize, supported: List<FrameSize>): FrameSize? {
        if (supported.isEmpty()) return null
        if (requested in supported) return requested
        val sameAspect = supported.filter { abs(it.aspect - requested.aspect) <= ASPECT_TOLERANCE }
        if (sameAspect.isNotEmpty()) {
            val covering = sameAspect.filter { it.area >= requested.area }
            return (if (covering.isNotEmpty()) {
                covering.minWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
            } else {
                sameAspect.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
            })
        }
        return supported.minWithOrNull(
            compareBy(
                { abs(it.aspect - requested.aspect) },
                { abs(it.area - requested.area) },
                { it.width },
                { it.height },
            ),
        )
    }

    /**
     * Validates [requested] up front: [Result.success] carries the size to
     * configure (the request itself or its deterministic substitute); failure
     * carries the typed rejection so the session can refuse before opening.
     */
    fun validatePreviewSize(
        requested: FrameSize,
        supported: List<FrameSize>,
    ): Result<FrameSize> {
        if (supported.isEmpty()) {
            return Result.failure(IllegalStateException("no supported preview sizes"))
        }
        val selected = selectPreviewSize(requested, supported)
            ?: return Result.failure(IllegalStateException("no supported preview sizes"))
        return Result.success(selected)
    }

    /**
     * Supported JPEG still sizes in facade order (empty = no still output).
     * When [includeHighResolution] is true (default), appends slower (<20 fps)
     * high-resolution still sizes from `getHighResolutionOutputSizes(JPEG)`
     * where `BURST_CAPTURE` HALs place full-sensor still sizes.
     */
    fun supportedJpegSizes(
        snapshot: LensCharacteristicsSnapshot,
        includeHighResolution: Boolean = true,
    ): List<FrameSize> {
        val standard = snapshot.streamConfig.sizesFor(ImageFormat.JPEG)
        val highRes = if (includeHighResolution) {
            snapshot.streamConfig.highResolutionSizesFor(ImageFormat.JPEG)
        } else {
            emptyList()
        }
        return (standard + highRes).map { FrameSize.from(it) }.distinct()
    }

    /**
     * Pixel cap for the JPEG / JPEG_R still outputs (12.6 MP). Some HALs list
     * 50-200 MP sizes in the default stream map; buffers that large make the
     * capture session configure slowly on every lens init. Pixels top out at
     * ~12.5 MP in the default map, so the cap does not change them.
     */
    const val MAX_STILL_PIXELS: Long = 4096L * 3072L

    /**
     * Picks the best still size from [sizes] for [snapshot]: prefers the
     * largest size matching the sensor's native aspect ratio (active array,
     * defaulting to 4:3) so height-capped stream lists do not pick a wider
     * screen-aspect crop (e.g. 2336x1080 over 1440x1080), unless another
     * aspect yields more than 2x the usable pixels after cropping to native.
     * Sizes over [MAX_STILL_PIXELS] are skipped unless nothing fits, so a
     * huge default-map still never slows session configure.
     */
    fun selectBestStillSize(
        sizes: List<FrameSize>,
        snapshot: LensCharacteristicsSnapshot,
    ): FrameSize? {
        if (sizes.isEmpty()) return null
        val capped = sizes.filter { it.area.toLong() <= MAX_STILL_PIXELS }
        val candidates = if (capped.isNotEmpty()) capped else sizes
        val nativeAspect = if (snapshot.activeArrayWidth > 0 && snapshot.activeArrayHeight > 0) {
            snapshot.activeArrayWidth.toFloat() / snapshot.activeArrayHeight.toFloat()
        } else {
            NATIVE_STILL_ASPECT
        }
        val bestNative = candidates
            .filter { abs(it.aspect - nativeAspect) <= STILL_ASPECT_TOLERANCE }
            .maxWithOrNull(
                compareBy({ it.width.toLong() * it.height.toLong() }, { it.width }, { it.height }),
            )
        val bestCropped = candidates.maxWithOrNull(
            compareBy(
                { usableStillArea(it, nativeAspect) },
                { -abs(it.aspect - nativeAspect) },
                { it.width.toLong() * it.height.toLong() },
                { it.width },
                { it.height },
            ),
        )
        if (bestNative == null) return bestCropped
        if (bestCropped == null) return bestNative
        val nativePixels = bestNative.width.toLong() * bestNative.height.toLong()
        return if (usableStillArea(bestCropped, nativeAspect) > nativePixels * 2L) {
            bestCropped
        } else {
            bestNative
        }
    }

    /** Widest aspect open gate accepts; 21:9 and wider streams are excluded. */
    const val OPEN_GATE_MAX_ASPECT = 2.0f

    /** Width slack over the tier's 16:9 width for open gate's native-aspect streams (4096 for UHD). */
    const val OPEN_GATE_WIDTH_SLACK = 1.1f

    /** Preview cap for recording viewfinders (1080p class). */
    const val RECORDING_PREVIEW_MAX_WIDTH = 1920
    const val RECORDING_PREVIEW_MAX_HEIGHT = 1080

    /**
     * The largest stream the lens offers for [tier]'s resolution class at the sensor's
     * native aspect ratio (open gate): within 10% of the tier's width (4096 qualifies for
     * UHD), no wider than [OPEN_GATE_MAX_ASPECT] (no 21:9), matching the active array
     * aspect, and accepted by [encoderSupports]. Null when no such stream exists; the
     * caller keeps the 16:9 tier size.
     */
    fun selectOpenGateVideoSize(
        tier: VideoQualityTier,
        snapshot: LensCharacteristicsSnapshot,
        sizes: List<FrameSize>,
        encoderSupports: (FrameSize) -> Boolean = { true },
    ): FrameSize? {
        val nativeAspect = nativeAspect(snapshot)
        val maxWidth = tier.width * OPEN_GATE_WIDTH_SLACK
        return sizes
            .filter { size ->
                size.width > 0 && size.height > 0 &&
                    size.width >= size.height &&
                    size.width <= maxWidth &&
                    size.aspect <= OPEN_GATE_MAX_ASPECT &&
                    abs(size.aspect - nativeAspect) <= STILL_ASPECT_TOLERANCE
            }
            .filter(encoderSupports)
            .maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
    }

    private fun nativeAspect(snapshot: LensCharacteristicsSnapshot): Float =
        if (snapshot.activeArrayWidth > 0 && snapshot.activeArrayHeight > 0) {
            snapshot.activeArrayWidth.toFloat() / snapshot.activeArrayHeight.toFloat()
        } else {
            NATIVE_STILL_ASPECT
        }

    /**
     * Preview stream size for a take recorded at [recordSize]: the largest supported
     * preview size at the record's aspect within the 1080p preview cap, else an
     * aspect-preserving capped size when the lens snapshot is unavailable or has no match.
     */
    fun selectRecordingPreviewSize(
        recordSize: FrameSize,
        snapshot: LensCharacteristicsSnapshot?,
    ): FrameSize {
        if (snapshot != null) {
            val supported = supportedPreviewSizes(snapshot)
            val targetAspect = recordSize.aspect
            val pool = if (targetAspect < 1.6f) {
                // Open gate / 4:3: preserve width, cap long edge at 1920 so the
                // preview stays as wide as 16:9 (1920x1440 instead of 1440x1080).
                supported.filter { maxOf(it.width, it.height) <= RECORDING_PREVIEW_MAX_WIDTH }
            } else {
                supported.filter { it.area.toLong() <= LIMITED_STREAM_MAX_PIXELS }
            }
            val matching = pool.filter { abs(it.aspect - targetAspect) <= ASPECT_TOLERANCE }
            return matching.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
                ?: pool.minWithOrNull(
                    compareBy(
                        { abs(it.aspect - targetAspect) },
                        { abs(maxOf(it.width, it.height) - RECORDING_PREVIEW_MAX_WIDTH) },
                        { it.width },
                        { it.height },
                    )
                ) ?: fallbackRecordingPreviewSize(recordSize)
        }
        return fallbackRecordingPreviewSize(recordSize)
    }

    private fun fallbackRecordingPreviewSize(recordSize: FrameSize): FrameSize {
        val scale = minOf(
            1f,
            RECORDING_PREVIEW_MAX_WIDTH.toFloat() / recordSize.width,
            RECORDING_PREVIEW_MAX_HEIGHT.toFloat() / recordSize.height,
        )
        val width = ((recordSize.width * scale).roundToInt() / 2) * 2
        val height = ((recordSize.height * scale).roundToInt() / 2) * 2
        return FrameSize(width.coerceAtLeast(2), height.coerceAtLeast(2))
    }

    private fun usableStillArea(size: FrameSize, targetAspect: Float): Long {
        if (size.width <= 0 || size.height <= 0 || targetAspect <= 0f) return 0L
        val w = size.width.toDouble()
        val h = size.height.toDouble()
        val target = targetAspect.toDouble()
        return if (w / h > target) {
            (h * target).toLong() * size.height.toLong()
        } else {
            size.width.toLong() * (w / target).toLong()
        }
    }

    /**
     * The JPEG still size to configure: largest native-aspect still size
     * (including `getHighResolutionOutputSizes(JPEG)` when
     * [includeHighResolution] is true). Null when the lens reports no JPEG
     * sizes — preview still works, still capture is unavailable
     * ([StillEnginePolicy] excludes it).
     */
    fun selectJpegSize(
        snapshot: LensCharacteristicsSnapshot,
        includeHighResolution: Boolean = true,
    ): FrameSize? = selectBestStillSize(
        supportedJpegSizes(snapshot, includeHighResolution),
        snapshot,
    )

    /** Supported JPEG_R (Ultra HDR) still sizes in facade order. */
    fun supportedJpegRSizes(
        snapshot: LensCharacteristicsSnapshot,
        includeHighResolution: Boolean = true,
    ): List<FrameSize> {
        val standard = snapshot.streamConfig.sizesFor(ImageFormat.JPEG_R)
        val highRes = if (includeHighResolution) {
            snapshot.streamConfig.highResolutionSizesFor(ImageFormat.JPEG_R)
        } else {
            emptyList()
        }
        return (standard + highRes).map { FrameSize.from(it) }.distinct()
    }

    /**
     * The JPEG_R still size to configure, matching [selectJpegSize]. Null
     * when the lens reports no JPEG_R sizes (pre-API 34 or no Ultra HDR
     * output) — the session then has no Ultra HDR output and still capture
     * falls back to plain JPEG.
     */
    fun selectJpegRSize(
        snapshot: LensCharacteristicsSnapshot,
        includeHighResolution: Boolean = true,
    ): FrameSize? = selectBestStillSize(
        supportedJpegRSizes(snapshot, includeHighResolution),
        snapshot,
    )

    /** Supported YUV_420_888 sizes in facade order (empty = no ring). */
    fun supportedYuvSizes(snapshot: LensCharacteristicsSnapshot): List<FrameSize> =
        snapshot.streamConfig.sizesFor(ImageFormat.YUV_420_888)
            .map { FrameSize.from(it) }.distinct()

    /**
     * The ring size: the largest advertised reprocess-input size that is
     * also a YUV output (the only size a reprocess request can honestly
     * consume), else the largest YUV output. Null when the lens reports
     * no YUV sizes — no ring output is configured then.
     */
    fun selectRingSize(snapshot: LensCharacteristicsSnapshot): FrameSize? {
        val yuv = supportedYuvSizes(snapshot)
        if (yuv.isEmpty()) return null
        val inputSizes = snapshot.reprocessInputSizes.map { FrameSize.from(it) }
        val reprocessable = yuv.filter { it in inputSizes }
        val pool = if (reprocessable.isNotEmpty()) reprocessable else yuv
        val underCap = pool.filter { it.area.toLong() <= MAX_RING_PIXELS }
        return if (underCap.isNotEmpty()) {
            underCap.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        } else {
            pool.minWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        }
    }

    /** Pixel cap for the analysis stream: the CameraX analysis cap (~1.2 MP, 1280x960). */
    const val MAX_ANALYSIS_PIXELS: Long = 1280L * 960L

    /**
     * The analysis size: the largest YUV size at or under
     * [MAX_ANALYSIS_PIXELS] (luma/motion consumers gain nothing from sensor
     * resolution), else the smallest YUV size over the cap. Null when the
     * lens reports no YUV sizes — no analysis output is configured then.
     */
    fun selectAnalysisSize(snapshot: LensCharacteristicsSnapshot): FrameSize? {
        val yuv = supportedYuvSizes(snapshot)
        if (yuv.isEmpty()) return null
        val underCap = yuv.filter { it.area.toLong() <= MAX_ANALYSIS_PIXELS }
        return if (underCap.isNotEmpty()) {
            underCap.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        } else {
            yuv.minWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        }
    }

    /** Supported RAW sizes for the facade's RAW ring format (empty = no RAW ring). */
    fun supportedRawSizes(snapshot: LensCharacteristicsSnapshot): List<FrameSize> {
        val format = snapshot.rawRingFormat?.toImageFormat() ?: return emptyList()
        return snapshot.streamConfig.sizesFor(format).map { FrameSize.from(it) }.distinct()
    }

    /**
     * The RAW ring size: the largest advertised RAW size, capped at
     * [MAX_RAW_RING_PIXELS] — a full-sensor RAW ring at 8+ frames is a
     * memory and HAL-bandwidth liability the night burst does not need,
     * so the largest size at or under the cap wins, else the smallest
     * over it. Null when the lens reports no RAW sizes.
     */
    fun selectRawRingSize(snapshot: LensCharacteristicsSnapshot): FrameSize? {
        val raw = supportedRawSizes(snapshot)
        if (raw.isEmpty()) return null
        val underCap = raw.filter { it.area.toLong() <= MAX_RAW_RING_PIXELS }
        return if (underCap.isNotEmpty()) {
            underCap.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        } else {
            raw.minWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        }
    }

    /** 1080p pixel budget: the LIMITED guaranteed-combination cap for PRIV/YUV targets. */
    const val LIMITED_STREAM_MAX_PIXELS: Long = 1920L * 1080L

    /**
     * True when this lens must be planned against the conservative
     * guaranteed stream-combination table. Note the Android constants are
     * NOT ordered: LIMITED=0, FULL=1, LEGACY=2, LEVEL_3=3, EXTERNAL=4.
     * Only LEVEL_3 guarantees RAW/second-JPEG-class combinations, so every
     * other level (and an unreadable level) gets the guaranteed combo.
     */
    fun isLimitedOrLower(snapshot: LensCharacteristicsSnapshot): Boolean =
        snapshot.hardwareLevel !=
            android.hardware.camera2.CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3

    /** Largest YUV size at or under [capPixels], else the smallest YUV size; null when no YUV. */
    fun selectYuvSizeAtMost(snapshot: LensCharacteristicsSnapshot, capPixels: Long): FrameSize? {
        val yuv = supportedYuvSizes(snapshot)
        if (yuv.isEmpty()) return null
        val under = yuv.filter { it.area.toLong() <= capPixels }
        return if (under.isNotEmpty()) {
            under.maxWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        } else {
            yuv.minWithOrNull(compareBy({ it.area }, { it.width }, { it.height }))
        }
    }

    /** Sizes chosen for one capture session, legal by construction for the lens level. */
    data class SessionStreamPlan(
        val jpeg: FrameSize?,
        val jpegR: FrameSize?,
        val ring: FrameSize?,
        val raw: FrameSize?,
        val analysis: FrameSize?,
        /** Preview pixel cap implied by the combination, or null for no cap. */
        val previewMaxPixels: Long?,
    )

    /**
     * Plans one session's outputs from the guaranteed stream-combination
     * table for the lens's hardware level — never by trial configure.
     *
     * LIMITED/LEGACY (and unknown levels) guarantee, alongside a preview,
     * at most: one JPEG at MAX size, one YUV target at ≤1080p, and a
     * preview (PRIVATE) target at ≤1080p. There is no guaranteed second
     * JPEG-class stream (JPEG_R), no RAW stream, and no second YUV stream,
     * so the richest legal LIMITED combination is preview(≤1080p) +
     * JPEG(MAX) + one YUV(≤1080p). That single YUV serves analysis when a
     * consumer exists (QR/luma/motion keep working) and the ZSL ring
     * otherwise; stills fall back to a regular capture when the ring is
     * not configured. FULL/LEVEL_3 lenses keep the richer selection.
     */
    fun planSessionStreams(
        snapshot: LensCharacteristicsSnapshot,
        ringEnabled: Boolean,
        rawEnabled: Boolean,
        ultraHdrEnabled: Boolean,
        hasAnalysisConsumer: Boolean,
        allowHighResolutionStill: Boolean = true,
    ): SessionStreamPlan {
        val jpeg = selectJpegSize(snapshot, includeHighResolution = allowHighResolutionStill)
        if (isLimitedOrLower(snapshot)) {
            return SessionStreamPlan(
                jpeg = jpeg,
                jpegR = null,
                // The single YUV serves the ring only when no analysis
                // consumer exists; a 1080p ring is not per-frame processed.
                ring = if (!hasAnalysisConsumer && ringEnabled) {
                    selectYuvSizeAtMost(snapshot, LIMITED_STREAM_MAX_PIXELS)
                } else {
                    null
                },
                raw = null,
                // Analysis is per-frame processed (plane stats), so it gets
                // the preview-class cap (<=1280x960), not a 1080p frame:
                // full-rate preview must not pay for sensor-class YUV.
                analysis = if (hasAnalysisConsumer) selectAnalysisSize(snapshot) else null,
                previewMaxPixels = LIMITED_STREAM_MAX_PIXELS,
            )
        }
        return SessionStreamPlan(
            jpeg = jpeg,
            jpegR = if (ultraHdrEnabled && snapshot.supportsJpegR) {
                selectJpegRSize(snapshot, includeHighResolution = allowHighResolutionStill)
            } else {
                null
            },
            ring = if (ringEnabled) selectRingSize(snapshot) else null,
            raw = if (rawEnabled) selectRawRingSize(snapshot) else null,
            analysis = if (hasAnalysisConsumer) selectAnalysisSize(snapshot) else null,
            previewMaxPixels = null,
        )
    }

    /**
     * [selectPreviewSize] for a request expressed in *view* (display)
     * coordinates against [supported] sizes in *sensor* coordinates.
     *
     * Supported sizes are always sensor-oriented (a phone sensor lists
     * 1440x1080, never 1080x1440), while the TextureView request is
     * display-oriented (a 3:4 portrait box is 1080x1440). Comparing those
     * aspects directly makes a square size (aspect 1.0, distance 0.25
     * from 0.75) beat the sensor's native 4:3 (1.333, distance 0.583):
     * on Pixel 9 Pro the preview then streamed 1080x1080 into a 1344x1792
     * box — the HAL square-crops the 4:3 frame and the fill transform
     * crops it again, showing ~56% of the captured frame area (a 1.33x
     * tighter framing than the still). When the relative rotation swaps
     * the axes (90/270), the request is swapped into sensor coordinates
     * first, so aspect matching happens in one coordinate space.
     */
    fun selectPreviewSizeForView(
        requested: FrameSize,
        supported: List<FrameSize>,
        sensorOrientationDegrees: Int,
        displayRotationDegrees: Int,
        facing: com.vayunmathur.camera.domain.LensFacing?,
    ): FrameSize? {
        val rotation = com.vayunmathur.camera.domain.AnalysisRotation.rotationDegrees(
            sensorOrientationDegrees, displayRotationDegrees, facing,
        )
        val oriented = if (rotation == 90 || rotation == 270) {
            FrameSize(requested.height, requested.width)
        } else {
            requested
        }
        return selectPreviewSize(oriented, supported)
    }

    /**
     * The preview size one session will actually configure for
     * [requested]: [supportedPreviewSizes] capped at 1080p on every
     * hardware level (the LIMITED guaranteed-combination ceiling from
     * [planSessionStreams]; on FULL/LEVEL_3 a covering size for a
     * high-density screen is ~3264x1836, which costs ISP bandwidth and
     * power for no visible gain on a phone viewfinder), then
     * [selectPreviewSizeForView] (the request
     * is a view size; supported sizes are sensor-oriented). This is the
     * single selection both the session (validation) and the preview
     * surface (buffer pinning in `PreviewSurfaceBridge`) must agree on —
     * if the surface pins a different size than the session selected, the
     * HAL stream and the TextureView buffer disagree and the view
     * stretches. Null only when the lens reports no preview sizes at all.
     */
    fun selectSessionPreviewSize(
        requested: FrameSize,
        snapshot: LensCharacteristicsSnapshot,
        displayRotationDegrees: Int = 0,
    ): FrameSize? {
        val allSupported = supportedPreviewSizes(snapshot)
        val supported = if (requested.aspect < 1.6f) {
            // Taller-than-16:9 (open gate / 4:3): cap the long edge so the preview
            // stays as wide as a 16:9 stream (e.g. 1920x1440 for 4:3 instead of
            // 1440x1080 which is narrower than 1920x1080).
            allSupported.filter { maxOf(it.width, it.height) <= RECORDING_PREVIEW_MAX_WIDTH }
        } else {
            allSupported.filter { it.area.toLong() <= LIMITED_STREAM_MAX_PIXELS }
        }.ifEmpty { allSupported }
        return selectPreviewSizeForView(
            requested, supported,
            snapshot.sensorOrientationDegrees, displayRotationDegrees, snapshot.lensFacing,
        )
    }

    /** The rejection for [requested], or null when a size can be selected. */
    fun rejectionFor(
        requested: FrameSize,
        supported: List<FrameSize>,
    ): PreviewSizeRejection? = when {
        supported.isEmpty() -> PreviewSizeRejection.NoSupportedSizes
        selectPreviewSize(requested, supported) == null ->
            PreviewSizeRejection.Unsupported(requested)
        else -> null
    }
}
