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

enum class CursorSpeed(val label: String, val multiplier: Float) {
    SLOW("Slow", 0.75f),
    NORMAL("Normal", 1.0f),
    FAST("Fast", 1.38f)
}

class PreferencesStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("kyros_browser_prefs", Context.MODE_PRIVATE)

    var shieldsEnabled: Boolean
        get() = prefs.getBoolean("shields_enabled", true)
        set(value) = prefs.edit().putBoolean("shields_enabled", value).apply()

    var showBlockedCountBadge: Boolean
        get() = prefs.getBoolean("show_blocked_badge", true)
        set(value) = prefs.edit().putBoolean("show_blocked_badge", value).apply()

    var shieldLevel: ShieldLevel
        get() = when (prefs.getString("shield_level", ShieldLevel.AGGRESSIVE.name)) {
            ShieldLevel.STANDARD.name -> ShieldLevel.STANDARD
            ShieldLevel.DISABLED.name -> ShieldLevel.DISABLED
            else -> ShieldLevel.AGGRESSIVE
        }
        set(value) = prefs.edit().putString("shield_level", value.name).apply()

    var blockScriptsEnabled: Boolean
        get() = prefs.getBoolean("block_scripts", false)
        set(value) = prefs.edit().putBoolean("block_scripts", value).apply()

    var antiFingerprintEnabled: Boolean
        get() = prefs.getBoolean("anti_fingerprint", true)
        set(value) = prefs.edit().putBoolean("anti_fingerprint", value).apply()

    var cookieMode: CookieMode
        get() = when (prefs.getString("cookie_mode", CookieMode.BLOCK_THIRD_PARTY.name)) {
            CookieMode.BLOCK_ALL.name -> CookieMode.BLOCK_ALL
            CookieMode.ALLOW_ALL.name -> CookieMode.ALLOW_ALL
            else -> CookieMode.BLOCK_THIRD_PARTY
        }
        set(value) = prefs.edit().putString("cookie_mode", value.name).apply()

    var forgetSiteOnClose: Boolean
        get() = prefs.getBoolean("forget_site_on_close", false)
        set(value) = prefs.edit().putBoolean("forget_site_on_close", value).apply()

    var storeBrokenReportContact: Boolean
        get() = prefs.getBoolean("store_broken_contact", true)
        set(value) = prefs.edit().putBoolean("store_broken_contact", value).apply()

    var brokenReportContact: String
        get() = prefs.getString("broken_contact_value", "") ?: ""
        set(value) = prefs.edit().putString("broken_contact_value", value.trim()).apply()

    var allowElementBlockInPrivate: Boolean
        get() = prefs.getBoolean("allow_element_block_private", false)
        set(value) = prefs.edit().putBoolean("allow_element_block_private", value).apply()

    var adblockOnlyMode: Boolean
        get() = prefs.getBoolean("adblock_only_mode", false)
        set(value) = prefs.edit().putBoolean("adblock_only_mode", value).apply()

    var blockSocialWidgetsEnabled: Boolean
        get() = prefs.getBoolean("block_social_widgets", true)
        set(value) = prefs.edit().putBoolean("block_social_widgets", value).apply()

    var customElementSelectors: Set<String>
        get() = prefs.getStringSet("custom_element_selectors", emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet("custom_element_selectors", value).apply()

    var customFilterRulesText: String
        get() = prefs.getString("custom_filter_rules_text", "") ?: ""
        set(value) = prefs.edit().putString("custom_filter_rules_text", value).apply()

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

    var forceH264Enabled: Boolean
        get() = prefs.getBoolean("force_h264", true)
        set(value) = prefs.edit().putBoolean("force_h264", value).apply()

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

    var autoCloudSync: Boolean
        get() = prefs.getBoolean("auto_cloud_sync", true)
        set(value) = prefs.edit().putBoolean("auto_cloud_sync", value).apply()

    var lastCloudSyncMs: Long
        get() = prefs.getLong("last_cloud_sync_ms", 0L)
        set(value) = prefs.edit().putLong("last_cloud_sync_ms", value).apply()

    var customBlocklistUrl: String
        get() = prefs.getString("custom_blocklist_url", "https://small.oisd.nl/domainswild2") ?: ""
        set(value) = prefs.edit().putString("custom_blocklist_url", value.trim()).apply()

    var cursorEnabledByDefault: Boolean
        get() = prefs.getBoolean("cursor_enabled", true)
        set(value) = prefs.edit().putBoolean("cursor_enabled", value).apply()

    var cursorSpeed: CursorSpeed
        get() = when (prefs.getString("cursor_speed", CursorSpeed.NORMAL.name)) {
            CursorSpeed.SLOW.name -> CursorSpeed.SLOW
            CursorSpeed.FAST.name -> CursorSpeed.FAST
            else -> CursorSpeed.NORMAL
        }
        set(value) = prefs.edit().putString("cursor_speed", value.name).apply()

    var startupRestoreSession: Boolean
        get() = prefs.getBoolean("startup_restore_session", false)
        set(value) = prefs.edit().putBoolean("startup_restore_session", value).apply()

    var pageZoomPercent: Int
        get() = prefs.getInt("page_zoom_pct", 100)
        set(value) = prefs.edit().putInt("page_zoom_pct", value.coerceIn(75, 175)).apply()

    var nightDimmerEnabled: Boolean
        get() = prefs.getBoolean("night_dimmer", false)
        set(value) = prefs.edit().putBoolean("night_dimmer", value).apply()

    var screenPrivacyLock: Boolean
        get() = prefs.getBoolean("screen_privacy_lock", false)
        set(value) = prefs.edit().putBoolean("screen_privacy_lock", value).apply()

    var cachePolicy: CachePolicy
        get() = when (prefs.getString("cache_policy", CachePolicy.BALANCED.name)) {
            CachePolicy.MINIMAL.name -> CachePolicy.MINIMAL
            CachePolicy.HIGH_SPEED.name -> CachePolicy.HIGH_SPEED
            else -> CachePolicy.BALANCED
        }
        set(value) = prefs.edit().putString("cache_policy", value.name).apply()

    var gpuOffloadEnabled: Boolean
        get() = prefs.getBoolean("gpu_offload", true)
        set(value) = prefs.edit().putBoolean("gpu_offload", value).apply()

    var safeBrowsingEnabled: Boolean
        get() = prefs.getBoolean("safe_browsing_enabled", true)
        set(value) = prefs.edit().putBoolean("safe_browsing_enabled", value).apply()

    var strictMixedContent: Boolean
        get() = prefs.getBoolean("strict_mixed_content", true)
        set(value) = prefs.edit().putBoolean("strict_mixed_content", value).apply()

    var blockDangerousDownloads: Boolean
        get() = prefs.getBoolean("block_dangerous_downloads", true)
        set(value) = prefs.edit().putBoolean("block_dangerous_downloads", value).apply()

    var ramSaverEnabled: Boolean
        get() = prefs.getBoolean("ram_saver_enabled", true)
        set(value) = prefs.edit().putBoolean("ram_saver_enabled", value).apply()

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
                        accentHex = obj.optString("accent", "#5B9BFF")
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
        Bookmark("Google", "https://www.google.com", "#5B9BFF"),
        Bookmark("YouTube", "https://m.youtube.com", "#F87171"),
        Bookmark("YouTube Music", "https://music.youtube.com", "#FB7185"),
        Bookmark("Dailymotion", "https://www.dailymotion.com", "#60A5FA"),
        Bookmark("Wikipedia", "https://en.wikipedia.org", "#A1A1AA"),
        Bookmark("Internet Archive", "https://archive.org", "#34D399")
    )
}
