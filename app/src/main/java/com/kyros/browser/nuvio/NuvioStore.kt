package com.kyros.browser.nuvio

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight local store for Nuvio addons, Continue Watching progress, and Watchlist.
 */
class NuvioStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("kyros_nuvio_store", Context.MODE_PRIVATE)

    var debridProvider: DebridProvider
        get() = when (prefs.getString("debrid_provider", DebridProvider.NONE.name)) {
            DebridProvider.TORBOX.name -> DebridProvider.TORBOX
            DebridProvider.REALDEBRID.name -> DebridProvider.REALDEBRID
            DebridProvider.ALLDEBRID.name -> DebridProvider.ALLDEBRID
            else -> DebridProvider.NONE
        }
        set(value) = prefs.edit().putString("debrid_provider", value.name).apply()

    var debridApiKey: String
        get() = com.kyros.browser.SecureVaultStore.decrypt(prefs.getString("debrid_key_enc", null))
        set(value) = prefs.edit().putString(
            "debrid_key_enc",
            com.kyros.browser.SecureVaultStore.encrypt(value.trim())
        ).apply()

    fun loadAddons(): MutableList<NuvioAddon> {
        val raw = prefs.getString("addons_json", null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultAddons().toMutableList()
            saveAddons(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<NuvioAddon>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val baseUrl = o.getString("baseUrl")
                if (!baseUrl.startsWith("https://", true)) continue
                list.add(
                    NuvioAddon(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        baseUrl = baseUrl,
                        description = o.optString("description", ""),
                        resources = jsonArrayToList(o.optJSONArray("resources")),
                        types = jsonArrayToList(o.optJSONArray("types")),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
            if (list.isEmpty()) defaultAddons().toMutableList() else list
        } catch (_: Exception) {
            defaultAddons().toMutableList()
        }
    }

    fun saveAddons(addons: List<NuvioAddon>) {
        val arr = JSONArray()
        addons.forEach { a ->
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("name", a.name)
                    .put("baseUrl", a.baseUrl)
                    .put("description", a.description)
                    .put("resources", JSONArray(a.resources))
                    .put("types", JSONArray(a.types))
                    .put("enabled", a.enabled)
            )
        }
        prefs.edit().putString("addons_json", arr.toString()).apply()
    }

    fun loadWatchHistory(): MutableList<NuvioWatchEntry> {
        val raw = prefs.getString("watch_history_json", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<NuvioWatchEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    NuvioWatchEntry(
                        id = o.getString("id"),
                        type = o.getString("type"),
                        title = o.getString("title"),
                        posterUrl = o.optString("posterUrl", ""),
                        streamUrl = o.optString("streamUrl", ""),
                        episodeId = o.optString("episodeId", ""),
                        episodeLabel = o.optString("episodeLabel", ""),
                        positionMs = o.optLong("positionMs", 0L),
                        durationMs = o.optLong("durationMs", 0L),
                        updatedMs = o.optLong("updatedMs", 0L)
                    )
                )
            }
            out.sortedByDescending { it.updatedMs }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveWatchProgress(entry: NuvioWatchEntry) {
        val list = loadWatchHistory()
        list.removeAll { it.id == entry.id && it.episodeId == entry.episodeId }
        list.add(0, entry.copy(updatedMs = System.currentTimeMillis()))
        val trimmed = list.take(24)
        val arr = JSONArray()
        trimmed.forEach { w ->
            arr.put(
                JSONObject()
                    .put("id", w.id)
                    .put("type", w.type)
                    .put("title", w.title)
                    .put("posterUrl", w.posterUrl)
                    .put("streamUrl", w.streamUrl)
                    .put("episodeId", w.episodeId)
                    .put("episodeLabel", w.episodeLabel)
                    .put("positionMs", w.positionMs)
                    .put("durationMs", w.durationMs)
                    .put("updatedMs", w.updatedMs)
            )
        }
        prefs.edit().putString("watch_history_json", arr.toString()).apply()
    }

    fun loadWatchlist(): MutableList<NuvioMetaItem> {
        val raw = prefs.getString("watchlist_json", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<NuvioMetaItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    NuvioMetaItem(
                        id = o.getString("id"),
                        type = o.getString("type"),
                        title = o.getString("title"),
                        posterUrl = o.optString("posterUrl", ""),
                        releaseInfo = o.optString("releaseInfo", ""),
                        imdbRating = o.optString("imdbRating", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun isInWatchlist(id: String): Boolean = loadWatchlist().any { it.id == id }

    fun toggleWatchlist(item: NuvioMetaItem): Boolean {
        val list = loadWatchlist()
        val removed = list.removeAll { it.id == item.id }
        if (!removed) {
            list.add(0, item)
        }
        val arr = JSONArray()
        list.take(60).forEach { m ->
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("type", m.type)
                    .put("title", m.title)
                    .put("posterUrl", m.posterUrl)
                    .put("releaseInfo", m.releaseInfo)
                    .put("imdbRating", m.imdbRating)
            )
        }
        prefs.edit().putString("watchlist_json", arr.toString()).apply()
        return !removed
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            out.add(arr.optString(i))
        }
        return out
    }

    private fun defaultAddons() = listOf(
        NuvioAddon(
            id = "com.linvo.cinemeta",
            name = "Cinemeta",
            baseUrl = "https://v3-cinemeta.strem.io",
            description = "Official movies & series metadata catalog (no streams)",
            resources = listOf("catalog", "meta"),
            types = listOf("movie", "series"),
            enabled = true
        )
    )
}
