package com.pinsave.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("pinsave", Context.MODE_PRIVATE)
    private val file = File(ctx.filesDir, "history.json")

    fun loadSettings() = AppSettings(
        autoPaste = prefs.getBoolean("autoPaste", true),
        autoFetch = prefs.getBoolean("autoFetch", true),
        instant = prefs.getBoolean("instant", false),
        connections = prefs.getInt("connections", 8),
        quality = prefs.getString("quality", "auto") ?: "auto",
        theme = prefs.getString("theme", "system") ?: "system",
        wifiOnly = prefs.getBoolean("wifiOnly", false),
        subfolders = prefs.getBoolean("subfolders", false)
    )

    var igCookie: String?
        get() = prefs.getString("igCookie", null)
        set(v) { prefs.edit().putString("igCookie", v).apply() }

    fun saveSettings(s: AppSettings) {
        prefs.edit().putBoolean("autoPaste", s.autoPaste).putBoolean("autoFetch", s.autoFetch)
            .putBoolean("instant", s.instant).putInt("connections", s.connections)
            .putString("quality", s.quality).putString("theme", s.theme)
            .putBoolean("wifiOnly", s.wifiOnly).putBoolean("subfolders", s.subfolders).apply()
    }

    fun loadHistory(): List<HistoryItem> = runCatching {
        if (!file.exists()) return emptyList()
        val a = JSONArray(file.readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            HistoryItem(
                o.getLong("time"), o.optString("pinId"), o.optString("title"),
                o.optString("thumb").ifBlank { null }, o.getString("path"), o.optString("label"),
                o.optLong("size"), o.optBoolean("audio"), o.optString("sourceUrl"),
                o.optString("platform", "pinterest")
            )
        }
    }.getOrDefault(emptyList())

    fun saveHistory(list: List<HistoryItem>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("time", it.time).put("pinId", it.pinId).put("title", it.title)
                .put("thumb", it.thumb ?: "").put("path", it.path).put("label", it.label)
                .put("size", it.size).put("audio", it.audio).put("sourceUrl", it.sourceUrl).put("platform", it.platform))
        }
        runCatching { file.writeText(a.toString()) }
    }
}
