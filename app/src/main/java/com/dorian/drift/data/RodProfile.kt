package com.dorian.drift.data

import org.json.JSONArray
import org.json.JSONObject

data class RodProfile(
    val id: String,
    val name: String,
    val control: Float = 0.05f,
    val castHoldMs: Int = 900,
    val kp: Float = 1.65f,
    val kd: Float = 0.24f,
    val sideBarRatio: Float = 0.70f,
    val leftMult: Float = 1.00f,
    val rightMult: Float = 1.00f,
    val ankleBreak: Float = 0.45f,
    val skipShake: Boolean = false,
    val autoAdaptive: Boolean = true,
    val isCustom: Boolean = false
) {
    /**
     * Official Roblox Fisch catch bar width fraction derived from the rod's Control stat:
     * base 0.30 (30% of track) + control stat.
     */
    fun estimatedBarWidth(): Float = (0.30f + control).coerceIn(0.10f, 0.75f)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("control", control.toDouble())
        put("castHoldMs", castHoldMs)
        put("kp", kp.toDouble())
        put("kd", kd.toDouble())
        put("sideBarRatio", sideBarRatio.toDouble())
        put("leftMult", leftMult.toDouble())
        put("rightMult", rightMult.toDouble())
        put("ankleBreak", ankleBreak.toDouble())
        put("skipShake", skipShake)
        put("autoAdaptive", autoAdaptive)
        put("isCustom", isCustom)
    }

    companion object {
        fun fromJson(o: JSONObject): RodProfile = RodProfile(
            id = o.optString("id", "custom_${System.currentTimeMillis()}"),
            name = o.optString("name", "Custom Rod"),
            control = o.optDouble("control", 0.05).toFloat().coerceIn(-0.15f, 0.40f),
            castHoldMs = o.optInt("castHoldMs", 900).coerceIn(200, 2000),
            kp = o.optDouble("kp", 1.65).toFloat().coerceIn(0.50f, 3.00f),
            kd = o.optDouble("kd", 0.24).toFloat().coerceIn(0.00f, 1.00f),
            sideBarRatio = o.optDouble("sideBarRatio", 0.70).toFloat().coerceIn(0.30f, 0.90f),
            leftMult = o.optDouble("leftMult", 1.00).toFloat().coerceIn(0.50f, 1.80f),
            rightMult = o.optDouble("rightMult", 1.00).toFloat().coerceIn(0.50f, 1.80f),
            ankleBreak = o.optDouble("ankleBreak", 0.45).toFloat().coerceIn(0.00f, 1.20f),
            skipShake = o.optBoolean("skipShake", false),
            autoAdaptive = o.optBoolean("autoAdaptive", true),
            isCustom = o.optBoolean("isCustom", false)
        )

        fun defaultPresets(): List<RodProfile> = listOf(
            RodProfile("auto_adaptive", "Auto-Adaptive (Any Rod)", control = 0.05f, castHoldMs = 900, kp = 1.65f, kd = 0.24f, sideBarRatio = 0.70f, ankleBreak = 0.45f, skipShake = false, autoAdaptive = true),
            RodProfile("flimsy", "Flimsy Rod", control = 0.00f, castHoldMs = 860, kp = 1.72f, kd = 0.26f, sideBarRatio = 0.70f, ankleBreak = 0.48f),
            RodProfile("training", "Training Rod", control = 0.20f, castHoldMs = 860, kp = 1.50f, kd = 0.20f, sideBarRatio = 0.72f, ankleBreak = 0.35f),
            RodProfile("carbon", "Carbon Rod", control = 0.05f, castHoldMs = 880, kp = 1.68f, kd = 0.25f, sideBarRatio = 0.70f, ankleBreak = 0.45f),
            RodProfile("steady", "Steady Rod", control = 0.05f, castHoldMs = 950, kp = 1.66f, kd = 0.24f, sideBarRatio = 0.70f, ankleBreak = 0.45f),
            RodProfile("magnet", "Magnet Rod", control = 0.05f, castHoldMs = 900, kp = 1.68f, kd = 0.25f, sideBarRatio = 0.70f, ankleBreak = 0.45f),
            RodProfile("fortune", "Fortune Rod", control = 0.00f, castHoldMs = 920, kp = 1.74f, kd = 0.26f, sideBarRatio = 0.68f, ankleBreak = 0.48f),
            RodProfile("mythical", "Mythical Rod", control = 0.05f, castHoldMs = 940, kp = 1.70f, kd = 0.26f, sideBarRatio = 0.70f, ankleBreak = 0.48f),
            RodProfile("aurora", "Aurora Rod", control = 0.06f, castHoldMs = 910, kp = 1.68f, kd = 0.25f, sideBarRatio = 0.70f, ankleBreak = 0.46f),
            RodProfile("trident", "Trident Rod", control = 0.00f, castHoldMs = 860, kp = 1.78f, kd = 0.28f, sideBarRatio = 0.68f, ankleBreak = 0.52f),
            RodProfile("kings", "Kings Rod", control = 0.15f, castHoldMs = 980, kp = 1.56f, kd = 0.22f, sideBarRatio = 0.72f, ankleBreak = 0.40f),
            RodProfile("destiny", "Destiny Rod", control = 0.00f, castHoldMs = 900, kp = 1.76f, kd = 0.27f, sideBarRatio = 0.68f, ankleBreak = 0.50f),
            RodProfile("sunken", "Sunken Rod", control = 0.15f, castHoldMs = 920, kp = 1.58f, kd = 0.23f, sideBarRatio = 0.72f, ankleBreak = 0.40f),
            RodProfile("rotd", "Rod of the Depths", control = 0.15f, castHoldMs = 860, kp = 1.58f, kd = 0.23f, sideBarRatio = 0.72f, ankleBreak = 0.42f),
            RodProfile("heavens", "Heaven's Rod", control = 0.20f, castHoldMs = 860, kp = 1.52f, kd = 0.22f, sideBarRatio = 0.74f, ankleBreak = 0.38f),
            RodProfile("kraken", "Kraken Rod", control = 0.20f, castHoldMs = 850, kp = 1.54f, kd = 0.22f, sideBarRatio = 0.74f, ankleBreak = 0.40f),
            RodProfile("poseidon", "Poseidon Rod", control = 0.20f, castHoldMs = 850, kp = 1.52f, kd = 0.22f, sideBarRatio = 0.74f, ankleBreak = 0.38f),
            RodProfile("tempest", "Tempest Rod", control = 0.15f, castHoldMs = 840, kp = 1.58f, kd = 0.23f, sideBarRatio = 0.72f, ankleBreak = 0.42f),
            RodProfile("challengers", "Challenger's Rod", control = 0.20f, castHoldMs = 840, kp = 1.54f, kd = 0.22f, sideBarRatio = 0.74f, ankleBreak = 0.38f),
            RodProfile("nolife", "No-Life Rod", control = 0.23f, castHoldMs = 780, kp = 1.50f, kd = 0.21f, sideBarRatio = 0.74f, ankleBreak = 0.36f, skipShake = true),
            RodProfile("ethereal_prism", "Ethereal Prism Rod", control = 0.25f, castHoldMs = 760, kp = 1.48f, kd = 0.20f, sideBarRatio = 0.75f, ankleBreak = 0.35f, skipShake = true),
            RodProfile("seraphic", "Seraphic Rod", control = 0.25f, castHoldMs = 750, kp = 1.46f, kd = 0.20f, sideBarRatio = 0.75f, ankleBreak = 0.35f, skipShake = true),
            RodProfile("verdant_oath", "Verdant Oath", control = 0.20f, castHoldMs = 780, kp = 1.52f, kd = 0.22f, sideBarRatio = 0.74f, ankleBreak = 0.38f, skipShake = true),
            RodProfile("masterline", "Masterline Rod", control = 0.15f, castHoldMs = 800, kp = 1.58f, kd = 0.23f, sideBarRatio = 0.72f, ankleBreak = 0.42f, skipShake = true)
        )

        fun serializeList(list: List<RodProfile>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun deserializeList(raw: String?): List<RodProfile> {
            if (raw.isNullOrBlank()) return defaultPresets()
            return try {
                val arr = JSONArray(raw)
                val out = ArrayList<RodProfile>(arr.length())
                for (i in 0 until arr.length()) {
                    out.add(fromJson(arr.getJSONObject(i)))
                }
                if (out.isEmpty()) defaultPresets() else out
            } catch (_: Throwable) {
                defaultPresets()
            }
        }
    }
}
