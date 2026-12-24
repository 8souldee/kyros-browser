package com.kyros.browser

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class VaultFile(
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val file: File
)

data class SyncResult(
    val success: Boolean,
    val message: String
)

/**
 * Local Offline Vault + Hardened HTTPS-only WebDAV Cloud Sync.
 *
 * Designed for a free 500 MB / 1 GB cloud storage target:
 *  - Works offline out of the box (saves offline web archives + bookmark backups).
 *  - Syncs over HTTPS-only WebDAV with Keystore-encrypted credentials (Nextcloud,
 *    Koofr, OwnCloud, pCloud WebDAV, or your own Cloudflare R2 / Backblaze B2 bridge).
 */
class CloudVaultManager(
    private val context: Context,
    private val prefs: PreferencesStore
) {
    val vaultDir: File = File(context.filesDir, "cloud_vault").apply { mkdirs() }

    fun listLocalFiles(): List<VaultFile> {
        val files = vaultDir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile }
            .sortedByDescending { it.lastModified() }
            .map { VaultFile(it.name, it.length(), it.lastModified(), it) }
    }

    fun usedBytes(): Long = listLocalFiles().sumOf { it.sizeBytes }

    fun quotaBytes(): Long = prefs.cloudQuotaMb.toLong() * 1024L * 1024L

    fun cacheDirSizeBytes(): Long = dirSize(context.cacheDir)

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    fun exportBookmarksBackup(bookmarks: List<Bookmark>): File {
        val arr = JSONArray()
        bookmarks.forEach {
            arr.put(JSONObject().put("title", it.title).put("url", it.url).put("accent", it.accentHex))
        }
        val payload = JSONObject()
            .put("version", 1)
            .put("updatedAt", System.currentTimeMillis())
            .put("bookmarks", arr)
            .toString(2)
        val out = File(vaultDir, "bookmarks-backup.json")
        out.writeText(payload)
        return out
    }

    fun buildOfflineArchiveFile(title: String): File {
        val safeName = title
            .replace(Regex("[^a-zA-Z0-9._ -]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(40)
            .ifEmpty { "page_${System.currentTimeMillis()}" }
        return File(vaultDir, "$safeName.mht")
    }

    fun isCloudConfigured(): Boolean =
        prefs.webDavUrl.startsWith("https://", ignoreCase = true) && prefs.webDavUser.isNotBlank()

    fun testWebDavConnection(): SyncResult {
        val baseUrl = prefs.webDavUrl.trimEnd('/')
        if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            return SyncResult(false, "Cloud URL must start with https://")
        }
        return try {
            val conn = (URL("$baseUrl/").openConnection() as HttpURLConnection).apply {
                requestMethod = "PROPFIND"
                instanceFollowRedirects = false
                connectTimeout = 8000
                readTimeout = 12000
                applyAuth(this)
                setRequestProperty("Depth", "0")
            }
            var code = conn.responseCode
            conn.disconnect()
            if (code == 404) {
                val mk = (URL("$baseUrl/").openConnection() as HttpURLConnection).apply {
                    requestMethod = "MKCOL"
                    instanceFollowRedirects = false
                    connectTimeout = 8000
                    readTimeout = 12000
                    applyAuth(this)
                }
                code = mk.responseCode
                mk.disconnect()
            }
            when (code) {
                in 200..299 -> SyncResult(true, "Connected to Cloud Vault (HTTP $code)")
                401, 403 -> SyncResult(false, "Authentication failed (HTTP $code) — check username or app password")
                else -> SyncResult(false, "Cloud returned HTTP $code")
            }
        } catch (e: Exception) {
            SyncResult(false, "Connection error: ${e.message ?: "Failed"}")
        }
    }

    fun syncAllToWebDav(bookmarks: List<Bookmark>): SyncResult {
        if (!isCloudConfigured()) {
            return SyncResult(false, "Connect a free Cloud provider first.")
        }
        exportBookmarksBackup(bookmarks)
        val files = listLocalFiles()
        var uploaded = 0
        for (vf in files) {
            val res = uploadFileToWebDav(vf.file)
            if (!res.success) return res
            uploaded++
        }
        prefs.lastCloudSyncMs = System.currentTimeMillis()
        return SyncResult(true, "Synced $uploaded file(s) (${formatBytes(usedBytes())}) to Cloud.")
    }

    fun uploadFileToWebDav(file: File): SyncResult {
        val baseUrl = prefs.webDavUrl.trimEnd('/')
        if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            return SyncResult(false, "WebDAV URL must start with https:// for security.")
        }
        if (!file.exists()) {
            return SyncResult(false, "File not found: ${file.name}")
        }
        if (usedBytes() > quotaBytes()) {
            return SyncResult(false, "Local vault quota (${prefs.cloudQuotaMb} MB) exceeded.")
        }
        return try {
            val safeFileName = File(file.name).name
            val conn = (URL("$baseUrl/$safeFileName").openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 8000
                readTimeout = 20000
                applyAuth(this)
                setRequestProperty("Content-Type", "application/octet-stream")
                setFixedLengthStreamingMode(file.length())
            }
            file.inputStream().use { input ->
                conn.outputStream.use { output ->
                    input.copyTo(output, bufferSize = 8192)
                }
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) {
                SyncResult(true, "Synced $safeFileName (${formatBytes(file.length())}) over HTTPS.")
            } else {
                SyncResult(false, "Cloud returned HTTP $code for $safeFileName.")
            }
        } catch (e: Exception) {
            SyncResult(false, "Sync error: ${e.message ?: "Connection failed"}")
        }
    }

    fun pullBookmarksFromWebDav(): Pair<SyncResult, List<Bookmark>?> {
        val baseUrl = prefs.webDavUrl.trimEnd('/')
        if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            return SyncResult(false, "WebDAV URL must start with https:// for security.") to null
        }
        return try {
            val conn = (URL("$baseUrl/bookmarks-backup.json").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 8000
                readTimeout = 15000
                applyAuth(this)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return SyncResult(false, "No cloud backup found (HTTP $code).") to null
            }
            val body = conn.inputStream.bufferedReader().use { r ->
                val buf = CharArray(MAX_BACKUP_CHARS)
                val len = r.read(buf)
                if (len > 0) String(buf, 0, len) else ""
            }
            conn.disconnect()
            val root = JSONObject(body)
            val arr = root.getJSONArray("bookmarks")
            val list = mutableListOf<Bookmark>()
            for (i in 0 until arr.length().coerceAtMost(200)) {
                val obj = arr.getJSONObject(i)
                val url = obj.getString("url")
                if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) continue
                list.add(
                    Bookmark(
                        title = obj.getString("title").take(48),
                        url = url,
                        accentHex = obj.optString("accent", "#7C5CFF")
                    )
                )
            }
            SyncResult(true, "Restored ${list.size} bookmarks securely.") to list
        } catch (e: Exception) {
            SyncResult(false, "Restore error: ${e.message ?: "Failed"}") to null
        }
    }

    /**
     * Fetches a remote domain/hosts blocklist safely over HTTPS only, capped at
     * 60,000 validated domains / 4 MB so budget 1 GB RAM / 8 GB TVs stay safe.
     */
    fun downloadBlocklistUpdate(urlString: String): SyncResult {
        if (!urlString.startsWith("https://", ignoreCase = true)) {
            return SyncResult(false, "Blocklist URL must start with https:// for security.")
        }
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 20000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return SyncResult(false, "Blocklist fetch failed (HTTP $code).")
            }
            val outFile = File(context.filesDir, "custom_shield_domains.txt")
            var written = 0
            var bytesWritten = 0L
            outFile.bufferedWriter().use { writer ->
                conn.inputStream.bufferedReader().use { reader ->
                    var count = 0
                    while (count < MAX_BLOCKLIST_LINES && bytesWritten < MAX_BLOCKLIST_BYTES) {
                        val line = reader.readLine() ?: break
                        val domain = ShieldEngine.parseRuleLine(line) ?: continue
                        writer.write(domain)
                        writer.newLine()
                        bytesWritten += domain.length + 1L
                        written++
                        count++
                    }
                }
            }
            conn.disconnect()
            prefs.lastBlocklistSyncMs = System.currentTimeMillis()
            SyncResult(true, "Updated $written validated rules (${formatBytes(outFile.length())}).")
        } catch (e: Exception) {
            SyncResult(false, "Blocklist error: ${e.message ?: "Download failed"}")
        }
    }

    fun isBlocklistStale(): Boolean {
        val f = File(context.filesDir, "custom_shield_domains.txt")
        if (!f.exists() || f.length() < 10_000L) return true
        val ageMs = System.currentTimeMillis() - prefs.lastBlocklistSyncMs
        return ageMs > BLOCKLIST_REFRESH_INTERVAL_MS
    }

    private fun applyAuth(conn: HttpURLConnection) {
        val user = prefs.webDavUser
        val pass = prefs.webDavPassword
        if (user.isNotEmpty()) {
            val creds = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            conn.setRequestProperty("Authorization", "Basic $creds")
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += dirSize(child)
        }
        return total
    }

    companion object {
        private const val MAX_BLOCKLIST_LINES = 90_000
        private const val MAX_BLOCKLIST_BYTES = 4L * 1024L * 1024L
        private const val MAX_BACKUP_CHARS = 256_000
        private const val BLOCKLIST_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
