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
     * Identitatea dispozitivului, generată la prima pornire, în formatul
     * acceptat de serverul de activare existent (UUID simplu, ca înainte).
     * Identitățile vechi cu prefix „amp-” se înlocuiesc automat, pentru că
     * serverul nu le-a înregistrat niciodată.
     */
    fun deviceId(): String {
        var id = prefs.getString(KEY_DEVICE_ID, null)
        if (id.isNullOrBlank() || !UUID_PATTERN.matches(id)) {
            id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }
        return id
    }

    fun ownerEmail(): String? = prefs.getString(KEY_OWNER_EMAIL, null)

    fun saveOwnerEmail(email: String) {
        prefs.edit().putString(KEY_OWNER_EMAIL, email.trim().lowercase()).apply()
    }

    /** Aprobarea confirmată de server, păstrată ca aplicația să pornească
     *  direct în canale chiar dacă serverul nu răspunde momentan. */
    fun isApprovedCached(): Boolean = prefs.getBoolean(KEY_APPROVED, false)

    fun saveApproved(approved: Boolean) {
        prefs.edit().putBoolean(KEY_APPROVED, approved).apply()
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
        private const val KEY_OWNER_EMAIL = "owner_email"
        private const val KEY_APPROVED = "approved"
        private val UUID_PATTERN = Regex(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$"
        )
    }
}
