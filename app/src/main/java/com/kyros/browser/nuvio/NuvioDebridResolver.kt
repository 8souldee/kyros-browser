package com.kyros.browser.nuvio

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Resolves Stremio-style `infoHash` streams into direct HTTPS video URLs via a
 * user-configured Cloud Debrid provider (TorBox, Real-Debrid, or AllDebrid).
 * Runs zero P2P torrenting on the 1 GB RAM TV.
 */
object NuvioDebridResolver {

    fun resolveToHttpsUrl(
        provider: DebridProvider,
        apiKey: String,
        infoHash: String,
        fileIdx: Int?
    ): Result<String> {
        val token = apiKey.trim()
        val hash = infoHash.trim().lowercase()
        if (provider == DebridProvider.NONE || token.isBlank()) {
            return Result.failure(IllegalStateException("Configure a Cloud Debrid key in Nuvio Addons to play infoHash sources without torrenting."))
        }
        if (!hash.matches(Regex("^[a-f0-9]{32,64}$"))) {
            return Result.failure(IllegalArgumentException("Invalid stream hash"))
        }
        return when (provider) {
            DebridProvider.TORBOX -> resolveTorBox(token, hash, fileIdx)
            DebridProvider.REALDEBRID -> resolveRealDebrid(token, hash, fileIdx)
            DebridProvider.ALLDEBRID -> resolveAllDebrid(token, hash, fileIdx)
            DebridProvider.NONE -> Result.failure(IllegalStateException("No Debrid provider configured"))
        }
    }

    private fun resolveTorBox(token: String, hash: String, fileIdx: Int?): Result<String> {
        return try {
            val check = getJson(
                "https://api.torbox.app/v1/api/torrents/checkcached?hash=$hash&format=list&list_files=true",
                token
            )
            val data = check.optJSONArray("data")
            if (data == null || data.length() == 0) {
                return Result.failure(IllegalStateException("Not cached on TorBox cloud yet"))
            }
            val form = "magnet=${URLEncoder.encode("magnet:?xt=urn:btih:$hash", "UTF-8")}"
            val created = postForm("https://api.torbox.app/v1/api/torrents/createtorrent", token, form)
            val torrentId = created.optJSONObject("data")?.optInt("torrent_id", -1) ?: -1
            if (torrentId <= 0) {
                return Result.failure(IllegalStateException("TorBox did not return torrent_id"))
            }
            val list = getJson("https://api.torbox.app/v1/api/torrents/mylist?id=$torrentId", token)
            val files = list.optJSONObject("data")?.optJSONArray("files")
            val pickedId = pickVideoFileId(files, fileIdx)
            val dl = getJson(
                "https://api.torbox.app/v1/api/torrents/requestdl?token=$token&torrent_id=$torrentId&file_id=$pickedId",
                token
            )
            val url = dl.optString("data", "").trim()
            if (url.startsWith("https://", true)) Result.success(url)
            else Result.failure(IllegalStateException("TorBox returned no HTTPS stream"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveRealDebrid(token: String, hash: String, fileIdx: Int?): Result<String> {
        return try {
            val magnet = URLEncoder.encode("magnet:?xt=urn:btih:$hash", "UTF-8")
            val added = postForm("https://api.real-debrid.com/rest/1.0/torrents/addMagnet", token, "magnet=$magnet")
            val id = added.optString("id", "")
            if (id.isBlank()) return Result.failure(IllegalStateException("Real-Debrid failed to add source"))

            val info = getJson("https://api.real-debrid.com/rest/1.0/torrents/info/$id", token)
            val files = info.optJSONArray("files")
            val chosenId = pickRealDebridFileId(files, fileIdx)
            postForm("https://api.real-debrid.com/rest/1.0/torrents/selectFiles/$id", token, "files=$chosenId")

            val updated = getJson("https://api.real-debrid.com/rest/1.0/torrents/info/$id", token)
            val links = updated.optJSONArray("links")
            val rawLink = links?.optString(0)?.takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("Source not instant-cached on Real-Debrid"))

            val unrestrict = postForm(
                "https://api.real-debrid.com/rest/1.0/unrestrict/link",
                token,
                "link=${URLEncoder.encode(rawLink, "UTF-8")}"
            )
            val streamUrl = unrestrict.optString("download", "").trim()
            if (streamUrl.startsWith("https://", true)) Result.success(streamUrl)
            else Result.failure(IllegalStateException("Real-Debrid returned no HTTPS URL"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveAllDebrid(token: String, hash: String, fileIdx: Int?): Result<String> {
        return try {
            val magnet = URLEncoder.encode("magnet:?xt=urn:btih:$hash", "UTF-8")
            val up = getJson(
                "https://api.alldebrid.com/v4/magnet/upload?agent=Kyros&apikey=$token&magnets[]=$magnet",
                null
            )
            val mag = up.optJSONObject("data")?.optJSONArray("magnets")?.optJSONObject(0)
            val id = mag?.optLong("id", -1L) ?: -1L
            if (id <= 0L) return Result.failure(IllegalStateException("AllDebrid upload failed"))

            val status = getJson(
                "https://api.alldebrid.com/v4/magnet/status?agent=Kyros&apikey=$token&id=$id",
                null
            )
            val links = status.optJSONObject("data")?.optJSONObject("magnets")?.optJSONArray("links")
            val idx = (fileIdx ?: 0).coerceIn(0, ((links?.length() ?: 1) - 1).coerceAtLeast(0))
            val linkObj = links?.optJSONObject(idx) ?: links?.optJSONObject(0)
            val link = linkObj?.optString("link", "") ?: ""
            if (link.isBlank()) return Result.failure(IllegalStateException("Not instant-cached on AllDebrid"))

            val unlocked = getJson(
                "https://api.alldebrid.com/v4/link/unlock?agent=Kyros&apikey=$token&link=${URLEncoder.encode(link, "UTF-8")}",
                null
            )
            val streamUrl = unlocked.optJSONObject("data")?.optString("link", "")?.trim() ?: ""
            if (streamUrl.startsWith("https://", true)) Result.success(streamUrl)
            else Result.failure(IllegalStateException("AllDebrid returned no HTTPS URL"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun pickVideoFileId(files: org.json.JSONArray?, fileIdx: Int?): Int {
        if (files == null || files.length() == 0) return 0
        if (fileIdx != null && fileIdx in 0 until files.length()) {
            return files.optJSONObject(fileIdx)?.optInt("id", 0) ?: 0
        }
        var bestId = files.optJSONObject(0)?.optInt("id", 0) ?: 0
        var bestSize = -1L
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val name = f.optString("short_name", f.optString("name", "")).lowercase()
            if (name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".webm")) {
                val sz = f.optLong("size", 0L)
                if (sz > bestSize) {
                    bestSize = sz
                    bestId = f.optInt("id", bestId)
                }
            }
        }
        return bestId
    }

    private fun pickRealDebridFileId(files: org.json.JSONArray?, fileIdx: Int?): String {
        if (files == null || files.length() == 0) return "all"
        if (fileIdx != null && fileIdx in 0 until files.length()) {
            val id = files.optJSONObject(fileIdx)?.optInt("id", -1) ?: -1
            if (id > 0) return id.toString()
        }
        var bestId = -1
        var bestBytes = -1L
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val path = f.optString("path", "").lowercase()
            if (path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm")) {
                val b = f.optLong("bytes", 0L)
                if (b > bestBytes) {
                    bestBytes = b
                    bestId = f.optInt("id", bestId)
                }
            }
        }
        return if (bestId > 0) bestId.toString() else "all"
    }

    private fun getJson(urlString: String, bearer: String?): JSONObject {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            if (!bearer.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(urlString: String, bearer: String?, formBody: String): JSONObject {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            if (!bearer.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }
}
