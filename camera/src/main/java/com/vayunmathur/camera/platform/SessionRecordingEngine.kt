package com.vayunmathur.camera.platform

import com.vayunmathur.camera.platform.camera2.Camera2Session
import com.vayunmathur.camera.platform.camera2.setEncoderActive
import com.vayunmathur.library.log.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One take recorded through the viewfinder session: [core]'s encoder surface is already a configured
 * output of [session], so starting only starts the codec, muxer and audio and adds that surface to the
 * repeating request. The session keeps the camera device the whole time; this engine opens nothing.
 * [onSpent] runs once the take is finalized, when [core] (one take per core) can be released.
 */
internal class SessionRecordingEngine(
    val core: Camera2RecordingCore,
    private val session: Camera2Session,
    private val orientationDegrees: Int,
    private val audioEnabled: Boolean,
    private val awbLock: Boolean = false,
    private val onSpent: () -> Unit,
) : VideoRecordingEngine {
    private var outputFile: File? = null
    private var finalized: ((VideoRecordingOutcome) -> Unit)? = null

    @Volatile private var running = false

    override fun start(request: VideoRecordingRequest, onFinalized: (VideoRecordingOutcome) -> Unit) {
        outputFile = request.outputFile
        finalized = onFinalized
        core.setupMuxerAndAudio(request.outputFile, orientationDegrees, audioEnabled)
        core.startVideoCodec()
        core.markSessionStreaming()
        core.startDrain()
        core.startAudio()
        running = true
        session.setEncoderActive(true, lockAwb = awbLock)
    }

    /** Blocks until the muxer is finalized: call off the main thread. */
    override fun stop() {
        if (!running) return
        running = false
        val file = outputFile
        val done = finalized
        finalized = null
        // End of stream only once the request no longer targets the encoder.
        val requestApplied = CountDownLatch(1)
        session.setEncoderActive(false) { requestApplied.countDown() }
        requestApplied.await(REQUEST_WAIT_MS, TimeUnit.MILLISECONDS)
        try {
            core.signalVideoEos()
            core.stopAudio()
            core.joinDrainAndAudio()
            core.finishMuxer()
        } catch (e: IllegalStateException) {
            Log.error("SessionRecording", "stop() failed", e)
        }
        onSpent()
        if (file == null || done == null) return
        val validation = Camera2VideoRecordingEngine.validateOutput(file)
        if (validation.readable) {
            done(VideoRecordingOutcome(file))
        } else {
            file.delete()
            done(VideoRecordingOutcome(file, IllegalStateException("Read-back validation failed: $validation")))
        }
    }

    private companion object {
        const val REQUEST_WAIT_MS = 500L
    }
}
