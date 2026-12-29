package com.ampiptv.app

import android.content.Context
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/**
 * Stocare locală: playlistul (fișier privat), URL-ul sursă pentru
 * reîmprospătare, favoritele și identitatea dispozitivului.
 * URL-ul playlistului poate conține credențiale: nu se loghează niciodată.
 */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("ampiptv", Context.MODE_PRIVATE)
    private val playlistFile = File(context.filesDir, "playlist.m3u")

    fun hasPlaylist(): Boolean = playlistFile.exists() && playlistFile.length() > 0

    fun readPlaylist(): String? =
        if (hasPlaylist()) playlistFile.readText(Charsets.UTF_8) else null

    fun savePlaylist(content: String, sourceUrl: String?) {
        playlistFile.writeText(content, Charsets.UTF_8)
        prefs.edit().apply {
            if (sourceUrl != null) putString(KEY_PLAYLIST_URL, sourceUrl)
            apply()
        }
    }

    fun playlistUrl(): String? = prefs.getString(KEY_PLAYLIST_URL, null)

    fun clearPlaylist() {
        playlistFile.delete()
        prefs.edit().remove(KEY_PLAYLIST_URL).apply()
    }

    fun favorites(): MutableSet<String> =
        (prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet()).toMutableSet()

    fun setFavorite(key: String, favorite: Boolean) {
        val set = favorites()
        if (favorite) set.add(key) else set.remove(key)
        prefs.edit().putStringSet(KEY_FAVORITES, set).apply()
    }

    /**
     * Identitatea proprie a aplicației noi, generată la prima pornire.
     * Serverul actual acceptă doar dispozitive aprobate din vechiul sistem;
     * vezi README pentru ajustarea de server necesară.
     */
    fun deviceId(): String {
        var id = prefs.getString(KEY_DEVICE_ID, null)
        if (id.isNullOrBlank()) {
            id = "amp-" + UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }
        return id
    }

    fun deviceSecret(): String {
        var secret = prefs.getString(KEY_DEVICE_SECRET, null)
        if (secret.isNullOrBlank()) {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            secret = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_DEVICE_SECRET, secret).apply()
        }
        return secret
    }

    companion object {
        private const val KEY_PLAYLIST_URL = "playlist_url"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_SECRET = "device_secret"
    }
}
