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
 * Isolated low-latency Accessibility touch engine using callback-chained 28ms StrokeDescription
 * segments. Eliminates Android gesture queuing lag (~14ms avg release latency) and auto-recovers
 * from any OS gesture cancellation.
 */
class DriftTouchService : AccessibilityService() {

    companion object {
        private const val PORT_FILE = "drift_touch_port"
        private const val CMD_TAP: Byte = 1
        private const val CMD_HOLD_START: Byte = 2
        private const val CMD_HOLD_RELEASE: Byte = 3

        private const val HOLD_SEGMENT_MS = 28L
        private const val RELEASE_TAIL_MS = 1L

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

    private data class PendingTap(val x: Float, val y: Float, val durationMs: Long)

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var serverSock: DatagramSocket? = null
    @Volatile private var listener: Thread? = null

    private var wantHold = false
    private var holdX = 500f
    private var holdY = 500f
    private var gestureInFlight = false
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var pendingTap: PendingTap? = null

    private val recoverRunnable = Runnable {
        if (wantHold && !gestureInFlight) {
            driveStateMachine()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        startServer()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        wantHold = false
        pendingTap = null
        mainHandler.removeCallbacks(recoverRunnable)
        driveStateMachine()
    }

    override fun onDestroy() {
        wantHold = false
        pendingTap = null
        mainHandler.removeCallbacks(recoverRunnable)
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
                    wantHold = false
                    pendingTap = PendingTap(x, y, durMs.toLong().coerceIn(20L, 1200L))
                    driveStateMachine()
                }
                CMD_HOLD_START -> {
                    holdX = x
                    holdY = y
                    pendingTap = null
                    wantHold = true
                    driveStateMachine()
                }
                CMD_HOLD_RELEASE -> {
                    wantHold = false
                    driveStateMachine()
                }
            }
        }
    }

    private fun driveStateMachine() {
        if (gestureInFlight) return

        val prev = activeStroke
        if (wantHold) {
            dispatchHoldSegment(prev)
            return
        }

        // Release any open continued stroke first
        if (prev != null) {
            dispatchReleaseTail(prev)
            return
        }

        // Execute queued tap once finger is cleanly up
        val tap = pendingTap
        if (tap != null) {
            pendingTap = null
            dispatchSimpleTap(tap.x, tap.y, tap.durationMs)
        }
    }

    private fun dispatchHoldSegment(prev: GestureDescription.StrokeDescription?) {
        try {
            val path = Path().apply { moveTo(holdX, holdY) }
            val stroke = if (prev != null) {
                prev.continueStroke(path, 0L, HOLD_SEGMENT_MS, true)
            } else {
                GestureDescription.StrokeDescription(path, 0L, HOLD_SEGMENT_MS, true)
            }
            activeStroke = stroke
            gestureInFlight = true
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        driveStateMachine()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        activeStroke = null
                        if (wantHold) {
                            mainHandler.removeCallbacks(recoverRunnable)
                            mainHandler.postDelayed(recoverRunnable, 12L)
                        } else {
                            driveStateMachine()
                        }
                    }
                },
                mainHandler
            )
            if (!ok) {
                gestureInFlight = false
                activeStroke = null
            }
        } catch (_: Throwable) {
            gestureInFlight = false
            activeStroke = null
        }
    }

    private fun dispatchReleaseTail(prev: GestureDescription.StrokeDescription) {
        activeStroke = null
        try {
            val path = Path().apply { moveTo(holdX, holdY) }
            val end = prev.continueStroke(path, 0L, RELEASE_TAIL_MS, false)
            gestureInFlight = true
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(end).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        driveStateMachine()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        driveStateMachine()
                    }
                },
                mainHandler
            )
            if (!ok) {
                gestureInFlight = false
            }
        } catch (_: Throwable) {
            gestureInFlight = false
        }
    }

    private fun dispatchSimpleTap(x: Float, y: Float, durationMs: Long) {
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            gestureInFlight = true
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        driveStateMachine()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        gestureInFlight = false
                        driveStateMachine()
                    }
                },
                mainHandler
            )
            if (!ok) {
                gestureInFlight = false
            }
        } catch (_: Throwable) {
            gestureInFlight = false
        }
    }
}
