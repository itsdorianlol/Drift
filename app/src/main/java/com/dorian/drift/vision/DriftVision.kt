package com.dorian.drift.vision

import android.media.Image
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.data.NormRect
import java.nio.ByteBuffer

enum class BarTrackMode {
    WHITE,
    ARROW_LEFT,
    ARROW_RIGHT
}

data class ReelFrame(
    val active: Boolean,
    val fishX: Float,
    val barLeft: Float,
    val barRight: Float,
    val barX: Float,
    val barWidth: Float,
    val mode: BarTrackMode,
    val fishColorMatched: Boolean
)

data class HotbarCheck(
    val autoDetected: Boolean,
    val normX: Float,
    val normY: Float,
    val equipped: Boolean
)

class DriftVision {

    companion object {
        @Volatile
        private var loaded = false

        init {
            try {
                System.loadLibrary("driftvision")
                loaded = true
            } catch (_: Throwable) {
                loaded = false
            }
        }
    }

    private var lastLockedReelY = -1
    private var lastKnownBarWidth = 0.30f

    fun resetLock(estimatedBarWidth: Float = 0.30f) {
        lastLockedReelY = -1
        lastKnownBarWidth = estimatedBarWidth.coerceIn(0.10f, 0.80f)
    }

    fun detectHotbar(
        image: Image,
        slot: Int,
        fallbackX: Float,
        fallbackY: Float,
        autoDetect: Boolean
    ): HotbarCheck {
        if (!loaded) return HotbarCheck(false, fallbackX, fallbackY, false)
        val p = image.planes[0]
        val arr = nativeDetectHotbar(
            p.buffer, image.width, image.height, p.rowStride, p.pixelStride,
            slot, fallbackX, fallbackY, autoDetect
        )
        return if (arr.size >= 4) {
            HotbarCheck(arr[0] > 0.5f, arr[1], arr[2], arr[3] > 0.5f)
        } else {
            HotbarCheck(false, fallbackX, fallbackY, false)
        }
    }

    fun detectShake(image: Image, roi: NormRect, exclude: NormRect?): Pair<Float, Float>? {
        if (!loaded) return null
        val p = image.planes[0]
        val arr = nativeDetectShake(
            p.buffer, image.width, image.height, p.rowStride, p.pixelStride,
            roi.left, roi.top, roi.right, roi.bottom,
            exclude?.left ?: -1f, exclude?.top ?: -1f,
            exclude?.right ?: -1f, exclude?.bottom ?: -1f
        )
        return if (arr.size >= 3 && arr[0] > 0.5f) Pair(arr[1], arr[2]) else null
    }

    fun analyzeReel(
        image: Image,
        roi: NormRect,
        fishColorRgb: Int = DriftPreferences.DEFAULT_FISH_COLOR,
        fishTol: Int = DriftPreferences.DEFAULT_FISH_TOLERANCE,
        whiteTol: Int = DriftPreferences.DEFAULT_WHITE_BAR_TOLERANCE,
        arrowTol: Int = DriftPreferences.DEFAULT_ARROW_TOLERANCE
    ): ReelFrame {
        if (!loaded) {
            return ReelFrame(false, 0.5f, 0.35f, 0.65f, 0.5f, lastKnownBarWidth, BarTrackMode.WHITE, false)
        }
        val p = image.planes[0]
        val arr = nativeAnalyzeReel(
            p.buffer, image.width, image.height, p.rowStride, p.pixelStride,
            roi.left, roi.top, roi.right, roi.bottom,
            lastLockedReelY,
            fishColorRgb,
            fishTol,
            whiteTol,
            arrowTol,
            lastKnownBarWidth
        )
        return if (arr.size >= 10 && arr[0] > 0.5f) {
            lastLockedReelY = arr[9].toInt()
            val mode = when (arr[6].toInt()) {
                1 -> BarTrackMode.ARROW_LEFT
                2 -> BarTrackMode.ARROW_RIGHT
                else -> BarTrackMode.WHITE
            }
            val bw = arr[5].coerceIn(0.06f, 0.88f)
            if (mode == BarTrackMode.WHITE) {
                lastKnownBarWidth = (lastKnownBarWidth * 0.70f + bw * 0.30f).coerceIn(0.08f, 0.85f)
            }
            ReelFrame(
                active = true,
                fishX = arr[1],
                barLeft = arr[2],
                barRight = arr[3],
                barX = arr[4],
                barWidth = bw,
                mode = mode,
                fishColorMatched = arr[7] > 0.5f
            )
        } else {
            lastLockedReelY = -1
            ReelFrame(false, 0.5f, 0.35f, 0.65f, 0.5f, lastKnownBarWidth, BarTrackMode.WHITE, false)
        }
    }

    private external fun nativeDetectShake(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        roiL: Float, roiT: Float, roiR: Float, roiB: Float,
        exL: Float, exT: Float, exR: Float, exB: Float
    ): FloatArray

    private external fun nativeAnalyzeReel(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        roiL: Float, roiT: Float, roiR: Float, roiB: Float,
        lastLockedY: Int,
        fishColorRgb: Int,
        fishTol: Int,
        whiteTol: Int,
        arrowTol: Int,
        lastKnownBarWidth: Float
    ): FloatArray

    private external fun nativeDetectHotbar(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        targetSlot: Int, fallbackX: Float, fallbackY: Float, autoDetect: Boolean
    ): FloatArray
}
