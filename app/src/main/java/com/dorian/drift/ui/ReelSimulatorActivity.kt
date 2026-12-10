package com.dorian.drift.ui

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dorian.drift.R
import com.dorian.drift.data.DriftPreferences
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Offline Roblox Fisch Minigame Simulator for testing Drift's live 60 FPS Color & Pixel Vision
 * and Accessibility Touch engine without requiring Wi-Fi or Roblox.
 *
 * Uses exact Roblox Fisch RGB hex colors:
 * - Fish marker line: #434B5B
 * - White catch bar (on-fish): #FFFFFF
 * - Moving arrow / dimmed bar (off-fish): #848587
 * - Shake pill: #FFFFFF pill with dark "Shake" text
 */
class ReelSimulatorActivity : AppCompatActivity() {

    private lateinit var simView: FischSimCanvasView
    private lateinit var tvStats: TextView
    private lateinit var btnDiff: TextView
    private lateinit var btnShakeMode: TextView

    private val difficulties = listOf("Easy", "Normal", "Mythical", "Boss")
    private var diffIdx = 1
    private var includeShake = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val prefs = DriftPreferences(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0A0D12"))
        }

        simView = FischSimCanvasView(this, prefs.getActiveRod().estimatedBarWidth()) { catches, prog, phase ->
            tvStats.text = String.format("PHASE: %s  •  CATCHES: %d  •  PROGRESS: %.0f%%", phase, catches, prog * 100f)
        }
        root.addView(
            simView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        // Minimal top monochrome control bar (kept well above the Fisch reel ROI at y=0.72..0.92)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 14, 24, 14)
            setBackgroundColor(Color.parseColor("#CC060607"))
        }

        val title = TextView(this).apply {
            text = "DRIFT OFFLINE FISCH SIMULATOR"
            setTextColor(Color.WHITE)
            textSize = 12f
            letterSpacing = 0.08f
        }
        tvStats = TextView(this).apply {
            text = "PHASE: REEL  •  CATCHES: 0  •  PROGRESS: 25%"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 11f
            setPadding(24, 0, 24, 0)
        }

        btnDiff = makeTopBtn("Diff: Normal") {
            diffIdx = (diffIdx + 1) % difficulties.size
            btnDiff.text = "Diff: ${difficulties[diffIdx]}"
            simView.setDifficulty(diffIdx)
        }

        btnShakeMode = makeTopBtn("Shake: OFF") {
            includeShake = !includeShake
            btnShakeMode.text = if (includeShake) "Shake: ON" else "Shake: OFF"
            simView.setIncludeShake(includeShake)
        }

        val btnClose = makeTopBtn("Close") { finish() }

        topBar.addView(title)
        topBar.addView(tvStats, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(btnDiff)
        topBar.addView(btnShakeMode)
        topBar.addView(btnClose)

        root.addView(
            topBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        setContentView(root)
    }

    private fun makeTopBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_outline)
            setPadding(22, 10, 22, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = 12 }
            setOnClickListener { onClick() }
        }
    }

    private class FischSimCanvasView(
        context: Context,
        private val barWidthFrac: Float,
        private val onUpdate: (catches: Int, progress: Float, phase: String) -> Unit
    ) : View(context) {

        private enum class Phase { SHAKE, REEL }

        private var phase = Phase.REEL
        private var difficulty = 1
        private var includeShake = false
        private var catches = 0

        // Shake state
        private var shakeX = 0.50f
        private var shakeY = 0.42f
        private var shakesLeft = 3

        // Reel physics (0..1 normalized along Fisch track)
        private var fishX = 0.50f
        private var fishTargetX = 0.72f
        private var fishVel = 0f
        private var nextFishPickMs = 0L

        private var barCenter = 0.50f
        private var barVel = 0f
        private var holding = false
        private var progress = 0.25f
        private var lastTickMs = SystemClock.elapsedRealtime()
        private var lastUiMs = 0L

        // Exact Roblox Fisch RGB colors
        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1B1F26") }
        private val trackBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#313640")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val whiteBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFFFF") }
        private val dimmedBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#545861") }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#848587") }
        private val fishPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#434B5B") }
        private val progBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#14171D") }
        private val progFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E4E4E7") }
        private val shakePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val shakeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#18181B")
            textSize = 36f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#52525B")
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }
        private val rect = RectF()
        private val arrowPath = Path()

        private val ticker = object : Runnable {
            override fun run() {
                stepPhysics()
                invalidate()
                postOnAnimation(this)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            lastTickMs = SystemClock.elapsedRealtime()
            postOnAnimation(ticker)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(ticker)
            super.onDetachedFromWindow()
        }

        fun setDifficulty(d: Int) {
            difficulty = d.coerceIn(0, 3)
        }

        fun setIncludeShake(enabled: Boolean) {
            includeShake = enabled
            if (enabled) startShakePhase() else startReelPhase()
        }

        private fun startShakePhase() {
            phase = Phase.SHAKE
            shakesLeft = 3
            spawnShake()
        }

        private fun spawnShake() {
            shakeX = 0.24f + Random.nextFloat() * 0.52f
            shakeY = 0.24f + Random.nextFloat() * 0.36f
        }

        private fun startReelPhase() {
            phase = Phase.REEL
            fishX = 0.50f
            fishTargetX = 0.25f + Random.nextFloat() * 0.50f
            fishVel = 0f
            barCenter = 0.50f
            barVel = 0f
            progress = 0.25f
            nextFishPickMs = SystemClock.elapsedRealtime() + 700L
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (phase == Phase.SHAKE) {
                        val sx = shakeX * width
                        val sy = shakeY * height
                        if (abs(event.x - sx) <= 130f && abs(event.y - sy) <= 75f) {
                            shakesLeft--
                            if (shakesLeft <= 0) startReelPhase() else spawnShake()
                        }
                    } else {
                        holding = true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holding = false
                }
            }
            return true
        }

        private fun stepPhysics() {
            val now = SystemClock.elapsedRealtime()
            val dt = ((now - lastTickMs) / 1000f).coerceIn(0.004f, 0.05f)
            lastTickMs = now

            if (phase == Phase.REEL) {
                // Fish AI scaled by difficulty
                val speed = when (difficulty) {
                    0 -> 0.42f
                    1 -> 0.72f
                    2 -> 1.05f
                    else -> 1.38f
                }
                val retargetMin = when (difficulty) {
                    0 -> 900L
                    1 -> 620L
                    2 -> 420L
                    else -> 280L
                }
                if (now >= nextFishPickMs || abs(fishTargetX - fishX) < 0.03f) {
                    // Occasionally jump near left/right edge to test Bar Left & Bar Right wall lock!
                    fishTargetX = when (Random.nextInt(5)) {
                        0 -> 0.03f + Random.nextFloat() * 0.08f
                        1 -> 0.89f + Random.nextFloat() * 0.08f
                        else -> 0.12f + Random.nextFloat() * 0.76f
                    }
                    nextFishPickMs = now + retargetMin + Random.nextLong(650L)
                }

                val desiredVel = ((fishTargetX - fishX) * 4.5f).coerceIn(-speed, speed)
                fishVel += (desiredVel - fishVel) * (dt * 7.5f).coerceAtMost(1f)
                fishX = (fishX + fishVel * dt + sin(now * 0.008).toFloat() * 0.0005f).coerceIn(0.02f, 0.98f)

                // Catch bar inertia physics (hold accelerates right, release accelerates left)
                val accel = if (holding) 2.35f else -2.35f
                barVel = (barVel + accel * dt).coerceIn(-1.45f, 1.45f)
                barVel *= (1f - 1.6f * dt).coerceIn(0.7f, 1f)
                barCenter += barVel * dt

                val halfW = barWidthFrac * 0.5f
                if (barCenter < halfW) {
                    barCenter = halfW
                    if (barVel < 0f) barVel = -barVel * 0.12f
                } else if (barCenter > 1f - halfW) {
                    barCenter = 1f - halfW
                    if (barVel > 0f) barVel = -barVel * 0.12f
                }

                val onFish = abs(fishX - barCenter) <= halfW
                progress = (progress + (if (onFish) 0.24f else -0.14f) * dt).coerceIn(0f, 1f)
                if (progress >= 1f) {
                    catches++
                    if (includeShake) startShakePhase() else startReelPhase()
                }
            }

            if (now - lastUiMs >= 80L) {
                lastUiMs = now
                onUpdate(catches, progress, phase.name)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            canvas.drawText(
                "Tap Drift Circle -> START (Turn off Auto-Equip & Auto-Cast to test pure Reel/Shake offline)",
                w * 0.5f,
                h * 0.66f,
                hintPaint
            )

            if (phase == Phase.SHAKE) {
                val cx = shakeX * w
                val cy = shakeY * h
                val pillW = (w * 0.075f).coerceIn(130f, 220f)
                val pillH = (h * 0.068f).coerceIn(58f, 92f)
                rect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f)
                canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, shakePillPaint)
                canvas.drawText("Shake", cx, cy + 12f, shakeTextPaint)
                return
            }

            // Authentic Roblox Fisch Reel Track at Y ≈ 0.80..0.85, X ≈ 0.24..0.76
            val trackL = w * 0.24f
            val trackR = w * 0.76f
            val trackW = trackR - trackL
            val trackT = h * 0.785f
            val trackB = h * 0.845f
            val trackH = trackB - trackT

            rect.set(trackL, trackT, trackR, trackB)
            canvas.drawRoundRect(rect, 12f, 12f, trackBgPaint)
            canvas.drawRoundRect(rect, 12f, 12f, trackBorderPaint)

            val halfW = barWidthFrac * 0.5f
            val bL = trackL + (barCenter - halfW).coerceIn(0f, 1f) * trackW
            val bR = trackL + (barCenter + halfW).coerceIn(0f, 1f) * trackW
            val onFish = abs(fishX - barCenter) <= halfW

            // White bar (#FFFFFF) when on fish; dimmed bar + #848587 directional arrow when off fish
            rect.set(bL, trackT + 4f, bR, trackB - 4f)
            canvas.drawRoundRect(rect, 8f, 8f, if (onFish) whiteBarPaint else dimmedBarPaint)

            if (!onFish) {
                val arrowCx = (bL + bR) * 0.5f
                val arrowCy = (trackT + trackB) * 0.5f
                val sz = trackH * 0.34f
                arrowPath.reset()
                if (fishX < barCenter) {
                    // Pointing left
                    arrowPath.moveTo(arrowCx - sz, arrowCy)
                    arrowPath.lineTo(arrowCx + sz * 0.6f, arrowCy - sz)
                    arrowPath.lineTo(arrowCx + sz * 0.6f, arrowCy + sz)
                } else {
                    // Pointing right
                    arrowPath.moveTo(arrowCx + sz, arrowCy)
                    arrowPath.lineTo(arrowCx - sz * 0.6f, arrowCy - sz)
                    arrowPath.lineTo(arrowCx - sz * 0.6f, arrowCy + sz)
                }
                arrowPath.close()
                canvas.drawPath(arrowPath, arrowPaint)
            }

            // Authentic Roblox Fisch vertical fish line (#434B5B)
            val fx = trackL + fishX * trackW
            val fishHalfW = (trackW * 0.0085f).coerceIn(5f, 11f)
            rect.set(fx - fishHalfW, trackT - 4f, fx + fishHalfW, trackB + 4f)
            canvas.drawRoundRect(rect, 4f, 4f, fishPaint)

            // Catch Progress Bar below track
            val pT = trackB + 16f
            val pB = pT + 14f
            rect.set(trackL, pT, trackR, pB)
            canvas.drawRoundRect(rect, 7f, 7f, progBgPaint)
            rect.set(trackL, pT, trackL + trackW * progress, pB)
            canvas.drawRoundRect(rect, 7f, 7f, progFillPaint)
        }
    }
}
