package com.vayunmathur.camera.platform.camera2

import android.media.MediaExtractor
import android.media.MediaFormat
import com.vayunmathur.library.log.Log
import java.io.File

/**
 * Piece-6 read-back: walk the muxed video samples and prove slow playback
 * via [SloMoStretchMath].
 */
internal fun sloMoOutputIsStretched(
    file: File,
    selection: HighSpeedSelection?,
    wallMs: Long,
): Boolean {
    val sel = selection ?: return false
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        var videoTrack = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) { videoTrack = i; break }
        }
        if (videoTrack < 0) return false
        extractor.selectTrack(videoTrack)
        var frames = 0
        var firstPtsUs = -1L
        var lastPtsUs = -1L
        while (true) {
            val pts = extractor.sampleTime
            if (pts < 0) break
            if (firstPtsUs < 0) firstPtsUs = pts
            lastPtsUs = pts
            frames++
            if (!extractor.advance()) break
        }
        SloMoStretchMath.isStretched(
            frameCount = frames,
            firstPtsUs = firstPtsUs,
            lastPtsUs = lastPtsUs,
            playbackFps = sel.playbackFps,
            wallDurationMs = wallMs,
        )
    } catch (e: Exception) {
        Log.error("Camera2SloMoPreview", "slo-mo read-back failed", e)
        false
    } finally {
        extractor.release()
    }
}
