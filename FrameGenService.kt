package com.seuapp.framebooster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager

class FrameGenService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: SurfaceView? = null
    private var activeSurface: Surface? = null
    private var isReceiverRegistered = false

    private val handler = Handler(Looper.getMainLooper())
    private var isLoopRunning = false

    // Intervalo de 5s para não gerar calor nem roubar CPU no mapa aberto (BR)
    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (!isLoopRunning) return
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            apply120Hz()
            handler.postDelayed(this, 5000)
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT || intent?.action == Intent.ACTION_SCREEN_ON) {
                pulseSurface()
                apply120Hz()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        registerUnlockReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        // Libera memória ociosa do serviço antes de entrar na partida
        Runtime.getRuntime().gc()

        startForeground(1, createNotification())

        removeOverlay()
        setupUltraLightOverlay()
        startKeepAliveLoop()

        return START_STICKY
    }

    private fun registerUnlockReceiver() {
        if (!isReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(unlockReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(unlockReceiver, filter)
            }
            isReceiverRegistered = true
        }
    }

    private fun createNotification(): Notification {
        val channelId = "frame_gen_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "TouchBooster 120Hz",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("120Hz Ultra Leve Ativo")
            .setContentText("Modo Estável BR — Baixo Aquecimento")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
    private fun getHighestRefreshRateModeId(): Int {
        val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0
        var bestModeId = 0
        var maxRefreshRate = 0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (mode in display.supportedModes) {
                if (mode.refreshRate > maxRefreshRate) {
                    maxRefreshRate = mode.refreshRate
                    bestModeId = mode.modeId
                }
            }
        }
        return bestModeId
    }

    private fun setupUltraLightOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            return
        }

        overlayView = SurfaceView(this).apply {
            setZOrderOnTop(true)
            holder.setFormat(PixelFormat.TRANSPARENT)
        }

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            2,
            2,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSPARENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0.05f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val modeId = getHighestRefreshRateModeId()
                if (modeId != 0) {
                    preferredDisplayModeId = modeId
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                preferredRefreshRate = 120f
            }
        }

        overlayView?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                activeSurface = holder.surface
                pulseSurface()
                apply120Hz()
            }

            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, height: Int) {
                apply120Hz()
            }

            override fun surfaceDestroyed(h: SurfaceHolder) {
                activeSurface = null
            }
        })

        try {
            windowManager.addView(overlayView, params)
        } catch (_: Exception) {
        }
    }

    private fun pulseSurface() {
        val holder = overlayView?.holder ?: return
        if (!holder.surface.isValid) return
        try {
            val canvas = holder.lockCanvas()
            if (canvas != null) {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                holder.unlockCanvasAndPost(canvas)
            }
        } catch (_: Exception) {
        }
    }

    private fun apply120Hz() {
        val surface = activeSurface
        if (surface != null && surface.isValid) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    surface.setFrameRate(
                        120f,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        Surface.CHANGE_FRAME_RATE_ALWAYS
                    )
                } catch (_: Exception) {
                    surface.setFrameRate(
                        120f,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                    )
                }
            }
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
            removeOverlay()
            setupUltraLightOverlay()
        }
    }

    private fun startKeepAliveLoop() {
        if (!isLoopRunning) {
            isLoopRunning = true
            handler.post(keepAliveRunnable)
        }
    }

    private fun stopKeepAliveLoop() {
        isLoopRunning = false
        handler.removeCallbacks(keepAliveRunnable)
    }

    private fun removeOverlay() {
        activeSurface = null
        overlayView?.let {
            if (it.isAttachedToWindow) {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
        }
        overlayView = null
    }

    override fun onDestroy() {
        stopKeepAliveLoop()
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(unlockReceiver)
            } catch (_: Exception) {
            }
            isReceiverRegistered = false
        }
        removeOverlay()
        super.onDestroy()
    }
}
