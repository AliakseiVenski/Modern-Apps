package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CaptureRequest

/**
 * Constant video frame rate on Qualcomm/Motorola HALs, done the way the stock
 * Motorola camera does it (read from its live request in `dumpsys media.camera`):
 * plain AE with the fixed `CONTROL_AE_TARGET_FPS_RANGE`, plus two vendor keys.
 * Without them the HAL drops the frame rate in the dark even with a fixed range
 * (while recording, and on the ultrawide/tele sensors in preview too).
 *
 * - [IQ_DYNAMIC_FPS_ENABLE] = 0: Motorola's "IQ dynamic FPS" (low-light frame rate drop) off.
 * - [DYNAMIC_FPS_CONFIG] = [2, 30, fps]: the stock app's value at 60 fps was [2, 30, 60];
 *   the first number's meaning is unknown and copied as is.
 *
 * Both are request keys and session keys on these HALs, so they are set on the
 * session parameters and on every repeating request. Only keys the lens lists
 * ([LensCharacteristicsSnapshot.constantFpsVendorKeys]) are written, so other
 * devices never see them.
 */
object ConstantFpsVendorKeys {
    const val IQ_DYNAMIC_FPS_ENABLE = "com.lenovo.moto.control.IQdynamicFPS_enable"
    const val DYNAMIC_FPS_CONFIG = "org.codeaurora.qcamera3.sessionParameters.dynamicFPSConfig"

    val NAMES: Set<String> = setOf(IQ_DYNAMIC_FPS_ENABLE, DYNAMIC_FPS_CONFIG)

    /** What one video stream at [fps] writes; [keys] are the listed ones among [NAMES]. */
    data class Values(val fps: Int, val keys: Set<String>)

    /** [Values] for a constant-fps video stream, or null when off or the lens lists none. */
    fun valuesFor(constantFps: Boolean, fps: Int?, snapshot: LensCharacteristicsSnapshot): Values? =
        if (constantFps && fps != null && snapshot.constantFpsVendorKeys.isNotEmpty()) {
            Values(fps, snapshot.constantFpsVendorKeys)
        } else {
            null
        }

    /** The [DYNAMIC_FPS_CONFIG] value for [fps], as the stock app sends it. */
    fun dynamicFpsConfig(fps: Int): FloatArray = floatArrayOf(2f, minOf(30, fps).toFloat(), fps.toFloat())

    /** Keys whose rejection was already logged: a repeating request would repeat the line. */
    private val loggedFailures = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Writes [values] onto this builder. A key the framework rejects is skipped, never thrown,
     * and logged once per key (`ConstantFps` tag) so a silent miss is visible in logcat.
     */
    fun CaptureRequest.Builder.applyConstantFps(values: Values) {
        if (IQ_DYNAMIC_FPS_ENABLE in values.keys) {
            runCatching { set(CaptureRequest.Key(IQ_DYNAMIC_FPS_ENABLE, Int::class.javaObjectType), 0) }
                .onFailure { logRejected(IQ_DYNAMIC_FPS_ENABLE, it) }
        }
        if (DYNAMIC_FPS_CONFIG in values.keys) {
            runCatching {
                set(CaptureRequest.Key(DYNAMIC_FPS_CONFIG, FloatArray::class.java), dynamicFpsConfig(values.fps))
            }.onFailure { logRejected(DYNAMIC_FPS_CONFIG, it) }
        }
    }

    private fun logRejected(key: String, error: Throwable) {
        if (loggedFailures.add(key)) {
            com.vayunmathur.library.log.Log.status("ConstantFps", "request key $key rejected: $error")
        }
    }
}
