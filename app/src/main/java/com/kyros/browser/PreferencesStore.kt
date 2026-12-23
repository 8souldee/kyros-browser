package com.kyros.browser

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(
    val title: String,
    val url: String,
    val accentHex: String = "#00D4FF"
)

data class SearchEngineOption(
    val id: String,
    val label: String,
    val queryPrefix: String
)

object SearchEngines {
    val ALL = listOf(
        SearchEngineOption("google", "Google", "https://www.google.com/search?q="),
        SearchEngineOption("ddg", "DuckDuckGo", "https://duckduckgo.com/?q="),
        SearchEngineOption("startpage", "Startpage", "https://www.startpage.com/sp/search?query=")
    )

    fun byId(id: String?): SearchEngineOption = ALL.find { it.id == id } ?: ALL[1]
}

class PreferencesStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("kyros_browser_prefs", Context.MODE_PRIVATE)

    var shieldsEnabled: Boolean
        get() = prefs.getBoolean("shields_enabled", true)
        set(value) = prefs.edit().putBoolean("shields_enabled", value).apply()

    var shieldLevel: ShieldLevel
        get() = if (prefs.getString("shield_level", "STANDARD") == "AGGRESSIVE") {
            ShieldLevel.AGGRESSIVE
        } else ShieldLevel.STANDARD
        set(value) = prefs.edit().putString("shield_level", value.name).apply()

    var cookieMode: CookieMode
        get() = when (prefs.getString("cookie_mode", CookieMode.BLOCK_THIRD_PARTY.name)) {
            CookieMode.BLOCK_ALL.name -> CookieMode.BLOCK_ALL
            CookieMode.ALLOW_ALL.name -> CookieMode.ALLOW_ALL
            else -> CookieMode.BLOCK_THIRD_PARTY
        }
        set(value) = prefs.edit().putString("cookie_mode", value.name).apply()

    var audioPreset: AudioPreset
        get() = when (prefs.getString("audio_preset", AudioPreset.CINEMA.name)) {
            AudioPreset.MUSIC.name -> AudioPreset.MUSIC
            AudioPreset.VOICE.name -> AudioPreset.VOICE
            AudioPreset.OFF.name -> AudioPreset.OFF
            else -> AudioPreset.CINEMA
        }
        set(value) = prefs.edit().putString("audio_preset", value.name).apply()

    var httpsUpgradeEnabled: Boolean
        get() = prefs.getBoolean("https_upgrade", true)
        set(value) = prefs.edit().putBoolean("https_upgrade", value).apply()

    var stripTrackingEnabled: Boolean
        get() = prefs.getBoolean("strip_tracking", true)
        set(value) = prefs.edit().putBoolean("strip_tracking", value).apply()

    var cosmeticFilterEnabled: Boolean
        get() = prefs.getBoolean("cosmetic_filter", true)
        set(value) = prefs.edit().putBoolean("cosmetic_filter", value).apply()

    var blockCookieBannersEnabled: Boolean
        get() = prefs.getBoolean("block_cookie_banners", true)
        set(value) = prefs.edit().putBoolean("block_cookie_banners", value).apply()

    var blockAdRedirectsEnabled: Boolean
        get() = prefs.getBoolean("block_ad_redirects", true)
        set(value) = prefs.edit().putBoolean("block_ad_redirects", value).apply()

    var ytAdSkipperEnabled: Boolean
        get() = prefs.getBoolean("yt_ad_skipper", true)
        set(value) = prefs.edit().putBoolean("yt_ad_skipper", value).apply()

    // Forces H.264 (hardware decoded) instead of CPU-heavy AV1/VP9 on budget 2021 TVs
    var forceH264Enabled: Boolean
        get() = prefs.getBoolean("force_h264", true)
        set(value) = prefs.edit().putBoolean("force_h264", value).apply()

    // Default false so strict bot checks & video players never break on navigator descriptor tampering
    var antiFingerprintEnabled: Boolean
        get() = prefs.getBoolean("anti_fingerprint", false)
        set(value) = prefs.edit().putBoolean("anti_fingerprint", value).apply()

    var blockPopupsEnabled: Boolean
        get() = prefs.getBoolean("block_popups", true)
        set(value) = prefs.edit().putBoolean("block_popups", value).apply()

    var lastBlocklistSyncMs: Long
        get() = prefs.getLong("last_blocklist_sync_ms", 0L)
        set(value) = prefs.edit().putLong("last_blocklist_sync_ms", value).apply()

    var clearOnExit: Boolean
        get() = prefs.getBoolean("clear_on_exit", false)
        set(value) = prefs.edit().putBoolean("clear_on_exit", value).apply()

    var desktopUserAgent: Boolean
        get() = prefs.getBoolean("desktop_ua", false)
        set(value) = prefs.edit().putBoolean("desktop_ua", value).apply()

    var searchEngineId: String
        get() = prefs.getString("search_engine", "ddg") ?: "ddg"
        set(value) = prefs.edit().putString("search_engine", value).apply()

    var totalBlocked: Long
        get() = prefs.getLong("total_blocked", 0L)
        set(value) = prefs.edit().putLong("total_blocked", value).apply()

    var allowlistedHosts: Set<String>
        get() = prefs.getStringSet("allowlist", emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet("allowlist", value).apply()

    var cloudQuotaMb: Int
        get() = prefs.getInt("cloud_quota_mb", 1024)
        set(value) = prefs.edit().putInt("cloud_quota_mb", value).apply()

    var webDavUrl: String
        get() = prefs.getString("webdav_url", "") ?: ""
        set(value) = prefs.edit().putString("webdav_url", value.trim()).apply()

    var webDavUser: String
        get() = SecureVaultStore.decrypt(prefs.getString("webdav_user_enc", null))
        set(value) = prefs.edit().putString("webdav_user_enc", SecureVaultStore.encrypt(value.trim())).apply()

    var webDavPassword: String
        get() = SecureVaultStore.decrypt(prefs.getString("webdav_pass_enc", null))
        set(value) = prefs.edit().putString("webdav_pass_enc", SecureVaultStore.encrypt(value)).apply()

    var customBlocklistUrl: String
        get() = prefs.getString("custom_blocklist_url", "https://small.oisd.nl/domainswild2") ?: ""
        set(value) = prefs.edit().putString("custom_blocklist_url", value.trim()).apply()

    var cursorEnabledByDefault: Boolean
        get() = prefs.getBoolean("cursor_enabled", true)
        set(value) = prefs.edit().putBoolean("cursor_enabled", value).apply()

    var pageZoomPercent: Int
        get() = prefs.getInt("page_zoom_pct", 100)
        set(value) = prefs.edit().putInt("page_zoom_pct", value.coerceIn(75, 175)).apply()

    var nightDimmerEnabled: Boolean
        get() = prefs.getBoolean("night_dimmer", false)
        set(value) = prefs.edit().putBoolean("night_dimmer", value).apply()

    fun loadBookmarks(): MutableList<Bookmark> {
        val raw = prefs.getString("bookmarks_json", null)
        if (raw.isNullOrBlank()) {
            return defaultBookmarks().toMutableList()
        }
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Bookmark>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val url = obj.getString("url")
                list.add(
                    Bookmark(
                        title = obj.getString("title"),
                        url = url,
                        accentHex = obj.optString("accent", "#00D4FF")
                    )
                )
            }
            if (list.isEmpty()) defaultBookmarks().toMutableList() else list
        } catch (_: Exception) {
            defaultBookmarks().toMutableList()
        }
    }

    fun saveBookmarks(list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(
                JSONObject()
                    .put("title", b.title)
                    .put("url", b.url)
                    .put("accent", b.accentHex)
            )
        }
        prefs.edit().putString("bookmarks_json", arr.toString()).apply()
    }

    private fun defaultBookmarks() = listOf(
        Bookmark("Google", "https://www.google.com", "#00D4FF"),
        Bookmark("YouTube", "https://m.youtube.com", "#FF4E45"),
        Bookmark("YouTube Music", "https://music.youtube.com", "#FF5E6C"),
        Bookmark("Dailymotion", "https://www.dailymotion.com", "#00AAFF"),
        Bookmark("Wikipedia", "https://en.wikipedia.org", "#8B5CF6"),
        Bookmark("Internet Archive", "https://archive.org", "#2ED573")
    )
}
