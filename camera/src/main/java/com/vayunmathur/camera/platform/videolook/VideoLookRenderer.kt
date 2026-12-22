package com.vayunmathur.camera.platform.videolook

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.vayunmathur.camera.domain.VideoLook
import com.vayunmathur.library.log.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GL stage between the camera and the video encoder. The camera writes into [inputSurface] (a
 * [SurfaceTexture]); every frame is drawn through the look shader into [encoderSurface] on a
 * dedicated GL thread, so the recorded pixels carry the look. [look] is read per frame, so
 * changes apply to a take already running. [start] returns false when GL setup fails and the
 * caller then feeds the encoder directly.
 */
internal class VideoLookRenderer(
    private val width: Int,
    private val height: Int,
    private val encoderSurface: Surface,
    private val look: () -> VideoLook,
) {
    private val thread = HandlerThread("VideoLookRenderer")
    private var handler: Handler? = null
    private val released = AtomicBoolean(false)

    @Volatile var inputSurface: Surface? = null
        private set

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var surfaceTexture: SurfaceTexture? = null
    private var program = 0
    private var textureId = 0
    private var finished = false
    private val stMatrix = FloatArray(MATRIX_SIZE)
    private val quad = ByteBuffer.allocateDirect(QUAD.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(QUAD).position(0) }

    fun start(): Boolean {
        thread.start()
        val h = Handler(thread.looper)
        handler = h
        val done = CountDownLatch(1)
        var ok = false
        h.post {
            ok = runCatching { setup(h) }.onFailure { Log.error(TAG, "GL setup failed", it) }.isSuccess
            done.countDown()
        }
        if (!done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS) || !ok) {
            release()
            return false
        }
        return true
    }

    /** Renders the frames already queued, then ignores later ones. Call before signalling encoder EOS. */
    fun finish() {
        val h = handler ?: return
        val done = CountDownLatch(1)
        if (h.post { finished = true; done.countDown() }) done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        val h = handler
        if (h != null) {
            val done = CountDownLatch(1)
            if (h.post { teardown(); done.countDown() }) done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        thread.quitSafely()
    }

    private fun setup(h: Handler) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0)) { "EGL init failed" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) {
            "no recordable EGL config"
        }
        val config = configs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "EGL context failed" }
        eglSurface = EGL14.eglCreateWindowSurface(display, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "EGL window surface failed" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val texture = SurfaceTexture(textureId).apply { setDefaultBufferSize(width, height) }
        texture.setOnFrameAvailableListener({ draw() }, h)
        surfaceTexture = texture
        inputSurface = Surface(texture)
    }

    private fun draw() {
        val texture = surfaceTexture ?: return
        if (finished || released.get()) return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(stMatrix)
            val l = look()
            val gains = l.channelGains
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uStMatrix"), 1, false, stMatrix, 0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uExposure"), l.exposureGain)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uContrast"), l.contrastFactor)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uSaturation"), l.saturationFactor)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uBalance"), gains[0], gains[1], gains[2])
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uVignette"), l.vignette)
            val position = GLES20.glGetAttribLocation(program, "aPosition")
            val texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
            quad.position(0)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, STRIDE, quad)
            GLES20.glEnableVertexAttribArray(position)
            quad.position(2)
            GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, STRIDE, quad)
            GLES20.glEnableVertexAttribArray(texCoord)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, texture.timestamp)
            EGL14.eglSwapBuffers(display, eglSurface)
        } catch (e: RuntimeException) {
            Log.error(TAG, "frame draw failed", e)
        }
    }

    private fun teardown() {
        surfaceTexture?.setOnFrameAvailableListener(null)
        inputSurface?.release()
        inputSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private fun buildProgram(vertex: String, fragment: String): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, vs)
        GLES20.glAttachShader(id, fs)
        GLES20.glLinkProgram(id)
        val status = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "link failed: ${GLES20.glGetProgramInfoLog(id)}" }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return id
    }

    private fun compile(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source)
        GLES20.glCompileShader(id)
        val status = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "shader compile failed: ${GLES20.glGetShaderInfoLog(id)}" }
        return id
    }

    private companion object {
        const val TAG = "VideoLookRenderer"
        const val EGL_RECORDABLE_ANDROID = 0x3142
        const val TIMEOUT_MS = 1_000L
        const val MATRIX_SIZE = 16
        const val STRIDE = 4 * Float.SIZE_BYTES

        // x, y, u, v per vertex
        val QUAD = floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)

        const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uStMatrix;
            varying vec2 vTexCoord;
            varying vec2 vUv;
            void main() {
                gl_Position = aPosition;
                vUv = aTexCoord;
                vTexCoord = (uStMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        // Exposure and white balance act in approximate linear light; contrast and saturation in the encoded domain.
        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            varying vec2 vUv;
            uniform samplerExternalOES uTexture;
            uniform float uExposure;
            uniform float uContrast;
            uniform float uSaturation;
            uniform vec3 uBalance;
            uniform float uVignette;
            void main() {
                vec3 c = texture2D(uTexture, vTexCoord).rgb;
                c = pow(c, vec3(2.2)) * uExposure * uBalance;
                c = pow(max(c, vec3(0.0)), vec3(1.0 / 2.2));
                c = (c - 0.5) * uContrast + 0.5;
                float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
                c = mix(vec3(y), c, uSaturation);
                c *= 1.0 - uVignette * smoothstep(0.35, 0.85, length(vUv - 0.5) * 1.4142);
                gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
        """
    }
}
