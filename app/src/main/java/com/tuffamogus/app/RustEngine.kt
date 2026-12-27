package com.tuffamogus.app

import android.graphics.Bitmap

object RustEngine {
    init {
        System.loadLibrary("tuff_amogus_core")
    }

    @JvmStatic
    external fun nativeConfigure(
        seed: Int,
        lineCount: Int,
        lineThickness: Int,
        colorMode: Int,
        orientationMode: Int,
        flickerIntensity: Int,
        flexCableRibbon: Boolean,
        flexRibbonPosPermille: Int,
        brokenLines: Boolean,
        progressiveSpread: Boolean,
        oledTintMode: Int,
        inkCount: Int,
        inkSizePermille: Int,
        inkSpreadSpeed: Int,
        deadPixelCount: Int,
        crackCount: Int,
        ghostTouchVisual: Boolean
    )

    @JvmStatic
    external fun nativeAddManualInk(normX: Float, normY: Float, radiusNorm: Float)

    @JvmStatic
    external fun nativeBeginInkStroke(normX: Float, normY: Float, radiusNorm: Float)

    @JvmStatic
    external fun nativeAppendInkStroke(normX: Float, normY: Float, radiusNorm: Float)

    @JvmStatic
    external fun nativeAddManualLine(
        normPos: Float,
        horizontal: Boolean,
        colorMode: Int,
        thickness: Int
    )

    @JvmStatic
    external fun nativeAddManualCrack(normX: Float, normY: Float)

    @JvmStatic
    external fun nativeUndoManual()

    @JvmStatic
    external fun nativeClearManual()

    @JvmStatic
    external fun nativeResetTimer()

    @JvmStatic
    external fun nativeRenderFrame(bitmap: Bitmap, nowMs: Long, darkBackdrop: Boolean)

    @JvmStatic
    external fun nativeComputeDeadZones(
        screenWidth: Int,
        screenHeight: Int,
        touchMode: Int,
        ccRightWidthPx: Int,
        ccTopHeightPx: Int
    ): IntArray

    @JvmStatic
    external fun nativeComputeInkBounds(
        screenWidth: Int,
        screenHeight: Int,
        ccRightWidthPx: Int,
        ccTopHeightPx: Int
    ): IntArray

    @JvmStatic
    external fun nativeOnHiddenTap(xNorm: Float, yNorm: Float, timestampMs: Long): Boolean

    fun applySettings(s: SimSettings) {
        nativeConfigure(
            seed = s.seed,
            lineCount = s.lineCount,
            lineThickness = s.lineThickness,
            colorMode = s.colorMode,
            orientationMode = s.orientationMode,
            flickerIntensity = s.flickerIntensity,
            flexCableRibbon = s.flexCableRibbon,
            flexRibbonPosPermille = s.flexRibbonPosPermille,
            brokenLines = s.brokenLines,
            progressiveSpread = s.progressiveSpread,
            oledTintMode = s.oledTintMode,
            inkCount = s.inkCount,
            inkSizePermille = s.inkSizePermille,
            inkSpreadSpeed = s.inkSpreadSpeed,
            deadPixelCount = s.deadPixelCount,
            crackCount = s.crackCount,
            ghostTouchVisual = s.ghostTouchVisual
        )
    }
}
