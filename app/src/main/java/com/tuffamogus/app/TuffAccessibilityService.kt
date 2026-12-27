package com.tuffamogus.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Renders Rust OLED lines & pitch-black #000000 ink at TYPE_ACCESSIBILITY_OVERLAY (Z-Layer 31),
 * which sits ON TOP OF HyperOS 4 Control Center, Notification Shade, Status Bar, and Lock Screen,
 * and is exempt from Android 12-17 untrusted-touch 0.8f opacity clamping.
 */
class TuffAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TuffAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val mainHandler = Handler(Looper.getMainLooper())

        fun isServiceConnected(): Boolean = instance != null

        fun syncNow() {
            mainHandler.post {
                instance?.syncOverlays()
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private var a11yVisualView: RustRenderView? = null
    private val a11yShieldViews = mutableListOf<View>()
    private var systemShadeExpanded = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
        _isConnected.value = true
        systemShadeExpanded = detectSystemShadeExpanded()
        syncOverlays()
        SimForegroundService.refreshIfRunning(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val active = SimStateStore.isRunning.value && SimStateStore.countdownRemaining.value == 0
        if (!active) return
        val settings = SimStateStore.ensureLoaded(this)
        val fullFreezeActive = settings.touchFreezeMode == 1 ||
            (settings.touchFreezeMode == 4 && SimForegroundService.isStutterBlocked)
        if (!fullFreezeActive) return

        // Only needed when falling back to Layer-31 body blocking (no SYSTEM_ALERT_WINDOW permission)
        if (!Settings.canDrawOverlays(this)) {
            val expanded = detectSystemShadeExpanded()
            if (expanded != systemShadeExpanded) {
                systemShadeExpanded = expanded
                rebuildShields(settings)
            }
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        removeAllViews()
        instance = null
        _isConnected.value = false
        SimForegroundService.refreshIfRunning(this)
    }

    fun syncOverlays() {
        if (!::windowManager.isInitialized) {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }
        val active = SimStateStore.isRunning.value && SimStateStore.countdownRemaining.value == 0
        if (!active) {
            removeAllViews()
            return
        }

        val settings = SimStateStore.ensureLoaded(this)
        RustEngine.applySettings(settings)
        attachVisualIfNeeded()
        rebuildShields(settings)
    }

    private fun attachVisualIfNeeded() {
        if (a11yVisualView != null) return
        val (screenW, screenH) = getRealScreenSize()

        val view = RustRenderView(this, darkBackdrop = false)
        val lp = WindowManager.LayoutParams(
            screenW,
            screenH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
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
            a11yVisualView = view
        } catch (_: Exception) {
        }
    }

    private fun rebuildShields(settings: SimSettings) {
        removeShields()

        val fullFreezeActive = settings.touchFreezeMode == 1 ||
            (settings.touchFreezeMode == 4 && SimForegroundService.isStutterBlocked)
        if (!fullFreezeActive) return

        val (screenW, screenH) = getRealScreenSize()
        val density = resources.displayMetrics.density
        val statusBarH = getStatusBarHeightPx()
        val ccRightW = (settings.ccRightWidthDp * density).toInt().coerceIn(24, (screenW * 2) / 3)
        val ccTopH = (settings.ccTopHeightDp * density).toInt().coerceIn(12, screenH / 4)
        val cutX = (screenW - ccRightW).coerceIn(24, screenW - 24)
        val shieldH = maxOf(ccTopH, statusBarH + (8 * density).toInt()).coerceAtMost(screenH / 4)

        // 1. Layer-31 Top-Left Status Bar shield: blocks Notification Shade pull-down completely
        addShieldView(0, 0, cutX, shieldH, settings, screenW, screenH)

        // 2. Layer-31 Top-Right Under-Keyhole shield: leaves ONLY [cutX..screenW, 0..ccTopH] open
        //    to pull down Control Center, while leaving y >= shieldH free so Quick Settings tiles work.
        if (shieldH > ccTopH) {
            addShieldView(cutX, ccTopH, screenW - cutX, shieldH - ccTopH, settings, screenW, screenH)
        }

        // 3. Fallback body blocker only when SYSTEM_ALERT_WINDOW is missing and shade isn't expanded
        if (!Settings.canDrawOverlays(this) && !systemShadeExpanded) {
            addShieldView(0, shieldH, screenW, screenH - shieldH, settings, screenW, screenH)
        }
    }

    private fun addShieldView(
        rx: Int,
        ry: Int,
        rw: Int,
        rh: Int,
        settings: SimSettings,
        screenW: Int,
        screenH: Int
    ) {
        if (rw <= 0 || rh <= 0) return

        val shield = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && settings.backupCornerTapStop) {
                    val normX = (event.rawX / screenW.toFloat()).coerceIn(0f, 1f)
                    val normY = (event.rawY / screenH.toFloat()).coerceIn(0f, 1f)
                    if (RustEngine.nativeOnHiddenTap(normX, normY, SystemClock.uptimeMillis())) {
                        SimForegroundService.stop(this@TuffAccessibilityService)
                    }
                }
                true
            }
        }

        val lp = WindowManager.LayoutParams(
            rw,
            rh,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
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
            windowManager.addView(shield, lp)
            a11yShieldViews.add(shield)
        } catch (_: Exception) {
        }
    }

    private fun detectSystemShadeExpanded(): Boolean {
        return try {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) return false
            val (_, screenH) = getRealScreenSize()
            val wins = windows ?: return false
            for (w in wins) {
                if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                    val r = Rect()
                    w.getBoundsInScreen(r)
                    if (r.height() > screenH / 3) return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun getStatusBarHeightPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallback = (38 * resources.displayMetrics.density).toInt()
        return if (id > 0) resources.getDimensionPixelSize(id).coerceAtLeast(fallback / 2) else fallback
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

    private fun removeShields() {
        for (v in a11yShieldViews) {
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        a11yShieldViews.clear()
    }

    private fun removeAllViews() {
        removeShields()
        a11yVisualView?.let { v ->
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        a11yVisualView = null
    }
}
