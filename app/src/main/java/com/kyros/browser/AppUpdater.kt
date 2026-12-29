package com.kyros.browser

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateRelease(
    val tagName: String,
    val versionName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val notes: String
)

/**
 * Lightweight, HTTPS-only in-app updater powered by GitHub Releases.
 * Downloads the persistently signed release APK into app cache and launches
 * Android's native in-place package installer via FileProvider.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/8souldee/kyros-browser/releases/latest"

    fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = normalizeVersion(remote)
        val cParts = normalizeVersion(current)
        val len = maxOf(rParts.size, cParts.size)
        for (i in 0 until len) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv > cv) return true
            if (rv < cv) return false
        }
        return false
    }

    private fun normalizeVersion(raw: String): List<Int> {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }
    }

    fun fetchLatestRelease(): UpdateRelease? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KyrosBrowser-Updater")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            if (tag.isBlank()) return null

            val assets = json.optJSONArray("assets") ?: return null
            var apkUrl = ""
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val dl = asset.optString("browser_download_url", "")
                if (name.endsWith(".apk", ignoreCase = true) &&
                    !name.contains("-debug", ignoreCase = true) &&
                    dl.startsWith("https://", ignoreCase = true)
                ) {
                    apkUrl = dl
                    apkSize = asset.optLong("size", 0L)
                    break
                }
            }
            if (apkUrl.isBlank()) return null

            UpdateRelease(
                tagName = tag,
                versionName = tag.removePrefix("v").removePrefix("V"),
                apkUrl = apkUrl,
                apkSizeBytes = apkSize,
                notes = json.optString("body", "").take(300)
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun checkCanInstallPackages(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!activity.packageManager.canRequestPackageInstalls()) {
                Toast.makeText(
                    activity,
                    "Allow Kyros to install updates, then tap Update again",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(intent)
                } catch (_: Exception) {
                }
                return false
            }
        }
        return true
    }

    fun downloadApk(
        activity: Activity,
        release: UpdateRelease,
        onProgress: (Int) -> Unit
    ): Result<File> {
        if (!release.apkUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Insecure update URL"))
        }
        var conn: HttpURLConnection? = null
        return try {
            val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { it.delete() }
            val outFile = File(updatesDir, "kyros-update-${release.versionName}.apk")

            conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "KyrosBrowser-Updater")
            }
            if (conn.responseCode !in 200..299) {
                return Result.failure(IllegalStateException("HTTP ${conn.responseCode}"))
            }

            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (!outFile.exists() || outFile.length() < 100_000L) {
                outFile.delete()
                return Result.failure(IllegalStateException("Incomplete APK download"))
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun launchInstaller(activity: Activity, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }
}
