package com.anibox.mobile.ui.home.styles

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 面向 Android 8.0–12L（API 26–32）的轻量级 OpenGL ES 2.0 水波纹轮播渲染视图：
 * - 独立单线程 EGL 上下文，按需单帧渲染（静止时 0% GPU/CPU 占用）；
 * - 缓存纹理对应的 Bitmap 引用，切换进度期间不重复执行 texImage2D；
 * - 完整运行与 banner_ripple_transition.frag 1:1 一致的 GLSL ES 1.00 着色器。
 */
internal class HeroRippleGlView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    private data class FrameSnapshot(
        val fromBitmap: Bitmap?,
        val toBitmap: Bitmap?,
        val progress: Float,
        val direction: Float,
        val bottomFadeStart: Float,
    )

    private val lock = Any()
    private var snapshot = FrameSnapshot(null, null, 0f, 1f, 1f)
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var glReady = false

    private var program = 0
    private var texFrom = 0
    private var texTo = 0
    private var uploadedFrom: Bitmap? = null
    private var uploadedTo: Bitmap? = null
    private var fromW = 1f
    private var fromH = 1f
    private var toW = 1f
    private var toH = 1f

    private var aPositionLoc = -1
    private var aTexCoordLoc = -1
    private var uSizeLoc = -1
    private var uFromSizeLoc = -1
    private var uToSizeLoc = -1
    private var uProgressLoc = -1
    private var uDirectionLoc = -1
    private var uBottomFadeStartLoc = -1
    private var uFromImageLoc = -1
    private var uToImageLoc = -1

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    private val renderRunnable = Runnable { drawFrameOnGlThread() }

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun updateFrame(
        fromBitmap: Bitmap?,
        toBitmap: Bitmap?,
        progress: Float,
        direction: Float,
        bottomFadeStart: Float = 1f,
    ) {
        synchronized(lock) {
            snapshot = FrameSnapshot(
                fromBitmap = fromBitmap,
                toBitmap = toBitmap,
                progress = progress.coerceIn(0f, 1f),
                direction = direction,
                bottomFadeStart = bottomFadeStart.coerceIn(0f, 1f),
            )
        }
        scheduleRender()
    }

    private fun scheduleRender() {
        val h = glHandler ?: return
        h.removeCallbacks(renderRunnable)
        h.post(renderRunnable)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) {
            surfaceWidth = width.coerceAtLeast(1)
            surfaceHeight = height.coerceAtLeast(1)
        }
        val thread = HandlerThread("HeroRippleGL").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler
        handler.post {
            initGlOnThread(surface)
            drawFrameOnGlThread()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) {
            surfaceWidth = width.coerceAtLeast(1)
            surfaceHeight = height.coerceAtLeast(1)
        }
        scheduleRender()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null
        if (handler != null && thread != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post {
                releaseGlOnThread()
                thread.quitSafely()
            }
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun initGlOnThread(surface: SurfaceTexture) {
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
                return
            }
            val eglConfig = configs[0] ?: return

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return

            val vs = compileShader(GLES20.GL_VERTEX_SHADER, HeroRippleShaderSource.BANNER_RIPPLE_GLSL_VERTEX)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, HeroRippleShaderSource.BANNER_RIPPLE_GLSL_FRAGMENT)
            if (vs == 0 || fs == 0) return

            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)

            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) {
                Log.e(TAG, "GL program link failed: ${GLES20.glGetProgramInfoLog(program)}")
                GLES20.glDeleteProgram(program)
                program = 0
                return
            }

            aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
            uSizeLoc = GLES20.glGetUniformLocation(program, "uSize")
            uFromSizeLoc = GLES20.glGetUniformLocation(program, "uFromSize")
            uToSizeLoc = GLES20.glGetUniformLocation(program, "uToSize")
            uProgressLoc = GLES20.glGetUniformLocation(program, "uProgress")
            uDirectionLoc = GLES20.glGetUniformLocation(program, "uDirection")
            uBottomFadeStartLoc = GLES20.glGetUniformLocation(program, "uBottomFadeStart")
            uFromImageLoc = GLES20.glGetUniformLocation(program, "uFromImage")
            uToImageLoc = GLES20.glGetUniformLocation(program, "uToImage")

            val textures = IntArray(2)
            GLES20.glGenTextures(2, textures, 0)
            texFrom = textures[0]
            texTo = textures[1]
            setupTextureParams(texFrom)
            setupTextureParams(texTo)
            glReady = true
        } catch (t: Throwable) {
            Log.e(TAG, "initGlOnThread failed", t)
            glReady = false
        }
    }

    private fun setupTextureParams(texId: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun drawFrameOnGlThread() {
        if (!glReady || program == 0) return
        val frame: FrameSnapshot
        val w: Int
        val h: Int
        synchronized(lock) {
            frame = snapshot
            w = surfaceWidth
            h = surfaceHeight
        }
        val fromBmp = frame.fromBitmap?.takeUnless { it.isRecycled }
        val toBmp = frame.toBitmap?.takeUnless { it.isRecycled } ?: fromBmp
        val safeFrom = fromBmp ?: toBmp
        if (safeFrom == null || toBmp == null || w <= 0 || h <= 0) return

        if (uploadedFrom !== safeFrom) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFrom)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, safeFrom, 0)
            uploadedFrom = safeFrom
            fromW = safeFrom.width.toFloat().coerceAtLeast(1f)
            fromH = safeFrom.height.toFloat().coerceAtLeast(1f)
        }
        if (uploadedTo !== toBmp) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texTo)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, toBmp, 0)
            uploadedTo = toBmp
            toW = toBmp.width.toFloat().coerceAtLeast(1f)
            toH = toBmp.height.toFloat().coerceAtLeast(1f)
        }

        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFrom)
        GLES20.glUniform1i(uFromImageLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texTo)
        GLES20.glUniform1i(uToImageLoc, 1)

        GLES20.glUniform2f(uSizeLoc, w.toFloat(), h.toFloat())
        GLES20.glUniform2f(uFromSizeLoc, fromW, fromH)
        GLES20.glUniform2f(uToSizeLoc, toW, toH)
        GLES20.glUniform1f(uProgressLoc, frame.progress)
        GLES20.glUniform1f(uDirectionLoc, frame.direction)
        GLES20.glUniform1f(uBottomFadeStartLoc, frame.bottomFadeStart)

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)

        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun releaseGlOnThread() {
        glReady = false
        uploadedFrom = null
        uploadedTo = null
        if (texFrom != 0 || texTo != 0) {
            GLES20.glDeleteTextures(2, intArrayOf(texFrom, texTo), 0)
            texFrom = 0
            texTo = 0
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program)
            program = 0
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile failed ($type): ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val TAG = "HeroRippleGlView"

        // 顶点坐标 (x, y) + 纹理坐标 (u, v)，其中 v=0 为顶部，与 Bitmap 行序和 AGSL 一致
        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f,
        )
    }
}
