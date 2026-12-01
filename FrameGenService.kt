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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.view.Choreographer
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
    private var renderThread: HandlerThread? = null
    private val isRunning = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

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

    private fun createNotification(): Notification {
        val channelId = "frame_gen_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "FrameBooster Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("FrameBooster Turbo Ativo")
            .setContentText("Modo desempenho máximo ativado")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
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

        val thread = HandlerThread("FrameGenGLThread", Process.THREAD_PRIORITY_URGENT_DISPLAY)
        thread.start()
        renderThread = thread
        val handler = Handler(thread.looper)

        handler.post {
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
            EGL14.eglSwapInterval(eglDisplay, 0)

            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_STENCIL_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDisable(GLES30.GL_DITHER)

            val textures = IntArray(3)
            GLES30.glGenTextures(3, textures, 0)
            val oesTex = textures.get(0)
            val prevTex = textures.get(1)
            val currTex = textures.get(2)

            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)

            for (tex in listOf(prevTex, currTex)) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            }

            val surfaceTexture = SurfaceTexture(oesTex)
            surfaceTexture.setDefaultBufferSize(width, height)
            val inputSurface = Surface(surfaceTexture)

            val hasNewFrame = AtomicBoolean(false)
            surfaceTexture.setOnFrameAvailableListener({
                hasNewFrame.set(true)
            }, handler)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "FrameBoosterDisplay",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface, null, handler
            )

            val fbo = IntArray(1)
            GLES30.glGenFramebuffers(1, fbo, 0)
            val fboId = fbo.get(0)

            val copyProgram = createProgram(VERTEX_SHADER, COPY_OES_FRAGMENT_SHADER)
            val interpProgram = createProgram(VERTEX_SHADER, INTERP_FRAGMENT_SHADER)

            val uPrevFrameLoc = GLES30.glGetUniformLocation(interpProgram, "uPrevFrame")
            val uCurrFrameLoc = GLES30.glGetUniformLocation(interpProgram, "uCurrFrame")
            val uAlphaLoc = GLES30.glGetUniformLocation(interpProgram, "uAlpha")

            val quadVertices = floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            )
            val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadVertices.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(quadVertices)

            vertexBuffer.position(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)
            GLES30.glEnableVertexAttribArray(0)

            vertexBuffer.position(2)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)
            GLES30.glEnableVertexAttribArray(1)

            var currentIndex = 0
            val frameTextures = intArrayOf(prevTex, currTex)
            val choreographer = Choreographer.getInstance()
            
            var interpolatedCount = 0
            val frameCallback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!isRunning.get()) {
                        virtualDisplay?.release()
                        inputSurface.release()
                        surfaceTexture.release()
                        GLES30.glDeleteTextures(3, textures, 0)
                        GLES30.glDeleteFramebuffers(1, fbo, 0)
                        GLES30.glDeleteProgram(copyProgram)
                        GLES30.glDeleteProgram(interpProgram)
                        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                        EGL14.eglDestroySurface(eglDisplay, eglSurface)
                        EGL14.eglDestroyContext(eglDisplay, eglContext)
                        EGL14.eglTerminate(eglDisplay)
                        thread.quitSafely()
                        return
                    }

                    val gotNewFrame = hasNewFrame.getAndSet(false)

                    if (gotNewFrame) {
                        surfaceTexture.updateTexImage()
                        val targetTex = frameTextures.get(currentIndex)

                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
                        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, targetTex, 0)
                        GLES30.glViewport(0, 0, width, height)

                        GLES30.glUseProgram(copyProgram)
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
                        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                        currentIndex = 1 - currentIndex
                        interpolatedCount = 0
                    } else {
                        interpolatedCount++
                    }

                    if (gotNewFrame || interpolatedCount == 1) {
                        GLES30.glViewport(0, 0, width, height)
                        GLES30.glUseProgram(interpProgram)

                        val prev = frameTextures.get(currentIndex)
                        val curr = frameTextures.get(1 - currentIndex)

                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prev)
                        GLES30.glUniform1i(uPrevFrameLoc, 0)

                        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curr)
                        GLES30.glUniform1i(uCurrFrameLoc, 1)

                        GLES30.glUniform1f(uAlphaLoc, if (gotNewFrame) 1.0f else 0.5f)

                        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                    }

                    choreographer.postFrameCallback(this)
                }
            }

            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = loadShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)
        return program
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, shaderCode)
        GLES30.glCompileShader(shader)
        return shader
    }

    override fun onDestroy() {
        isRunning.set(false)
        overlayView?.let {
            if (it.isAttachedToWindow) {
                windowManager.removeView(it)
            }
        }
        mediaProjection?.stop()
        super.onDestroy()
    }

    companion object {
        private const val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec4 aPosition;
            layout(location = 1) in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val COPY_OES_FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision lowp float;
            in vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            out vec4 fragColor;
            void main() {
                fragColor = texture(sTexture, vTexCoord);
            }
        """

        private const val INTERP_FRAGMENT_SHADER = """
            #version 300 es
            precision lowp float;
            in vec2 vTexCoord;
            uniform sampler2D uPrevFrame;
            uniform sampler2D uCurrFrame;
            uniform float uAlpha;
            out vec4 fragColor;
            void main() {
                vec4 prevColor = texture(uPrevFrame, vTexCoord);
                vec4 currColor = texture(uCurrFrame, vTexCoord);
                float diff = length(currColor.rgb - prevColor.rgb);
                float adaptiveAlpha = mix(uAlpha, 1.0, clamp(diff * 2.5, 0.0, 1.0));
                fragColor = mix(prevColor, currColor, adaptiveAlpha);
            }

        """
    }
}

