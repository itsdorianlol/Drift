package com.dorian.drift.control

import com.dorian.drift.data.RodProfile
import com.dorian.drift.vision.BarTrackMode
import com.dorian.drift.vision.ReelFrame
import kotlin.math.abs
import kotlin.math.sign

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

/**
 * Predictive stopping-distance (time-optimal bang-bang) + Bar Left/Right Edge-Lock +
 * Ankle-Break + Arrow Chase controller for Roblox Fisch's inertial catch bar.
 */
class ReelController {
    private var prevFishX = -1f
    private var prevBarX = -1f
    private var filteredFishVel = 0f
    private var filteredBarVel = 0f
    private var smoothedBarWidth = 0.30f
    private var lastHold = false

    // Ankle-break directional inertia state
    private var lastDir = 0
    private var dirMomentum = 0f
    private var ankleBrakeImpulse = 0f
    private var ankleBrakeRemainingSec = 0f

    fun reset(initialBarWidth: Float = 0.30f) {
        prevFishX = -1f
        prevBarX = -1f
        filteredFishVel = 0f
        filteredBarVel = 0f
        smoothedBarWidth = initialBarWidth.coerceIn(0.10f, 0.80f)
        lastHold = false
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
        val dt = dtSeconds.coerceIn(0.005f, 0.08f)

        if (frame.mode == BarTrackMode.WHITE) {
            val targetW = if (rod.autoAdaptive) {
                frame.barWidth
            } else {
                (frame.barWidth * 0.45f + rod.estimatedBarWidth() * 0.55f)
            }
            smoothedBarWidth = (smoothedBarWidth * 0.82f + targetW * 0.18f).coerceIn(0.08f, 0.82f)
        }

        // Exact Fisch MaxLeftBar / MaxRightBar wall-lock zones using SideBarRatio
        val edgeMargin = (smoothedBarWidth * rod.sideBarRatio * 0.82f).coerceIn(0.045f, 0.33f)
        val maxLeftBar = edgeMargin
        val maxRightBar = 1.0f - edgeMargin

        // Estimate fish velocity & bar velocity cleanly
        if (prevFishX >= 0f) {
            val rawFishVel = ((frame.fishX - prevFishX) / dt).coerceIn(-3.5f, 3.5f)
            filteredFishVel = 0.45f * rawFishVel + 0.55f * filteredFishVel
        }
        prevFishX = frame.fishX

        if (prevBarX >= 0f) {
            val rawBarVel = ((frame.barX - prevBarX) / dt).coerceIn(-3.0f, 3.0f)
            filteredBarVel = 0.50f * rawBarVel + 0.50f * filteredBarVel
        }
        prevBarX = frame.barX

        // 1) Bar Left Wall Lock
        if (frame.fishX <= maxLeftBar) {
            dirMomentum = 0f
            ankleBrakeRemainingSec = 0f
            lastDir = -1
            lastHold = false
            return ReelDecision(false, ReelZone.MAX_LEFT, maxLeftBar, maxRightBar)
        }

        // 2) Bar Right Wall Lock
        if (frame.fishX >= maxRightBar) {
            dirMomentum = 0f
            ankleBrakeRemainingSec = 0f
            lastDir = 1
            lastHold = true
            return ReelDecision(true, ReelZone.MAX_RIGHT, maxLeftBar, maxRightBar)
        }

        // 3) Arrow / Unstable Off-Fish Mode (#848587 / #787773)
        if (frame.mode == BarTrackMode.ARROW_LEFT) {
            if (lastDir == 1 && abs(dirMomentum) > 0.06f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = -dirMomentum * rod.ankleBreak * 0.30f
                ankleBrakeRemainingSec = (0.04f + abs(dirMomentum) * 0.05f * rod.ankleBreak).coerceIn(0.03f, 0.12f)
                dirMomentum = 0f
            }
            dirMomentum = (dirMomentum - dt * 1.5f).coerceIn(-1f, 1f)
            lastDir = -1
            lastHold = false
            return ReelDecision(false, ReelZone.ARROW_LEFT, maxLeftBar, maxRightBar)
        }
        if (frame.mode == BarTrackMode.ARROW_RIGHT) {
            if (lastDir == -1 && abs(dirMomentum) > 0.06f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = -dirMomentum * rod.ankleBreak * 0.30f
                ankleBrakeRemainingSec = (0.04f + abs(dirMomentum) * 0.05f * rod.ankleBreak).coerceIn(0.03f, 0.12f)
                dirMomentum = 0f
            }
            dirMomentum = (dirMomentum + dt * 1.5f).coerceIn(-1f, 1f)
            lastDir = 1
            lastHold = true
            return ReelDecision(true, ReelZone.ARROW_RIGHT, maxLeftBar, maxRightBar)
        }

        // 4) Predictive Stopping-Distance Bang-Bang Control + Ankle-Break
        val error = frame.fishX - frame.barX
        val desiredDir = when {
            error > 0.012f -> 1
            error < -0.012f -> -1
            else -> 0
        }

        if (desiredDir != 0 && lastDir != 0 && desiredDir != lastDir) {
            if (abs(dirMomentum) > 0.08f && rod.ankleBreak > 0.01f) {
                ankleBrakeImpulse = desiredDir * abs(dirMomentum) * rod.ankleBreak * 0.28f
                ankleBrakeRemainingSec = (0.035f + abs(dirMomentum) * 0.05f * rod.ankleBreak).coerceIn(0.025f, 0.11f)
            }
            dirMomentum = 0f
        } else if (desiredDir != 0) {
            dirMomentum = (dirMomentum + desiredDir * abs(error) * dt * 4.5f).coerceIn(-1f, 1f)
        } else {
            dirMomentum *= 0.82f
        }
        if (desiredDir != 0) lastDir = desiredDir

        var ankleTerm = 0f
        if (ankleBrakeRemainingSec > 0f) {
            ankleTerm = ankleBrakeImpulse
            ankleBrakeRemainingSec -= dt
            if (ankleBrakeRemainingSec <= 0f) ankleBrakeImpulse = 0f
        }

        // Auto-adaptive scaling based on measured catch bar width
        val widthScale = if (rod.autoAdaptive) {
            ((0.30f - smoothedBarWidth) * 0.70f).coerceIn(-0.20f, 0.25f)
        } else {
            0f
        }

        val dirMult = if (error >= 0f) rod.rightMult else rod.leftMult
        val effKp = (rod.kp + widthScale).coerceIn(0.85f, 2.80f)
        // Kd maps cleanly to inertial stopping/braking strength on bar velocity
        val brakeGain = (rod.kd * 0.90f + 0.06f).coerceIn(0.08f, 0.55f)
        val quadBrake = (sign(filteredBarVel) * filteredBarVel * filteredBarVel * (0.14f + rod.kd * 0.22f))
            .coerceIn(-0.32f, 0.32f)

        // Predict where fish & bar will be ~45ms ahead (compensating for touch latency + inertia)
        val predictedFishX = (frame.fishX + filteredFishVel * 0.048f).coerceIn(0.01f, 0.99f)
        val predictedBarX = (frame.barX + filteredBarVel * brakeGain + quadBrake).coerceIn(0.01f, 0.99f)
        val predError = predictedFishX - predictedBarX

        val outsideBoost = when {
            frame.fishX > frame.barRight -> 0.14f * rod.rightMult
            frame.fishX < frame.barLeft -> -0.14f * rod.leftMult
            else -> 0f
        }

        val signal = (effKp * dirMult * predError) + ankleTerm + outsideBoost
        val hyst = (smoothedBarWidth * 0.035f).coerceIn(0.004f, 0.014f)

        val hold = when {
            signal > hyst -> true
            signal < -hyst -> false
            else -> lastHold
        }
        lastHold = hold

        val zone = when {
            abs(error) < (smoothedBarWidth * 0.12f) && abs(filteredBarVel) < 0.25f -> ReelZone.LOCKED
            hold -> ReelZone.TRACK_RIGHT
            else -> ReelZone.TRACK_LEFT
        }

        return ReelDecision(hold, zone, maxLeftBar, maxRightBar)
    }
}
