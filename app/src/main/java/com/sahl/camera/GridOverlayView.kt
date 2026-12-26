package com.sahl.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.abs

/**
 * Downsampled real-time Pro Vision map produced by [QrDecoder] from the YUV luma plane:
 * - [peakingMask]: 1 where local Sobel edge gradient exceeds focus-peaking threshold.
 * - [zebraMask]: 1 where pixel luminance >= 248 (blown highlights).
 */
data class VisionOverlayData(
    val gridW: Int,
    val gridH: Int,
    val peakingMask: ByteArray?,
    val zebraMask: ByteArray?
)

class GridOverlayView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val goldColor = SahlUi.color(context, R.color.sahl_gold)
    private val emeraldColor = SahlUi.color(context, R.color.sahl_focus_success)

    var gridMode: GridMode = GridMode.OFF
        set(value) {
            field = value
            invalidate()
        }

    var showHorizonLevel: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var showDocumentGuide: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private var levelReading: LevelReading = LevelReading()
    private var visionData: VisionOverlayData? = null
    private var flashAlpha = 0

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 255, 255, 255)
        strokeWidth = 1.25f * dp
        style = Paint.Style.STROKE
    }

    private val gridShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(55, 0, 0, 0)
        strokeWidth = 2.5f * dp
        style = Paint.Style.STROKE
    }

    private val levelLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.25f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val levelRefPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 255, 255, 255)
        strokeWidth = 1.5f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val levelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * dp
        textAlign = Paint.Align.CENTER
        setShadowLayer(4f * dp, 0f, 1f * dp, Color.argb(180, 0, 0, 0))
    }

    private val docCornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = goldColor
        strokeWidth = 3f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val docDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 255, 255, 255)
        strokeWidth = 1.2f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f * dp, 6f * dp), 0f)
    }

    private val peakingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 16, 185, 129) // Glowing Emerald focus peaking
        style = Paint.Style.FILL
    }

    private val zebraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 245, 158, 11) // Warm amber/gold highlight warning stripes
        strokeWidth = 1.4f * dp
        style = Paint.Style.STROKE
    }

    private val docRect = RectF()
    private val cornerPath = Path()

    fun updateLevel(reading: LevelReading) {
        levelReading = reading
        if (showHorizonLevel || showDocumentGuide) {
            postInvalidateOnAnimation()
        }
    }

    fun updateVisionOverlay(data: VisionOverlayData?) {
        visionData = data
        postInvalidateOnAnimation()
    }

    fun clearVisionOverlay() {
        if (visionData != null) {
            visionData = null
            postInvalidateOnAnimation()
        }
    }

    fun triggerShutterBlink() {
        flashAlpha = 160
        invalidate()
        postDelayed({
            flashAlpha = 0
            invalidate()
        }, 70)
    }

    private fun drawShadowedLine(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
        canvas.drawLine(x1, y1, x2, y2, gridShadowPaint)
        canvas.drawLine(x1, y1, x2, y2, gridPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Pro Vision Overlays (Focus Peaking & Zebra Clipping)
        val vision = visionData
        if (vision != null && vision.gridW > 0 && vision.gridH > 0) {
            drawVisionOverlay(canvas, w, h, vision)
        }

        // 2. Composition Grid
        when (gridMode) {
            GridMode.THREE_BY_THREE -> {
                val x1 = w / 3f
                val x2 = 2f * w / 3f
                val y1 = h / 3f
                val y2 = 2f * h / 3f
                drawShadowedLine(canvas, x1, 0f, x1, h)
                drawShadowedLine(canvas, x2, 0f, x2, h)
                drawShadowedLine(canvas, 0f, y1, w, y1)
                drawShadowedLine(canvas, 0f, y2, w, y2)
            }
            GridMode.GOLDEN_RATIO -> {
                val r1 = 0.381966f
                val r2 = 0.618034f
                drawShadowedLine(canvas, w * r1, 0f, w * r1, h)
                drawShadowedLine(canvas, w * r2, 0f, w * r2, h)
                drawShadowedLine(canvas, 0f, h * r1, w, h * r1)
                drawShadowedLine(canvas, 0f, h * r2, w, h * r2)
            }
            GridMode.DIAGONAL -> {
                drawShadowedLine(canvas, 0f, 0f, w, h)
                drawShadowedLine(canvas, w, 0f, 0f, h)
                val cx = w / 2f
                val cy = h / 2f
                val arm = 14f * dp
                drawShadowedLine(canvas, cx - arm, cy, cx + arm, cy)
                drawShadowedLine(canvas, cx, cy - arm, cx, cy + arm)
            }
            GridMode.OFF -> Unit
        }

        // 3. Document Scanner Framing Guide
        if (showDocumentGuide) {
            drawDocumentGuide(canvas, w, h)
        }

        // 4. Precision Horizon Spirit Level / Overhead Flat-Lay Bullseye
        if (showHorizonLevel || (showDocumentGuide && levelReading.isOverhead)) {
            drawLevel(canvas, w, h)
        }

        // 5. Shutter Blink Flash
        if (flashAlpha > 0) {
            canvas.drawColor(Color.argb(flashAlpha, 255, 255, 255))
        }
    }

    private fun drawVisionOverlay(canvas: Canvas, w: Float, h: Float, data: VisionOverlayData) {
        val cellW = w / data.gridW.toFloat()
        val cellH = h / data.gridH.toFloat()
        val peaking = data.peakingMask
        val zebra = data.zebraMask
        val dotR = (minOf(cellW, cellH) * 0.34f).coerceAtLeast(1.5f * dp)

        for (gy in 0 until data.gridH) {
            val rowOff = gy * data.gridW
            val top = gy * cellH
            val cy = top + cellH * 0.5f
            for (gx in 0 until data.gridW) {
                val idx = rowOff + gx
                val left = gx * cellW
                if (peaking != null && peaking[idx].toInt() != 0) {
                    canvas.drawCircle(left + cellW * 0.5f, cy, dotR, peakingPaint)
                }
                if (zebra != null && zebra[idx].toInt() != 0) {
                    canvas.drawLine(left, top + cellH, left + cellW, top, zebraPaint)
                }
            }
        }
    }

    private fun drawDocumentGuide(canvas: Canvas, w: Float, h: Float) {
        val padX = w * 0.085f
        val padY = h * 0.11f
        docRect.set(padX, padY, w - padX, h - padY)
        canvas.drawRoundRect(docRect, 12f * dp, 12f * dp, docDashPaint)

        val corner = 26f * dp
        cornerPath.reset()
        // Top-left
        cornerPath.moveTo(docRect.left, docRect.top + corner)
        cornerPath.lineTo(docRect.left, docRect.top)
        cornerPath.lineTo(docRect.left + corner, docRect.top)
        // Top-right
        cornerPath.moveTo(docRect.right - corner, docRect.top)
        cornerPath.lineTo(docRect.right, docRect.top)
        cornerPath.lineTo(docRect.right, docRect.top + corner)
        // Bottom-right
        cornerPath.moveTo(docRect.right, docRect.bottom - corner)
        cornerPath.lineTo(docRect.right, docRect.bottom)
        cornerPath.lineTo(docRect.right - corner, docRect.bottom)
        // Bottom-left
        cornerPath.moveTo(docRect.left + corner, docRect.bottom)
        cornerPath.lineTo(docRect.left, docRect.bottom)
        cornerPath.lineTo(docRect.left, docRect.bottom - corner)
        canvas.drawPath(cornerPath, docCornerPaint)
    }

    private fun drawLevel(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.5f

        if (levelReading.isOverhead) {
            // Overhead flat-lay bullseye: fixed gold/white outer ring + moving inner target
            val maxShift = 44f * dp
            val tx = cx + levelReading.overheadDx * maxShift * 2.2f
            val ty = cy + levelReading.overheadDy * maxShift * 2.2f
            val flat = levelReading.isOverheadLevel
            val activeColor = if (flat) goldColor else Color.argb(230, 255, 255, 255)

            levelRefPaint.color = if (flat) Color.argb(190, 16, 185, 129) else Color.argb(130, 255, 255, 255)
            val ringR = 18f * dp
            val tick = 6f * dp
            canvas.drawCircle(cx, cy, ringR, levelRefPaint)
            canvas.drawLine(cx - ringR - tick, cy, cx - ringR, cy, levelRefPaint)
            canvas.drawLine(cx + ringR, cy, cx + ringR + tick, cy, levelRefPaint)
            canvas.drawLine(cx, cy - ringR - tick, cx, cy - ringR, levelRefPaint)
            canvas.drawLine(cx, cy + ringR, cx, cy + ringR + tick, levelRefPaint)

            levelLinePaint.color = activeColor
            canvas.drawCircle(tx, ty, 12f * dp, levelLinePaint)
            canvas.drawCircle(tx, ty, 2.2f * dp, levelLinePaint)
            return
        }

        // Standard Horizon Bar
        val halfBar = 54f * dp
        val gap = 12f * dp
        val refTick = 12f * dp

        // Fixed outer reference ticks
        levelRefPaint.color = Color.argb(150, 255, 255, 255)
        canvas.drawLine(cx - halfBar - refTick - 6f * dp, cy, cx - halfBar - 6f * dp, cy, levelRefPaint)
        canvas.drawLine(cx + halfBar + 6f * dp, cy, cx + halfBar + refTick + 6f * dp, cy, levelRefPaint)

        val locked = levelReading.isLevel
        val tilt = if (locked) 0f else levelReading.rollDeg.coerceIn(-45f, 45f)
        levelLinePaint.color = if (locked) goldColor else Color.argb(225, 255, 255, 255)

        canvas.save()
        canvas.rotate(-tilt, cx, cy)
        if (locked) {
            // Solid glowing gold unified line when perfectly level
            canvas.drawLine(cx - halfBar, cy, cx + halfBar, cy, levelLinePaint)
            levelRefPaint.color = emeraldColor
            canvas.drawCircle(cx, cy, 3.5f * dp, levelRefPaint)
        } else {
            canvas.drawLine(cx - halfBar, cy, cx - gap, cy, levelLinePaint)
            canvas.drawLine(cx + gap, cy, cx + halfBar, cy, levelLinePaint)
            canvas.drawCircle(cx, cy, 2f * dp, levelLinePaint)
        }
        canvas.restore()

        if (!locked && abs(levelReading.rollDeg) >= 2f) {
            levelTextPaint.color = Color.argb(220, 255, 255, 255)
            val degText = String.format(java.util.Locale.US, "%.0f°", abs(levelReading.rollDeg))
            canvas.drawText(degText, cx, cy - 12f * dp, levelTextPaint)
        }
    }
}
