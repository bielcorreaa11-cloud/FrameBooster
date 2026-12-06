package com.seuapp.framebooster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager

class FrameGenService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private var anchorView: View? = null
    private var isReceiverRegistered = false
    private var isDisplayListenerRegistered = false

    private val handler = Handler(Looper.getMainLooper())
    private var lastForceTime = 0L

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            updateRefreshRate()
            handler.postDelayed(this, 4000L)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
                val now = System.currentTimeMillis()
                if (display != null && display.refreshRate < 119f && (now - lastForceTime) > 300L) {
                    lastForceTime = now
                    updateRefreshRate()
                }
            }
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action
            if (action == Intent.ACTION_USER_PRESENT ||
                action == Intent.ACTION_SCREEN_ON ||
                action == ConnectivityManager.CONNECTIVITY_ACTION
            ) {
                handler.postDelayed({ updateRefreshRate() }, 250L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        registerUnlockReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(1, createNotification())
        removeOverlay()
        setupZeroGpuOverlay()

        handler.removeCallbacks(keepAliveRunnable)
        handler.post(keepAliveRunnable)

        return START_STICKY
    }

    private fun registerUnlockReceiver() {
        if (!isReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                @Suppress("DEPRECATION")
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(unlockReceiver, filter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(unlockReceiver, filter)
            }
            isReceiverRegistered = true
        }
        if (!isDisplayListenerRegistered) {
            displayManager.registerDisplayListener(displayListener, handler)
            isDisplayListenerRegistered = true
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
            .setContentText("Zero perda de FPS + 120Hz travado")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    private fun getHighestRefreshRateModeId(): Int {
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

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        return WindowManager.LayoutParams(
            1,
            1,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSPARENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0.01f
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
    }

    private fun setupZeroGpuOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            return
        }
        anchorView = View(this).apply {
            keepScreenOn = true
        }
        try {
            windowManager.addView(anchorView, buildLayoutParams())
        } catch (_: Exception) {
        }
    }

    private fun updateRefreshRate() {
        val view = anchorView
        if (view != null && view.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(view, buildLayoutParams())
            } catch (_: Exception) {
                removeOverlay()
                setupZeroGpuOverlay()
            }
        } else {
            removeOverlay()
            setupZeroGpuOverlay()
        }
    }

    private fun removeOverlay() {
        anchorView?.let {
            if (it.isAttachedToWindow) {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
        }
        anchorView = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(keepAliveRunnable)
        if (isDisplayListenerRegistered) {
            try {
                displayManager.unregisterDisplayListener(displayListener)
            } catch (_: Exception) {
            }
            isDisplayListenerRegistered = false
        }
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
