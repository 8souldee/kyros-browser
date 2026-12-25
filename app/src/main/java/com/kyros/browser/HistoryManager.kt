package com.kyros.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryEntry(
    val title: String,
    val url: String,
    val visitedAtMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight browsing history manager capped at 100 entries for 1 GB RAM TVs.
 * Encrypted on disk with Android Keystore AES-256-GCM; Private tabs are never recorded.
 */
class HistoryManager(context: Context) {
    private val prefs = context.getSharedPreferences("kyros_history", Context.MODE_PRIVATE)
    private val entries: MutableList<HistoryEntry> = mutableListOf()

    init {
        load()
    }

    fun record(title: String, url: String, isPrivate: Boolean) {
        if (isPrivate) return
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || cleanUrl == TabSnapshot.HOME_URL || cleanUrl == "about:blank") return
        if (!cleanUrl.startsWith("https://", true) && !cleanUrl.startsWith("http://", true)) return

        entries.removeAll { it.url == cleanUrl }
        entries.add(0, HistoryEntry(title = title.ifBlank { cleanUrl }.take(64), url = cleanUrl))
        while (entries.size > MAX_ENTRIES) {
            entries.removeAt(entries.lastIndex)
        }
        save()
    }

    fun recent(limit: Int = 8): List<HistoryEntry> = entries.take(limit)

    fun all(): List<HistoryEntry> = entries.toList()

    fun clear() {
        entries.clear()
        prefs.edit().remove("history_enc").remove("history_json").apply()
    }

    private fun save() {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("title", e.title)
                    .put("url", e.url)
                    .put("ts", e.visitedAtMs)
            )
        }
        val encrypted = SecureVaultStore.encrypt(arr.toString())
        prefs.edit().putString("history_enc", encrypted).remove("history_json").apply()
    }

    private fun load() {
        entries.clear()
        val enc = prefs.getString("history_enc", null)
        val raw = if (!enc.isNullOrBlank()) {
            SecureVaultStore.decrypt(enc)
        } else {
            // One-time migration from legacy plaintext key, then erase plaintext
            prefs.getString("history_json", null) ?: return
        }
        if (raw.isEmpty()) return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length().coerceAtMost(MAX_ENTRIES)) {
                val obj = arr.getJSONObject(i)
                entries.add(
                    HistoryEntry(
                        title = obj.optString("title", "Page"),
                        url = obj.getString("url"),
                        visitedAtMs = obj.optLong("ts", System.currentTimeMillis())
                    )
                )
            }
            if (enc.isNullOrBlank() && entries.isNotEmpty()) {
                save()
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    companion object {
        private const val MAX_ENTRIES = 100
    }
}
