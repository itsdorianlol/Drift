package com.dorian.drift.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.dorian.drift.control.ReelDecision
import com.dorian.drift.vision.BarTrackMode
import com.dorian.drift.vision.ReelFrame

/**
 * Pure monochrome live reel telemetry bar.
 * Displays detected Bar Left..Right span, MaxLeft/MaxRight edge zones, and Fish marker position.
 */
class ReelPreviewBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var active = false
    private var fishX = 0.5f
    private var barLeft = 0.35f
    private var barRight = 0.65f
    private var maxLeft = 0.16f
    private var maxRight = 0.84f
    private var mode = BarTrackMode.WHITE

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0A0A0C")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#242428")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val barWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val barArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#848587")
        style = Paint.Style.FILL
    }
    private val idleBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#27272A")
        style = Paint.Style.FILL
    }
    private val edgeTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#52525B")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val fishOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val fishCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#434B5B")
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    fun update(frame: ReelFrame?, decision: ReelDecision?) {
        if (frame == null || !frame.active) {
            if (active) {
                active = false
                invalidate()
            }
            return
        }
        active = true
        fishX = frame.fishX.coerceIn(0f, 1f)
        barLeft = frame.barLeft.coerceIn(0f, 1f)
        barRight = frame.barRight.coerceIn(barLeft, 1f)
        mode = frame.mode
        if (decision != null) {
            maxLeft = decision.maxLeftBar.coerceIn(0.02f, 0.45f)
            maxRight = decision.maxRightBar.coerceIn(0.55f, 0.98f)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val r = h * 0.45f
        rect.set(1f, 1f, w - 1f, h - 1f)
        canvas.drawRoundRect(rect, r, r, trackPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        val pad = 4f
        val innerW = (w - pad * 2f).coerceAtLeast(1f)

        // SideBarRatio edge ticks
        val lx = pad + maxLeft * innerW
        val rx = pad + maxRight * innerW
        canvas.drawLine(lx, 3f, lx, h - 3f, edgeTickPaint)
        canvas.drawLine(rx, 3f, rx, h - 3f, edgeTickPaint)

        // Catch Bar (barLeft..barRight)
        val bL = pad + barLeft * innerW
        val bR = (pad + barRight * innerW).coerceAtLeast(bL + 6f)
        rect.set(bL, 3f, bR, h - 3f)
        val bp = when {
            !active -> idleBarPaint
            mode == BarTrackMode.WHITE -> barWhitePaint
            else -> barArrowPaint
        }
        canvas.drawRoundRect(rect, h * 0.3f, h * 0.3f, bp)

        // Fish Needle
        if (active) {
            val fx = pad + fishX * innerW
            rect.set(fx - 3.5f, 1.5f, fx + 3.5f, h - 1.5f)
            canvas.drawRoundRect(rect, 2f, 2f, fishOutlinePaint)
            rect.set(fx - 2f, 2.5f, fx + 2f, h - 2.5f)
            canvas.drawRoundRect(rect, 1.5f, 1.5f, fishCorePaint)
        }
    }
}
