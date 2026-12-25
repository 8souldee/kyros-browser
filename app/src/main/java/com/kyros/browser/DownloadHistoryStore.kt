package com.kyros.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class DownloadEntry(
    val downloadId: Long,
    val fileName: String,
    val url: String,
    val mimeType: String,
    val startedAtMs: Long = System.currentTimeMillis()
)

/**
 * Stores recent downloads encrypted via Android Keystore AES-256-GCM.
 */
class DownloadHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("kyros_downloads", Context.MODE_PRIVATE)
    private val items = mutableListOf<DownloadEntry>()

    init {
        load()
    }

    fun add(entry: DownloadEntry) {
        items.removeAll { it.downloadId == entry.downloadId }
        items.add(0, entry)
        while (items.size > 40) items.removeAt(items.lastIndex)
        save()
    }

    fun all(): List<DownloadEntry> = items.toList()

    fun clear() {
        items.clear()
        prefs.edit().remove("downloads_enc").apply()
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach { d ->
            arr.put(
                JSONObject()
                    .put("id", d.downloadId)
                    .put("name", d.fileName)
                    .put("url", d.url)
                    .put("mime", d.mimeType)
                    .put("ts", d.startedAtMs)
            )
        }
        prefs.edit().putString("downloads_enc", SecureVaultStore.encrypt(arr.toString())).apply()
    }

    private fun load() {
        items.clear()
        val raw = SecureVaultStore.decrypt(prefs.getString("downloads_enc", null))
        if (raw.isEmpty()) return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length().coerceAtMost(40)) {
                val o = arr.getJSONObject(i)
                items.add(
                    DownloadEntry(
                        downloadId = o.getLong("id"),
                        fileName = o.getString("name"),
                        url = o.getString("url"),
                        mimeType = o.optString("mime", "*/*"),
                        startedAtMs = o.optLong("ts", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {
            items.clear()
        }
    }
}
