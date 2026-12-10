package com.dorian.drift.webhook

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Lightweight Discord Webhook client with monochrome-styled embeds.
 * Runs off the UI thread and reports exact HTTP status for diagnostics.
 */
object DiscordWebhookClient {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DriftWebhook").apply { isDaemon = true }
    }

    fun isValidDiscordUrl(url: String): Boolean {
        val u = url.trim()
        return u.startsWith("https://discord.com/api/webhooks/") ||
            u.startsWith("https://discordapp.com/api/webhooks/") ||
            u.startsWith("https://ptb.discord.com/api/webhooks/") ||
            u.startsWith("https://canary.discord.com/api/webhooks/")
    }

    fun sendTest(url: String, callback: (ok: Boolean, detail: String) -> Unit) {
        sendEmbed(
            url = url,
            title = "Drift Connected",
            description = "Your Discord webhook is linked and ready for session & catch alerts.",
            fields = listOf(
                "Engine" to "Pure Vision (60 FPS)",
                "Version" to "v0.1.0"
            ),
            callback = callback
        )
    }

    fun sendSessionEvent(url: String, started: Boolean, catches: Int, durationLabel: String) {
        val title = if (started) "Session Started" else "Session Stopped"
        val desc = if (started) "Drift vision macro is now running." else "Drift vision macro stopped."
        sendEmbed(
            url = url,
            title = title,
            description = desc,
            fields = listOf(
                "Catches" to catches.toString(),
                "Duration" to durationLabel
            ),
            callback = null
        )
    }

    fun sendCatchMilestone(url: String, catches: Int, durationLabel: String) {
        sendEmbed(
            url = url,
            title = "Catch Milestone — $catches",
            description = "Drift reached **$catches** catches in the current session.",
            fields = listOf(
                "Total Catches" to catches.toString(),
                "Session Time" to durationLabel
            ),
            callback = null
        )
    }

    private fun sendEmbed(
        url: String,
        title: String,
        description: String,
        fields: List<Pair<String, String>>,
        callback: ((ok: Boolean, detail: String) -> Unit)?
    ) {
        val cleanUrl = url.trim()
        if (!isValidDiscordUrl(cleanUrl)) {
            callback?.invoke(false, "Invalid Discord webhook URL")
            return
        }

        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.format(Date())

                val fieldsArr = JSONArray()
                for ((k, v) in fields) {
                    fieldsArr.put(
                        JSONObject()
                            .put("name", k)
                            .put("value", v)
                            .put("inline", true)
                    )
                }

                val embed = JSONObject()
                    .put("title", title)
                    .put("description", description)
                    .put("color", 0xFFFFFF)
                    .put("fields", fieldsArr)
                    .put("footer", JSONObject().put("text", "Drift • Pure Vision"))
                    .put("timestamp", iso)

                val payload = JSONObject()
                    .put("username", "Drift")
                    .put("embeds", JSONArray().put(embed))
                    .toString()

                conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 7000
                    readTimeout = 7000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("User-Agent", "Drift-Android/0.1.0")
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload)
                    writer.flush()
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    callback?.invoke(true, "HTTP $code — Delivered")
                } else {
                    callback?.invoke(false, "HTTP $code — Rejected by Discord")
                }
            } catch (t: Throwable) {
                callback?.invoke(false, t.message?.take(90) ?: "Network error")
            } finally {
                conn?.disconnect()
            }
        }
    }
}
