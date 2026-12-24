package com.kyros.browser.nuvio

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Clean, HTTPS-only client implementing the open Stremio Addon HTTP Protocol
 * (/manifest.json, /catalog/..., /meta/..., /stream/...).
 */
class NuvioAddonClient {

    fun fetchManifest(rawManifestUrl: String): Result<NuvioAddon> {
        val clean = normalizeBaseUrl(rawManifestUrl)
            ?: return Result.failure(IllegalArgumentException("Addon URL must start with https://"))
        return try {
            val json = getJson("$clean/manifest.json")
            val id = json.getString("id")
            val name = json.optString("name", id)
            val desc = json.optString("description", "")
            val resources = parseResources(json.optJSONArray("resources"))
            val types = parseStringArray(json.optJSONArray("types"))
            Result.success(
                NuvioAddon(
                    id = id,
                    name = name,
                    baseUrl = clean,
                    description = desc,
                    resources = resources,
                    types = types,
                    enabled = true
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun fetchCatalog(
        addon: NuvioAddon,
        type: String,
        catalogId: String = "top",
        searchQuery: String? = null
    ): List<NuvioMetaItem> {
        if (!addon.enabled || !addon.baseUrl.startsWith("https://", true)) return emptyList()
        val path = if (!searchQuery.isNullOrBlank()) {
            val q = URLEncoder.encode(searchQuery.trim(), "UTF-8").replace("+", "%20")
            "${addon.baseUrl}/catalog/$type/$catalogId/search=$q.json"
        } else {
            "${addon.baseUrl}/catalog/$type/$catalogId.json"
        }
        return try {
            val json = getJson(path)
            val metas = json.optJSONArray("metas") ?: return emptyList()
            val out = mutableListOf<NuvioMetaItem>()
            for (i in 0 until metas.length().coerceAtMost(40)) {
                val m = metas.optJSONObject(i) ?: continue
                val id = m.optString("id")
                val title = m.optString("name")
                if (id.isBlank() || title.isBlank()) continue
                out.add(
                    NuvioMetaItem(
                        id = id,
                        type = m.optString("type", type),
                        title = title,
                        posterUrl = m.optString("poster", ""),
                        backdropUrl = m.optString("background", ""),
                        releaseInfo = m.optString("releaseInfo", m.optString("year", "")),
                        imdbRating = m.optString("imdbRating", ""),
                        description = m.optString("description", ""),
                        genres = parseStringArray(m.optJSONArray("genres"))
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun fetchMeta(addon: NuvioAddon, type: String, id: String): NuvioMetaItem? {
        if (!addon.enabled || !addon.baseUrl.startsWith("https://", true)) return null
        return try {
            val safeId = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
            val json = getJson("${addon.baseUrl}/meta/$type/$safeId.json")
            val m = json.optJSONObject("meta") ?: return null
            val eps = mutableListOf<NuvioEpisode>()
            val videos = m.optJSONArray("videos")
            if (videos != null) {
                for (i in 0 until videos.length()) {
                    val v = videos.optJSONObject(i) ?: continue
                    val epId = v.optString("id")
                    val season = v.optInt("season", 0)
                    val epNum = v.optInt("episode", v.optInt("number", 0))
                    if (epId.isBlank() || season <= 0) continue
                    eps.add(
                        NuvioEpisode(
                            id = epId,
                            season = season,
                            episode = epNum,
                            title = v.optString("title", v.optString("name", "Episode $epNum")),
                            released = v.optString("released", "")
                        )
                    )
                }
            }
            NuvioMetaItem(
                id = m.optString("id", id),
                type = m.optString("type", type),
                title = m.optString("name", ""),
                posterUrl = m.optString("poster", ""),
                backdropUrl = m.optString("background", ""),
                releaseInfo = m.optString("releaseInfo", m.optString("year", "")),
                imdbRating = m.optString("imdbRating", ""),
                description = m.optString("description", ""),
                genres = parseStringArray(m.optJSONArray("genres")),
                episodes = eps.sortedWith(compareBy({ it.season }, { it.episode }))
            )
        } catch (_: Exception) {
            null
        }
    }

    fun fetchStreamsFromAllAddons(
        addons: List<NuvioAddon>,
        type: String,
        streamId: String
    ): List<NuvioStream> {
        val streamAddons = addons.filter {
            it.enabled &&
                it.baseUrl.startsWith("https://", true) &&
                (it.resources.isEmpty() || it.resources.contains("stream")) &&
                (it.types.isEmpty() || it.types.contains(type))
        }
        if (streamAddons.isEmpty()) return emptyList()

        val safeId = URLEncoder.encode(streamId, "UTF-8").replace("+", "%20")
        val results = mutableListOf<NuvioStream>()
        for (addon in streamAddons) {
            try {
                val json = getJson("${addon.baseUrl}/stream/$type/$safeId.json")
                val arr = json.optJSONArray("streams") ?: continue
                for (i in 0 until arr.length().coerceAtMost(30)) {
                    val s = arr.optJSONObject(i) ?: continue
                    val streamUrl = s.optString("url", "").trim()
                    val extUrl = s.optString("externalUrl", "").trim()
                    val infoHash = s.optString("infoHash", "").trim()
                    val fileIdx = if (s.has("fileIdx") && !s.isNull("fileIdx")) s.optInt("fileIdx") else null
                    if (streamUrl.isBlank() && extUrl.isBlank() && infoHash.isBlank()) continue
                    if (streamUrl.isNotBlank() && !streamUrl.startsWith("https://", true)) continue

                    val headersMap = mutableMapOf<String, String>()
                    val reqHeaders = s.optJSONObject("behaviorHints")
                        ?.optJSONObject("proxyHeaders")
                        ?.optJSONObject("request")
                    if (reqHeaders != null) {
                        val keys = reqHeaders.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = reqHeaders.optString(k, "")
                            if (k.isNotBlank() && v.isNotBlank()) headersMap[k] = v
                        }
                    }

                    val rawTitle = s.optString("title", s.optString("description", "Stream"))
                        .replace('\n', ' ')
                        .trim()
                    val nameTag = s.optString("name", addon.name).replace('\n', ' ').trim()
                    val quality = extractQualityBadge("$nameTag $rawTitle")
                    results.add(
                        NuvioStream(
                            addonName = nameTag.ifBlank { addon.name },
                            title = rawTitle.ifBlank { if (infoHash.isNotBlank()) "Cloud Source" else "Playable Stream" },
                            url = streamUrl,
                            externalUrl = extUrl,
                            qualityTag = quality,
                            infoHash = infoHash,
                            fileIdx = fileIdx,
                            requestHeaders = headersMap
                        )
                    )
                }
            } catch (_: Exception) {
                // Skip failing addon without blocking others
            }
        }
        return results
    }

    private fun getJson(urlString: String): JSONObject {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 12000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "KyrosBrowser/1.1 (Android TV)")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { r ->
                val buf = CharArray(MAX_JSON_CHARS)
                val sb = StringBuilder()
                while (sb.length < MAX_JSON_CHARS) {
                    val n = r.read(buf, 0, minOf(buf.size, MAX_JSON_CHARS - sb.length))
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseResources(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            when (item) {
                is String -> out.add(item)
                is JSONObject -> item.optString("name").takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
        }
        return out
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        return out
    }

    companion object {
        private const val MAX_JSON_CHARS = 1_500_000

        fun normalizeBaseUrl(raw: String): String? {
            var u = raw.trim()
            if (u.startsWith("stremio://", ignoreCase = true)) {
                u = "https://" + u.substring(10)
            }
            if (!u.startsWith("https://", ignoreCase = true)) return null
            u = u.trimEnd('/')
            if (u.endsWith("/manifest.json", ignoreCase = true)) {
                u = u.substring(0, u.length - "/manifest.json".length)
            }
            return u
        }

        fun extractQualityBadge(text: String): String {
            val lower = text.lowercase()
            return when {
                lower.contains("2160p") || lower.contains("4k") -> "4K"
                lower.contains("1080p") -> "1080p"
                lower.contains("720p") -> "720p"
                lower.contains("480p") -> "480p"
                else -> "HD"
            }
        }
    }
}
