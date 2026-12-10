package com.dorian.drift.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.data.NormRect
import kotlin.math.hypot

class DriftCalibratorView(
    context: Context,
    private val prefs: DriftPreferences,
    private val onDone: () -> Unit
) : View(context) {

    private enum class Target {
        NONE, DONE, CAST, SLOT, SHAKE_MOVE, SHAKE_RESIZE, REEL_MOVE, REEL_RESIZE
    }

    private var active = Target.NONE
    private var lastX = 0f
    private var lastY = 0f
    private val doneRect = RectF()

    private val dimPaint = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(30, 255, 255, 255) }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val dashedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D4D4D8")
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(242, 12, 12, 14) }
    private val doneBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        isFakeBoldText = true
        setShadowLayer(4f, 0f, 2f, Color.BLACK)
    }
    private val doneText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 28f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, dimPaint)

        // Shake ROI
        val s = prefs.shakeRoi
        val sRect = RectF(s.left * w, s.top * h, s.right * w, s.bottom * h)
        canvas.drawRoundRect(sRect, 14f, 14f, fillPaint)
        canvas.drawRoundRect(sRect, 14f, 14f, dashedStrokePaint)
        canvas.drawCircle(sRect.right, sRect.bottom, 16f, handlePaint)
        canvas.drawText("SHAKE ZONE", sRect.left + 16f, sRect.top + 36f, labelPaint)

        // Reel ROI
        val r = prefs.reelRoi
        val rRect = RectF(r.left * w, r.top * h, r.right * w, r.bottom * h)
        canvas.drawRoundRect(rRect, 12f, 12f, fillPaint)
        canvas.drawRoundRect(rRect, 12f, 12f, strokePaint)
        canvas.drawLine(rRect.left, rRect.centerY(), rRect.right, rRect.centerY(), strokePaint)
        canvas.drawCircle(rRect.right, rRect.bottom, 16f, handlePaint)
        canvas.drawText("REEL BAR", rRect.left + 12f, rRect.top - 12f, labelPaint)

        // Cast / Hold point
        val cx = prefs.castTapX * w
        val cy = prefs.castTapY * h
        canvas.drawCircle(cx, cy, 28f, fillPaint)
        canvas.drawCircle(cx, cy, 28f, strokePaint)
        canvas.drawCircle(cx, cy, 5f, handlePaint)
        canvas.drawText("CAST", cx + 36f, cy + 9f, labelPaint)

        // Hotbar Slot point
        val (sx, sy) = prefs.getHotbarSlotPoint(prefs.hotbarSlot)
        val px = sx * w
        val py = sy * h
        canvas.drawCircle(px, py, 26f, fillPaint)
        canvas.drawCircle(px, py, 26f, strokePaint)
        canvas.drawCircle(px, py, 5f, handlePaint)
        canvas.drawText("SLOT ${prefs.hotbarSlot}", px - 46f, py - 36f, labelPaint)

        // Monochrome Top Bar
        val bw = (w * 0.52f).coerceIn(420f, 680f)
        val bl = (w - bw) * 0.5f
        val bt = 24f
        val br = bl + bw
        val bb = bt + 70f
        val bRect = RectF(bl, bt, br, bb)
        canvas.drawRoundRect(bRect, 999f, 999f, bannerBg)
        canvas.drawRoundRect(bRect, 999f, 999f, strokePaint)
        canvas.drawText("Align targets over game UI", bl + 28f, bt + 44f, labelPaint)

        doneRect.set(br - 138f, bt + 10f, br - 12f, bb - 10f)
        canvas.drawRoundRect(doneRect, 999f, 999f, doneBg)
        canvas.drawText("DONE", doneRect.centerX(), doneRect.centerY() + 10f, doneText)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = x
                lastY = y
                active = hitTest(x, y, w, h)
                if (active == Target.DONE) {
                    onDone()
                    return true
                }
                return active != Target.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                if (active == Target.NONE || active == Target.DONE) return false
                val dx = (x - lastX) / w
                val dy = (y - lastY) / h
                lastX = x
                lastY = y
                when (active) {
                    Target.CAST -> {
                        prefs.castTapX += dx
                        prefs.castTapY += dy
                    }
                    Target.SLOT -> {
                        prefs.hotbarFirstX += dx
                        prefs.hotbarY += dy
                    }
                    Target.SHAKE_MOVE -> {
                        val s = prefs.shakeRoi
                        prefs.shakeRoi = NormRect(s.left + dx, s.top + dy, s.right + dx, s.bottom + dy)
                    }
                    Target.SHAKE_RESIZE -> {
                        val s = prefs.shakeRoi
                        prefs.shakeRoi = NormRect(s.left, s.top, (s.right + dx).coerceAtLeast(s.left + 0.14f), (s.bottom + dy).coerceAtLeast(s.top + 0.14f))
                    }
                    Target.REEL_MOVE -> {
                        val r = prefs.reelRoi
                        prefs.reelRoi = NormRect(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy)
                    }
                    Target.REEL_RESIZE -> {
                        val r = prefs.reelRoi
                        prefs.reelRoi = NormRect(r.left, r.top, (r.right + dx).coerceAtLeast(r.left + 0.14f), (r.bottom + dy).coerceAtLeast(r.top + 0.04f))
                    }
                    else -> Unit
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = Target.NONE
                return true
            }
        }
        return false
    }

    private fun hitTest(x: Float, y: Float, w: Float, h: Float): Target {
        if (doneRect.contains(x, y)) return Target.DONE
        if (hypot(x - prefs.castTapX * w, y - prefs.castTapY * h) <= 60f) return Target.CAST
        val (sx, sy) = prefs.getHotbarSlotPoint(prefs.hotbarSlot)
        if (hypot(x - sx * w, y - sy * h) <= 60f) return Target.SLOT
        val r = prefs.reelRoi
        if (hypot(x - r.right * w, y - r.bottom * h) <= 52f) return Target.REEL_RESIZE
        if (x in (r.left * w)..(r.right * w) && y in (r.top * h)..(r.bottom * h)) return Target.REEL_MOVE
        val s = prefs.shakeRoi
        if (hypot(x - s.right * w, y - s.bottom * h) <= 52f) return Target.SHAKE_RESIZE
        if (x in (s.left * w)..(s.right * w) && y in (s.top * h)..(s.bottom * h)) return Target.SHAKE_MOVE
        return Target.NONE
    }
}
