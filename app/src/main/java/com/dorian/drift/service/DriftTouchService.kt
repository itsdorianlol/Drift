package com.dorian.drift.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Isolated Accessibility touch engine using Android's GestureDescription.StrokeDescription
 * stroke continuation (willContinue = true -> continueStroke) for smooth, unbroken holds.
 */
class DriftTouchService : AccessibilityService() {

    companion object {
        private const val PORT_FILE = "drift_touch_port"
        private const val CMD_TAP: Byte = 1
        private const val CMD_HOLD_START: Byte = 2
        private const val CMD_HOLD_RELEASE: Byte = 3

        @Volatile
        private var clientSock: DatagramSocket? = null

        private val sender = Executors.newSingleThreadExecutor { r ->
            Thread(r, "DriftTouchSend").apply { isDaemon = true }
        }

        private fun portFile(context: Context): File = File(context.noBackupFilesDir, PORT_FILE)

        private fun readPort(context: Context): Int = try {
            val f = portFile(context)
            if (f.exists()) f.readText().trim().toIntOrNull() ?: 0 else 0
        } catch (_: Throwable) {
            0
        }

        private fun writePort(context: Context, port: Int) {
            try {
                portFile(context).writeText(port.toString())
            } catch (_: Throwable) {
            }
        }

        fun isEnabled(context: Context): Boolean {
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                val comp = ComponentName(context, DriftTouchService::class.java)
                val full = comp.flattenToString()
                val short = comp.flattenToShortString()
                enabled.split(':').any { it.equals(full, true) || it.equals(short, true) }
            } catch (_: Throwable) {
                readPort(context) > 0
            }
        }

        fun tap(context: Context, x: Float, y: Float, durationMs: Int = 35) {
            send(context.applicationContext, CMD_TAP, x, y, durationMs)
        }

        fun setHold(context: Context, hold: Boolean, x: Float, y: Float) {
            send(context.applicationContext, if (hold) CMD_HOLD_START else CMD_HOLD_RELEASE, x, y, 0)
        }

        private fun send(context: Context, cmd: Byte, x: Float, y: Float, extraMs: Int) {
            if (!x.isFinite() || !y.isFinite()) return
            val work = {
                val port = readPort(context)
                if (port > 0) {
                    try {
                        val s = clientSock ?: DatagramSocket().also { clientSock = it }
                        val data = ByteBuffer.allocate(13)
                            .put(cmd)
                            .putFloat(x.coerceAtLeast(1f))
                            .putFloat(y.coerceAtLeast(1f))
                            .putInt(extraMs)
                            .array()
                        s.send(DatagramPacket(data, data.size, InetAddress.getByName("127.0.0.1"), port))
                    } catch (_: Throwable) {
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                sender.execute(work)
            } else {
                work()
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var serverSock: DatagramSocket? = null
    @Volatile private var listener: Thread? = null

    private var isHolding = false
    private var holdX = 500f
    private var holdY = 500f
    private var activeStroke: GestureDescription.StrokeDescription? = null

    private val holdChainRunnable = object : Runnable {
        override fun run() {
            if (!isHolding) return
            continueHoldSegment()
            mainHandler.postDelayed(this, 160L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        startServer()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = releaseHold()

    override fun onDestroy() {
        releaseHold()
        stopServer()
        super.onDestroy()
    }

    private fun startServer() {
        stopServer()
        try {
            val sock = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            serverSock = sock
            writePort(applicationContext, sock.localPort)

            val t = Thread({
                val buf = ByteArray(32)
                val pkt = DatagramPacket(buf, buf.size)
                while (!sock.isClosed) {
                    try {
                        sock.receive(pkt)
                        if (pkt.length >= 13) {
                            val bb = ByteBuffer.wrap(buf, 0, 13)
                            val cmd = bb.get()
                            val x = bb.float
                            val y = bb.float
                            val dur = bb.int
                            handleCmd(cmd, x, y, dur)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }, "DriftTouchIPC")
            t.isDaemon = true
            t.start()
            listener = t
        } catch (_: Throwable) {
        }
    }

    private fun stopServer() {
        writePort(applicationContext, 0)
        try {
            serverSock?.close()
        } catch (_: Throwable) {
        }
        serverSock = null
        listener = null
    }

    private fun handleCmd(cmd: Byte, x: Float, y: Float, durMs: Int) {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return
        mainHandler.post {
            when (cmd) {
                CMD_TAP -> {
                    releaseHold()
                    dispatchSimpleTap(x, y, durMs.toLong().coerceIn(20L, 1200L))
                }
                CMD_HOLD_START -> {
                    holdX = x
                    holdY = y
                    if (!isHolding) {
                        isHolding = true
                        mainHandler.removeCallbacks(holdChainRunnable)
                        startHoldSegment()
                        mainHandler.postDelayed(holdChainRunnable, 160L)
                    }
                }
                CMD_HOLD_RELEASE -> releaseHold()
            }
        }
    }

    private fun startHoldSegment() {
        try {
            val path = Path().apply { moveTo(holdX, holdY) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 200L, true)
            activeStroke = stroke
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, mainHandler)
        } catch (_: Throwable) {
            activeStroke = null
        }
    }

    private fun continueHoldSegment() {
        val prev = activeStroke
        if (prev == null) {
            startHoldSegment()
            return
        }
        try {
            val path = Path().apply { moveTo(holdX, holdY) }
            val next = prev.continueStroke(path, 0L, 200L, true)
            activeStroke = next
            val gesture = GestureDescription.Builder().addStroke(next).build()
            dispatchGesture(gesture, null, mainHandler)
        } catch (_: Throwable) {
            startHoldSegment()
        }
    }

    private fun releaseHold() {
        mainHandler.removeCallbacks(holdChainRunnable)
        val wasHolding = isHolding
        isHolding = false
        val prev = activeStroke
        activeStroke = null
        if (wasHolding && prev != null) {
            try {
                val path = Path().apply { moveTo(holdX, holdY) }
                val end = prev.continueStroke(path, 0L, 20L, false)
                dispatchGesture(GestureDescription.Builder().addStroke(end).build(), null, mainHandler)
            } catch (_: Throwable) {
            }
        }
    }

    private fun dispatchSimpleTap(x: Float, y: Float, durationMs: Long) {
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, mainHandler)
        } catch (_: Throwable) {
        }
    }
}
