package com.kyros.browser.nuvio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.kyros.browser.CachePolicy
import com.kyros.browser.KyrosCacheManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Two-tier poster loader (adaptive RAM LruCache + bounded disk cache) tuned for
 * both 1 GB RAM Android TVs and high-DPI phones/tablets.
 */
object NuvioImageLoader {
    @Volatile
    private var cache: LruCache<String, Bitmap>? = null
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun getMemCache(context: Context): LruCache<String, Bitmap> {
        cache?.let { return it }
        val maxBytes = KyrosCacheManager.posterMemoryBudgetBytes(context)
        return object : LruCache<String, Bitmap>(maxBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }.also { cache = it }
    }

    fun trimMemory() {
        cache?.evictAll()
    }

    fun load(url: String?, target: ImageView, placeholderRes: Int, policy: CachePolicy = CachePolicy.BALANCED) {
        val ctx = target.context.applicationContext
        target.setTag(url)
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) {
            target.setImageResource(placeholderRes)
            return
        }
        val mem = getMemCache(ctx)
        mem.get(url)?.let {
            target.setImageBitmap(it)
            return
        }
        target.setImageResource(placeholderRes)
        executor.execute {
            val diskFile = File(KyrosCacheManager.posterDiskDir(ctx), sha256Short(url) + ".img")
            val bmp = decodeFromDisk(diskFile, 300, 450) ?: fetchAndSave(url, diskFile, 300, 450, ctx, policy)
            if (bmp != null) {
                mem.put(url, bmp)
                mainHandler.post {
                    if (target.getTag() == url) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun decodeFromDisk(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            file.setLastModified(System.currentTimeMillis())
            val bytes = file.readBytes()
            decodeSampled(bytes, reqWidth, reqHeight)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchAndSave(
        urlString: String,
        diskFile: File,
        reqWidth: Int,
        reqHeight: Int,
        context: Context,
        policy: CachePolicy
    ): Bitmap? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) {
                diskFile.writeBytes(bytes)
                KyrosCacheManager.trimDiskCacheIfNeeded(context, policy)
            }
            decodeSampled(bytes, reqWidth, reqHeight)
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampled(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        opts.inSampleSize = calculateInSampleSize(opts, reqWidth, reqHeight)
        opts.inJustDecodeBounds = false
        opts.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun calculateInSampleSize(opts: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        val (h, w) = opts.outHeight to opts.outWidth
        if (h > reqHeight || w > reqWidth) {
            val halfH = h / 2
            val halfW = w / 2
            while ((halfH / inSampleSize) >= reqHeight && (halfW / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }
}
