package com.dorian.drift.vision

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import android.view.Surface

/**
 * 60 FPS MediaProjection screen capture manager using live DisplayManager physical mode +
 * Display.rotation + DisplayListener so rotating from portrait to landscape immediately resizes
 * the VirtualDisplay without black letterbox bars on Android 11-16.
 */
class VisionCaptureManager(private val context: Context) {

    private val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var frameCallback: ((Image, Int, Int) -> Unit)? = null
    private var displayListener: DisplayManager.DisplayListener? = null

    @Volatile var screenWidth: Int = 1920
        private set
    @Volatile var screenHeight: Int = 1080
        private set
    private var screenDensity: Int = 320

    @Volatile var currentFps: Int = 0
        private set

    private var fpsFrames = 0
    private var fpsStartMs = 0L
    private var lastResizeCheckMs = 0L

    val isCapturing: Boolean
        get() = mediaProjection != null && imageReader != null

    fun getLiveScreenSize(): Pair<Int, Int> {
        readDisplayMetrics()
        return Pair(screenWidth, screenHeight)
    }

    fun start(resultCode: Int, data: Intent, onFrame: (Image, Int, Int) -> Unit): Boolean {
        stop()
        readDisplayMetrics()
        frameCallback = onFrame

        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mgr.getMediaProjection(resultCode, data) ?: return false
        mediaProjection = proj

        val thread = HandlerThread("DriftVision60Hz").apply { start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
            }
        }, handler)

        val dl = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    checkOrientationResize()
                }
            }
        }
        displayListener = dl
        dm.registerDisplayListener(dl, handler)

        rebuildSurface(proj, handler)
        return true
    }

    fun checkOrientationResize() {
        val proj = mediaProjection ?: return
        val handler = captureHandler ?: return
        val oldW = screenWidth
        val oldH = screenHeight
        readDisplayMetrics()
        if (screenWidth != oldW || screenHeight != oldH) {
            handler.post {
                if (mediaProjection === proj) {
                    rebuildSurface(proj, handler)
                }
            }
        }
    }

    private fun readDisplayMetrics() {
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val mode = display.mode
            val minDim = minOf(mode.physicalWidth, mode.physicalHeight).coerceAtLeast(320)
            val maxDim = maxOf(mode.physicalWidth, mode.physicalHeight).coerceAtLeast(320)
            val rot = display.rotation
            val landscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
            screenWidth = if (landscape) maxDim else minDim
            screenHeight = if (landscape) minDim else maxDim
        } else {
            val m = context.resources.displayMetrics
            screenWidth = m.widthPixels.coerceAtLeast(320)
            screenHeight = m.heightPixels.coerceAtLeast(320)
        }
        screenDensity = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
    }

    private fun rebuildSurface(proj: MediaProjection, handler: Handler) {
        val w = screenWidth
        val h = screenHeight
        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {
        }

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastResizeCheckMs >= 400L) {
                lastResizeCheckMs = now
                val pw = screenWidth
                val ph = screenHeight
                readDisplayMetrics()
                if (screenWidth != pw || screenHeight != ph) {
                    rebuildSurface(proj, handler)
                    return@setOnImageAvailableListener
                }
            }

            val img = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            }
            if (img != null) {
                try {
                    fpsFrames++
                    if (fpsStartMs == 0L) fpsStartMs = now
                    val elapsed = now - fpsStartMs
                    if (elapsed >= 1000L) {
                        currentFps = ((fpsFrames * 1000L) / elapsed).toInt()
                        fpsFrames = 0
                        fpsStartMs = now
                    }
                    frameCallback?.invoke(img, w, h)
                } finally {
                    img.close()
                }
            }
        }, handler)

        val existing = virtualDisplay
        if (existing != null) {
            try {
                existing.resize(w, h, screenDensity)
                existing.surface = reader.surface
                return
            } catch (_: Throwable) {
                try {
                    existing.release()
                } catch (_: Throwable) {
                }
                virtualDisplay = null
            }
        }

        virtualDisplay = proj.createVirtualDisplay(
            "DriftVisionDisplay",
            w,
            h,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    fun stop() {
        frameCallback = null
        currentFps = 0
        displayListener?.let {
            try {
                dm.unregisterDisplayListener(it)
            } catch (_: Throwable) {
            }
        }
        displayListener = null

        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null

        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
    }
}
