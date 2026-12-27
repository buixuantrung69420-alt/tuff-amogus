package com.tuffamogus.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class TuffTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        val currentlyRunning = SimStateStore.isRunning.value

        if (currentlyRunning) {
            // Instant hidden emergency OFF from HyperOS 4 Control Center!
            SimForegroundService.stop(this)
            SimStateStore.setRunningState(false, 0)
            syncTileUi(forceActive = false)
            return
        }

        if (!Settings.canDrawOverlays(this) && !HyperOsHelper.isAccessibilityEnabled(this)) {
            openMainAppFromTile()
            return
        }

        // Start simulation directly from Control Center!
        SimStateStore.ensureLoaded(this)
        try {
            SimForegroundService.start(this, skipCountdown = true)
            syncTileUi(forceActive = true)
        } catch (_: Exception) {
            // Fallback on strict background restriction: open app cleanly
            openMainAppFromTile()
        }
    }

    private fun openMainAppFromTile() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                420,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun syncTileUi(forceActive: Boolean? = null) {
        val tile = qsTile ?: return
        val active = forceActive ?: SimStateStore.isRunning.value
        val hasPerm = Settings.canDrawOverlays(this) || HyperOsHelper.isAccessibilityEnabled(this)

        tile.label = getString(R.string.qs_tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                active -> "Đang bật (Bấm để tắt)"
                !hasPerm -> "Cần cấp quyền"
                else -> "Tắt"
            }
        }
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
