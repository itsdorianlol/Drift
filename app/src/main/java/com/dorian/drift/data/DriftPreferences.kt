package com.dorian.drift.data

import android.content.Context
import android.content.SharedPreferences

data class NormRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun clamped(): NormRect {
        val l = left.coerceIn(0f, 0.96f)
        val t = top.coerceIn(0f, 0.96f)
        val r = right.coerceIn(l + 0.04f, 1f)
        val b = bottom.coerceIn(t + 0.03f, 1f)
        return NormRect(l, t, r, b)
    }
}

class DriftPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("drift_prefs_v1", Context.MODE_PRIVATE)

    // Basics
    var hotbarSlot: Int
        get() = prefs.getInt("hotbar_slot", 1).coerceIn(1, 9)
        set(v) = prefs.edit().putInt("hotbar_slot", v.coerceIn(1, 9)).apply()

    var autoEquip: Boolean
        get() = prefs.getBoolean("auto_equip", true)
        set(v) = prefs.edit().putBoolean("auto_equip", v).apply()

    var autoCast: Boolean
        get() = prefs.getBoolean("auto_cast", true)
        set(v) = prefs.edit().putBoolean("auto_cast", v).apply()

    var autoShake: Boolean
        get() = prefs.getBoolean("auto_shake", true)
        set(v) = prefs.edit().putBoolean("auto_shake", v).apply()

    var autoReel: Boolean
        get() = prefs.getBoolean("auto_reel", true)
        set(v) = prefs.edit().putBoolean("auto_reel", v).apply()

    // Settings
    var castHoldMs: Int
        get() = prefs.getInt("cast_hold_ms", 900).coerceIn(200, 2000)
        set(v) = prefs.edit().putInt("cast_hold_ms", v.coerceIn(200, 2000)).apply()

    var kp: Float
        get() = prefs.getFloat("pd_kp", 1.65f).coerceIn(0.5f, 3.0f)
        set(v) = prefs.edit().putFloat("pd_kp", v.coerceIn(0.5f, 3.0f)).apply()

    var kd: Float
        get() = prefs.getFloat("pd_kd", 0.24f).coerceIn(0.0f, 1.0f)
        set(v) = prefs.edit().putFloat("pd_kd", v.coerceIn(0.0f, 1.0f)).apply()

    var skipShake: Boolean
        get() = prefs.getBoolean("skip_shake", false)
        set(v) = prefs.edit().putBoolean("skip_shake", v).apply()

    var autoDetectUi: Boolean
        get() = prefs.getBoolean("auto_detect_ui", true)
        set(v) = prefs.edit().putBoolean("auto_detect_ui", v).apply()

    var circleOpacity: Int
        get() = prefs.getInt("circle_opacity", 92).coerceIn(40, 100)
        set(v) = prefs.edit().putInt("circle_opacity", v.coerceIn(40, 100)).apply()

    // Webhook
    var webhookEnabled: Boolean
        get() = prefs.getBoolean("webhook_enabled", false)
        set(v) = prefs.edit().putBoolean("webhook_enabled", v).apply()

    var webhookUrl: String
        get() = prefs.getString("webhook_url", "") ?: ""
        set(v) = prefs.edit().putString("webhook_url", v.trim()).apply()

    var webhookNotifySession: Boolean
        get() = prefs.getBoolean("webhook_session", true)
        set(v) = prefs.edit().putBoolean("webhook_session", v).apply()

    var webhookCatchInterval: Int
        get() = prefs.getInt("webhook_catch_interval", 5).coerceIn(1, 100)
        set(v) = prefs.edit().putInt("webhook_catch_interval", v.coerceIn(1, 100)).apply()

    // Calibration coordinates (landscape defaults)
    var hotbarFirstX: Float
        get() = prefs.getFloat("hotbar_first_x", 0.225f).coerceIn(0.05f, 0.85f)
        set(v) = prefs.edit().putFloat("hotbar_first_x", v.coerceIn(0.05f, 0.85f)).apply()

    var hotbarSpacing: Float
        get() = prefs.getFloat("hotbar_spacing", 0.068f).coerceIn(0.035f, 0.14f)
        set(v) = prefs.edit().putFloat("hotbar_spacing", v.coerceIn(0.035f, 0.14f)).apply()

    var hotbarY: Float
        get() = prefs.getFloat("hotbar_y", 0.91f).coerceIn(0.70f, 0.98f)
        set(v) = prefs.edit().putFloat("hotbar_y", v.coerceIn(0.70f, 0.98f)).apply()

    var castTapX: Float
        get() = prefs.getFloat("cast_tap_x", 0.50f).coerceIn(0.08f, 0.92f)
        set(v) = prefs.edit().putFloat("cast_tap_x", v.coerceIn(0.08f, 0.92f)).apply()

    var castTapY: Float
        get() = prefs.getFloat("cast_tap_y", 0.44f).coerceIn(0.10f, 0.85f)
        set(v) = prefs.edit().putFloat("cast_tap_y", v.coerceIn(0.10f, 0.85f)).apply()

    var shakeRoi: NormRect
        get() = NormRect(
            prefs.getFloat("shake_l", 0.08f),
            prefs.getFloat("shake_t", 0.12f),
            prefs.getFloat("shake_r", 0.92f),
            prefs.getFloat("shake_b", 0.82f)
        ).clamped()
        set(v) {
            val c = v.clamped()
            prefs.edit()
                .putFloat("shake_l", c.left)
                .putFloat("shake_t", c.top)
                .putFloat("shake_r", c.right)
                .putFloat("shake_b", c.bottom)
                .apply()
        }

    var reelRoi: NormRect
        get() = NormRect(
            prefs.getFloat("reel_l", 0.16f),
            prefs.getFloat("reel_t", 0.70f),
            prefs.getFloat("reel_r", 0.84f),
            prefs.getFloat("reel_b", 0.92f)
        ).clamped()
        set(v) {
            val c = v.clamped()
            prefs.edit()
                .putFloat("reel_l", c.left)
                .putFloat("reel_t", c.top)
                .putFloat("reel_r", c.right)
                .putFloat("reel_b", c.bottom)
                .apply()
        }

    fun getHotbarSlotPoint(slot: Int): Pair<Float, Float> {
        val idx = slot.coerceIn(1, 9) - 1
        return Pair((hotbarFirstX + idx * hotbarSpacing).coerceIn(0.04f, 0.96f), hotbarY)
    }

    fun resetCalibration() {
        prefs.edit()
            .remove("hotbar_first_x").remove("hotbar_spacing").remove("hotbar_y")
            .remove("cast_tap_x").remove("cast_tap_y")
            .remove("shake_l").remove("shake_t").remove("shake_r").remove("shake_b")
            .remove("reel_l").remove("reel_t").remove("reel_r").remove("reel_b")
            .apply()
    }
}
