package com.tuffamogus.app

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class LockScreenSimActivity : Activity() {

    private var scope: CoroutineScope? = null
    private var watchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            // Allows swiping top edge on HyperOS 4 lock screen to pull down Control Center & tap Tuff Amogus tile
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val settings = SimStateStore.ensureLoaded(this)
        RustEngine.applySettings(settings)

        val density = resources.displayMetrics.density
        val ccRightPx = (settings.ccRightWidthDp * density).toInt()
        val ccTopPx = (settings.ccTopHeightDp * density).toInt()

        val renderView = RustRenderView(this, darkBackdrop = true).apply {
            setOnTouchListener { v, event ->
                // Let swipes starting in the tiny top-right corner pull down HyperOS 4 Control Center
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    event.x >= v.width - ccRightPx &&
                    event.y <= ccTopPx
                ) {
                    return@setOnTouchListener false
                }
                if (event.actionMasked == MotionEvent.ACTION_DOWN && settings.backupCornerTapStop) {
                    val w = v.width.coerceAtLeast(1).toFloat()
                    val h = v.height.coerceAtLeast(1).toFloat()
                    if (RustEngine.nativeOnHiddenTap(event.x / w, event.y / h, SystemClock.uptimeMillis())) {
                        SimForegroundService.stop(this@LockScreenSimActivity)
                        finish()
                    }
                }
                true
            }
        }
        setContentView(renderView)

        val actScope = CoroutineScope(Dispatchers.Main.immediate)
        scope = actScope
        watchJob = actScope.launch {
            SimStateStore.isRunning.collect { running ->
                if (!running && !isFinishing) {
                    finish()
                }
            }
        }
    }

    override fun onBackPressed() {
        val settings = SimStateStore.ensureLoaded(this)
        if (settings.touchFreezeMode == 0) {
            super.onBackPressed()
        }
        // When touch freeze is enabled, block accidental Back navigation on lock screen
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope?.cancel()
        super.onDestroy()
    }
}
