package com.kyros.browser

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.util.Locale

enum class CachePolicy(val label: String, val posterDiskCapMb: Long) {
    MINIMAL("Minimal (Save Storage)", 10L),
    BALANCED("Balanced (Auto-Trim)", 32L),
    HIGH_SPEED("High Speed", 64L)
}

/**
 * Unified, predictable cache manager across WebView, Nuvio posters, and temp files.
 * Keeps 8 GB Android TVs and 1 GB RAM devices stable with automatic LRU trimming.
 */
object KyrosCacheManager {

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return true
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return am.isLowRamDevice || mi.totalMem <= 1_400L * 1024L * 1024L
    }

    fun posterMemoryBudgetBytes(context: Context): Int =
        if (isLowRamDevice(context)) 8 * 1024 * 1024 else 24 * 1024 * 1024

    fun posterDiskDir(context: Context): File =
        File(context.cacheDir, "kyros_posters").apply { mkdirs() }

    fun totalCacheBytes(context: Context): Long = dirSize(context.cacheDir)

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    fun trimDiskCacheIfNeeded(context: Context, policy: CachePolicy) {
        val capBytes = policy.posterDiskCapMb * 1024L * 1024L
        val dir = posterDiskDir(context)
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= capBytes) break
            val sz = f.length()
            if (f.delete()) {
                total -= sz
            }
        }
    }

    fun clearAllSafeCaches(context: Context) {
        try {
            posterDiskDir(context).deleteRecursively()
        } catch (_: Exception) {
        }
        try {
            context.cacheDir.listFiles()?.forEach { child ->
                if (child.name != "WebView" && child.name != "org.chromium.android_webview") {
                    child.deleteRecursively()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { sum += dirSize(it) }
        return sum
    }
}
