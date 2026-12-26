package com.sahl.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

object ZoomRulerMath {
    data class Stop(val label: String, val ratio: Float)

    fun buildStops(minZ: Float, maxZ: Float): List<Stop> {
        val list = mutableListOf<Stop>()
        if (minZ < 0.85f) {
            val wideLabel = if (minZ <= 0.55f) "0.5×" else "0.6×"
            list.add(Stop(wideLabel, minZ))
        }
        list.add(Stop("1×", 1f.coerceIn(minZ, maxZ)))
        if (maxZ >= 2f) list.add(Stop("2×", 2f))
        if (maxZ >= 3f) list.add(Stop("3×", 3f))
        if (maxZ >= 5f) list.add(Stop("5×", 5f))
        return list
    }

    /**
     * Maps normalized `0f..1f` ruler fraction logarithmically to `minZ..maxZ` so
     * zoom feels perceptually linear from 0.6x to 10x.
     */
    fun fractionToZoom(fraction: Float, minZ: Float, maxZ: Float): Float {
        val lo = minZ.coerceAtLeast(0.1f)
        val hi = maxZ.coerceAtLeast(lo)
        if (hi <= lo) return lo
        val f = fraction.coerceIn(0f, 1f)
        return (lo * exp(ln((hi / lo).toDouble()) * f.toDouble())).toFloat().coerceIn(lo, hi)
    }

    fun zoomToFraction(zoom: Float, minZ: Float, maxZ: Float): Float {
        val lo = minZ.coerceAtLeast(0.1f)
        val hi = maxZ.coerceAtLeast(lo)
        if (hi <= lo) return 0f
        val clamped = zoom.coerceIn(lo, hi)
        return (ln((clamped / lo).toDouble()) / ln((hi / lo).toDouble())).toFloat().coerceIn(0f, 1f)
    }

    fun formatZoomLabel(zoom: Float): String {
        return if (zoom >= 10f) {
            String.format(java.util.Locale.US, "%.0f×", zoom)
        } else if (abs(zoom - zoom.toInt()) < 0.05f && zoom >= 1f) {
            "${zoom.toInt()}×"
        } else {
            String.format(java.util.Locale.US, "%.1f×", zoom)
        }
    }

    fun nearestStopIndex(zoom: Float, stops: List<Stop>): Int {
        if (stops.isEmpty()) return 0
        val safe = zoom.coerceAtLeast(0.01f)
        return stops.indices.minByOrNull { idx ->
            abs(ln(safe.toDouble()) - ln(stops[idx].ratio.coerceAtLeast(0.01f).toDouble()))
        } ?: 0
    }
}

/**
 * Tactile, flagship Zoom Control:
 * - Idle state: crisp emerald & gold optical zoom pills (`0.6×`, `1×`, `2×`, `3×`, `5×`).
 * - Dragging horizontally anywhere across the bar expands into a smooth logarithmic
 *   tick-mark ruler with exact live magnification readout (`2.4×`) and haptic stop detents.
 */
class ZoomRulerView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val gold = SahlUi.color(context, R.color.sahl_gold)
    private val hudEmerald = SahlUi.color(context, R.color.sahl_hud_emerald)
    private val hudScrim = SahlUi.color(context, R.color.sahl_hud_scrim)
    private val hudPanel = SahlUi.color(context, R.color.sahl_hud_panel)
    private val hudBorder = SahlUi.color(context, R.color.sahl_hud_border)

    var onZoomSelected: ((Float) -> Unit)? = null

    private var minZoom = 1f
    private var maxZoom = 4f
    private var currentZoom = 1f
    private var stops: List<ZoomRulerMath.Stop> = ZoomRulerMath.buildStops(1f, 4f)

    private var scrubbing = false
    private var downX = 0f
    private var startZoom = 1f
    private var lastDetentIdx = -1

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * dp
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val pillRects = mutableListOf<RectF>()
    private val tmpRect = RectF()

    private val collapseRunnable = Runnable {
        if (scrubbing) {
            scrubbing = false
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(collapseRunnable)
        super.onDetachedFromWindow()
    }

    fun setZoomRange(minZ: Float, maxZ: Float, curZ: Float) {
        minZoom = minZ.coerceAtLeast(0.1f)
        maxZoom = maxZ.coerceAtLeast(minZoom)
        currentZoom = curZ.coerceIn(minZoom, maxZoom)
        stops = ZoomRulerMath.buildStops(minZoom, maxZoom)
        invalidate()
    }

    fun updateCurrentZoom(curZ: Float) {
        currentZoom = curZ.coerceIn(minZoom, maxZoom)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = (272 * dp).toInt()
        val desiredH = (44 * dp).toInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (scrubbing) {
            drawRuler(canvas, w, h)
        } else {
            drawPills(canvas, w, h)
        }
    }

    private fun drawPills(canvas: Canvas, w: Float, h: Float) {
        pillRects.clear()
        val count = stops.size.coerceAtLeast(1)
        val pillW = 42f * dp
        val pillH = 30f * dp
        val gap = 7f * dp
        val totalW = count * pillW + (count - 1) * gap
        val startX = (w - totalW) * 0.5f
        val top = (h - pillH) * 0.5f
        val radius = pillH * 0.5f
        val activeIdx = ZoomRulerMath.nearestStopIndex(currentZoom, stops)

        for (i in stops.indices) {
            val left = startX + i * (pillW + gap)
            val r = RectF(left, top, left + pillW, top + pillH)
            pillRects.add(r)

            val active = i == activeIdx
            bgPaint.color = if (active) hudEmerald else hudScrim
            canvas.drawRoundRect(r, radius, radius, bgPaint)

            strokePaint.color = if (active) gold else hudBorder
            strokePaint.strokeWidth = (if (active) 1.25f else 0.75f) * dp
            canvas.drawRoundRect(r, radius, radius, strokePaint)

            textPaint.color = if (active) gold else Color.WHITE
            textPaint.textSize = 11.5f * dp
            val label = if (active && abs(currentZoom - stops[i].ratio) > 0.12f) {
                ZoomRulerMath.formatZoomLabel(currentZoom)
            } else {
                stops[i].label
            }
            val textY = r.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(label, r.centerX(), textY, textPaint)
        }
    }

    private fun drawRuler(canvas: Canvas, w: Float, h: Float) {
        val barH = 38f * dp
        val top = (h - barH) * 0.5f
        tmpRect.set(4f * dp, top, w - 4f * dp, top + barH)
        bgPaint.color = hudPanel
        canvas.drawRoundRect(tmpRect, barH * 0.5f, barH * 0.5f, bgPaint)
        strokePaint.color = gold
        strokePaint.strokeWidth = 1.2f * dp
        canvas.drawRoundRect(tmpRect, barH * 0.5f, barH * 0.5f, strokePaint)

        val padX = 20f * dp
        val trackW = (w - padX * 2f).coerceAtLeast(1f)
        val ticks = 28
        val frac = ZoomRulerMath.zoomToFraction(currentZoom, minZoom, maxZoom)
        val markerX = padX + frac * trackW

        for (i in 0..ticks) {
            val t = i.toFloat() / ticks.toFloat()
            val x = padX + t * trackW
            val isMajor = i % 7 == 0
            val tickH = (if (isMajor) 11f else 6f) * dp
            tickPaint.strokeWidth = (if (isMajor) 1.5f else 1f) * dp
            tickPaint.color = if (abs(x - markerX) < 10f * dp) gold else Color.argb(145, 255, 255, 255)
            val cy = tmpRect.bottom - 9f * dp
            canvas.drawLine(x, cy - tickH * 0.5f, x, cy + tickH * 0.5f, tickPaint)
        }

        // Active golden indicator needle + live magnification text
        tickPaint.color = gold
        tickPaint.strokeWidth = 2.5f * dp
        canvas.drawLine(markerX, tmpRect.bottom - 17f * dp, markerX, tmpRect.bottom - 3f * dp, tickPaint)

        textPaint.color = gold
        textPaint.textSize = 12f * dp
        canvas.drawText(
            ZoomRulerMath.formatZoomLabel(currentZoom),
            w * 0.5f,
            tmpRect.top + 14.5f * dp,
            textPaint
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val touchSlop = 10f * dp
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(collapseRunnable)
                downX = event.x
                startZoom = currentZoom
                lastDetentIdx = ZoomRulerMath.nearestStopIndex(currentZoom, stops)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (!scrubbing && abs(dx) > touchSlop) {
                    scrubbing = true
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (scrubbing) {
                    val startFrac = ZoomRulerMath.zoomToFraction(startZoom, minZoom, maxZoom)
                    val spanPx = (width - 40f * dp).coerceAtLeast(80f * dp)
                    val nextFrac = (startFrac + dx / spanPx).coerceIn(0f, 1f)
                    val nextZoom = ZoomRulerMath.fractionToZoom(nextFrac, minZoom, maxZoom)
                    currentZoom = nextZoom
                    val nearestIdx = ZoomRulerMath.nearestStopIndex(nextZoom, stops)
                    if (nearestIdx != lastDetentIdx && abs(nextZoom - stops[nearestIdx].ratio) < 0.08f) {
                        lastDetentIdx = nearestIdx
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onZoomSelected?.invoke(nextZoom)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!scrubbing && event.actionMasked == MotionEvent.ACTION_UP) {
                    // Check pill tap
                    for (i in pillRects.indices) {
                        val r = pillRects[i]
                        if (event.x >= r.left - 4f * dp && event.x <= r.right + 4f * dp) {
                            val target = stops[i].ratio.coerceIn(minZoom, maxZoom)
                            currentZoom = target
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onZoomSelected?.invoke(target)
                            invalidate()
                            break
                        }
                    }
                } else if (scrubbing) {
                    postDelayed(collapseRunnable, 450L)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
