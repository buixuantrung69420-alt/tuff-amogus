package com.tuffamogus.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

class SimForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.tuffamogus.app.ACTION_START"
        const val ACTION_STOP = "com.tuffamogus.app.ACTION_STOP"
        const val ACTION_REFRESH = "com.tuffamogus.app.ACTION_REFRESH"
        const val EXTRA_SKIP_COUNTDOWN = "skip_countdown"

        private const val CHANNEL_SILENT = "tuff_sim_channel"
        private const val CHANNEL_LOCK = "tuff_lock_channel"
        private const val NOTIF_ID = 6942
        private const val LOCK_NOTIF_ID = 6943

        @Volatile
        var isStutterBlocked: Boolean = true
            private set

        fun start(context: Context, skipCountdown: Boolean = false) {
            val intent = Intent(context, SimForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SKIP_COUNTDOWN, skipCountdown)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, SimForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun refreshIfRunning(context: Context) {
            if (!SimStateStore.isRunning.value) return
            val intent = Intent(context, SimForegroundService::class.java).apply {
                action = ACTION_REFRESH
            }
            context.startService(intent)
        }
    }

    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private class OverlayPatchView(
        context: Context,
        private val baseView: RustRenderView
    ) : View(context) {
        private val srcRect = Rect()
        private val dstRect = Rect()
        private val paint = Paint(0).apply {
            isFilterBitmap = false
            isAntiAlias = false
            isDither = false
        }
        private val myLoc = IntArray(2)
        private val baseLoc = IntArray(2)

        override fun onDraw(canvas: Canvas) {
            val bmp = baseView.currentBitmap ?: return
            if (bmp.isRecycled || width <= 0 || height <= 0) return
            getLocationOnScreen(myLoc)
            baseView.getLocationOnScreen(baseLoc)
            val dx = (myLoc[0] - baseLoc[0]).coerceIn(0, (bmp.width - 1).coerceAtLeast(0))
            val dy = (myLoc[1] - baseLoc[1]).coerceIn(0, (bmp.height - 1).coerceAtLeast(0))
            val right = (dx + width).coerceAtMost(bmp.width)
            val bottom = (dy + height).coerceAtMost(bmp.height)
            if (right <= dx || bottom <= dy) return
            srcRect.set(dx, dy, right, bottom)
            dstRect.set(0, 0, srcRect.width(), srcRect.height())
            canvas.drawBitmap(bmp, srcRect, dstRect, paint)
        }
    }

    private var visualOverlayView: RustRenderView? = null
    private val patchOverlayViews = mutableListOf<OverlayPatchView>()

    private var countdownRunnable: Runnable? = null
    private var autoStopRunnable: Runnable? = null
    private var stutterRunnable: Runnable? = null
    private var stutterBlockedPhase = true
    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val act = intent?.action ?: return
            val settings = SimStateStore.ensureLoaded(context)
            if (!SimStateStore.isRunning.value || SimStateStore.countdownRemaining.value > 0) return
            if (!settings.showOnLockScreen) return
            // When Layer-31 Accessibility Overlay is active, it already draws directly on top of the real lock screen!
            if (TuffAccessibilityService.isServiceConnected()) return

            if (act == Intent.ACTION_SCREEN_OFF || act == Intent.ACTION_SCREEN_ON) {
                launchLockScreenOverlay()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannels()
        registerScreenReceiver()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSimulationAndSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                if (SimStateStore.isRunning.value && SimStateStore.countdownRemaining.value == 0) {
                    val settings = SimStateStore.ensureLoaded(this)
                    RustEngine.applySettings(settings)
                    applyOverlayLayers(settings)
                } else {
                    TuffAccessibilityService.syncNow()
                }
                return START_STICKY
            }
            else -> {
                if (!Settings.canDrawOverlays(this) && !TuffAccessibilityService.isServiceConnected()) {
                    stopSimulationAndSelf()
                    return START_NOT_STICKY
                }
                val settings = SimStateStore.ensureLoaded(this)
                RustEngine.applySettings(settings)
                val skipCountdown = intent?.getBooleanExtra(EXTRA_SKIP_COUNTDOWN, false) == true
                val delaySec = if (skipCountdown) 0 else settings.countdownSeconds

                promoteForeground(buildServiceNotification(isCountingDown = delaySec > 0, secLeft = delaySec))
                startWithCountdown(settings, delaySec)
                requestTileUpdate()
                return START_STICKY
            }
        }
    }

    private fun startWithCountdown(settings: SimSettings, delaySec: Int) {
        cancelTimers()
        removeOverlays()
        TuffAccessibilityService.syncNow()

        if (delaySec <= 0) {
            activateLiveOverlay(settings)
        } else {
            var remaining = delaySec
            SimStateStore.setRunningState(running = true, countdownSec = remaining)
            val tick = object : Runnable {
                override fun run() {
                    remaining -= 1
                    if (remaining <= 0) {
                        activateLiveOverlay(SimStateStore.ensureLoaded(this@SimForegroundService))
                    } else {
                        SimStateStore.setRunningState(running = true, countdownSec = remaining)
                        updateNotification(buildServiceNotification(isCountingDown = true, secLeft = remaining))
                        handler.postDelayed(this, 1000L)
                    }
                }
            }
            countdownRunnable = tick
            handler.postDelayed(tick, 1000L)
        }
    }

    private fun activateLiveOverlay(settings: SimSettings) {
        RustEngine.applySettings(settings)
        RustEngine.nativeResetTimer()
        isStutterBlocked = true
        stutterBlockedPhase = true
        SimStateStore.setRunningState(running = true, countdownSec = 0)
        updateNotification(buildServiceNotification(isCountingDown = false, secLeft = 0))

        applyOverlayLayers(settings)
        scheduleAutoStopIfNeeded(settings)
        scheduleStutterIfNeeded(settings)
        requestTileUpdate()
    }

    private fun applyOverlayLayers(settings: SimSettings) {
        val a11yActive = TuffAccessibilityService.isServiceConnected()
        TuffAccessibilityService.syncNow()

        if (a11yActive) {
            // Layer-31 Accessibility Service renders full alpha=1.0f visuals ABOVE Control Center,
            // Notification Shade, Status Bar, and Lock Screen. Remove Layer-12 visuals to avoid duplicate rendering.
            removeVisualOverlay()
            removePatchOverlays()
            removeTouchOnlyBlockers()
            if (Settings.canDrawOverlays(this)) {
                rebuildLayer12TouchOnlyBlockers(settings)
            }
        } else {
            removeTouchOnlyBlockers()
            if (Settings.canDrawOverlays(this)) {
                attachVisualOverlay()
                rebuildOpaqueAndTouchPatches(settings)
            } else {
                removeVisualOverlay()
                removePatchOverlays()
            }
        }
    }

    private val touchOnlyBlockerViews = mutableListOf<View>()

    private fun removeTouchOnlyBlockers() {
        for (v in touchOnlyBlockerViews) {
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        touchOnlyBlockerViews.clear()
    }

    private fun rebuildLayer12TouchOnlyBlockers(settings: SimSettings) {
        val mode = settings.touchFreezeMode
        if (mode == 0) return
        if (mode == 4 && !stutterBlockedPhase) return

        val (screenW, screenH) = getRealScreenSize()
        val density = resources.displayMetrics.density
        val ccRightW = (settings.ccRightWidthDp * density).toInt()
        val ccTopH = (settings.ccTopHeightDp * density).toInt()
        val effectiveMode = if (mode == 4) 1 else mode
        val flat = RustEngine.nativeComputeDeadZones(screenW, screenH, effectiveMode, ccRightW, ccTopH)

        var idx = 0
        while (idx + 3 < flat.size) {
            val rx = flat[idx]
            val ry = flat[idx + 1]
            val rw = flat[idx + 2]
            val rh = flat[idx + 3]
            idx += 4
            if (rw <= 0 || rh <= 0) continue

            val blocker = View(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && settings.backupCornerTapStop) {
                        val normX = (event.rawX / screenW.toFloat()).coerceIn(0f, 1f)
                        val normY = (event.rawY / screenH.toFloat()).coerceIn(0f, 1f)
                        if (RustEngine.nativeOnHiddenTap(normX, normY, SystemClock.uptimeMillis())) {
                            stopSimulationAndSelf()
                        }
                    }
                    true
                }
            }

            // Layer 12 blocks Home Screen & Apps while staying BELOW Layer 20 Control Center tiles!
            val lp = WindowManager.LayoutParams(
                rw,
                rh,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = rx
                y = ry
                alpha = 1.0f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    setFitInsetsTypes(0)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            try {
                windowManager.addView(blocker, lp)
                touchOnlyBlockerViews.add(blocker)
            } catch (_: Exception) {
            }
        }
    }

    private fun attachVisualOverlay() {
        if (visualOverlayView != null) return
        val (screenW, screenH) = getRealScreenSize()

        val view = RustRenderView(this, darkBackdrop = false).apply {
            onFrameRendered = {
                for (i in 0 until patchOverlayViews.size) {
                    patchOverlayViews[i].invalidate()
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            screenW,
            screenH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = 1.0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(view, lp)
            visualOverlayView = view
        } catch (_: Exception) {
        }
    }

    private fun rebuildOpaqueAndTouchPatches(settings: SimSettings) {
        removePatchOverlays()
        val baseView = visualOverlayView ?: return

        val (screenW, screenH) = getRealScreenSize()
        val density = resources.displayMetrics.density
        val ccRightW = (settings.ccRightWidthDp * density).toInt()
        val ccTopH = (settings.ccTopHeightDp * density).toInt()

        val mode = settings.touchFreezeMode
        val rects = mutableListOf<IntArray>()

        fun appendFlat(flat: IntArray) {
            var idx = 0
            while (idx + 3 < flat.size) {
                val rx = flat[idx]
                val ry = flat[idx + 1]
                val rw = flat[idx + 2]
                val rh = flat[idx + 3]
                idx += 4
                if (rw > 0 && rh > 0) {
                    rects.add(intArrayOf(rx, ry, rw, rh))
                }
            }
        }

        if (mode == 1 || (mode == 4 && stutterBlockedPhase)) {
            // Covers entire screen minus tiny top-right Control Center keyhole at unclamped alpha=1.0f,
            // so BOTH lines and pitch-black ink bypass HyperOS 4's 0.8f FLAG_NOT_TOUCHABLE dim clamp.
            appendFlat(RustEngine.nativeComputeDeadZones(screenW, screenH, 1, ccRightW, ccTopH))
        } else {
            // Always wrap ink blots in unclamped alpha=1.0f windows so #000000 ink is 100% solid
            // even when touch freeze is disabled.
            appendFlat(RustEngine.nativeComputeInkBounds(screenW, screenH, ccRightW, ccTopH))
            if (mode == 2 || mode == 3) {
                val deadFlat = RustEngine.nativeComputeDeadZones(screenW, screenH, mode, ccRightW, ccTopH)
                var idx = 0
                while (idx + 3 < deadFlat.size) {
                    val rx = deadFlat[idx]
                    val ry = deadFlat[idx + 1]
                    val rw = deadFlat[idx + 2]
                    val rh = deadFlat[idx + 3]
                    idx += 4
                    if (rw <= 0 || rh <= 0) continue
                    // Skip dead zone patch if completely covered by an existing patch
                    val alreadyCovered = rects.any {
                        it[0] <= rx && it[1] <= ry &&
                            it[0] + it[2] >= rx + rw && it[1] + it[3] >= ry + rh
                    }
                    if (!alreadyCovered) {
                        rects.add(intArrayOf(rx, ry, rw, rh))
                    }
                }
            }
        }

        for (r in rects) {
            val rx = r[0]
            val ry = r[1]
            val rw = r[2]
            val rh = r[3]

            val patch = OverlayPatchView(this, baseView).apply {
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && settings.backupCornerTapStop) {
                        val normX = (event.rawX / screenW.toFloat()).coerceIn(0f, 1f)
                        val normY = (event.rawY / screenH.toFloat()).coerceIn(0f, 1f)
                        if (RustEngine.nativeOnHiddenTap(normX, normY, SystemClock.uptimeMillis())) {
                            stopSimulationAndSelf()
                        }
                    }
                    // Consume touch event to bypass 0.8f FLAG_NOT_TOUCHABLE opacity clamp & freeze dead zone
                    true
                }
            }

            // Intentionally omit FLAG_NOT_TOUCHABLE so HyperOS 4 / Android 17 renders true alpha=1.0f #000000!
            val lp = WindowManager.LayoutParams(
                rw,
                rh,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = rx
                y = ry
                alpha = 1.0f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    setFitInsetsTypes(0)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            try {
                windowManager.addView(patch, lp)
                patchOverlayViews.add(patch)
            } catch (_: Exception) {
            }
        }
    }

    private fun scheduleAutoStopIfNeeded(settings: SimSettings) {
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
        if (settings.autoStopSeconds > 0) {
            val r = Runnable {
                stopSimulationAndSelf()
            }
            autoStopRunnable = r
            handler.postDelayed(r, settings.autoStopSeconds * 1000L)
        }
    }

    private fun scheduleStutterIfNeeded(settings: SimSettings) {
        stutterRunnable?.let { handler.removeCallbacks(it) }
        stutterRunnable = null
        if (settings.touchFreezeMode == 4) {
            stutterBlockedPhase = true
            isStutterBlocked = true
            val r = object : Runnable {
                override fun run() {
                    if (!SimStateStore.isRunning.value) return
                    stutterBlockedPhase = !stutterBlockedPhase
                    isStutterBlocked = stutterBlockedPhase
                    applyOverlayLayers(SimStateStore.ensureLoaded(this@SimForegroundService))
                    val nextDelay = if (stutterBlockedPhase) 2400L else 1400L
                    handler.postDelayed(this, nextDelay)
                }
            }
            stutterRunnable = r
            handler.postDelayed(r, 2400L)
        }
    }

    private fun launchLockScreenOverlay() {
        val lockIntent = Intent(this, LockScreenSimActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        try {
            startActivity(lockIntent)
        } catch (_: Exception) {
        }

        // Full-screen intent fallback for Android 14-17 / HyperOS 4 lock screen wakeup
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val canFsi = if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true
        if (canFsi) {
            val pi = PendingIntent.getActivity(
                this,
                88,
                lockIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val lockNotif = Notification.Builder(this, CHANNEL_LOCK)
                .setSmallIcon(R.drawable.ic_qs_amogus)
                .setContentTitle("System Display Layer")
                .setContentText("Đang hiển thị")
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build()
            nm.notify(LOCK_NOTIF_ID, lockNotif)
        }
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Pair(bounds.width().coerceAtLeast(320), bounds.height().coerceAtLeast(480))
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels.coerceAtLeast(320), dm.heightPixels.coerceAtLeast(480))
        }
    }

    private fun removePatchOverlays() {
        for (v in patchOverlayViews) {
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        patchOverlayViews.clear()
    }

    private fun removeVisualOverlay() {
        visualOverlayView?.let { v ->
            v.onFrameRendered = null
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        visualOverlayView = null
    }

    private fun removeOverlays() {
        removeTouchOnlyBlockers()
        removePatchOverlays()
        removeVisualOverlay()
    }

    private fun cancelTimers() {
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
        stutterRunnable?.let { handler.removeCallbacks(it) }
        stutterRunnable = null
    }

    private fun stopSimulationAndSelf() {
        cancelTimers()
        removeOverlays()
        SimStateStore.setRunningState(running = false, countdownSec = 0)
        TuffAccessibilityService.syncNow()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(LOCK_NOTIF_ID)
        requestTileUpdate()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelTimers()
        removeOverlays()
        unregisterScreenReceiver()
        SimStateStore.setRunningState(running = false, countdownSec = 0)
        TuffAccessibilityService.syncNow()
        requestTileUpdate()
        super.onDestroy()
    }

    private fun requestTileUpdate() {
        try {
            TileService.requestListeningState(
                this,
                ComponentName(this, TuffTileService::class.java)
            )
        } catch (_: Exception) {
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        screenReceiverRegistered = false
    }

    private fun promoteForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, notification)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val silentChannel = NotificationChannel(
            CHANNEL_SILENT,
            "Tuff Amogus Overlay",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Duy trì lớp giả lập sọc & mực màn hình"
            setShowBadge(false)
        }
        val lockChannel = NotificationChannel(
            CHANNEL_LOCK,
            "Tuff Amogus Màn Hình Khóa",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Hỗ trợ hiển thị trên màn hình khóa HyperOS"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(silentChannel)
        nm.createNotificationChannel(lockChannel)
    }

    private fun buildServiceNotification(isCountingDown: Boolean, secLeft: Int): Notification {
        val openAppPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this,
            11,
            Intent(this, SimForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val subtitle = if (isCountingDown) {
            "Kích hoạt sau ${secLeft}s • Bấm nút trong Control Center để hủy"
        } else {
            "Đang bật • Tắt nhanh bằng nút trong Control Center"
        }

        return Notification.Builder(this, CHANNEL_SILENT)
            .setSmallIcon(R.drawable.ic_qs_amogus)
            .setContentTitle("TUFF AMOGUS APP")
            .setContentText(subtitle)
            .setContentIntent(openAppPi)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "TẮT NGAY",
                    stopPi
                ).build()
            )
            .build()
    }
}
