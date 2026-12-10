package com.dorian.drift.control

import com.dorian.drift.data.RodProfile
import com.dorian.drift.vision.BarTrackMode
import com.dorian.drift.vision.ReelFrame
import kotlin.math.abs

enum class ReelZone(val tag: String) {
    MAX_LEFT("BAR LEFT"),
    MAX_RIGHT("BAR RIGHT"),
    ARROW_LEFT("ARROW <<<"),
    ARROW_RIGHT("ARROW >>>"),
    TRACK_LEFT("LEFT <"),
    TRACK_RIGHT("RIGHT >"),
    LOCKED("LOCKED")
}

data class ReelDecision(
    val hold: Boolean,
    val zone: ReelZone,
    val maxLeftBar: Float,
    val maxRightBar: Float
)

class ReelController {
    private var prevError = 0f
    private var prevFishX = -1f
    private var filteredDeriv = 0f
    private var filteredFishVel = 0f
    private var smoothedBarWidth = 0.30f

    // Ankle-break directional inertia state
    private var lastDir = 0 // -1 = left, +1 = right
    private var dirMomentum = 0f // signed accumulated drive
    private var ankleBrakeImpulse = 0f
    private var ankleBrakeRemainingSec = 0f

    fun reset(initialBarWidth: Float = 0.30f) {
        prevError = 0f
        prevFishX = -1f
        filteredDeriv = 0f
        filteredFishVel = 0f
        smoothedBarWidth = initialBarWidth.coerceIn(0.10f, 0.80f)
        lastDir = 0
        dirMomentum = 0f
        ankleBrakeImpulse = 0f
        ankleBrakeRemainingSec = 0f
    }

    fun compute(
        frame: ReelFrame,
        rod: RodProfile,
        dtSeconds: Float
    ): ReelDecision {
        val dt = dtSeconds.coerceIn(0.004f, 0.08f)

        if (frame.mode == BarTrackMode.WHITE) {
            val targetW = if (rod.autoAdaptive) {
                frame.barWidth
            } else {
                (frame.barWidth * 0.45f + rod.estimatedBarWidth() * 0.55f)
            }
            smoothedBarWidth = (smoothedBarWidth * 0.80f + targetW * 0.20f).coerceIn(0.08f, 0.82f)
        }

        // Exact Fisch MaxLeftBar / MaxRightBar wall-lock zones using SideBarRatio
        val edgeMargin = (smoothedBarWidth * rod.sideBarRatio * 0.85f).coerceIn(0.04f, 0.34f)
        val maxLeftBar = edgeMargin
        val maxRightBar = 1.0f - edgeMargin

        // Update fish velocity even in edge zones for clean re-entry
        if (prevFishX >= 0f) {
            val rawFishVel = (frame.fishX - prevFishX) / dt
            filteredFishVel = (0.50f * rawFishVel) + (0.50f * filteredFishVel)
        }
        prevFishX = frame.fishX

        // 1) Bar Left Wall Lock: fish is safely within left-pinned bar span
        if (frame.fishX <= maxLeftBar) {
            dirMomentum = 0f
            ankleBrakeRemainingSec = 0f
            lastDir = -1
            prevError = frame.fishX - frame.barX
            return ReelDecision(false, ReelZone.MAX_LEFT, maxLeftBar, maxRightBar)
        }

        // 2) Bar Right Wall Lock: fish is safely within right-pinned bar span
        if (frame.fishX >= maxRightBar) {
            dirMomentum = 0f
            ankleBrakeRemainingSec = 0f
            lastDir = 1
            prevError = frame.fishX - frame.barX
            return ReelDecision(true, ReelZone.MAX_RIGHT, maxLeftBar, maxRightBar)
        }

        // 3) Arrow / Unstable Off-Fish Mode (#848587 / #787773)
        if (frame.mode == BarTrackMode.ARROW_LEFT) {
            if (lastDir == 1 && abs(dirMomentum) > 0.05f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = -dirMomentum * rod.ankleBreak
                ankleBrakeRemainingSec = (0.045f + abs(dirMomentum) * 0.06f * rod.ankleBreak).coerceIn(0.03f, 0.14f)
                dirMomentum = 0f
            }
            dirMomentum = (dirMomentum - dt * 1.4f).coerceIn(-1f, 1f)
            lastDir = -1
            return ReelDecision(false, ReelZone.ARROW_LEFT, maxLeftBar, maxRightBar)
        }
        if (frame.mode == BarTrackMode.ARROW_RIGHT) {
            if (lastDir == -1 && abs(dirMomentum) > 0.05f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = -dirMomentum * rod.ankleBreak
                ankleBrakeRemainingSec = (0.045f + abs(dirMomentum) * 0.06f * rod.ankleBreak).coerceIn(0.03f, 0.14f)
                dirMomentum = 0f
            }
            dirMomentum = (dirMomentum + dt * 1.4f).coerceIn(-1f, 1f)
            lastDir = 1
            return ReelDecision(true, ReelZone.ARROW_RIGHT, maxLeftBar, maxRightBar)
        }

        // 4) Precision White Bar Mode: Directional Left/Right Multipliers + Ankle-Break + PD
        val error = frame.fishX - frame.barX
        val rawDeriv = (error - prevError) / dt
        filteredDeriv = (0.55f * rawDeriv) + (0.45f * filteredDeriv)
        prevError = error

        val desiredDir = when {
            error > 0.014f -> 1
            error < -0.014f -> -1
            else -> 0
        }

        // Trigger ankle-break counter-braking when fish reverses rapidly after sustained momentum
        if (desiredDir != 0 && lastDir != 0 && desiredDir != lastDir) {
            if (abs(dirMomentum) > 0.08f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = desiredDir * abs(dirMomentum) * rod.ankleBreak * 0.42f
                ankleBrakeRemainingSec = (0.04f + abs(dirMomentum) * 0.065f * rod.ankleBreak).coerceIn(0.03f, 0.14f)
            }
            dirMomentum = 0f
        } else if (desiredDir != 0) {
            dirMomentum = (dirMomentum + desiredDir * abs(error) * dt * 5.0f).coerceIn(-1f, 1f)
        } else {
            dirMomentum *= 0.85f
        }
        if (desiredDir != 0) lastDir = desiredDir

        var ankleTerm = 0f
        if (ankleBrakeRemainingSec > 0f) {
            ankleTerm = ankleBrakeImpulse
            ankleBrakeRemainingSec -= dt
            if (ankleBrakeRemainingSec <= 0f) {
                ankleBrakeImpulse = 0f
            }
        }

        // Auto-adaptive responsiveness scaled by catch bar width
        val widthFactor = if (rod.autoAdaptive) {
            ((0.30f - smoothedBarWidth) * 1.25f).coerceIn(-0.32f, 0.38f)
        } else {
            0f
        }
        val effKp = (rod.kp + widthFactor).coerceIn(0.85f, 2.75f)
        val effKd = (rod.kd + widthFactor * 0.18f).coerceIn(0.06f, 0.65f)

        val dirMult = if (error >= 0f) rod.rightMult else rod.leftMult
        val lead = (filteredFishVel * 0.052f).coerceIn(-0.18f, 0.18f)

        // Extra edge urgency if fish is outside [barLeft..barRight]
        val outsideBoost = when {
            frame.fishX > frame.barRight -> 0.12f * rod.rightMult
            frame.fishX < frame.barLeft -> -0.12f * rod.leftMult
            else -> 0f
        }

        val signal = (effKp * dirMult * (error + lead)) + (effKd * filteredDeriv) + ankleTerm + outsideBoost
        val deadzone = (smoothedBarWidth * 0.085f).coerceIn(0.008f, 0.028f)

        val hold = if (abs(error) < deadzone && abs(filteredDeriv) < 0.05f && ankleBrakeRemainingSec <= 0f) {
            signal > -0.006f
        } else {
            signal > 0f
        }

        val zone = when {
            abs(error) < deadzone -> ReelZone.LOCKED
            hold -> ReelZone.TRACK_RIGHT
            else -> ReelZone.TRACK_LEFT
        }

        return ReelDecision(hold, zone, maxLeftBar, maxRightBar)
    }
}
