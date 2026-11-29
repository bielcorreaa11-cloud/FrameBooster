package com.seuapp.framebooster

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Build
import android.os.IBinder
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

class FrameGenService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: SurfaceView? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private val isRunning = AtomicBoolean(false)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null && !isRunning.get()) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = manager.getMediaProjection(resultCode, data)
            setupOverlay()
        }

        return START_NOT_STICKY
    }

    private fun setupOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = SurfaceView(this)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )

        overlayView?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    holder.surface.setFrameRate(
                        120f,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                    )
                }
                startRenderLoop(holder.surface)
            }

            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, height: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                isRunning.set(false)
            }
        })

        windowManager.addView(overlayView, params)
    }

    private fun startRenderLoop(outputSurface: Surface) {
        isRunning.set(true)
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        Thread {
            val eglDisplay: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglInitialize(eglDisplay, IntArray(1), 0, IntArray(1), 0)

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

            val chosenConfig = configs.get(0)
            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val eglContext: EGLContext = EGL14.eglCreateContext(eglDisplay, chosenConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            val eglSurface: EGLSurface = EGL14.eglCreateWindowSurface(eglDisplay, chosenConfig, outputSurface, intArrayOf(EGL14.EGL_NONE), 0)

            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

            val textures = IntArray(3)
            GLES30.glGenTextures(3, textures, 0)
            val oesTex = textures.get(0)
            val prevTex = textures.get(1)
            val currTex = textures.get(2)

            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

            for (tex in listOf(prevTex, currTex)) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            }

            val surfaceTexture = SurfaceTexture(oesTex)
            surfaceTexture.setDefaultBufferSize(width, height)
            val inputSurface = Surface(surfaceTexture)

            val hasNewFrame = AtomicBoolean(false)
            surfaceTexture.setOnFrameAvailableListener {
                hasNewFrame.set(true)
            }

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "FrameBoosterDisplay",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface, null, null
            )

            val fbo = IntArray(1)
            GLES30.glGenFramebuffers(1, fbo, 0)
            val fboId = fbo.get(0)

            val copyProgram = createProgram(VERTEX_SHADER, COPY_OES_FRAGMENT_SHADER)
            val interpProgram = createProgram(VERTEX_SHADER, INTERP_FRAGMENT_SHADER)

            val quadVertices = floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            )
            val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadVertices.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(quadVertices)
            vertexBuffer.position(0)

            var isInterpolatedTurn = false
            var currentIndex = 0
            val frameTextures = intArrayOf(prevTex, currTex)

            while (isRunning.get()) {
                if (hasNewFrame.getAndSet(false)) {
                    surfaceTexture.updateTexImage()
                    val targetTex = frameTextures.get(currentIndex)

                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
                    GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, targetTex, 0)
                    GLES30.glViewport(0, 0, width, height)

                    GLES30.glUseProgram(copyProgram)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
                    drawQuad(vertexBuffer)

                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    currentIndex = 1 - currentIndex
                    isInterpolatedTurn = false
                } else {
                    isInterpolatedTurn = true
                }

                GLES30.glViewport(0, 0, width, height)
                GLES30.glUseProgram(interpProgram)

                val prev = frameTextures.get(currentIndex)
                val curr = frameTextures.get(1 - currentIndex)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prev)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(interpProgram, "uPrevFrame"), 0)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curr)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(interpProgram, "uCurrFrame"), 1)

                val alpha = if (isInterpolatedTurn) 0.5f else 1.0f
                GLES30.glUniform1f(GLES30.glGetUniformLocation(interpProgram, "uAlpha"), alpha)

                drawQuad(vertexBuffer)
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                Thread.sleep(7)
            }

            virtualDisplay?.release()
            inputSurface.release()
            surfaceTexture.release()
