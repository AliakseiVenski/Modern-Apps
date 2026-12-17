package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest

/**
 * How much stabilization the constant-frame-rate request asks for. NO_OIS turns OIS off too,
 * OFF keeps OIS and smart EIS off, EIS also turns video stabilization on.
 */
enum class ConstantFpsStabilization {
    NO_OIS,
    OFF,
    EIS,
}

/** What a tunable vendor key does: the stock value, left out, or the opposite value. */
enum class VendorKeyMode { STOCK, NOT_SENT, FLIPPED }

/**
 * Vendor keys of the stock Motorola camera. With the Constant FPS toggle on, [KEYS] are written
 * with stock values; [OTHER_KEYS] are written too, each per its [VendorKeyMode] set in Settings.
 * With the toggle off nothing is written. Only keys the lens lists are written.
 */
object ConstantFpsVendorKeys {
    const val IQ_DYNAMIC_FPS_ENABLE = "com.lenovo.moto.control.IQdynamicFPS_enable"
    const val DYNAMIC_FPS_CONFIG = "org.codeaurora.qcamera3.sessionParameters.dynamicFPSConfig"
    const val IS_MOTCAMERA2 = "com.lenovo.moto.clientapp.is_motcamera2"
    const val CURRENT_MODE = "com.lenovo.moto.clientapp.current_mode"
    const val VSTAB_SMART_EIS_ENABLE = "com.lenovo.moto.control.vstab_smarteis_enable"
    const val SAT_FALLBACK_W2UW = "com.lenovo.moto.SATFallback.W2UW"
    const val SUPER_ZOOM = "com.lenovo.moto.control.super_zoom"
    const val EXTENDED_MAX_ZOOM = "org.codeaurora.qcamera3.sessionParameters.ExtendedMaxZoom"

    /** Not a vendor key: the face detection FULL the stock request carries. */
    const val FACE_DETECT = "statistics.faceDetectMode"

    /** Written with stock values while Constant FPS is on. */
    val KEYS: Set<String> = setOf(IQ_DYNAMIC_FPS_ENABLE, DYNAMIC_FPS_CONFIG, CURRENT_MODE)

    /** Written while Constant FPS is on, per the Settings rows. */
    val OTHER_KEYS: Set<String> =
        setOf(IS_MOTCAMERA2, VSTAB_SMART_EIS_ENABLE, SAT_FALLBACK_W2UW, SUPER_ZOOM, EXTENDED_MAX_ZOOM)

    /** Settings rows, always shown: the key and whether it has a flipped value (else on/off only). */
    val TUNABLE: List<Pair<String, Boolean>> = listOf(
        IS_MOTCAMERA2 to true,
        VSTAB_SMART_EIS_ENABLE to true,
        SAT_FALLBACK_W2UW to true,
        SUPER_ZOOM to true,
        EXTENDED_MAX_ZOOM to true,
        FACE_DETECT to false,
    )

    /** Persisted form of the non-stock modes: `name=MODE;name=MODE`. */
    fun encodeModes(modes: Map<String, VendorKeyMode>): String =
        modes.filterValues { it != VendorKeyMode.STOCK }.entries.joinToString(";") { "${it.key}=${it.value.name}" }

    fun decodeModes(text: String): Map<String, VendorKeyMode> {
        val names = TUNABLE.map { it.first }
        return text.split(';').mapNotNull { part ->
            val (name, mode) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            val parsed = runCatching { VendorKeyMode.valueOf(mode) }.getOrNull() ?: return@mapNotNull null
            if (name in names) name to parsed else null
        }.toMap()
    }

    /**
     * What one constant-fps stream at [fps] writes. [keys] are the listed ones among [KEYS] and [OTHER_KEYS];
     * [eis] and [noOis] say whether the stabilization choice turns those on (the lens supports them).
     */
    data class Values(
        val fps: Int,
        val keys: Set<String>,
        val stabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
        val eis: Boolean = false,
        val noOis: Boolean = false,
        val faceDetect: Boolean = false,
        val modes: Map<String, VendorKeyMode> = emptyMap(),
    )

    /** [Values] for a constant-fps stream, or null when the toggle is off or the lens lists none. */
    fun valuesFor(
        constantFps: Boolean,
        fps: Int?,
        snapshot: LensCharacteristicsSnapshot,
        stabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
        modes: Map<String, VendorKeyMode> = emptyMap(),
    ): Values? {
        if (!constantFps || fps == null) return null
        val keys = snapshot.constantFpsVendorKeys.intersect(KEYS + OTHER_KEYS)
        if (keys.isEmpty()) return null
        return Values(
            fps = fps,
            keys = keys,
            stabilization = stabilization,
            eis = stabilization == ConstantFpsStabilization.EIS &&
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in snapshot.videoStabilizationModes,
            noOis = stabilization == ConstantFpsStabilization.NO_OIS &&
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF in snapshot.opticalStabilizationModes,
            faceDetect = CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in snapshot.faceDetectModes,
            modes = modes,
        )
    }

    /** The [DYNAMIC_FPS_CONFIG] value for [fps], as the stock app sends it. */
    fun dynamicFpsConfig(fps: Int): FloatArray = floatArrayOf(2f, minOf(30, fps).toFloat(), fps.toFloat())

    /** Keys whose rejection was already logged: a repeating request would repeat the line. */
    private val loggedFailures = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Writes [values] onto this builder. A key the framework rejects is skipped, never thrown,
     * and logged once per key (`ConstantFps` tag). Types are the stock request's.
     */
    fun CaptureRequest.Builder.applyConstantFps(values: Values) {
        setVendor(values, IQ_DYNAMIC_FPS_ENABLE, Int::class.javaObjectType, 0, 1)
        setVendor(values, DYNAMIC_FPS_CONFIG, FloatArray::class.java, dynamicFpsConfig(values.fps))
        setVendor(values, IS_MOTCAMERA2, Byte::class.javaObjectType, 1.toByte(), 0.toByte())
        setVendor(values, CURRENT_MODE, Int::class.javaObjectType, 1, 0)
        val smartEis = if (values.stabilization == ConstantFpsStabilization.EIS) 1 else 0
        setVendor(values, VSTAB_SMART_EIS_ENABLE, Int::class.javaObjectType, smartEis, 1 - smartEis)
        // Explicit zeros the stock request carries; unset, the HAL applies its own defaults.
        setVendor(values, SAT_FALLBACK_W2UW, Byte::class.javaObjectType, 0.toByte(), 1.toByte())
        setVendor(values, SUPER_ZOOM, Byte::class.javaObjectType, 0.toByte(), 1.toByte())
        setVendor(values, EXTENDED_MAX_ZOOM, Int::class.javaObjectType, 0, 1)
        if (values.faceDetect && values.modes[FACE_DETECT] != VendorKeyMode.NOT_SENT) {
            set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL)
        }
        if (values.noOis) {
            set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        }
        if (values.eis) {
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
        }
    }

    private fun <T : Any> CaptureRequest.Builder.setVendor(
        values: Values,
        name: String,
        type: Class<T>,
        value: T,
        flipped: T = value,
    ) {
        if (name !in values.keys) return
        val sent = when (values.modes[name] ?: VendorKeyMode.STOCK) {
            VendorKeyMode.STOCK -> value
            VendorKeyMode.NOT_SENT -> return
            VendorKeyMode.FLIPPED -> flipped
        }
        runCatching { set(CaptureRequest.Key(name, type), sent) }.onFailure { logRejected(name, it) }
    }

    private fun logRejected(key: String, error: Throwable) {
        if (loggedFailures.add(key)) {
            com.vayunmathur.library.log.Log.status("ConstantFps", "request key $key rejected: $error")
        }
    }
}
