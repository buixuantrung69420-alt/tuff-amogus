package com.tuffamogus.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SimSettings(
    val seed: Int = 42069,
    val lineCount: Int = 3,
    val lineThickness: Int = 2,
    val colorMode: Int = 2, // 0=Xanh OLED, 1=Hồng AMOLED, 2=Xanh+Hồng, 3=Trắng, 4=Đa sắc RGB, 5=Đen đứt mạch
    val orientationMode: Int = 0, // 0=Dọc, 1=Ngang, 2=Dọc + Ngang
    val flickerIntensity: Int = 18, // 0..100
    val flexCableRibbon: Boolean = false,
    val flexRibbonPosPermille: Int = 740,
    val brokenLines: Boolean = false,
    val progressiveSpread: Boolean = false,
    val oledTintMode: Int = 0, // 0=Tắt, 1=Ám xanh OLED, 2=Ám hồng tím, 3=Sóng quét PWM
    val inkCount: Int = 2,
    val inkSizePermille: Int = 125,
    val inkSpreadSpeed: Int = 25,
    val deadPixelCount: Int = 0,
    val crackCount: Int = 0,
    val ghostTouchVisual: Boolean = false,

    // Touch freeze & tiny top-right Control Center keyhole (per flavor: HyperOS 4 / ColorOS 17)
    val touchFreezeMode: Int = 0, // 0=Tắt, 1=Toàn màn, 2=Nửa dưới, 3=Vùng hỏng, 4=Loạn
    val ccRightWidthDp: Int = BuildConfig.DEFAULT_CC_W_DP,
    val ccTopHeightDp: Int = BuildConfig.DEFAULT_CC_H_DP,
    val autoStopSeconds: Int = 180, // 0=Tắt, 60, 180, 300, 600
    val backupCornerTapStop: Boolean = true, // 5 chạm góc trên trái
    val countdownSeconds: Int = 0, // 0, 3, 5, 10, 30
    val showOnLockScreen: Boolean = true
)

data class PresetItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val transform: (SimSettings) -> SimSettings
)

val BUILTIN_PRESETS: List<PresetItem> = listOf(
    PresetItem(
        id = "oled_green",
        title = "Sọc xanh OLED",
        subtitle = "2 tia xanh lá 1:1",
        badge = "OLED",
        transform = {
            it.copy(
                lineCount = 2,
                lineThickness = 2,
                colorMode = 0,
                orientationMode = 0,
                flickerIntensity = 15,
                flexCableRibbon = false,
                brokenLines = false,
                oledTintMode = 0,
                inkCount = 0,
                deadPixelCount = 0,
                crackCount = 0
            )
        }
    ),
    PresetItem(
        id = "green_pink_mix",
        title = "Xanh + Hồng",
        subtitle = "Cụm sọc cấn cáp",
        badge = "HOT",
        transform = {
            it.copy(
                lineCount = 6,
                lineThickness = 2,
                colorMode = 2,
                orientationMode = 0,
                flickerIntensity = 22,
                flexCableRibbon = false,
                brokenLines = false,
                oledTintMode = 0,
                inkCount = 1,
                inkSizePermille = 95,
                deadPixelCount = 0,
                crackCount = 0
            )
        }
    ),
    PresetItem(
        id = "flex_cable_rip",
        title = "Hỏng cổ cáp",
        subtitle = "56 sọc RGB + đứt",
        badge = "CÁP",
        transform = {
            it.copy(
                lineCount = 14,
                lineThickness = 2,
                colorMode = 4,
                orientationMode = 2,
                flickerIntensity = 55,
                flexCableRibbon = true,
                brokenLines = true,
                oledTintMode = 3,
                inkCount = 1,
                inkSizePermille = 105,
                deadPixelCount = 24,
                crackCount = 0
            )
        }
    ),
    PresetItem(
        id = "ink_bleed_corner",
        title = "Mực đen loang",
        subtitle = "#000000 lan dần",
        badge = "MỰC",
        transform = {
            it.copy(
                lineCount = 1,
                lineThickness = 1,
                colorMode = 0,
                orientationMode = 0,
                flickerIntensity = 15,
                flexCableRibbon = false,
                progressiveSpread = true,
                oledTintMode = 0,
                inkCount = 3,
                inkSizePermille = 145,
                inkSpreadSpeed = 50,
                deadPixelCount = 0,
                crackCount = 0
            )
        }
    ),
    PresetItem(
        id = "drop_smash_zone_freeze",
        title = "Rơi vỡ + Liệt",
        subtitle = "Nứt + mực + đơ vùng",
        badge = "VỠ",
        transform = {
            it.copy(
                lineCount = 8,
                lineThickness = 2,
                colorMode = 2,
                orientationMode = 2,
                flickerIntensity = 38,
                flexCableRibbon = true,
                brokenLines = true,
                oledTintMode = 0,
                inkCount = 3,
                inkSizePermille = 140,
                inkSpreadSpeed = 30,
                deadPixelCount = 32,
                crackCount = 2,
                touchFreezeMode = 3
            )
        }
    ),
    PresetItem(
        id = "dying_panel_ghost",
        title = "Hấp hối + Loạn",
        subtitle = "Ám xanh + chạm ma",
        badge = "LOẠN",
        transform = {
            it.copy(
                lineCount = 10,
                lineThickness = 2,
                colorMode = 4,
                orientationMode = 2,
                flickerIntensity = 65,
                flexCableRibbon = true,
                brokenLines = true,
                progressiveSpread = true,
                oledTintMode = 1,
                inkCount = 3,
                inkSizePermille = 125,
                inkSpreadSpeed = 55,
                deadPixelCount = 48,
                crackCount = 1,
                ghostTouchVisual = true,
                touchFreezeMode = 4
            )
        }
    ),
    PresetItem(
        id = "full_freeze_troll",
        title = "Liệt full màn",
        subtitle = "Khóa cả màn",
        badge = "FULL",
        transform = {
            it.copy(
                lineCount = 4,
                lineThickness = 2,
                colorMode = 2,
                orientationMode = 0,
                flickerIntensity = 20,
                flexCableRibbon = false,
                inkCount = 2,
                inkSizePermille = 120,
                deadPixelCount = 0,
                touchFreezeMode = 1,
                ccRightWidthDp = BuildConfig.DEFAULT_CC_W_DP,
                ccTopHeightDp = BuildConfig.DEFAULT_CC_H_DP,
                autoStopSeconds = 180
            )
        }
    ),
    PresetItem(
        id = "pure_ink_only",
        title = "Chỉ chảy mực",
        subtitle = "Không sọc",
        badge = "ĐEN",
        transform = {
            it.copy(
                lineCount = 0,
                flexCableRibbon = false,
                oledTintMode = 0,
                inkCount = 4,
                inkSizePermille = 140,
                inkSpreadSpeed = 35,
                deadPixelCount = 0,
                crackCount = 0
            )
        }
    )
)

object SimStateStore {
    private const val PREFS_NAME = "tuff_amogus_prefs"
    private const val PREFS_SCHEMA_VERSION = 2

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _countdownRemaining = MutableStateFlow(0)
    val countdownRemaining: StateFlow<Int> = _countdownRemaining.asStateFlow()

    private val _settings = MutableStateFlow(SimSettings())
    val settings: StateFlow<SimSettings> = _settings.asStateFlow()

    private var loaded = false

    fun ensureLoaded(context: Context): SimSettings {
        if (!loaded) {
            val loadedSettings = readPrefs(context)
            _settings.value = loadedSettings
            RustEngine.applySettings(loadedSettings)
            loaded = true
        }
        return _settings.value
    }

    fun updateSettings(context: Context, updated: SimSettings) {
        _settings.value = updated
        loaded = true
        writePrefs(context, updated)
        RustEngine.applySettings(updated)
    }

    fun setRunningState(running: Boolean, countdownSec: Int = 0) {
        _isRunning.value = running
        _countdownRemaining.value = countdownSec
    }

    private fun readPrefs(context: Context): SimSettings {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val d = SimSettings()
        if (p.getInt("schemaVersion", 1) < PREFS_SCHEMA_VERSION) {
            // Upgrade v1.7.0 users seamlessly to crisp v1.8.0 Mi 15 Ultra defaults
            writePrefs(context, d)
            return d
        }
        return SimSettings(
            seed = p.getInt("seed", d.seed),
            lineCount = p.getInt("lineCount", d.lineCount),
            lineThickness = p.getInt("lineThickness", d.lineThickness),
            colorMode = p.getInt("colorMode", d.colorMode),
            orientationMode = p.getInt("orientationMode", d.orientationMode),
            flickerIntensity = p.getInt("flickerIntensity", d.flickerIntensity),
            flexCableRibbon = p.getBoolean("flexCableRibbon", d.flexCableRibbon),
            flexRibbonPosPermille = p.getInt("flexRibbonPosPermille", d.flexRibbonPosPermille),
            brokenLines = p.getBoolean("brokenLines", d.brokenLines),
            progressiveSpread = p.getBoolean("progressiveSpread", d.progressiveSpread),
            oledTintMode = p.getInt("oledTintMode", d.oledTintMode),
            inkCount = p.getInt("inkCount", d.inkCount),
            inkSizePermille = p.getInt("inkSizePermille", d.inkSizePermille),
            inkSpreadSpeed = p.getInt("inkSpreadSpeed", d.inkSpreadSpeed),
            deadPixelCount = p.getInt("deadPixelCount", d.deadPixelCount),
            crackCount = p.getInt("crackCount", d.crackCount),
            ghostTouchVisual = p.getBoolean("ghostTouchVisual", d.ghostTouchVisual),
            touchFreezeMode = p.getInt("touchFreezeMode", d.touchFreezeMode),
            ccRightWidthDp = p.getInt("ccRightWidthDp", d.ccRightWidthDp),
            ccTopHeightDp = p.getInt("ccTopHeightDp", d.ccTopHeightDp),
            autoStopSeconds = p.getInt("autoStopSeconds", d.autoStopSeconds),
            backupCornerTapStop = p.getBoolean("backupCornerTapStop", d.backupCornerTapStop),
            countdownSeconds = p.getInt("countdownSeconds", d.countdownSeconds),
            showOnLockScreen = p.getBoolean("showOnLockScreen", d.showOnLockScreen)
        )
    }

    private fun writePrefs(context: Context, s: SimSettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("schemaVersion", PREFS_SCHEMA_VERSION)
            .putInt("seed", s.seed)
            .putInt("lineCount", s.lineCount)
            .putInt("lineThickness", s.lineThickness)
            .putInt("colorMode", s.colorMode)
            .putInt("orientationMode", s.orientationMode)
            .putInt("flickerIntensity", s.flickerIntensity)
            .putBoolean("flexCableRibbon", s.flexCableRibbon)
            .putInt("flexRibbonPosPermille", s.flexRibbonPosPermille)
            .putBoolean("brokenLines", s.brokenLines)
            .putBoolean("progressiveSpread", s.progressiveSpread)
            .putInt("oledTintMode", s.oledTintMode)
            .putInt("inkCount", s.inkCount)
            .putInt("inkSizePermille", s.inkSizePermille)
            .putInt("inkSpreadSpeed", s.inkSpreadSpeed)
            .putInt("deadPixelCount", s.deadPixelCount)
            .putInt("crackCount", s.crackCount)
            .putBoolean("ghostTouchVisual", s.ghostTouchVisual)
            .putInt("touchFreezeMode", s.touchFreezeMode)
            .putInt("ccRightWidthDp", s.ccRightWidthDp)
            .putInt("ccTopHeightDp", s.ccTopHeightDp)
            .putInt("autoStopSeconds", s.autoStopSeconds)
            .putBoolean("backupCornerTapStop", s.backupCornerTapStop)
            .putInt("countdownSeconds", s.countdownSeconds)
            .putBoolean("showOnLockScreen", s.showOnLockScreen)
            .apply()
    }
}
