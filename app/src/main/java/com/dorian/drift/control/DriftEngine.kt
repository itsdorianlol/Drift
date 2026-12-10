package com.dorian.drift.control

import android.content.Context
import android.media.Image
import android.os.SystemClock
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.data.NormRect
import com.dorian.drift.service.DriftTouchService
import com.dorian.drift.vision.BarTrackMode
import com.dorian.drift.vision.DriftVision
import com.dorian.drift.vision.ReelFrame
import com.dorian.drift.webhook.DiscordWebhookClient

enum class DriftState { IDLE, EQUIP, CAST, WAIT_BITE, SHAKE, REEL, COOLDOWN }

data class DriftTelemetry(
    val state: DriftState,
    val catches: Int,
    val summary: String,
    val reelFrame: ReelFrame? = null,
    val reelDecision: ReelDecision? = null
)

class DriftEngine(
    private val context: Context,
    private val prefs: DriftPreferences,
    private val onTelemetry: (DriftTelemetry) -> Unit
) {
    private val vision = DriftVision()
    private val reelController = ReelController()

    @Volatile var isRunning: Boolean = false
        private set

    @Volatile var state: DriftState = DriftState.IDLE
        private set

    @Volatile var catches: Int = 0
        private set

    private var sessionStartMs: Long = 0L
    private var stateEnteredMs: Long = 0L
    private var lastActionMs: Long = 0L
    private var castReleasedMs: Long = 0L
    private var lastFrameMs: Long = 0L
    private var reelSeenFrames: Int = 0
    private var reelLostFrames: Int = 0
    private var equipSent: Boolean = false

    fun start() {
        val rod = prefs.getActiveRod()
        isRunning = true
        catches = 0
        sessionStartMs = SystemClock.elapsedRealtime()
        reelController.reset(rod.estimatedBarWidth())
        vision.resetLock(rod.estimatedBarWidth())

        if (prefs.webhookEnabled && prefs.webhookNotifySession && prefs.webhookUrl.isNotBlank()) {
            DiscordWebhookClient.sendSessionEvent(prefs.webhookUrl, started = true, catches = 0, durationLabel = "0m 00s")
        }

        val firstState = when {
            prefs.autoEquip -> DriftState.EQUIP
            prefs.autoCast -> DriftState.CAST
            prefs.autoShake && !rod.skipShake -> DriftState.SHAKE
            else -> DriftState.WAIT_BITE
        }
        transitionTo(firstState)
    }

    fun stop() {
        val wasRunning = isRunning
        isRunning = false
        vision.resetLock(prefs.getActiveRod().estimatedBarWidth())
        DriftTouchService.setHold(context, false, 500f, 500f)

        if (wasRunning && prefs.webhookEnabled && prefs.webhookNotifySession && prefs.webhookUrl.isNotBlank()) {
            DiscordWebhookClient.sendSessionEvent(prefs.webhookUrl, started = false, catches = catches, durationLabel = formatDuration())
        }

        transitionTo(DriftState.IDLE)
    }

    private fun formatDuration(): String {
        if (sessionStartMs <= 0L) return "0m 00s"
        val sec = ((SystemClock.elapsedRealtime() - sessionStartMs) / 1000L).coerceAtLeast(0L)
        val m = sec / 60L
        val s = sec % 60L
        return String.format("%dm %02ds", m, s)
    }

    private fun transitionTo(next: DriftState) {
        val rod = prefs.getActiveRod()
        state = next
        stateEnteredMs = SystemClock.elapsedRealtime()
        lastActionMs = 0L
        castReleasedMs = 0L
        reelSeenFrames = 0
        reelLostFrames = 0
        equipSent = false
        if (next == DriftState.CAST || next == DriftState.COOLDOWN) {
            vision.resetLock(rod.estimatedBarWidth())
        }
        if (next != DriftState.REEL && next != DriftState.CAST) {
            DriftTouchService.setHold(context, false, 500f, 500f)
        }
        onTelemetry(DriftTelemetry(state, catches, "${state.name} • ${rod.name}"))
    }

    private fun scanReel(image: Image): ReelFrame = vision.analyzeReel(
        image = image,
        roi = prefs.reelRoi,
        fishColorRgb = prefs.fishColorRgb,
        fishTol = prefs.fishColorTolerance,
        whiteTol = prefs.whiteBarTolerance,
        arrowTol = prefs.arrowColorTolerance
    )

    @Synchronized
    fun onFrame(image: Image, w: Int, h: Int, excludeOverlay: NormRect?) {
        if (!isRunning) return

        val now = SystemClock.elapsedRealtime()
        val dt = if (lastFrameMs > 0L) ((now - lastFrameMs) / 1000f).coerceIn(0.005f, 0.08f) else 0.016f
        lastFrameMs = now

        val rod = prefs.getActiveRod()
        val tapX = prefs.castTapX * w
        val tapY = prefs.castTapY * h

        when (state) {
            DriftState.IDLE -> Unit

            DriftState.EQUIP -> {
                if (prefs.autoReel && scanReel(image).active) {
                    reelController.reset(rod.estimatedBarWidth())
                    transitionTo(DriftState.REEL)
                    return
                }
                val (fbX, fbY) = prefs.getHotbarSlotPoint(prefs.hotbarSlot)
                if (!equipSent) {
                    val check = vision.detectHotbar(image, prefs.hotbarSlot, fbX, fbY, prefs.autoDetectUi)
                    if (check.equipped) {
                        val next = when {
                            prefs.autoCast -> DriftState.CAST
                            prefs.autoShake && !rod.skipShake -> DriftState.SHAKE
                            else -> DriftState.WAIT_BITE
                        }
                        transitionTo(next)
                        return
                    }
                    DriftTouchService.tap(context, check.normX * w, check.normY * h, 45)
                    equipSent = true
                    lastActionMs = now
                    onTelemetry(
                        DriftTelemetry(
                            DriftState.EQUIP, catches,
                            String.format("EQUIP SLOT %d (%.0f%%, %.0f%%)", prefs.hotbarSlot, check.normX * 100f, check.normY * 100f)
                        )
                    )
                } else if (now - lastActionMs >= 420L) {
                    val next = when {
                        prefs.autoCast -> DriftState.CAST
                        prefs.autoShake && !rod.skipShake -> DriftState.SHAKE
                        else -> DriftState.WAIT_BITE
                    }
                    transitionTo(next)
                }
            }

            DriftState.CAST -> {
                if (prefs.autoReel && scanReel(image).active) {
                    reelController.reset(rod.estimatedBarWidth())
                    transitionTo(DriftState.REEL)
                    return
                }
                if (lastActionMs == 0L) {
                    DriftTouchService.setHold(context, true, tapX, tapY)
                    lastActionMs = now
                } else if (castReleasedMs == 0L) {
                    if (now - lastActionMs >= rod.castHoldMs.toLong()) {
                        DriftTouchService.setHold(context, false, tapX, tapY)
                        castReleasedMs = now
                    }
                } else if (now - castReleasedMs >= 360L) {
                    val skip = !prefs.autoShake || rod.skipShake
                    transitionTo(if (skip) DriftState.WAIT_BITE else DriftState.SHAKE)
                }
            }

            DriftState.WAIT_BITE -> {
                val reel = scanReel(image)
                if (prefs.autoReel && reel.active) {
                    reelSeenFrames++
                    if (reelSeenFrames >= 2) {
                        reelController.reset(rod.estimatedBarWidth())
                        transitionTo(DriftState.REEL)
                        return
                    }
                } else {
                    reelSeenFrames = 0
                }
                if (now - stateEnteredMs > 14000L) {
                    val next = when {
                        prefs.autoEquip -> DriftState.EQUIP
                        prefs.autoCast -> DriftState.CAST
                        else -> DriftState.WAIT_BITE
                    }
                    transitionTo(next)
                }
            }

            DriftState.SHAKE -> {
                val reel = scanReel(image)
                if (prefs.autoReel && reel.active) {
                    reelSeenFrames++
                    if (reelSeenFrames >= 2) {
                        reelController.reset(rod.estimatedBarWidth())
                        transitionTo(DriftState.REEL)
                        return
                    }
                } else {
                    reelSeenFrames = 0
                }

                if (now - lastActionMs >= 135L) {
                    val t0 = System.nanoTime()
                    val pos = vision.detectShake(image, prefs.shakeRoi, excludeOverlay)
                    val us = (System.nanoTime() - t0) / 1000L
                    if (pos != null) {
                        DriftTouchService.tap(context, pos.first * w, pos.second * h, 30)
                        lastActionMs = now
                        onTelemetry(
                            DriftTelemetry(
                                DriftState.SHAKE, catches,
                                String.format("SHAKE %dµs • (%.0f%%, %.0f%%)", us, pos.first * 100f, pos.second * 100f)
                            )
                        )
                    }
                }

                if (now - stateEnteredMs > 14000L) {
                    val next = when {
                        prefs.autoEquip -> DriftState.EQUIP
                        prefs.autoCast -> DriftState.CAST
                        else -> DriftState.SHAKE
                    }
                    transitionTo(next)
                }
            }

            DriftState.REEL -> {
                val t0 = System.nanoTime()
                val reel = scanReel(image)
                val us = (System.nanoTime() - t0) / 1000L

                if (reel.active) {
                    reelLostFrames = 0
                    val decision = reelController.compute(reel, rod, dt)
                    DriftTouchService.setHold(context, decision.hold, tapX, tapY)
                    val modeTag = when (reel.mode) {
                        BarTrackMode.WHITE -> if (reel.fishColorMatched) "RGB" else "BAR"
                        BarTrackMode.ARROW_LEFT -> "ARR<"
                        BarTrackMode.ARROW_RIGHT -> "ARR>"
                    }
                    onTelemetry(
                        DriftTelemetry(
                            state = DriftState.REEL,
                            catches = catches,
                            summary = String.format(
                                "%s %dµs • F:%.0f%% B:%.0f%% [%.0f%%] • %s",
                                modeTag, us,
                                reel.fishX * 100f,
                                reel.barX * 100f,
                                reel.barWidth * 100f,
                                decision.zone.tag
                            ),
                            reelFrame = reel,
                            reelDecision = decision
                        )
                    )
                } else {
                    reelLostFrames++
                    DriftTouchService.setHold(context, false, tapX, tapY)
                    if (reelLostFrames >= 30) {
                        catches++
                        if (prefs.webhookEnabled && prefs.webhookUrl.isNotBlank() && catches % prefs.webhookCatchInterval == 0) {
                            DiscordWebhookClient.sendCatchMilestone(prefs.webhookUrl, catches, formatDuration())
                        }
                        transitionTo(DriftState.COOLDOWN)
                    }
                }
            }

            DriftState.COOLDOWN -> {
                if (now - stateEnteredMs >= 750L) {
                    val next = when {
                        prefs.autoEquip -> DriftState.EQUIP
                        prefs.autoCast -> DriftState.CAST
                        prefs.autoShake && !rod.skipShake -> DriftState.SHAKE
                        else -> DriftState.WAIT_BITE
                    }
                    transitionTo(next)
                }
            }
        }
    }
}
