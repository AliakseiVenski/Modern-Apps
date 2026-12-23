package com.vayunmathur.camera.platform.camera2

import android.hardware.camera2.CaptureRequest

/**
 * Vendor keys the stock Motorola camera puts on its slow-motion (constrained high-speed) requests.
 * `current_mode = 3` is the stock slow-motion app mode and the rest are its stock values; keys the
 * framework rejects are skipped, never thrown.
 */
object SlomoVendorKeys {
    const val IS_MOTC_APP = "com.lenovo.moto.clientapp.is_motcamera2"
    const val CURRENT_MODE = "com.lenovo.moto.clientapp.current_mode"
    const val IS_PRO_MODE = "com.lenovo.moto.clientapp.is_pro_mode"
    const val IS_MACRO_MODE = "com.lenovo.moto.clientapp.is_macro_mode"
    const val SCENE_MODE = "com.lenovo.moto.control.scene_mode"
    const val MOTION_CAPTURE = "com.lenovo.moto.control.motion_capture"
    const val SUPER_ZOOM = "com.lenovo.moto.control.super_zoom"
    const val ADRC_ENABLE = "com.lenovo.moto.adrc.enable"
    const val ARC_PT_DATA_USE_FLAG = "com.lenovo.moto.arc.pt.data.useFlag"
    const val ARC_PT_DATA_PT_TYPE = "com.lenovo.moto.arc.pt.data.ptType"
    const val ARC_ST_DATA_ENABLED = "com.lenovo.moto.arc.st.data.enabled"
    const val POSTPROC_EV_FRAME_NUMBER = "com.lenovo.moto.postproc.ev_frame_number"
    const val POSTPROC_USE_CUSTOM_ZSL = "com.lenovo.moto.postproc.use_custom_zsl"
    const val POSTPROC_FRAME_INDEX = "com.lenovo.moto.postproc.frame_index"

    fun applyTo(builder: CaptureRequest.Builder) {
        set(builder, IS_MOTC_APP, Byte::class.javaObjectType, 1.toByte())
        set(builder, CURRENT_MODE, Int::class.javaObjectType, 3)
        set(builder, IS_PRO_MODE, Byte::class.javaObjectType, 0.toByte())
        set(builder, IS_MACRO_MODE, Byte::class.javaObjectType, 0.toByte())
        set(builder, SCENE_MODE, Byte::class.javaObjectType, 0.toByte())
        set(builder, MOTION_CAPTURE, Byte::class.javaObjectType, 0.toByte())
        set(builder, SUPER_ZOOM, Byte::class.javaObjectType, 0.toByte())
        set(builder, ADRC_ENABLE, Byte::class.javaObjectType, 1.toByte())
        set(builder, ARC_PT_DATA_USE_FLAG, Byte::class.javaObjectType, 0.toByte())
        set(builder, ARC_PT_DATA_PT_TYPE, Byte::class.javaObjectType, 255.toByte())
        set(builder, ARC_ST_DATA_ENABLED, Byte::class.javaObjectType, 0.toByte())
        set(builder, POSTPROC_EV_FRAME_NUMBER, Byte::class.javaObjectType, 0.toByte())
        set(builder, POSTPROC_USE_CUSTOM_ZSL, Byte::class.javaObjectType, 0.toByte())
        set(builder, POSTPROC_FRAME_INDEX, Int::class.javaObjectType, 0)
    }

    private fun <T : Any> set(builder: CaptureRequest.Builder, name: String, type: Class<T>, value: T) {
        runCatching { builder.set(CaptureRequest.Key(name, type), value) }
    }
}
