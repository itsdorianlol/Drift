package com.dorian.drift.control

import android.content.Context
import android.media.Image
import android.os.SystemClock
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.data.NormRect
import com.dorian.drift.service.DriftTouchService
import com.dorian.drift.vision.DriftVision
import com.dorian.drift.webhook.DiscordWebhookClient

enum class DriftState { IDLE, EQUIP, CAST, WAIT_BITE, SHAKE, REEL, COOLDOWN }

data class DriftTelemetry(
    val state: DriftState,
    val catches: Int,
    val summary: String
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
        isRunning = true
        catches = 0
        sessionStartMs = SystemClock.elapsedRealtime()
        reelController.reset()
        vision.resetLock()

        if (prefs.webhookEnabled && prefs.webhookNotifySession && prefs.webhookUrl.isNotBlank()) {
            DiscordWebhookClient.sendSessionEvent(prefs.webhookUrl, started = true, catches = 0, durationLabel = "0m 00s")
        }

        transitionTo(if (prefs.autoEquip) DriftState.EQUIP else DriftState.CAST)
    }

    fun stop() {
        val wasRunning = isRunning
        isRunning = false
        vision.resetLock()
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
        state = next
        stateEnteredMs = SystemClock.elapsedRealtime()
        lastActionMs = 0L
        castReleasedMs = 0L
        reelSeenFrames = 0
        reelLostFrames = 0
        equipSent = false
        if (next == DriftState.CAST || next == DriftState.COOLDOWN) {
            vision.resetLock()
        }
        if (next != DriftState.REEL && next != DriftState.CAST) {
            DriftTouchService.setHold(context, false, 500f, 500f)
        }
        onTelemetry(DriftTelemetry(state, catches, "STATE: ${state.name}"))
    }

    @Synchronized
    fun onFrame(image: Image, w: Int, h: Int, excludeOverlay: NormRect?) {
        if (!isRunning) return

        val now = SystemClock.elapsedRealtime()
        val dt = if (lastFrameMs > 0L) ((now - lastFrameMs) / 1000f).coerceIn(0.005f, 0.08f) else 0.016f
        lastFrameMs = now

        val tapX = prefs.castTapX * w
        val tapY = prefs.castTapY * h

        when (state) {
            DriftState.IDLE -> Unit

            DriftState.EQUIP -> {
                val (fbX, fbY) = prefs.getHotbarSlotPoint(prefs.hotbarSlot)
                if (!equipSent) {
                    val check = vision.detectHotbar(image, prefs.hotbarSlot, fbX, fbY, prefs.autoDetectUi)
                    if (check.equipped) {
                        transitionTo(if (prefs.autoCast) DriftState.CAST else DriftState.SHAKE)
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
                    transitionTo(if (prefs.autoCast) DriftState.CAST else DriftState.SHAKE)
                }
            }

            DriftState.CAST -> {
                if (lastActionMs == 0L) {
                    DriftTouchService.setHold(context, true, tapX, tapY)
                    lastActionMs = now
                } else if (castReleasedMs == 0L) {
                    if (now - lastActionMs >= prefs.castHoldMs.toLong()) {
                        DriftTouchService.setHold(context, false, tapX, tapY)
                        castReleasedMs = now
                    }
                } else if (now - castReleasedMs >= 360L) {
                    val skip = !prefs.autoShake || prefs.skipShake
                    transitionTo(if (skip) DriftState.WAIT_BITE else DriftState.SHAKE)
                }
            }

            DriftState.WAIT_BITE -> {
                val reel = vision.analyzeReel(image, prefs.reelRoi)
                if (prefs.autoReel && reel.active) {
                    reelSeenFrames++
                    if (reelSeenFrames >= 2) {
                        reelController.reset()
                        transitionTo(DriftState.REEL)
                        return
                    }
                } else {
                    reelSeenFrames = 0
                }
                if (now - stateEnteredMs > 14000L) {
                    transitionTo(if (prefs.autoEquip) DriftState.EQUIP else DriftState.CAST)
                }
            }

            DriftState.SHAKE -> {
                val reel = vision.analyzeReel(image, prefs.reelRoi)
                if (prefs.autoReel && reel.active) {
                    reelSeenFrames++
                    if (reelSeenFrames >= 2) {
                        reelController.reset()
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
                    transitionTo(if (prefs.autoEquip) DriftState.EQUIP else DriftState.CAST)
                }
            }

            DriftState.REEL -> {
                val t0 = System.nanoTime()
                val reel = vision.analyzeReel(image, prefs.reelRoi)
                val us = (System.nanoTime() - t0) / 1000L

                if (reel.active) {
                    reelLostFrames = 0
                    val hold = reelController.computeHold(reel.fishX, reel.barX, reel.barWidth, prefs.kp, prefs.kd, dt)
                    DriftTouchService.setHold(context, hold, tapX, tapY)
                    onTelemetry(
                        DriftTelemetry(
                            DriftState.REEL, catches,
                            String.format("REEL %dµs • F:%.0f%% B:%.0f%% • %s", us, reel.fishX * 100f, reel.barX * 100f, if (hold) "HOLD" else "REL")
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
                        else -> DriftState.SHAKE
                    }
                    transitionTo(next)
                }
            }
        }
    }
}
