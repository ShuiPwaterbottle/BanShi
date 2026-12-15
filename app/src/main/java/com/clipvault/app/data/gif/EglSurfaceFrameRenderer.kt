package com.clipvault.app.data.gif

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Offscreen EGL14 + OpenGL ES 2.0 renderer backed by an `EGL_PBUFFER_BIT` surface and a
 * `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`).
 *
 * Allows `MediaCodec` (both hardware and software decoders) to decode into a standard
 * Android `Surface` so the GPU/driver handles arbitrary vendor YUV/UBWC/tiled color formats,
 * non-16-aligned crop rects (such as 270x270 Twitter GIFs), display rotation, and bilinear
 * scaling before `glReadPixels` extracts exact `ARGB_8888` frames.
 */
internal class EglSurfaceFrameRenderer(
    private val outWidth: Int,
    private val outHeight: Int,
    rotationDegrees: Int
) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var program = 0
    private var textureId = 0
    private var posHandle = -1
    private var texHandle = -1
    private var stMatrixHandle = -1
    private var samplerHandle = -1

    private val posBuffer: FloatBuffer
    private val texBuffer: FloatBuffer
    private val stMatrix = FloatArray(16)
    private val pixelBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())

    private val handlerThread = HandlerThread("VidGifEglSurface").apply { start() }
    private val frameSyncObject = Object()
    @Volatile
    private var frameAvailable = false

    private var surfaceTexture: SurfaceTexture? = null
    private var _surface: Surface? = null
    val surface: Surface
        get() = requireNotNull(_surface) { "EglSurfaceFrameRenderer surface is not initialized or already released" }

    init {
        val quadCoords = floatArrayOf(
            -1f, -1f, // bottom-left
            1f, -1f,  // bottom-right
            -1f, 1f,  // top-left
            1f, 1f    // top-right
        )
        posBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(quadCoords)
                position(0)
            }

        val texCoords = texCoordsForRotation(rotationDegrees)
        texBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(texCoords)
                position(0)
            }

        try {
            setupEgl()
            setupGlProgram()
            val st = SurfaceTexture(textureId)
            st.setOnFrameAvailableListener(
                {
                    synchronized(frameSyncObject) {
                        frameAvailable = true
                        frameSyncObject.notifyAll()
                    }
                },
                Handler(handlerThread.looper)
            )
            surfaceTexture = st
            _surface = Surface(st)
            // Release EGL context from this thread so coroutine resumptions on other
            // Dispatchers.IO threads never hit EGL_BAD_ACCESS.
            makeNothingCurrent()
        } catch (e: Exception) {
            release()
            throw e
        }
    }

    /**
     * Waits for the frame rendered by `MediaCodec.releaseOutputBuffer(idx, true)`,
     * draws it onto the offscreen Pbuffer with rotation & GPU scaling, and populates [outArgb].
     */
    fun awaitAndReadFrame(outArgb: IntArray, timeoutMs: Long = 2500L): Boolean {
        val st = surfaceTexture ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(frameSyncObject) {
            while (!frameAvailable) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return false
                frameSyncObject.wait(remaining)
            }
            frameAvailable = false
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw IllegalStateException("eglMakeCurrent failed (err=0x${Integer.toHexString(EGL14.eglGetError())})")
        }

        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)

            GLES20.glViewport(0, 0, outWidth, outHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(samplerHandle, 0)
            GLES20.glUniformMatrix4fv(stMatrixHandle, 1, false, stMatrix, 0)

            posBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, posBuffer)

            texBuffer.position(0)
            GLES20.glEnableVertexAttribArray(texHandle)
            GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(texHandle)
            GLES20.glFinish()

            pixelBuffer.rewind()
            GLES20.glReadPixels(0, 0, outWidth, outHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuffer)
            YuvToArgbConverter.rgbaBottomUpToArgbTopDown(pixelBuffer, outWidth, outHeight, outArgb)
            return true
        } finally {
            makeNothingCurrent()
        }
    }

    private fun makeNothingCurrent() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
            }
        }
    }

    fun release() {
        runCatching { _surface?.release() }
        _surface = null
        runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        runCatching { handlerThread.quitSafely() }

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                if (program != 0) {
                    GLES20.glDeleteProgram(program)
                    program = 0
                }
                if (textureId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                    textureId = 0
                }
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            runCatching { EGL14.eglTerminate(eglDisplay) }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    private fun setupEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw IllegalStateException("Unable to get EGL14 display")
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw IllegalStateException("Unable to initialize EGL14")
        }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] <= 0 || configs[0] == null
        ) {
            throw IllegalStateException("Unable to find RGB8888 ES2 Pbuffer EGLConfig")
        }

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("Unable to create EGL14 context")
        }

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, outWidth,
            EGL14.EGL_HEIGHT, outHeight,
            EGL14.EGL_NONE
        )
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], pbufferAttribs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("Unable to create EGL14 Pbuffer surface (${outWidth}x${outHeight})")
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw IllegalStateException("Initial eglMakeCurrent failed")
        }
    }

    private fun setupGlProgram() {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram()
        if (program == 0) {
            throw IllegalStateException("glCreateProgram returned 0")
        }
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        if (linkStatus[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            program = 0
            throw IllegalStateException("GL program link failed: $log")
        }

        posHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        stMatrixHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")
        samplerHandle = GLES20.glGetUniformLocation(program, "sTexture")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) throw IllegalStateException("glCreateShader($type) returned 0")
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uSTMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uSTMatrix * aTexCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """

        /**
         * Texture coordinates in TRIANGLE_STRIP order `(BL, BR, TL, TR)` matching clockwise
         * display rotation `[0, 90, 180, 270]`.
         */
        internal fun texCoordsForRotation(rotationDegrees: Int): FloatArray {
            val rot = ((rotationDegrees % 360) + 360) % 360
            return when (rot) {
                90 -> floatArrayOf(
                    1f, 0f, // BL -> orig BR
                    1f, 1f, // BR -> orig TR
                    0f, 0f, // TL -> orig BL
                    0f, 1f  // TR -> orig TL
                )
                180 -> floatArrayOf(
                    1f, 1f, // BL -> orig TR
                    0f, 1f, // BR -> orig TL
                    1f, 0f, // TL -> orig BR
                    0f, 0f  // TR -> orig BL
                )
                270 -> floatArrayOf(
                    0f, 1f, // BL -> orig TL
                    0f, 0f, // BR -> orig BL
                    1f, 1f, // TL -> orig TR
                    1f, 0f  // TR -> orig BR
                )
                else -> floatArrayOf(
                    0f, 0f, // BL
                    1f, 0f, // BR
                    0f, 1f, // TL
                    1f, 1f  // TR
                )
            }
        }
    }
}
