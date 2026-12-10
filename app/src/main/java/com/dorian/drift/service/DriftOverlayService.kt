package com.dorian.drift.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dorian.drift.MainActivity
import com.dorian.drift.R
import com.dorian.drift.control.DriftEngine
import com.dorian.drift.control.DriftState
import com.dorian.drift.control.DriftTelemetry
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.data.NormRect
import com.dorian.drift.ui.DriftCalibratorView
import com.dorian.drift.vision.VisionCaptureManager
import com.dorian.drift.webhook.DiscordWebhookClient
import kotlin.math.abs

class DriftOverlayService : Service() {

    companion object {
        const val ACTION_START_CIRCLE = "com.dorian.drift.START_CIRCLE"
        const val ACTION_SET_PROJECTION = "com.dorian.drift.SET_PROJECTION"
        const val ACTION_STOP = "com.dorian.drift.STOP"

        const val EXTRA_PROJ_CODE = "extra_proj_code"
        const val EXTRA_PROJ_DATA = "extra_proj_data"
        const val EXTRA_SHOW_CIRCLE = "extra_show_circle"

        private const val CHANNEL_ID = "drift_overlay_v1"
        private const val NOTIF_ID = 5101

        @Volatile var isVisionRunning: Boolean = false
            private set
        @Volatile var liveFps: Int = 0
            private set
    }

    private lateinit var wm: WindowManager
    private lateinit var themedContext: Context
    private lateinit var prefs: DriftPreferences
    private lateinit var capture: VisionCaptureManager
    private lateinit var engine: DriftEngine

    private val uiHandler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var calibratorView: DriftCalibratorView? = null
    private var focusable = false

    @Volatile private var screenW = 1920
    @Volatile private var screenH = 1080
    private var lastUiMs = 0L

    private lateinit var layoutCircle: View
    private lateinit var viewCircleDot: View
    private lateinit var layoutPanel: View
    private lateinit var tvPanelStateBadge: TextView
    private lateinit var tvPanelCatches: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var btnStartStop: TextView
    private lateinit var tvSlotValue: TextView

    override fun onCreate() {
        super.onCreate()
        themedContext = ContextThemeWrapper(this, R.style.Theme_Drift)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        readScreenSize()

        prefs = DriftPreferences(this)
        capture = VisionCaptureManager(this)
        engine = DriftEngine(this, prefs) { frame ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastUiMs >= 45L || frame.state == DriftState.IDLE) {
                lastUiMs = now
                uiHandler.post { renderTelemetry(frame) }
            }
        }

        startForegroundNotif(withMediaProjection = false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        readScreenSize()
        capture.checkOrientationResize()
    }

    private fun readScreenSize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            screenW = b.width().coerceAtLeast(320)
            screenH = b.height().coerceAtLeast(320)
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            screenW = m.widthPixels.coerceAtLeast(320)
            screenH = m.heightPixels.coerceAtLeast(320)
        }
    }

    private fun currentOverlayNormRect(): NormRect? {
        val root = rootView ?: return null
        val p = overlayParams ?: return null
        val w = screenW.toFloat().coerceAtLeast(1f)
        val h = screenH.toFloat().coerceAtLeast(1f)
        return NormRect(
            (p.x / w).coerceIn(0f, 1f),
            (p.y / h).coerceIn(0f, 1f),
            ((p.x + root.width.coerceAtLeast(1)) / w).coerceIn(0f, 1f),
            ((p.y + root.height.coerceAtLeast(1)) / h).coerceIn(0f, 1f)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CIRCLE -> mountOverlay()
            ACTION_SET_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA)
                }
                if (intent.getBooleanExtra(EXTRA_SHOW_CIRCLE, false)) {
                    mountOverlay()
                }
                if (code == Activity.RESULT_OK && data != null) {
                    startForegroundNotif(withMediaProjection = true)
                    val ok = capture.start(code, data) { img, fw, fh ->
                        screenW = fw
                        screenH = fh
                        isVisionRunning = true
                        liveFps = capture.currentFps
                        if (engine.isRunning) {
                            engine.onFrame(img, fw, fh, currentOverlayNormRect())
                        }
                    }
                    isVisionRunning = ok
                }
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        engine.stop()
        capture.stop()
        isVisionRunning = false
        liveFps = 0
        hideCalibrator()
        rootView?.let {
            try {
                wm.removeView(it)
            } catch (_: Throwable) {
            }
        }
        rootView = null
        super.onDestroy()
    }

    private fun startForegroundNotif(withMediaProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Drift Overlay", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Drift Active")
            .setContentText(if (withMediaProjection) "Pure Vision 60 FPS running" else "Floating circle ready")
            .setSmallIcon(R.drawable.ic_drift_notif)
            .setContentIntent(open)
            .setOngoing(true)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (withMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withMediaProjection) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
    }

    private fun setOverlayFocusable(enable: Boolean) {
        if (focusable == enable) return
        val p = overlayParams ?: return
        val v = rootView ?: return
        focusable = enable
        p.flags = if (enable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        try {
            wm.updateViewLayout(v, p)
        } catch (_: Throwable) {
        }
        if (!enable) {
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(v.windowToken, 0)
            } catch (_: Throwable) {
            }
        }
    }

    private fun mountOverlay() {
        if (rootView != null || !Settings.canDrawOverlays(this)) return
        val v = LayoutInflater.from(themedContext).inflate(R.layout.overlay_circle, null)
        rootView = v

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 28
            y = 140
        }
        overlayParams = params
        bindViews(v)
        wm.addView(v, params)
    }

    private fun bindViews(root: View) {
        layoutCircle = root.findViewById(R.id.layoutCircle)
        viewCircleDot = root.findViewById(R.id.viewCircleDot)
        layoutPanel = root.findViewById(R.id.layoutPanel)
        tvPanelStateBadge = root.findViewById(R.id.tvPanelStateBadge)
        tvPanelCatches = root.findViewById(R.id.tvPanelCatches)
        tvTelemetry = root.findViewById(R.id.tvTelemetry)
        btnStartStop = root.findViewById(R.id.btnStartStop)
        tvSlotValue = root.findViewById(R.id.tvSlotValue)

        layoutCircle.alpha = prefs.circleOpacity / 100f

        // Circle supports: Drag to move, Tap to expand panel, Long-press to quick Start/Stop!
        attachCircleTouch(layoutCircle)
        attachHeaderDrag(root.findViewById(R.id.layoutPanelHeader))

        root.findViewById<View>(R.id.btnMinimizeCircle).setOnClickListener {
            setOverlayFocusable(false)
            layoutPanel.visibility = View.GONE
            layoutCircle.visibility = View.VISIBLE
        }

        // Tabs
        val tabBasics = root.findViewById<TextView>(R.id.tabBasics)
        val tabSettings = root.findViewById<TextView>(R.id.tabSettings)
        val tabWebhook = root.findViewById<TextView>(R.id.tabWebhook)
        val panelBasics = root.findViewById<View>(R.id.panelBasics)
        val panelSettings = root.findViewById<View>(R.id.panelSettings)
        val panelWebhook = root.findViewById<View>(R.id.panelWebhook)

        fun selectTab(idx: Int) {
            setOverlayFocusable(false)
            val tabs = listOf(tabBasics, tabSettings, tabWebhook)
            val panels = listOf(panelBasics, panelSettings, panelWebhook)
            tabs.forEachIndexed { i, tv ->
                if (i == idx) {
                    tv.setBackgroundResource(R.drawable.bg_btn_white)
                    tv.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_black))
                } else {
                    tv.background = null
                    tv.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_text_secondary))
                }
            }
            panels.forEachIndexed { i, p ->
                p.visibility = if (i == idx) View.VISIBLE else View.GONE
            }
        }
        tabBasics.setOnClickListener { selectTab(0) }
        tabSettings.setOnClickListener { selectTab(1) }
        tabWebhook.setOnClickListener { selectTab(2) }

        // Basics tab
        tvSlotValue.text = prefs.hotbarSlot.toString()
        root.findViewById<View>(R.id.btnSlotDec).setOnClickListener {
            prefs.hotbarSlot = (prefs.hotbarSlot - 1).coerceIn(1, 9)
            tvSlotValue.text = prefs.hotbarSlot.toString()
        }
        root.findViewById<View>(R.id.btnSlotInc).setOnClickListener {
            prefs.hotbarSlot = (prefs.hotbarSlot + 1).coerceIn(1, 9)
            tvSlotValue.text = prefs.hotbarSlot.toString()
        }
        root.findViewById<View>(R.id.btnOpenCalibrator).setOnClickListener {
            showCalibrator()
        }

        val swAutoEquip = root.findViewById<SwitchCompat>(R.id.swAutoEquip)
        val swAutoCast = root.findViewById<SwitchCompat>(R.id.swAutoCast)
        val swAutoShake = root.findViewById<SwitchCompat>(R.id.swAutoShake)
        val swAutoReel = root.findViewById<SwitchCompat>(R.id.swAutoReel)
        swAutoEquip.isChecked = prefs.autoEquip
        swAutoCast.isChecked = prefs.autoCast
        swAutoShake.isChecked = prefs.autoShake
        swAutoReel.isChecked = prefs.autoReel
        swAutoEquip.setOnCheckedChangeListener { _, c -> prefs.autoEquip = c }
        swAutoCast.setOnCheckedChangeListener { _, c -> prefs.autoCast = c }
        swAutoShake.setOnCheckedChangeListener { _, c -> prefs.autoShake = c }
        swAutoReel.setOnCheckedChangeListener { _, c -> prefs.autoReel = c }

        btnStartStop.setOnClickListener { toggleRun() }

        // Settings tab
        val tvCastHold = root.findViewById<TextView>(R.id.tvCastHold)
        val seekCastHold = root.findViewById<SeekBar>(R.id.seekCastHold)
        val tvKp = root.findViewById<TextView>(R.id.tvKp)
        val seekKp = root.findViewById<SeekBar>(R.id.seekKp)
        val tvKd = root.findViewById<TextView>(R.id.tvKd)
        val seekKd = root.findViewById<SeekBar>(R.id.seekKd)
        val tvOpacity = root.findViewById<TextView>(R.id.tvOpacity)
        val seekOpacity = root.findViewById<SeekBar>(R.id.seekOpacity)

        tvCastHold.text = "Cast Hold: ${prefs.castHoldMs} ms"
        seekCastHold.progress = (prefs.castHoldMs - 200).coerceIn(0, 1800)
        seekCastHold.setOnSeekBarChangeListener(simpleSeek { p ->
            val ms = 200 + p
            prefs.castHoldMs = ms
            tvCastHold.text = "Cast Hold: $ms ms"
        })

        tvKp.text = String.format("Sensitivity (Kp): %.2f", prefs.kp)
        seekKp.progress = ((prefs.kp - 0.5f) * 100f).toInt().coerceIn(0, 250)
        seekKp.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = 0.5f + p / 100f
            prefs.kp = v
            tvKp.text = String.format("Sensitivity (Kp): %.2f", v)
        })

        tvKd.text = String.format("Damping (Kd): %.2f", prefs.kd)
        seekKd.progress = (prefs.kd * 100f).toInt().coerceIn(0, 100)
        seekKd.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p / 100f
            prefs.kd = v
            tvKd.text = String.format("Damping (Kd): %.2f", v)
        })

        tvOpacity.text = "Circle Opacity: ${prefs.circleOpacity}%"
        seekOpacity.progress = (prefs.circleOpacity - 40).coerceIn(0, 60)
        seekOpacity.setOnSeekBarChangeListener(simpleSeek { p ->
            val pct = 40 + p
            prefs.circleOpacity = pct
            tvOpacity.text = "Circle Opacity: $pct%"
            layoutCircle.alpha = pct / 100f
        })

        val swSkipShake = root.findViewById<SwitchCompat>(R.id.swSkipShake)
        val swAutoDetectUi = root.findViewById<SwitchCompat>(R.id.swAutoDetectUi)
        swSkipShake.isChecked = prefs.skipShake
        swAutoDetectUi.isChecked = prefs.autoDetectUi
        swSkipShake.setOnCheckedChangeListener { _, c -> prefs.skipShake = c }
        swAutoDetectUi.setOnCheckedChangeListener { _, c -> prefs.autoDetectUi = c }

        root.findViewById<View>(R.id.btnResetCalib).setOnClickListener {
            prefs.resetCalibration()
            Toast.makeText(this, "Calibration reset", Toast.LENGTH_SHORT).show()
        }

        // Webhook tab
        val swWebhookEnabled = root.findViewById<SwitchCompat>(R.id.swWebhookEnabled)
        val etWebhookUrl = root.findViewById<EditText>(R.id.etOverlayWebhookUrl)
        val swWebhookSession = root.findViewById<SwitchCompat>(R.id.swWebhookSession)
        val tvMilestoneVal = root.findViewById<TextView>(R.id.tvMilestoneVal)
        val tvWebhookStatus = root.findViewById<TextView>(R.id.tvOverlayWebhookStatus)

        swWebhookEnabled.isChecked = prefs.webhookEnabled
        etWebhookUrl.setText(prefs.webhookUrl)
        swWebhookSession.isChecked = prefs.webhookSessionOrDefault()
        tvMilestoneVal.text = prefs.webhookCatchInterval.toString()

        swWebhookEnabled.setOnCheckedChangeListener { _, c -> prefs.webhookEnabled = c }
        swWebhookSession.setOnCheckedChangeListener { _, c -> prefs.webhookNotifySession = c }

        etWebhookUrl.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                setOverlayFocusable(true)
                v.requestFocus()
            }
            false
        }

        val steps = listOf(1, 5, 10, 25, 50)
        root.findViewById<View>(R.id.btnMilestoneDec).setOnClickListener {
            val cur = steps.indexOfFirst { it >= prefs.webhookCatchInterval }.coerceAtLeast(0)
            val next = steps[(cur - 1).coerceAtLeast(0)]
            prefs.webhookCatchInterval = next
            tvMilestoneVal.text = next.toString()
        }
        root.findViewById<View>(R.id.btnMilestoneInc).setOnClickListener {
            val cur = steps.indexOfLast { it <= prefs.webhookCatchInterval }.coerceAtLeast(0)
            val next = steps[(cur + 1).coerceAtMost(steps.lastIndex)]
            prefs.webhookCatchInterval = next
            tvMilestoneVal.text = next.toString()
        }

        root.findViewById<View>(R.id.btnOverlaySaveWebhook).setOnClickListener {
            setOverlayFocusable(false)
            val url = etWebhookUrl.text.toString().trim()
            prefs.webhookUrl = url
            tvWebhookStatus.text = if (DiscordWebhookClient.isValidDiscordUrl(url)) "URL saved" else "Invalid Discord URL"
        }

        root.findViewById<View>(R.id.btnOverlayTestWebhook).setOnClickListener {
            setOverlayFocusable(false)
            val url = etWebhookUrl.text.toString().trim()
            prefs.webhookUrl = url
            tvWebhookStatus.text = "Sending test..."
            DiscordWebhookClient.sendTest(url) { ok, detail ->
                uiHandler.post {
                    tvWebhookStatus.text = detail
                    Toast.makeText(this, if (ok) "Webhook delivered!" else detail, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun DriftPreferences.webhookSessionOrDefault(): Boolean = webhookNotifySession

    private fun simpleSeek(onChange: (Int) -> Unit): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        }
    }

    private fun toggleRun() {
        if (engine.isRunning) {
            engine.stop()
            return
        }
        if (!DriftTouchService.isEnabled(this)) {
            Toast.makeText(this, "Enable Drift Touch Engine in Accessibility first", Toast.LENGTH_LONG).show()
            return
        }
        if (!capture.isCapturing) {
            Toast.makeText(this, "Enable 60 FPS Screen Vision in Drift first", Toast.LENGTH_LONG).show()
            val i = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_REQUEST_VISION, true)
            }
            startActivity(i)
            return
        }
        readScreenSize()
        capture.checkOrientationResize()
        engine.start()
    }

    private fun renderTelemetry(frame: DriftTelemetry) {
        if (rootView == null) return
        tvPanelStateBadge.text = frame.state.name
        tvPanelCatches.text = frame.catches.toString()
        tvTelemetry.text = frame.summary

        if (engine.isRunning) {
            layoutCircle.setBackgroundResource(R.drawable.bg_circle_active)
            viewCircleDot.setBackgroundResource(R.drawable.bg_pill_solid)
            tvPanelStateBadge.setBackgroundResource(R.drawable.bg_pill_solid)
            tvPanelStateBadge.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_black))

            btnStartStop.text = "STOP"
            btnStartStop.setBackgroundResource(R.drawable.bg_btn_outline)
            btnStartStop.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_white))
        } else {
            layoutCircle.setBackgroundResource(R.drawable.bg_circle_idle)
            viewCircleDot.setBackgroundResource(R.drawable.bg_pill_muted)
            tvPanelStateBadge.setBackgroundResource(R.drawable.bg_pill_muted)
            tvPanelStateBadge.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_text_secondary))

            btnStartStop.text = "START"
            btnStartStop.setBackgroundResource(R.drawable.bg_btn_white)
            btnStartStop.setTextColor(ContextCompat.getColor(themedContext, R.color.mono_black))
        }
    }

    private fun showCalibrator() {
        if (calibratorView != null || !Settings.canDrawOverlays(this)) return
        if (engine.isRunning) engine.stop()
        setOverlayFocusable(false)
        rootView?.visibility = View.GONE

        val view = DriftCalibratorView(themedContext, prefs) {
            hideCalibrator()
            rootView?.visibility = View.VISIBLE
            Toast.makeText(this, "Calibration saved", Toast.LENGTH_SHORT).show()
        }
        calibratorView = view

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(view, params)
    }

    private fun hideCalibrator() {
        calibratorView?.let {
            try {
                wm.removeView(it)
            } catch (_: Throwable) {
            }
        }
        calibratorView = null
    }

    private fun attachCircleTouch(circle: View) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var downTime = 0L
        var dragged = false
        var longPressed = false

        val longPressRunnable = Runnable {
            if (!dragged) {
                longPressed = true
                toggleRun()
            }
        }

        circle.setOnTouchListener { _, ev ->
            val p = overlayParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = p.x
                    initY = p.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    downTime = SystemClock.uptimeMillis()
                    dragged = false
                    longPressed = false
                    uiHandler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        dragged = true
                        uiHandler.removeCallbacks(longPressRunnable)
                    }
                    p.x = initX + dx
                    p.y = initY + dy
                    rootView?.let { wm.updateViewLayout(it, p) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    uiHandler.removeCallbacks(longPressRunnable)
                    if (!dragged && !longPressed && (SystemClock.uptimeMillis() - downTime) < 550L) {
                        layoutCircle.visibility = View.GONE
                        layoutPanel.visibility = View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun attachHeaderDrag(header: View) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        header.setOnTouchListener { _, ev ->
            val p = overlayParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = p.x
                    initY = p.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = initX + (ev.rawX - touchX).toInt()
                    p.y = initY + (ev.rawY - touchY).toInt()
                    rootView?.let { wm.updateViewLayout(it, p) }
                    true
                }
                else -> false
            }
        }
    }
}
