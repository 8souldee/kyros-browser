package com.kyros.browser.nuvio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Memory-safe poster loader tuned for 1 GB RAM Android TVs (12 MB LruCache + downsampling).
 */
object NuvioImageLoader {
    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(url: String?, target: ImageView, placeholderRes: Int) {
        target.setTag(url)
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) {
            target.setImageResource(placeholderRes)
            return
        }
        cache.get(url)?.let {
            target.setImageBitmap(it)
            return
        }
        target.setImageResource(placeholderRes)
        executor.execute {
            val bmp = fetchBitmap(url, reqWidth = 300, reqHeight = 450)
            if (bmp != null) {
                cache.put(url, bmp)
                mainHandler.post {
                    if (target.getTag() == url) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun fetchBitmap(urlString: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.inSampleSize = calculateInSampleSize(opts, reqWidth, reqHeight)
            opts.inJustDecodeBounds = false
            opts.inPreferredConfig = Bitmap.Config.RGB_565
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        }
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
