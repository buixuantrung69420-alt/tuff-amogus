package com.tuffamogus.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.max
import kotlin.math.min

class RustRenderView(
    context: Context,
    var darkBackdrop: Boolean = false
) : View(context), Choreographer.FrameCallback {

    private var frameBitmap: Bitmap? = null
    val currentBitmap: Bitmap? get() = frameBitmap
    var onFrameRendered: (() -> Unit)? = null

    private val dstRect = Rect()
    // Zero filtering/antialiasing so 1px physical AMOLED columns never blur
    private val paint = Paint(0).apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private var running = false
    private var lastFrameNs = 0L

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        frameBitmap?.recycle()
        frameBitmap = null
        super.onDetachedFromWindow()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        // ~35 FPS cadence keeps 1440x3200 PWM shimmer smooth with low CPU usage
        if (frameTimeNanos - lastFrameNs >= 28_000_000L) {
            lastFrameNs = frameTimeNanos
            invalidate()
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dstRect.set(0, 0, w, h)
        rebuildBuffer(w, h)
    }

    private fun rebuildBuffer(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        // Native 1:1 hardware pixel resolution (1440x3200 on Xiaomi 15 Ultra stays exact 1:1!)
        val targetShortEdge = 1600
        val shortEdge = min(viewW, viewH)
        val scale = if (shortEdge > targetShortEdge) {
            targetShortEdge.toFloat() / shortEdge.toFloat()
        } else {
            1.0f
        }
        val bw = max(64, (viewW * scale).toInt())
        val bh = max(64, (viewH * scale).toInt())

        val existing = frameBitmap
        if (existing != null && existing.width == bw && existing.height == bh && !existing.isRecycled) {
            return
        }
        existing?.recycle()
        frameBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = frameBitmap
        if (bmp == null || bmp.isRecycled) {
            rebuildBuffer(width, height)
        }
        val activeBmp = frameBitmap ?: return
        RustEngine.nativeRenderFrame(activeBmp, SystemClock.uptimeMillis(), darkBackdrop)
        dstRect.set(0, 0, width, height)
        canvas.drawBitmap(activeBmp, null, dstRect, paint)
        onFrameRendered?.invoke()
    }
}
