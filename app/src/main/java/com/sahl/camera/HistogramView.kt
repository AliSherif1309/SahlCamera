package com.sahl.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

class HistogramView(context: Context) : View(context) {
    private val bins = IntArray(64)
    private var maxBin = 1

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA101216.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3E8F5E9.toInt()
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val rect = RectF()
    private val path = Path()

    fun updateBins(newBins: IntArray) {
        if (newBins.size != 64) return
        System.arraycopy(newBins, 0, bins, 0, 64)
        var peak = 1
        for (b in bins) {
            if (b > peak) peak = b
        }
        maxBin = peak
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = 16f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        val padX = 8f
        val padY = 6f
        val plotW = (w - padX * 2f).coerceAtLeast(1f)
        val plotH = (h - padY * 2f).coerceAtLeast(1f)
        val stepX = plotW / 63f

        path.reset()
        path.moveTo(padX, h - padY)
        for (i in 0 until 64) {
            val norm = (bins[i].toFloat() / maxBin.toFloat()).coerceIn(0f, 1f)
            val x = padX + i * stepX
            val y = h - padY - norm * plotH
            path.lineTo(x, y)
        }
        path.lineTo(padX + plotW, h - padY)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, linePaint)
    }
}
