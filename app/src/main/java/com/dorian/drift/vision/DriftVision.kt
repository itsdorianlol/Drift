package com.dorian.drift.vision

import android.media.Image
import com.dorian.drift.data.NormRect
import java.nio.ByteBuffer

data class ReelFrame(
    val active: Boolean,
    val fishX: Float,
    val barX: Float,
    val barWidth: Float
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

    fun resetLock() {
        lastLockedReelY = -1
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

    fun analyzeReel(image: Image, roi: NormRect): ReelFrame {
        if (!loaded) return ReelFrame(false, 0.5f, 0.5f, 0.2f)
        val p = image.planes[0]
        val arr = nativeAnalyzeReel(
            p.buffer, image.width, image.height, p.rowStride, p.pixelStride,
            roi.left, roi.top, roi.right, roi.bottom, lastLockedReelY
        )
        return if (arr.size >= 7 && arr[0] > 0.5f) {
            lastLockedReelY = arr[6].toInt()
            ReelFrame(true, arr[1], arr[2], arr[3])
        } else {
            lastLockedReelY = -1
            ReelFrame(false, 0.5f, 0.5f, 0.2f)
        }
    }

    private external fun nativeDetectShake(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        roiL: Float, roiT: Float, roiR: Float, roiB: Float,
        exL: Float, exT: Float, exR: Float, exB: Float
    ): FloatArray

    private external fun nativeAnalyzeReel(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        roiL: Float, roiT: Float, roiR: Float, roiB: Float, lastLockedY: Int
    ): FloatArray

    private external fun nativeDetectHotbar(
        byteBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pxStride: Int,
        targetSlot: Int, fallbackX: Float, fallbackY: Float, autoDetect: Boolean
    ): FloatArray
}
