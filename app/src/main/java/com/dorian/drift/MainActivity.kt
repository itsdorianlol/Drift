package com.dorian.drift

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.dorian.drift.data.DriftPreferences
import com.dorian.drift.service.DriftOverlayService
import com.dorian.drift.service.DriftTouchService
import com.dorian.drift.webhook.DiscordWebhookClient

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REQUEST_VISION = "extra_request_vision"
    }

    private lateinit var prefs: DriftPreferences
    private lateinit var tvOverlayBadge: TextView
    private lateinit var tvVisionBadge: TextView
    private lateinit var tvTouchBadge: TextView
    private lateinit var swMainWebhook: SwitchCompat
    private lateinit var etMainWebhookUrl: EditText
    private lateinit var tvMainWebhookStatus: TextView

    private var launchAfterVision = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, DriftOverlayService::class.java).apply {
                action = DriftOverlayService.ACTION_SET_PROJECTION
                putExtra(DriftOverlayService.EXTRA_PROJ_CODE, result.resultCode)
                putExtra(DriftOverlayService.EXTRA_PROJ_DATA, result.data)
                putExtra(DriftOverlayService.EXTRA_SHOW_CIRCLE, launchAfterVision)
            }
            launchAfterVision = false
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "60 FPS Vision Active", Toast.LENGTH_SHORT).show()
            tvVisionBadge.postDelayed({ refreshStatus() }, 300L)
        } else {
            launchAfterVision = false
            Toast.makeText(this, "Screen capture permission cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = DriftPreferences(this)
        tvOverlayBadge = findViewById(R.id.tvOverlayBadge)
        tvVisionBadge = findViewById(R.id.tvVisionBadge)
        tvTouchBadge = findViewById(R.id.tvTouchBadge)
        swMainWebhook = findViewById(R.id.swMainWebhook)
        etMainWebhookUrl = findViewById(R.id.etMainWebhookUrl)
        tvMainWebhookStatus = findViewById(R.id.tvMainWebhookStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        findViewById<View>(R.id.btnGrantOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Overlay already granted", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnGrantVision).setOnClickListener {
            requestVision(showCircleAfter = false)
        }

        findViewById<View>(R.id.btnGrantTouch).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        swMainWebhook.isChecked = prefs.webhookEnabled
        etMainWebhookUrl.setText(prefs.webhookUrl)
        swMainWebhook.setOnCheckedChangeListener { _, checked ->
            prefs.webhookEnabled = checked
        }

        findViewById<View>(R.id.btnMainSaveWebhook).setOnClickListener {
            val url = etMainWebhookUrl.text.toString().trim()
            prefs.webhookUrl = url
            tvMainWebhookStatus.text = if (DiscordWebhookClient.isValidDiscordUrl(url)) "Saved" else "Invalid URL"
            Toast.makeText(this, "Webhook URL saved", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnMainTestWebhook).setOnClickListener {
            val url = etMainWebhookUrl.text.toString().trim()
            prefs.webhookUrl = url
            tvMainWebhookStatus.text = "Sending test..."
            DiscordWebhookClient.sendTest(url) { ok, detail ->
                runOnUiThread {
                    tvMainWebhookStatus.text = detail
                    Toast.makeText(this, if (ok) "Webhook test sent!" else detail, Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<View>(R.id.btnLaunchCircle).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant Floating Circle Overlay first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            requestBatteryExemption()
            if (!DriftOverlayService.isVisionRunning) {
                requestVision(showCircleAfter = true)
            } else {
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, DriftOverlayService::class.java).apply {
                        action = DriftOverlayService.ACTION_START_CIRCLE
                    }
                )
                Toast.makeText(this, "Drift Circle Launched", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnOpenSimulator).setOnClickListener {
            startActivity(Intent(this, com.dorian.drift.ui.ReelSimulatorActivity::class.java))
        }

        findViewById<View>(R.id.btnStopCircle).setOnClickListener {
            try {
                startService(Intent(this, DriftOverlayService::class.java).apply {
                    action = DriftOverlayService.ACTION_STOP
                })
                tvVisionBadge.postDelayed({ refreshStatus() }, 250L)
            } catch (_: Throwable) {
            }
        }

        if (intent?.getBooleanExtra(EXTRA_REQUEST_VISION, false) == true) {
            requestVision(showCircleAfter = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_REQUEST_VISION, false)) {
            requestVision(showCircleAfter = true)
        }
    }

    override fun onResume() {
        super.onResume()
        swMainWebhook.isChecked = prefs.webhookEnabled
        etMainWebhookUrl.setText(prefs.webhookUrl)
        refreshStatus()
    }

    private fun requestVision(showCircleAfter: Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant Floating Circle Overlay first", Toast.LENGTH_SHORT).show()
            return
        }
        launchAfterVision = showCircleAfter
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun requestBatteryExemption() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        } catch (_: Throwable) {
        }
    }

    private fun setMonoBadge(tv: TextView, label: String, active: Boolean) {
        tv.text = label
        if (active) {
            tv.setBackgroundResource(R.drawable.bg_pill_solid)
            tv.setTextColor(ContextCompat.getColor(this, R.color.mono_black))
        } else {
            tv.setBackgroundResource(R.drawable.bg_pill_muted)
            tv.setTextColor(ContextCompat.getColor(this, R.color.mono_text_secondary))
        }
    }

    private fun refreshStatus() {
        setMonoBadge(tvOverlayBadge, if (Settings.canDrawOverlays(this)) "READY" else "NEEDED", Settings.canDrawOverlays(this))
        val fps = DriftOverlayService.liveFps
        val visLabel = if (DriftOverlayService.isVisionRunning) {
            if (fps > 0) "ACTIVE (${fps} FPS)" else "ACTIVE"
        } else {
            "OFF"
        }
        setMonoBadge(tvVisionBadge, visLabel, DriftOverlayService.isVisionRunning)
        val touchOk = DriftTouchService.isEnabled(this)
        setMonoBadge(tvTouchBadge, if (touchOk) "READY" else "OFF", touchOk)
    }
}
