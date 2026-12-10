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
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
import com.dorian.drift.data.RodProfile
import com.dorian.drift.ui.DriftCalibratorView
import com.dorian.drift.ui.ReelPreviewBarView
import com.dorian.drift.vision.VisionCaptureManager
import com.dorian.drift.webhook.DiscordWebhookClient
import kotlin.math.abs
import kotlin.math.roundToInt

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
    private lateinit var dm: DisplayManager
    private lateinit var themedContext: Context
    private lateinit var prefs: DriftPreferences
    private lateinit var capture: VisionCaptureManager
    private lateinit var engine: DriftEngine

    private val uiHandler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var calibratorView: DriftCalibratorView? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var focusable = false

    @Volatile private var screenW = 1920
    @Volatile private var screenH = 1080
    private var lastUiMs = 0L

    private lateinit var layoutCircle: View
    private lateinit var viewCircleDot: View
    private lateinit var layoutPanel: View
    private lateinit var scrollTabBody: ScrollView
    private lateinit var tvPanelStateBadge: TextView
    private lateinit var tvPanelCatches: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var reelPreviewBar: ReelPreviewBarView
    private lateinit var btnStartStop: TextView
    private lateinit var tvSlotValue: TextView

    // Rod UI handles
    private lateinit var tvQuickRodName: TextView
    private lateinit var tvQuickRodMeta: TextView
    private lateinit var tvSelectedRodLabel: TextView
    private lateinit var tvRodDropArrow: TextView
    private lateinit var layoutRodDropdownList: LinearLayout
    private lateinit var btnDeleteOrResetRod: TextView
    private lateinit var tvRodControl: TextView
    private lateinit var seekRodControl: SeekBar
    private lateinit var tvCastHold: TextView
    private lateinit var seekCastHold: SeekBar
    private lateinit var tvSideBarRatio: TextView
    private lateinit var seekSideBarRatio: SeekBar
    private lateinit var tvLeftMult: TextView
    private lateinit var seekLeftMult: SeekBar
    private lateinit var tvRightMult: TextView
    private lateinit var seekRightMult: SeekBar
    private lateinit var tvAnkleBreak: TextView
    private lateinit var seekAnkleBreak: SeekBar
    private lateinit var tvKp: TextView
    private lateinit var seekKp: SeekBar
    private lateinit var tvKd: TextView
    private lateinit var seekKd: SeekBar
    private lateinit var swAutoAdaptive: SwitchCompat
    private lateinit var swSkipShake: SwitchCompat
    private var syncingRodUi = false

    override fun onCreate() {
        super.onCreate()
        themedContext = ContextThemeWrapper(this, R.style.Theme_Drift)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        readScreenSize()

        prefs = DriftPreferences(this)
        capture = VisionCaptureManager(this)
        engine = DriftEngine(this, prefs) { frame ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastUiMs >= 40L || frame.state == DriftState.IDLE) {
                lastUiMs = now
                uiHandler.post { renderTelemetry(frame) }
            }
        }

        val dl = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    uiHandler.post { onScreenGeometryChanged() }
                }
            }
        }
        displayListener = dl
        dm.registerDisplayListener(dl, uiHandler)

        startForegroundNotif(withMediaProjection = false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenGeometryChanged()
    }

    private fun onScreenGeometryChanged() {
        readScreenSize()
        capture.checkOrientationResize()
        applyAdaptivePanelBounds()
        clampOverlayToScreen()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun readScreenSize() {
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val mode = display.mode
            val minDim = minOf(mode.physicalWidth, mode.physicalHeight).coerceAtLeast(320)
            val maxDim = maxOf(mode.physicalWidth, mode.physicalHeight).coerceAtLeast(320)
            val rot = display.rotation
            val landscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
            screenW = if (landscape) maxDim else minDim
            screenH = if (landscape) minDim else maxDim
        } else {
            val m = resources.displayMetrics
            screenW = m.widthPixels.coerceAtLeast(320)
            screenH = m.heightPixels.coerceAtLeast(320)
        }
    }

    private fun applyAdaptivePanelBounds() {
        if (rootView == null) return
        val w = screenW
        val h = screenH
        val targetPanelW = minOf(dp(304), (w * 0.86f).toInt()).coerceAtLeast(dp(250))
        val targetBodyH = (h * 0.48f).toInt().coerceIn(dp(138), dp(310))

        layoutPanel.layoutParams = layoutPanel.layoutParams.apply {
            width = targetPanelW
        }
        scrollTabBody.layoutParams = scrollTabBody.layoutParams.apply {
            height = targetBodyH
        }
        layoutPanel.requestLayout()
    }

    private fun clampOverlayToScreen() {
        val root = rootView ?: return
        val p = overlayParams ?: return
        val vw = root.width.coerceAtLeast(dp(48))
        val vh = root.height.coerceAtLeast(dp(48))
        val maxX = (screenW - vw - dp(6)).coerceAtLeast(0)
        val maxY = (screenH - vh - dp(6)).coerceAtLeast(0)
        val nx = p.x.coerceIn(dp(4), maxX)
        val ny = p.y.coerceIn(dp(4), maxY)
        if (nx != p.x || ny != p.y) {
            p.x = nx
            p.y = ny
            try {
                wm.updateViewLayout(root, p)
            } catch (_: Throwable) {
            }
        }
    }

    private fun collapseToCircle() {
        if (rootView == null) return
        setOverlayFocusable(false)
        layoutRodDropdownList.visibility = View.GONE
        tvRodDropArrow.text = "▾"
        layoutPanel.visibility = View.GONE
        layoutCircle.visibility = View.VISIBLE
        uiHandler.post { clampOverlayToScreen() }
    }

    private fun expandPanel() {
        if (rootView == null) return
        readScreenSize()
        applyAdaptivePanelBounds()
        layoutCircle.visibility = View.GONE
        layoutPanel.visibility = View.VISIBLE
        uiHandler.post { clampOverlayToScreen() }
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
        displayListener?.let {
            try {
                dm.unregisterDisplayListener(it)
            } catch (_: Throwable) {
            }
        }
        displayListener = null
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
            .setContentText(if (withMediaProjection) "60 FPS RGB Color Vision running" else "Floating circle ready")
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
        readScreenSize()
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
            x = dp(12)
            y = dp(48)
        }
        overlayParams = params
        bindViews(v)
        applyAdaptivePanelBounds()
        wm.addView(v, params)
    }

    private fun makeEditFocusable(et: EditText) {
        et.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                setOverlayFocusable(true)
                v.requestFocus()
            }
            false
        }
    }

    private fun bindViews(root: View) {
        layoutCircle = root.findViewById(R.id.layoutCircle)
        viewCircleDot = root.findViewById(R.id.viewCircleDot)
        layoutPanel = root.findViewById(R.id.layoutPanel)
        scrollTabBody = root.findViewById(R.id.scrollTabBody)
        tvPanelStateBadge = root.findViewById(R.id.tvPanelStateBadge)
        tvPanelCatches = root.findViewById(R.id.tvPanelCatches)
        tvTelemetry = root.findViewById(R.id.tvTelemetry)
        reelPreviewBar = root.findViewById(R.id.reelPreviewBar)
        btnStartStop = root.findViewById(R.id.btnStartStop)
        tvSlotValue = root.findViewById(R.id.tvSlotValue)

        tvQuickRodName = root.findViewById(R.id.tvQuickRodName)
        tvQuickRodMeta = root.findViewById(R.id.tvQuickRodMeta)
        tvSelectedRodLabel = root.findViewById(R.id.tvSelectedRodLabel)
        tvRodDropArrow = root.findViewById(R.id.tvRodDropArrow)
        layoutRodDropdownList = root.findViewById(R.id.layoutRodDropdownList)
        btnDeleteOrResetRod = root.findViewById(R.id.btnDeleteOrResetRod)
        tvRodControl = root.findViewById(R.id.tvRodControl)
        seekRodControl = root.findViewById(R.id.seekRodControl)
        tvCastHold = root.findViewById(R.id.tvCastHold)
        seekCastHold = root.findViewById(R.id.seekCastHold)
        tvSideBarRatio = root.findViewById(R.id.tvSideBarRatio)
        seekSideBarRatio = root.findViewById(R.id.seekSideBarRatio)
        tvLeftMult = root.findViewById(R.id.tvLeftMult)
        seekLeftMult = root.findViewById(R.id.seekLeftMult)
        tvRightMult = root.findViewById(R.id.tvRightMult)
        seekRightMult = root.findViewById(R.id.seekRightMult)
        tvAnkleBreak = root.findViewById(R.id.tvAnkleBreak)
        seekAnkleBreak = root.findViewById(R.id.seekAnkleBreak)
        tvKp = root.findViewById(R.id.tvKp)
        seekKp = root.findViewById(R.id.seekKp)
        tvKd = root.findViewById(R.id.tvKd)
        seekKd = root.findViewById(R.id.seekKd)
        swAutoAdaptive = root.findViewById(R.id.swAutoAdaptive)
        swSkipShake = root.findViewById(R.id.swSkipShake)

        layoutCircle.alpha = prefs.circleOpacity / 100f

        attachCircleTouch(layoutCircle)
        attachHeaderDrag(root.findViewById(R.id.layoutPanelHeader))

        root.findViewById<View>(R.id.btnMinimizeCircle).setOnClickListener { collapseToCircle() }

        // 4 Monochrome Tabs
        val tabBasics = root.findViewById<TextView>(R.id.tabBasics)
        val tabRods = root.findViewById<TextView>(R.id.tabRods)
        val tabVision = root.findViewById<TextView>(R.id.tabVision)
        val tabWebhook = root.findViewById<TextView>(R.id.tabWebhook)
        val panelBasics = root.findViewById<View>(R.id.panelBasics)
        val panelRods = root.findViewById<View>(R.id.panelRods)
        val panelVision = root.findViewById<View>(R.id.panelVision)
        val panelWebhook = root.findViewById<View>(R.id.panelWebhook)

        fun selectTab(idx: Int) {
            setOverlayFocusable(false)
            layoutRodDropdownList.visibility = View.GONE
            tvRodDropArrow.text = "▾"
            val tabs = listOf(tabBasics, tabRods, tabVision, tabWebhook)
            val panels = listOf(panelBasics, panelRods, panelVision, panelWebhook)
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
            scrollTabBody.scrollTo(0, 0)
        }
        tabBasics.setOnClickListener { selectTab(0) }
        tabRods.setOnClickListener { selectTab(1) }
        tabVision.setOnClickListener { selectTab(2) }
        tabWebhook.setOnClickListener { selectTab(3) }

        // ==================== TAB 1: BASICS ====================
        root.findViewById<View>(R.id.btnQuickRodPrev).setOnClickListener { cycleRod(-1) }
        root.findViewById<View>(R.id.btnQuickRodNext).setOnClickListener { cycleRod(1) }
        root.findViewById<View>(R.id.btnQuickRodJump).setOnClickListener { selectTab(1) }

        tvSlotValue.text = prefs.hotbarSlot.toString()
        root.findViewById<View>(R.id.btnSlotDec).setOnClickListener {
            prefs.hotbarSlot = (prefs.hotbarSlot - 1).coerceIn(1, 9)
            tvSlotValue.text = prefs.hotbarSlot.toString()
        }
        root.findViewById<View>(R.id.btnSlotInc).setOnClickListener {
            prefs.hotbarSlot = (prefs.hotbarSlot + 1).coerceIn(1, 9)
            tvSlotValue.text = prefs.hotbarSlot.toString()
        }
        root.findViewById<View>(R.id.btnOpenCalibrator).setOnClickListener { showCalibrator() }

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

        // ==================== TAB 2: RODS ====================
        root.findViewById<View>(R.id.btnToggleRodList).setOnClickListener {
            setOverlayFocusable(false)
            val show = layoutRodDropdownList.visibility != View.VISIBLE
            if (show) rebuildRodDropdownList()
            layoutRodDropdownList.visibility = if (show) View.VISIBLE else View.GONE
            tvRodDropArrow.text = if (show) "▴" else "▾"
        }

        val etCustomRodName = root.findViewById<EditText>(R.id.etCustomRodName)
        makeEditFocusable(etCustomRodName)

        root.findViewById<View>(R.id.btnAddCustomRod).setOnClickListener {
            setOverlayFocusable(false)
            val name = etCustomRodName.text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(this, "Enter a custom rod name first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val created = prefs.addCustomRod(name)
            etCustomRodName.setText("")
            syncRodControls(created)
            layoutRodDropdownList.visibility = View.GONE
            tvRodDropArrow.text = "▾"
            Toast.makeText(this, "Added custom rod: ${created.name}", Toast.LENGTH_SHORT).show()
        }

        btnDeleteOrResetRod.setOnClickListener {
            val active = prefs.getActiveRod()
            if (active.isCustom) {
                prefs.deleteCustomRod(active.id)
                syncRodControls(prefs.getActiveRod())
                Toast.makeText(this, "Deleted custom rod: ${active.name}", Toast.LENGTH_SHORT).show()
            } else {
                val reset = prefs.resetActiveRodPreset()
                if (reset != null) {
                    syncRodControls(reset)
                    Toast.makeText(this, "Reset ${reset.name} to defaults", Toast.LENGTH_SHORT).show()
                }
            }
        }

        seekRodControl.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val ctrl = (-0.15f + p * 0.01f).coerceIn(-0.15f, 0.35f)
            updateRodLabels(prefs.updateActiveRod { it.copy(control = ctrl) })
        })

        seekCastHold.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            updateRodLabels(prefs.updateActiveRod { it.copy(castHoldMs = 200 + p) })
        })

        seekSideBarRatio.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val ratio = (0.30f + p * 0.01f).coerceIn(0.30f, 0.90f)
            updateRodLabels(prefs.updateActiveRod { it.copy(sideBarRatio = ratio) })
        })

        seekLeftMult.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val mult = (0.50f + p * 0.01f).coerceIn(0.50f, 1.80f)
            updateRodLabels(prefs.updateActiveRod { it.copy(leftMult = mult) })
        })

        seekRightMult.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val mult = (0.50f + p * 0.01f).coerceIn(0.50f, 1.80f)
            updateRodLabels(prefs.updateActiveRod { it.copy(rightMult = mult) })
        })

        seekAnkleBreak.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val ab = (p * 0.01f).coerceIn(0.0f, 1.20f)
            updateRodLabels(prefs.updateActiveRod { it.copy(ankleBreak = ab) })
        })

        seekKp.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val v = (0.50f + p * 0.01f).coerceIn(0.50f, 3.00f)
            updateRodLabels(prefs.updateActiveRod { it.copy(kp = v) })
        })

        seekKd.setOnSeekBarChangeListener(simpleSeek { p ->
            if (syncingRodUi) return@simpleSeek
            val v = (p * 0.01f).coerceIn(0.0f, 1.00f)
            updateRodLabels(prefs.updateActiveRod { it.copy(kd = v) })
        })

        swAutoAdaptive.setOnCheckedChangeListener { _, checked ->
            if (syncingRodUi) return@setOnCheckedChangeListener
            updateRodLabels(prefs.updateActiveRod { it.copy(autoAdaptive = checked) })
        }

        swSkipShake.setOnCheckedChangeListener { _, checked ->
            if (syncingRodUi) return@setOnCheckedChangeListener
            updateRodLabels(prefs.updateActiveRod { it.copy(skipShake = checked) })
        }

        syncRodControls(prefs.getActiveRod())

        // ==================== TAB 3: VISION ====================
        val viewFishSwatch = root.findViewById<View>(R.id.viewFishSwatch)
        val etFishColorHex = root.findViewById<EditText>(R.id.etFishColorHex)
        val tvFishTol = root.findViewById<TextView>(R.id.tvFishTol)
        val seekFishTol = root.findViewById<SeekBar>(R.id.seekFishTol)
        val tvWhiteTol = root.findViewById<TextView>(R.id.tvWhiteTol)
        val seekWhiteTol = root.findViewById<SeekBar>(R.id.seekWhiteTol)
        val tvArrowTol = root.findViewById<TextView>(R.id.tvArrowTol)
        val seekArrowTol = root.findViewById<SeekBar>(R.id.seekArrowTol)
        val tvOpacity = root.findViewById<TextView>(R.id.tvOpacity)
        val seekOpacity = root.findViewById<SeekBar>(R.id.seekOpacity)
        val swAutoCollapse = root.findViewById<SwitchCompat>(R.id.swAutoCollapse)
        val swAutoDetectUi = root.findViewById<SwitchCompat>(R.id.swAutoDetectUi)

        makeEditFocusable(etFishColorHex)

        fun syncVisionControls() {
            val rgb = prefs.fishColorRgb
            etFishColorHex.setText(String.format("#%06X", rgb and 0xFFFFFF))
            viewFishSwatch.setBackgroundColor(0xFF000000.toInt() or (rgb and 0xFFFFFF))

            tvFishTol.text = "Fish RGB Tolerance: ${prefs.fishColorTolerance}"
            seekFishTol.progress = (prefs.fishColorTolerance - 4).coerceIn(0, 44)

            tvWhiteTol.text = "White Bar Tolerance (#FFF): ${prefs.whiteBarTolerance}"
            seekWhiteTol.progress = (prefs.whiteBarTolerance - 8).coerceIn(0, 62)

            tvArrowTol.text = "Arrow Tolerance (#848587): ${prefs.arrowColorTolerance}"
            seekArrowTol.progress = (prefs.arrowColorTolerance - 4).coerceIn(0, 44)

            tvOpacity.text = "Circle Opacity: ${prefs.circleOpacity}%"
            seekOpacity.progress = (prefs.circleOpacity - 40).coerceIn(0, 60)
            layoutCircle.alpha = prefs.circleOpacity / 100f

            swAutoCollapse.isChecked = prefs.autoCollapseOnStart
            swAutoDetectUi.isChecked = prefs.autoDetectUi
        }
        syncVisionControls()

        root.findViewById<View>(R.id.btnApplyFishHex).setOnClickListener {
            setOverlayFocusable(false)
            val raw = etFishColorHex.text.toString().trim().removePrefix("#")
            val parsed = raw.toIntOrNull(16)
            if (raw.length == 6 && parsed != null) {
                prefs.fishColorRgb = parsed and 0xFFFFFF
                syncVisionControls()
                Toast.makeText(this, "Fish color set to #${raw.uppercase()}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Use 6-digit hex (e.g. #434B5B)", Toast.LENGTH_SHORT).show()
            }
        }

        seekFishTol.setOnSeekBarChangeListener(simpleSeek { p ->
            val tol = 4 + p
            prefs.fishColorTolerance = tol
            tvFishTol.text = "Fish RGB Tolerance: $tol"
        })

        seekWhiteTol.setOnSeekBarChangeListener(simpleSeek { p ->
            val tol = 8 + p
            prefs.whiteBarTolerance = tol
            tvWhiteTol.text = "White Bar Tolerance (#FFF): $tol"
        })

        seekArrowTol.setOnSeekBarChangeListener(simpleSeek { p ->
            val tol = 4 + p
            prefs.arrowColorTolerance = tol
            tvArrowTol.text = "Arrow Tolerance (#848587): $tol"
        })

        seekOpacity.setOnSeekBarChangeListener(simpleSeek { p ->
            val pct = 40 + p
            prefs.circleOpacity = pct
            tvOpacity.text = "Circle Opacity: $pct%"
            layoutCircle.alpha = pct / 100f
        })

        swAutoCollapse.setOnCheckedChangeListener { _, c -> prefs.autoCollapseOnStart = c }
        swAutoDetectUi.setOnCheckedChangeListener { _, c -> prefs.autoDetectUi = c }

        root.findViewById<View>(R.id.btnResetColors).setOnClickListener {
            prefs.resetColorSettings()
            syncVisionControls()
            Toast.makeText(this, "Fisch RGB colors reset (#434B5B)", Toast.LENGTH_SHORT).show()
        }

        root.findViewById<View>(R.id.btnResetCalib).setOnClickListener {
            prefs.resetCalibration()
            Toast.makeText(this, "Calibration reset", Toast.LENGTH_SHORT).show()
        }

        // ==================== TAB 4: WEBHOOK ====================
        val swWebhookEnabled = root.findViewById<SwitchCompat>(R.id.swWebhookEnabled)
        val etWebhookUrl = root.findViewById<EditText>(R.id.etOverlayWebhookUrl)
        val swWebhookSession = root.findViewById<SwitchCompat>(R.id.swWebhookSession)
        val tvMilestoneVal = root.findViewById<TextView>(R.id.tvMilestoneVal)
        val tvWebhookStatus = root.findViewById<TextView>(R.id.tvOverlayWebhookStatus)

        swWebhookEnabled.isChecked = prefs.webhookEnabled
        etWebhookUrl.setText(prefs.webhookUrl)
        swWebhookSession.isChecked = prefs.webhookNotifySession
        tvMilestoneVal.text = prefs.webhookCatchInterval.toString()

        swWebhookEnabled.setOnCheckedChangeListener { _, c -> prefs.webhookEnabled = c }
        swWebhookSession.setOnCheckedChangeListener { _, c -> prefs.webhookNotifySession = c }
        makeEditFocusable(etWebhookUrl)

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

    private fun cycleRod(delta: Int) {
        val list = prefs.getRods()
        if (list.isEmpty()) return
        val nextIdx = (prefs.getActiveRodIndex() + delta + list.size) % list.size
        val chosen = list[nextIdx]
        prefs.selectedRodId = chosen.id
        syncRodControls(chosen)
    }

    private fun rebuildRodDropdownList() {
        layoutRodDropdownList.removeAllViews()
        val activeId = prefs.selectedRodId
        for (rod in prefs.getRods()) {
            val selected = (rod.id == activeId)
            val row = TextView(themedContext).apply {
                val suffix = if (rod.isCustom) " [Custom]" else String.format(" (%+.2f)", rod.control)
                text = "${rod.name}$suffix"
                textSize = 11f
                setPadding(dp(10), dp(7), dp(10), dp(7))
                if (selected) {
                    setBackgroundResource(R.drawable.bg_btn_white)
                    setTextColor(Color.BLACK)
                } else {
                    background = null
                    setTextColor(ContextCompat.getColor(themedContext, R.color.mono_text_primary))
                }
                setOnClickListener {
                    prefs.selectedRodId = rod.id
                    syncRodControls(rod)
                    layoutRodDropdownList.visibility = View.GONE
                    tvRodDropArrow.text = "▾"
                }
            }
            layoutRodDropdownList.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun syncRodControls(rod: RodProfile) {
        syncingRodUi = true
        updateRodLabels(rod)
        seekRodControl.progress = ((rod.control + 0.15f) * 100f).roundToInt().coerceIn(0, 50)
        seekCastHold.progress = (rod.castHoldMs - 200).coerceIn(0, 1800)
        seekSideBarRatio.progress = ((rod.sideBarRatio - 0.30f) * 100f).roundToInt().coerceIn(0, 60)
        seekLeftMult.progress = ((rod.leftMult - 0.50f) * 100f).roundToInt().coerceIn(0, 130)
        seekRightMult.progress = ((rod.rightMult - 0.50f) * 100f).roundToInt().coerceIn(0, 130)
        seekAnkleBreak.progress = (rod.ankleBreak * 100f).roundToInt().coerceIn(0, 120)
        seekKp.progress = ((rod.kp - 0.50f) * 100f).roundToInt().coerceIn(0, 250)
        seekKd.progress = (rod.kd * 100f).roundToInt().coerceIn(0, 100)
        swAutoAdaptive.isChecked = rod.autoAdaptive
        swSkipShake.isChecked = rod.skipShake
        syncingRodUi = false
    }

    private fun updateRodLabels(rod: RodProfile) {
        tvQuickRodName.text = rod.name
        val skipTag = if (rod.skipShake) " • INSTANT" else ""
        tvQuickRodMeta.text = String.format("CTRL %+.2f • EDGE %.2f%s", rod.control, rod.sideBarRatio, skipTag)
        tvSelectedRodLabel.text = if (rod.isCustom) "${rod.name} [Custom]" else rod.name
        btnDeleteOrResetRod.text = if (rod.isCustom) "Delete" else "Reset"

        tvRodControl.text = String.format("Control: %+.2f (Bar ~%.0f%%)", rod.control, rod.estimatedBarWidth() * 100f)
        tvCastHold.text = "Cast Hold: ${rod.castHoldMs} ms"
        tvSideBarRatio.text = String.format("Bar L/R Edge Ratio: %.2f", rod.sideBarRatio)
        tvLeftMult.text = String.format("Bar Left Mult: %.2f", rod.leftMult)
        tvRightMult.text = String.format("Bar Right Mult: %.2f", rod.rightMult)
        tvAnkleBreak.text = String.format("Ankle-Break Brake: %.2f", rod.ankleBreak)
        tvKp.text = String.format("Sensitivity (Kp): %.2f", rod.kp)
        tvKd.text = String.format("Brake / Damping (Kd): %.2f", rod.kd)
    }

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
        if (prefs.autoCollapseOnStart) {
            collapseToCircle()
        }
        engine.start()
    }

    private fun renderTelemetry(frame: DriftTelemetry) {
        if (rootView == null) return
        tvPanelStateBadge.text = frame.state.name
        tvPanelCatches.text = frame.catches.toString()
        tvTelemetry.text = frame.summary
        reelPreviewBar.update(frame.reelFrame, frame.reelDecision)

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
                    readScreenSize()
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
                    val maxX = (screenW - circle.width.coerceAtLeast(dp(48)) - dp(4)).coerceAtLeast(0)
                    val maxY = (screenH - circle.height.coerceAtLeast(dp(48)) - dp(4)).coerceAtLeast(0)
                    p.x = (initX + dx).coerceIn(dp(4), maxX)
                    p.y = (initY + dy).coerceIn(dp(4), maxY)
                    rootView?.let { wm.updateViewLayout(it, p) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    uiHandler.removeCallbacks(longPressRunnable)
                    if (!dragged && !longPressed && (SystemClock.uptimeMillis() - downTime) < 550L) {
                        expandPanel()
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
                    readScreenSize()
                    initX = p.x
                    initY = p.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val root = rootView ?: return@setOnTouchListener true
                    val maxX = (screenW - root.width.coerceAtLeast(dp(200)) - dp(4)).coerceAtLeast(0)
                    val maxY = (screenH - root.height.coerceAtLeast(dp(200)) - dp(4)).coerceAtLeast(0)
                    p.x = (initX + (ev.rawX - touchX).toInt()).coerceIn(dp(4), maxX)
                    p.y = (initY + (ev.rawY - touchY).toInt()).coerceIn(dp(4), maxY)
                    wm.updateViewLayout(root, p)
                    true
                }
                else -> false
            }
        }
    }
}
