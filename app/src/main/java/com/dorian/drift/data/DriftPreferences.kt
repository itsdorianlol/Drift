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
    companion object {
        const val DEFAULT_FISH_COLOR = 0x434B5B
        const val DEFAULT_FISH_TOLERANCE = 18
        const val DEFAULT_WHITE_BAR_TOLERANCE = 32
        const val DEFAULT_ARROW_TOLERANCE = 18
    }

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

    // Rods (presets + custom)
    private var cachedRods: MutableList<RodProfile>? = null

    fun getRods(): List<RodProfile> {
        val cur = cachedRods
        if (cur != null) return cur.toList()
        val loaded = RodProfile.deserializeList(prefs.getString("rods_json", null)).toMutableList()
        // Merge in any newly added default presets without losing user edits or custom rods
        val existingIds = loaded.map { it.id }.toHashSet()
        for (preset in RodProfile.defaultPresets()) {
            if (!existingIds.contains(preset.id)) {
                loaded.add(preset)
            }
        }
        cachedRods = loaded
        return loaded.toList()
    }

    private fun saveRods(list: List<RodProfile>) {
        cachedRods = list.toMutableList()
        prefs.edit().putString("rods_json", RodProfile.serializeList(list)).apply()
    }

    var selectedRodId: String
        get() = prefs.getString("selected_rod_id", "auto_adaptive") ?: "auto_adaptive"
        set(v) = prefs.edit().putString("selected_rod_id", v).apply()

    fun getActiveRod(): RodProfile {
        val list = getRods()
        return list.firstOrNull { it.id == selectedRodId } ?: list.first()
    }

    fun getActiveRodIndex(): Int {
        val list = getRods()
        val idx = list.indexOfFirst { it.id == selectedRodId }
        return if (idx >= 0) idx else 0
    }

    fun updateActiveRod(transform: (RodProfile) -> RodProfile): RodProfile {
        val list = getRods().toMutableList()
        val idx = list.indexOfFirst { it.id == selectedRodId }.let { if (it >= 0) it else 0 }
        val updated = transform(list[idx])
        list[idx] = updated
        saveRods(list)
        return updated
    }

    fun addCustomRod(name: String, base: RodProfile = getActiveRod()): RodProfile {
        val cleanName = name.trim().ifEmpty { "Custom Rod" }
        val id = "custom_${System.currentTimeMillis()}"
        val custom = base.copy(
            id = id,
            name = cleanName,
            isCustom = true
        )
        val list = getRods().toMutableList()
        list.add(custom)
        saveRods(list)
        selectedRodId = id
        return custom
    }

    fun deleteCustomRod(id: String): Boolean {
        val list = getRods().toMutableList()
        val target = list.firstOrNull { it.id == id } ?: return false
        if (!target.isCustom) return false
        list.remove(target)
        saveRods(list)
        if (selectedRodId == id) {
            selectedRodId = list.firstOrNull()?.id ?: "auto_adaptive"
        }
        return true
    }

    fun resetActiveRodPreset(): RodProfile? {
        val cur = getActiveRod()
        val def = RodProfile.defaultPresets().firstOrNull { it.id == cur.id } ?: return null
        return updateActiveRod { def }
    }

    // Color & Pixel Detection Settings
    var fishColorRgb: Int
        get() = prefs.getInt("fish_color_rgb", DEFAULT_FISH_COLOR) and 0xFFFFFF
        set(v) = prefs.edit().putInt("fish_color_rgb", v and 0xFFFFFF).apply()

    var fishColorTolerance: Int
        get() = prefs.getInt("fish_color_tol", DEFAULT_FISH_TOLERANCE).coerceIn(4, 48)
        set(v) = prefs.edit().putInt("fish_color_tol", v.coerceIn(4, 48)).apply()

    var whiteBarTolerance: Int
        get() = prefs.getInt("white_bar_tol", DEFAULT_WHITE_BAR_TOLERANCE).coerceIn(8, 70)
        set(v) = prefs.edit().putInt("white_bar_tol", v.coerceIn(8, 70)).apply()

    var arrowColorTolerance: Int
        get() = prefs.getInt("arrow_color_tol", DEFAULT_ARROW_TOLERANCE).coerceIn(4, 48)
        set(v) = prefs.edit().putInt("arrow_color_tol", v.coerceIn(4, 48)).apply()

    fun resetColorSettings() {
        prefs.edit()
            .remove("fish_color_rgb")
            .remove("fish_color_tol")
            .remove("white_bar_tol")
            .remove("arrow_color_tol")
            .apply()
    }

    // General Settings
    var autoDetectUi: Boolean
        get() = prefs.getBoolean("auto_detect_ui", true)
        set(v) = prefs.edit().putBoolean("auto_detect_ui", v).apply()

    var autoCollapseOnStart: Boolean
        get() = prefs.getBoolean("auto_collapse_on_start", true)
        set(v) = prefs.edit().putBoolean("auto_collapse_on_start", v).apply()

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
            prefs.getFloat("reel_l", 0.20f),
            prefs.getFloat("reel_t", 0.72f),
            prefs.getFloat("reel_r", 0.80f),
            prefs.getFloat("reel_b", 0.90f)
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
