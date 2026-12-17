package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest

/**
 * How much stabilization the constant-frame-rate request asks for. The stock Motorola recording
 * request has both on; the options exist because EIS crops the frame (viewfinder zoomed in about
 * 1.5-2x on a first test) and may cause hitches, and it is not known which setting holds the rate.
 */
enum class ConstantFpsStabilization {
    /**
     * No stabilization at all: OIS (the optical, lens-shift stabilizer only the main lens has)
     * explicitly off too. The main lens alone stutters and chirps in the dark; this tests whether
     * OIS is the cause.
     */
    NO_OIS,

    /** No EIS, smart EIS key 0; OIS stays at the camera's default (on). */
    OFF,

    /** Smart EIS key plus `CONTROL_VIDEO_STABILIZATION_MODE_ON` (what the stock app sends). */
    EIS,
}

/** What a tunable constant-fps request key does: the stock value, left out, or the opposite value. */
enum class VendorKeyMode { STOCK, NOT_SENT, FLIPPED }

/**
 * Constant video frame rate on Qualcomm/Motorola HALs, done the way the stock
 * Motorola camera does it: the settings below are what its live recording request
 * carried in `dumpsys media.camera` (plain AE, fixed `CONTROL_AE_TARGET_FPS_RANGE`
 * and these). In the same dark scene the stock app held 1/60 s at ISO 2202 while
 * this app, with only the first two keys, still stretched to 1/33 s at ISO 798,
 * so the rest is written too as one stock-like request, to be narrowed down by test:
 *
 * - [IQ_DYNAMIC_FPS_ENABLE] = 0: Motorola's "IQ dynamic FPS" (low-light frame rate drop) off.
 * - [DYNAMIC_FPS_CONFIG] = [2, 30, fps]: the stock value at 60 fps was [2, 30, 60];
 *   the first number's meaning is unknown and copied as is.
 * - [IS_MOTCAMERA2] = 1, [CURRENT_MODE] = 1: tell the HAL its client is the Motorola camera
 *   in video mode (the stock request carries both; the HAL may tune video AE by them).
 * - [VSTAB_SMART_EIS_ENABLE] = 1 and `CONTROL_VIDEO_STABILIZATION_MODE_ON`: the stock app
 *   records with EIS, which usually caps the exposure per frame. Cost: EIS crops the
 *   frame a little.
 * - [SAT_FALLBACK_W2UW], [SUPER_ZOOM], [EXTENDED_MAX_ZOOM] = 0 and face detection FULL: also in
 *   the stock request and absent from this app's. With face detection off (scene mode
 *   FACE_PRIORITY) auto exposure flapped CONVERGED/SEARCHING with a ~100 ms frame gap on each
 *   re-search; the stock app's stays converged.
 *
 * All are request keys and session keys on these HALs, so they are set on the
 * session parameters and on every repeating request. Only keys the lens lists
 * ([LensCharacteristicsSnapshot.constantFpsVendorKeys]) are written, so other
 * devices never see them.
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

    /** Not a vendor key: the face detection FULL the stock request carries, tunable with the keys. */
    const val FACE_DETECT = "statistics.faceDetectMode"

    val NAMES: Set<String> = setOf(
        IQ_DYNAMIC_FPS_ENABLE, DYNAMIC_FPS_CONFIG, IS_MOTCAMERA2, CURRENT_MODE, VSTAB_SMART_EIS_ENABLE,
        SAT_FALLBACK_W2UW, SUPER_ZOOM, EXTENDED_MAX_ZOOM,
    )

    /** What Settings lists to test one by one: the key and whether it has a flipped value (else on/off only). */
    val TUNABLE: List<Pair<String, Boolean>> = listOf(
        IQ_DYNAMIC_FPS_ENABLE to true, DYNAMIC_FPS_CONFIG to false, IS_MOTCAMERA2 to true,
        CURRENT_MODE to true, VSTAB_SMART_EIS_ENABLE to true, SAT_FALLBACK_W2UW to true,
        SUPER_ZOOM to true, EXTENDED_MAX_ZOOM to true, FACE_DETECT to false,
    )

    /** Persisted form of the non-stock modes: `name=MODE;name=MODE`. */
    fun encodeModes(modes: Map<String, VendorKeyMode>): String =
        modes.filterValues { it != VendorKeyMode.STOCK }.entries.joinToString(";") { "${it.key}=${it.value.name}" }

    fun decodeModes(text: String): Map<String, VendorKeyMode> = text.split(';').mapNotNull { part ->
        val (name, mode) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        runCatching { VendorKeyMode.valueOf(mode) }.getOrNull()?.takeIf { name in TUNABLE.map { t -> t.first } }
            ?.let { name to it }
    }.toMap()

    /**
     * What one video stream at [fps] writes; [keys] are the listed ones among [NAMES];
     * [stabilization] is the user's choice (see [ConstantFpsStabilization]); [eis] is whether
     * it also turns `CONTROL_VIDEO_STABILIZATION_MODE_ON` on (the lens supports it).
     */
    data class Values(
        val fps: Int,
        val keys: Set<String>,
        val stabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
        val eis: Boolean = false,
        val noOis: Boolean = false,
        /** Also turns face detection FULL on (the stock request does, mine had it off). */
        val faceDetect: Boolean = false,
        /** Per-key overrides for testing; a key not listed sends its stock value. */
        val modes: Map<String, VendorKeyMode> = emptyMap(),
    )

    /** [Values] for a constant-fps video stream, or null when off or the lens lists none. */
    fun valuesFor(
        constantFps: Boolean,
        fps: Int?,
        snapshot: LensCharacteristicsSnapshot,
        stabilization: ConstantFpsStabilization = ConstantFpsStabilization.OFF,
        modes: Map<String, VendorKeyMode> = emptyMap(),
    ): Values? =
        if (constantFps && fps != null && snapshot.constantFpsVendorKeys.isNotEmpty()) {
            Values(
                fps,
                snapshot.constantFpsVendorKeys,
                stabilization,
                eis = stabilization == ConstantFpsStabilization.EIS &&
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in snapshot.videoStabilizationModes,
                noOis = stabilization == ConstantFpsStabilization.NO_OIS &&
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF in snapshot.opticalStabilizationModes,
                faceDetect = CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in snapshot.faceDetectModes,
                modes = modes,
            )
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
     * The types are the stock request's: `is_motcamera2` is a byte, the others int32 or float[3].
     */
    fun CaptureRequest.Builder.applyConstantFps(values: Values) {
        setVendor(values, IQ_DYNAMIC_FPS_ENABLE, Int::class.javaObjectType, 0, 1)
        setVendor(values, DYNAMIC_FPS_CONFIG, FloatArray::class.java, dynamicFpsConfig(values.fps))
        setVendor(values, IS_MOTCAMERA2, Byte::class.javaObjectType, 1.toByte(), 0.toByte())
        setVendor(values, CURRENT_MODE, Int::class.javaObjectType, 1, 0)
        val smartEis = if (values.stabilization == ConstantFpsStabilization.OFF ||
            values.stabilization == ConstantFpsStabilization.NO_OIS
        ) {
            0
        } else {
            1
        }
        setVendor(values, VSTAB_SMART_EIS_ENABLE, Int::class.javaObjectType, smartEis, 1 - smartEis)
        // Explicit zeros the stock request carries: Motorola's wide-to-ultrawide camera fallback and
        // super zoom, and the extended max zoom; unset, the HAL applies its own defaults.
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
