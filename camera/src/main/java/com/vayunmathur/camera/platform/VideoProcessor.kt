package com.vayunmathur.camera.platform

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import com.vayunmathur.library.log.Log
import java.io.File

/** Offline video post-processing helpers, such as timelapse speed adjustment. */
object VideoProcessor {
    /** Sample buffer size (2MB); no-video-track sentinel. */
    private const val SAMPLE_BUFFER_BYTES = 2 * 1024 * 1024
    private const val NO_TRACK = -1
    private const val TIMELAPSE_OUTPUT_FPS = 30
    private const val DEQUEUE_TIMEOUT_US = 10_000L

    /**
     * Speeds a recording up by [speedFactor] into a normal 30 fps video:
     * keeps every `speedFactor`-th decoded frame and re-encodes on the GPU,
     * so the output timeline stays at 30 fps instead of packing hundreds of
     * frames into one second (players show those as a slideshow).
     */
    fun adjustSpeed(inputFile: File, outputFile: File, speedFactor: Float) {
        val speed = speedFactor.toInt().coerceAtLeast(1)
        val rotation = readRotation(inputFile)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(inputFile.path)
            val videoTrack = findVideoTrack(extractor)
            if (videoTrack == NO_TRACK) {
                throw java.io.IOException("Timelapse input has no video track")
            }
            extractor.selectTrack(videoTrack)
            val trackFormat = extractor.getTrackFormat(videoTrack)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw java.io.IOException("Timelapse input track has no mime")
            val width = trackFormat.getInteger(MediaFormat.KEY_WIDTH)
            val height = trackFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val sourceBitrate = if (trackFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_BIT_RATE)
            } else {
                0
            }
            val bitrate = sourceBitrate.takeIf { it > 0 }
                ?: maxOf(8_000_000, width * height * 2)

            val enc = MediaCodec.createEncoderByType(mime).apply {
                val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, TIMELAPSE_OUTPUT_FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            encoder = enc
            val surface = enc.createInputSurface()
            enc.start()

            val dec = MediaCodec.createDecoderByType(mime).apply {
                configure(trackFormat, surface, null, 0)
                start()
            }
            decoder = dec

            val out = MediaMuxer(outputFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                setOrientationHint(rotation)
            }
            muxer = out
            transcode(extractor, dec, enc, out, speed)
            try {
                out.stop()
            } catch (e: IllegalStateException) {
                deleteQuietly(outputFile)
                throw java.io.IOException("Failed to finalize timelapse output", e)
            }
        } finally {
            decoder?.let { codec ->
                try { codec.stop() } catch (e: IllegalStateException) { Log.debug(TAG, "decoder.stop failed", e) }
                try { codec.release() } catch (e: IllegalStateException) { Log.debug(TAG, "decoder.release failed", e) }
            }
            encoder?.let { codec ->
                try { codec.stop() } catch (e: IllegalStateException) { Log.debug(TAG, "encoder.stop failed", e) }
                try { codec.release() } catch (e: IllegalStateException) { Log.debug(TAG, "encoder.release failed", e) }
            }
            muxer?.let { m ->
                try { m.release() } catch (e: IllegalStateException) { Log.debug(TAG, "muxer.release failed", e) }
            }
            try { extractor.release() } catch (e: IllegalStateException) { Log.debug(TAG, "extractor.release failed", e) }
        }
    }

    private fun transcode(
        extractor: MediaExtractor,
        decoder: MediaCodec,
        encoder: MediaCodec,
        muxer: MediaMuxer,
        speed: Int,
    ) {
        val decoderInfo = MediaCodec.BufferInfo()
        val encoderInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var decoderDone = false
        var encoderDone = false
        var inputFrames = 0L
        var outputFrames = 0L
        var muxerTrack = -1
        var muxerStarted = false
        while (!encoderDone) {
            if (!inputDone) {
                val inIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                if (inIndex >= 0) {
                    val input = decoder.getInputBuffer(inIndex)
                    if (input == null) {
                        decoder.queueInputBuffer(inIndex, 0, 0, 0, 0)
                    } else {
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
            }
            if (!decoderDone) {
                val outIndex = decoder.dequeueOutputBuffer(decoderInfo, DEQUEUE_TIMEOUT_US)
                if (outIndex >= 0) {
                    val eos = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (eos) {
                        decoder.releaseOutputBuffer(outIndex, false)
                        decoderDone = true
                        encoder.signalEndOfInputStream()
                    } else {
                        val keep = inputFrames % speed == 0L
                        inputFrames++
                        if (keep) {
                            val ptsUs = outputFrames * 1_000_000L / TIMELAPSE_OUTPUT_FPS
                            outputFrames++
                            decoder.releaseOutputBuffer(outIndex, ptsUs * 1_000L)
                        } else {
                            decoder.releaseOutputBuffer(outIndex, false)
                        }
                    }
                }
            }
            while (true) {
                val outIndex = encoder.dequeueOutputBuffer(encoderInfo, 0)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        muxerTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (outIndex >= 0) {
                    if (encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        encoderInfo.size = 0
                    }
                    if (encoderInfo.size > 0 && muxerStarted) {
                        val buffer = encoder.getOutputBuffer(outIndex)
                        if (buffer != null) {
                            buffer.position(encoderInfo.offset)
                            buffer.limit(encoderInfo.offset + encoderInfo.size)
                            muxer.writeSampleData(muxerTrack, buffer, encoderInfo)
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        encoderDone = true
                        break
                    }
                } else {
                    break
                }
            }
        }
    }

    /** Reads the source rotation metadata; 0 when unavailable. */
    private fun readRotation(inputFile: File): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputFile.path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
        } catch (e: IllegalArgumentException) {
            Log.debug(TAG, "readRotation failed for ${inputFile.name}", e)
            0
        } catch (e: IllegalStateException) {
            Log.debug(TAG, "readRotation failed for ${inputFile.name}", e)
            0
        } finally {
            try {
                retriever.release()
            } catch (e: IllegalStateException) {
                Log.debug(TAG, "retriever.release failed", e)
            } catch (e: java.io.IOException) {
                Log.debug(TAG, "retriever.release failed", e)
            }
        }
    }

    /** Finds the first video track without adding it to a muxer; NO_TRACK when absent. */
    private fun findVideoTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("video/")) return i
        }
        return NO_TRACK
    }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (e: SecurityException) {
            Log.debug(TAG, "Failed to delete ${file.name}", e)
        }
    }

    private const val TAG = "VideoProcessor"

    /** Presentation timestamp after the speed remap (pts / speedFactor). Pure for unit tests. */
    internal fun remappedPtsUs(sampleTimeUs: Long, speedFactor: Float): Long =
        (sampleTimeUs.toDouble() / speedFactor).toLong()

    /**
     * Sample buffer size: the fixed floor, grown to the encoder's declared
     * max input size when larger.
     */
    internal fun sampleBufferSize(maxInputSize: Int): Int =
        maxOf(SAMPLE_BUFFER_BYTES, maxInputSize)
}
