package com.dorian.drift.control

import kotlin.math.abs

class ReelController {
    private var prevError = 0f
    private var prevFishX = -1f
    private var filteredDeriv = 0f
    private var filteredFishVel = 0f

    fun reset() {
        prevError = 0f
        prevFishX = -1f
        filteredDeriv = 0f
        filteredFishVel = 0f
    }

    fun computeHold(
        fishX: Float,
        barCenterX: Float,
        barWidth: Float,
        kp: Float,
        kd: Float,
        dtSeconds: Float
    ): Boolean {
        val dt = dtSeconds.coerceIn(0.004f, 0.08f)
        val error = fishX - barCenterX

        val rawDeriv = (error - prevError) / dt
        filteredDeriv = (0.55f * rawDeriv) + (0.45f * filteredDeriv)
        prevError = error

        if (prevFishX >= 0f) {
            val rawFishVel = (fishX - prevFishX) / dt
            filteredFishVel = (0.50f * rawFishVel) + (0.50f * filteredFishVel)
        }
        prevFishX = fishX

        // Auto-adapt responsiveness to live measured catch bar width
        val widthFactor = ((0.28f - barWidth) * 1.35f).coerceIn(-0.30f, 0.35f)
        val effKp = (kp + widthFactor).coerceIn(1.10f, 2.35f)
        val effKd = (kd + widthFactor * 0.18f).coerceIn(0.12f, 0.40f)

        val halfBar = barWidth * 0.5f
        if (barCenterX + halfBar >= 0.965f && fishX > 0.88f) return error > -0.008f
        if (barCenterX - halfBar <= 0.035f && fishX < 0.12f) return false

        val lead = (filteredFishVel * 0.055f).coerceIn(-0.18f, 0.18f)
        val signal = (effKp * (error + lead)) + (effKd * filteredDeriv)

        val deadzone = (barWidth * 0.09f).coerceIn(0.008f, 0.030f)
        if (abs(error) < deadzone && abs(filteredDeriv) < 0.05f) {
            return signal > -0.006f
        }
        return signal > 0f
    }
}
