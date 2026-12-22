package com.vayunmathur.camera.platform.videolook

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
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
 * GL stage between the camera and the video encoder. The camera writes into [inputSurface], an
 * encoder-usage YUV [ImageReader] surface, so the Motorola HAL keeps recognizing it as a video
 * recorder stream (smart EIS stays on); every frame is drawn through the look shader into
 * [encoderSurface] on a dedicated GL thread, so the recorded pixels carry the look. [look] is read
 * per frame, so changes apply to a take already running. [start] returns false when GL setup fails
 * and the caller then feeds the encoder directly.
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

    @Volatile private var encoding = false

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var imageReader: ImageReader? = null
    private var program = 0
    private var yTexture = 0
    private var uTexture = 0
    private var vTexture = 0
    private var finished = false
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

    fun setEncoding(active: Boolean) {
        encoding = active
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
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) {
            "no recordable EGL config"
        }
        val config = configs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "EGL context failed" }
        eglSurface = EGL14.eglCreateWindowSurface(display, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "EGL window surface failed" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        val ids = IntArray(3)
        GLES20.glGenTextures(3, ids, 0)
        yTexture = ids[0]
        uTexture = ids[1]
        vTexture = ids[2]
        for (texture in ids) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        val reader = ImageReader.newInstance(
            width,
            height,
            ImageFormat.YUV_420_888,
            4,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_VIDEO_ENCODE,
        )
        reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { draw(it) } }, h)
        imageReader = reader
        inputSurface = reader.surface
    }

    private fun draw(image: Image) {
        if (!encoding || finished || released.get()) {
            image.close()
            return
        }
        try {
            val timestamp = image.timestamp
            val planes = image.planes
            val y = planes[0]
            val u = planes[1]
            val v = planes[2]
            val uvWidth = width / 2
            val uvHeight = height / 2
            val interleaved = u.pixelStride == 2 && v.pixelStride == 2
            uploadRed(yTexture, y.buffer, y.rowStride, width, height)
            if (interleaved) {
                val uvBuffer = u.buffer.duplicate().apply { position(0) }
                uploadRg(uTexture, uvBuffer, u.rowStride, uvWidth, uvHeight)
            } else {
                uploadRed(uTexture, u.buffer, u.rowStride, uvWidth, uvHeight)
                uploadRed(vTexture, v.buffer, v.rowStride, uvWidth, uvHeight)
            }
            image.close()
            drawFrame(timestamp, interleaved)
        } catch (e: RuntimeException) {
            runCatching { image.close() }
            Log.error(TAG, "frame draw failed", e)
        }
    }

    private fun uploadRed(texture: Int, source: ByteBuffer, rowStride: Int, w: Int, h: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowStride)
        val buffer = source.duplicate().apply { position(0) }
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, buffer,
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
    }

    private fun uploadRg(texture: Int, source: ByteBuffer, rowStride: Int, w: Int, h: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowStride / 2)
        val buffer = source.duplicate().apply { position(0) }
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RG8, w, h, 0, GLES30.GL_RG, GLES20.GL_UNSIGNED_BYTE, buffer,
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
    }

    private fun drawFrame(timestamp: Long, interleaved: Boolean) {
        val l = look()
        val gains = l.channelGains
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, yTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uY"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uU"), 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, vTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uV"), 2)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uInterleaved"), if (interleaved) 1f else 0f)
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
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, timestamp)
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    private fun teardown() {
        imageReader?.setOnImageAvailableListener(null, null)
        inputSurface?.release()
        inputSurface = null
        imageReader?.close()
        imageReader = null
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
        const val EGL_OPENGL_ES3_BIT = 0x40
        const val TIMEOUT_MS = 1_000L
        const val STRIDE = 4 * Float.SIZE_BYTES

        // x, y, u, v per vertex
        val QUAD = floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)

        const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            varying vec2 vUv;
            void main() {
                gl_Position = aPosition;
                vUv = aTexCoord;
                // Keep the sensor's raw orientation: the direct path feeds raw camera buffers
                // and the muxer applies the capture rotation. ImageReader rows stay top-first.
                vTexCoord = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
            }
        """

        // Exposure and white balance act in approximate linear light; contrast and saturation in the encoded domain.
        const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            varying vec2 vUv;
            uniform sampler2D uY;
            uniform sampler2D uU;
            uniform sampler2D uV;
            uniform float uInterleaved;
            uniform float uExposure;
            uniform float uContrast;
            uniform float uSaturation;
            uniform vec3 uBalance;
            uniform float uVignette;
            void main() {
                float y = texture2D(uY, vTexCoord).r;
                vec2 uv = mix(vec2(texture2D(uU, vTexCoord).r, texture2D(uV, vTexCoord).r), texture2D(uU, vTexCoord).rg, uInterleaved);
                uv -= 0.5;
                vec3 rgb = vec3(
                    y + 1.402 * uv.y,
                    y - 0.344136 * uv.x - 0.714136 * uv.y,
                    y + 1.772 * uv.x
                );
                vec3 c = clamp(rgb, 0.0, 1.0);
                c = pow(c, vec3(2.2)) * uExposure * uBalance;
                c = pow(max(c, vec3(0.0)), vec3(1.0 / 2.2));
                c = (c - 0.5) * uContrast + 0.5;
                float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                c = mix(vec3(luma), c, uSaturation);
                c *= 1.0 - uVignette * smoothstep(0.35, 0.85, length(vUv - 0.5) * 1.4142);
                gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
        """
    }
}
