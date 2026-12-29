package com.ampiptv.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Descărcări simple HTTP, fără logarea adreselor (pot conține credențiale). */
object Net {

    fun downloadText(url: String): String {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = Config.HTTP_TIMEOUT_MS
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.0 (Android TV)")
        return conn
    }
}

/** Cache mic de logo-uri, cu descărcare în fundal. */
object LogoCache {
    private val cache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val pool = Executors.newFixedThreadPool(4)

    fun load(url: String, onReady: (Bitmap) -> Unit) {
        cache.get(url)?.let { onReady(it); return }
        pool.execute {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8_000
                conn.readTimeout = 8_000
                conn.setRequestProperty("User-Agent", "AMPIPTV/1.0 (Android TV)")
                conn.inputStream.use { input ->
                    val bmp = BitmapFactory.decodeStream(input)
                    if (bmp != null) {
                        cache.put(url, bmp)
                        onReady(bmp)
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
                // Logo lipsă: rândul rămâne cu inițiala canalului.
            }
        }
    }
}
