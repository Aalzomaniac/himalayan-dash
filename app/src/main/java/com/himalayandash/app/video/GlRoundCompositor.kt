package com.himalayandash.app.video

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dedicated OpenGL ES 2.0 compositor:
 * - Provides an input [Surface] backed by a [SurfaceTexture] for Android Auto, Video, or Image sources
 * - Preserves source aspect ratio and fits inside the Himalayan 450 round TFT (`528x304` H.264 stream)
 */
class GlRoundCompositor(
    private val outputWidth: Int = H264DashEncoder.DASH_WIDTH,
    private val outputHeight: Int = H264DashEncoder.DASH_HEIGHT,
    @Volatile var targetFps: Int = 4,
    @Volatile var fitMode: FitMode = FitMode.CIRCLE_FIT,
    private val onLog: (String) -> Unit,
) {
    enum class FitMode(val label: String) {
        CIRCLE_FIT("Circle Fit"),
        FILL_DOME("Fill Dome"),
        ZOOM("Zoom"),
    }

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var program = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var decoderInputSurface: Surface? = null

    private var aPos = 0
    private var aTex = 0
    private var uTexMatrix = 0
    private var uScale = 0

    private val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var hasFrame = false
    @Volatile private var running = false
    @Volatile private var sourceWidth = 800
    @Volatile private var sourceHeight = 480

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f,
                )
            )
            position(0)
        }

    fun start(encoderSurface: Surface): Surface {
        stop()
        val ready = CountDownLatch(1)
        var createdSurface: Surface? = null
        var startupError: Throwable? = null

        val thread = HandlerThread("GlDashCompositor").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        handler.post {
            try {
                initEgl(encoderSurface)
                initShaders()
                initInputTexture()
                createdSurface = decoderInputSurface
                running = true
                scheduleTick(handler)
            } catch (t: Throwable) {
                startupError = t
            } finally {
                ready.countDown()
            }
        }

        ready.await(3, TimeUnit.SECONDS)
        startupError?.let { throw IllegalStateException("GL compositor failed: ${it.message}", it) }
        return requireNotNull(createdSurface) { "GL compositor failed to create input surface" }
    }

    fun updateSourceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        sourceWidth = width
        sourceHeight = height
        glHandler?.post {
            runCatching { surfaceTexture?.setDefaultBufferSize(width, height) }
        }
    }

    fun stop() {
        running = false
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null
        if (handler != null && thread != null && thread.isAlive) {
            val done = CountDownLatch(1)
            handler.post {
                releaseGl()
                done.countDown()
            }
            done.await(1, TimeUnit.SECONDS)
            thread.quitSafely()
        }
    }

    private fun scheduleTick(handler: Handler) {
        if (!running) return
        val intervalMs = (1000L / targetFps.coerceIn(2, 10)).coerceAtLeast(100L)
        drawFrame()
        if (running) {
            handler.postDelayed({ scheduleTick(handler) }, intervalMs)
        }
    }

    private fun drawFrame() {
        val st = surfaceTexture ?: return
        if (encoderEglSurface == EGL14.EGL_NO_SURFACE) return

        EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)
        runCatching {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }

        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (hasFrame) {
            val spec = computeViewport(sourceWidth, sourceHeight, fitMode)
            GLES20.glViewport(spec.x, spec.y, spec.w, spec.h)

            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

            quadBuffer.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

            quadBuffer.position(2)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
            GLES20.glUniform2f(uScale, spec.uvScaleX, spec.uvScaleY)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aTex)
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, SystemClock.elapsedRealtimeNanos())
        EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
    }

    private fun computeViewport(srcW: Int, srcH: Int, mode: FitMode): ViewportSpec {
        val aspect = (srcW.toDouble() / srcH.coerceAtLeast(1)).coerceIn(0.25, 4.0)
        return when (mode) {
            FitMode.CIRCLE_FIT -> {
                // Dash round screen: 526x300, circle centered at (263, 263), radius 263.
                // 528x304 adds 4 bottom rows -> GL y=4 rests cleanly on the bike's gold bar.
                val radius = 263.0
                val r2 = radius * radius
                val below = 300.0 - 263.0 // 37
                var w = 526
                while (w > 16) {
                    val half = w / 2.0
                    val h = w / aspect
                    val above = h - below
                    if (h <= 300.0 && half * half + below * below <= r2 && half * half + above * above <= r2) {
                        break
                    }
                    w -= 2
                }
                val h = (w / aspect).roundToInt().coerceIn(16, 300)
                val x = (outputWidth - w) / 2
                ViewportSpec(x, 4, w, h, 1f, 1f)
            }
            FitMode.FILL_DOME -> {
                val frameW = 526.0
                val frameH = 300.0
                val scale = min(frameW / srcW, frameH / srcH)
                val w = (srcW * scale).roundToInt().coerceIn(16, 526)
                val h = (srcH * scale).roundToInt().coerceIn(16, 300)
                val x = (outputWidth - w) / 2
                ViewportSpec(x, 4, w, h, 1f, 1f)
            }
            FitMode.ZOOM -> {
                // Aspect-preserving center crop + 1.12x zoom into the full 528x304 frame
                val targetAspect = outputWidth.toDouble() / outputHeight
                val (cropX, cropY) = if (aspect > targetAspect) {
                    (aspect / targetAspect).toFloat() to 1f
                } else {
                    1f to (targetAspect / aspect).toFloat()
                }
                ViewportSpec(0, 0, outputWidth, outputHeight, cropX * 1.12f, cropY * 1.12f)
            }
        }
    }

    private fun initEgl(encoderSurface: Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val cfgAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numCfg = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
            "No recordable EGLConfig"
        }
        eglConfig = configs[0]
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        encoderEglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay,
            eglConfig,
            encoderSurface,
            intArrayOf(EGL14.EGL_NONE),
            0,
        )
        check(encoderEglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        check(EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)) {
            "eglMakeCurrent failed"
        }
    }

    private fun initShaders() {
        val vs = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexMatrix;
            uniform vec2 uScale;
            varying vec2 vUv;
            void main() {
                gl_Position = aPos;
                vec2 centered = (aTex.xy - 0.5) / uScale + 0.5;
                vUv = (uTexMatrix * vec4(centered, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uSampler;
            void main() {
                if (vUv.x < 0.0 || vUv.x > 1.0 || vUv.y < 0.0 || vUv.y > 1.0) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                } else {
                    gl_FragColor = texture2D(uSampler, vUv);
                }
            }
        """.trimIndent()

        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        program = GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vShader)
            GLES20.glAttachShader(prog, fShader)
            GLES20.glLinkProgram(prog)
        }
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uScale = GLES20.glGetUniformLocation(program, "uScale")
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, src)
        GLES20.glCompileShader(id)
        return id
    }

    private fun initInputTexture() {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(textureId).apply {
            setDefaultBufferSize(sourceWidth, sourceHeight)
            setOnFrameAvailableListener({ hasFrame = true }, glHandler)
        }
        surfaceTexture = st
        decoderInputSurface = Surface(st)
        onLog("GL: compositor ready (${outputWidth}x$outputHeight)")
    }

    private fun releaseGl() {
        runCatching { decoderInputSurface?.release() }
        runCatching { surfaceTexture?.release() }
        decoderInputSurface = null
        surfaceTexture = null
        if (program != 0) GLES20.glDeleteProgram(program)
        if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
        }
        encoderEglSurface = EGL14.EGL_NO_SURFACE
        pbuffer = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private data class ViewportSpec(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val uvScaleX: Float,
        val uvScaleY: Float,
    )
}
