package com.tuffamogus.app

import android.app.NotificationManager
import android.app.StatusBarManager
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import java.util.concurrent.Executors

object HyperOsHelper {

    fun isColorOsBuild(): Boolean = BuildConfig.ROM_TARGET == "coloros"

    fun isXiaomiOrHyperOs(): Boolean {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
    }

    fun isColorOsDevice(): Boolean {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return m.contains("oppo") || m.contains("oneplus") || m.contains("realme")
    }

    fun openColorOsAutoLaunch(context: Context) {
        val targets = listOf(
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            ),
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.startupapp.StartupAppListActivity"
            ),
            ComponentName(
                "com.oplus.battery",
                "com.oplus.powermanager.fuelgaue.PowerControlActivity"
            ),
            ComponentName(
                "com.oppo.safe",
                "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
        )
        for (c in targets) {
            val i = Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, i)) return
        }
        openAppDetails(context)
    }

    fun openColorOsBattery(context: Context) {
        val targets = listOf(
            ComponentName(
                "com.oplus.battery",
                "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
            ),
            ComponentName(
                "com.coloros.oppoguardelf",
                "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
            )
        )
        for (c in targets) {
            val i = Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, i)) return
        }
        requestBatteryUnrestricted(context)
    }

    fun canOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (TuffAccessibilityService.isServiceConnected()) return true
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val fullName = "${context.packageName}/${TuffAccessibilityService::class.java.name}"
        val shortName = "${context.packageName}/.TuffAccessibilityService"
        return enabled.split(':').any {
            it.equals(fullName, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStart(context, intent)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 34) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    fun openOverlayPermission(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStart(context, intent)
    }

    /**
     * Opens Xiaomi MIUI / HyperOS 4 "Other Permissions" screen directly where
     * "Show on Lock screen" and "Display pop-up windows while running in background" live.
     */
    fun openHyperOsOtherPermissions(context: Context) {
        val miuiV8 = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            )
            putExtra("extra_pkgname", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val miuiLegacy = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.AppPermissionsEditorActivity"
            )
            putExtra("extra_pkgname", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!tryStart(context, miuiV8) && !tryStart(context, miuiLegacy)) {
            openAppDetails(context)
        }
    }

    fun openHyperOsAutostart(context: Context) {
        val autoStart = Intent().apply {
            component = ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!tryStart(context, autoStart)) {
            openAppDetails(context)
        }
    }

    fun requestBatteryUnrestricted(context: Context) {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!tryStart(context, intent)) {
            openAppDetails(context)
        }
    }

    fun openFullScreenIntentSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 34) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, intent)) return
        }
        openAppDetails(context)
    }

    fun openAppDetails(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStart(context, intent)
    }

    /**
     * Uses Android 13-17 StatusBarManager.requestAddTileService to add the Tuff Amogus button
     * directly into HyperOS 4 Control Center with 1 tap!
     */
    fun requestAddControlCenterTile(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sbm = context.getSystemService(StatusBarManager::class.java)
            if (sbm != null) {
                sbm.requestAddTileService(
                    ComponentName(context, TuffTileService::class.java),
                    context.getString(R.string.qs_tile_label),
                    Icon.createWithResource(context, R.drawable.ic_qs_amogus),
                    Executors.newSingleThreadExecutor()
                ) { result ->
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        val msg = when (result) {
                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                "Đã thêm nút Tuff Amogus vào Control Center!"
                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                "Nút Tuff Amogus đã có sẵn trong Control Center rồi!"
                            else ->
                                "Hãy kéo Control Center xuống → Sửa → kéo nút Tuff Amogus lên nhé."
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                }
                return
            }
        }
        Toast.makeText(
            context,
            "Hãy kéo Control Center xuống → bấm Sửa → thêm nút Tuff Amogus!",
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * Renders a crisp broken-OLED frame via Rust and applies it directly to the Lock Screen wallpaper.
     */
    fun applyLockScreenWallpaper(context: Context, onDone: (Boolean) -> Unit) {
        Executors.newSingleThreadExecutor().execute {
            val ok = try {
                val dm = context.resources.displayMetrics
                val w = dm.widthPixels.coerceIn(720, 1600)
                val h = dm.heightPixels.coerceIn(1280, 3600)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val settings = SimStateStore.ensureLoaded(context)
                RustEngine.applySettings(settings)
                RustEngine.nativeRenderFrame(bmp, SystemClock.uptimeMillis(), true)
                val wm = WallpaperManager.getInstance(context)
                wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
                bmp.recycle()
                true
            } catch (_: Exception) {
                false
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                onDone(ok)
            }
        }
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun safeStart(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "Không mở được trang cài đặt này", Toast.LENGTH_SHORT).show()
        }
    }
}
