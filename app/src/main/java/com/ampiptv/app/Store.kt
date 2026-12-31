package com.ampiptv.app

import android.content.Context
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/** Statistici locale de redare pentru un canal („Cele mai vizionate”). */
data class PlayStat(val count: Int, val lastPlayedAt: Long)

/**
 * Stocare locală: playlistul (fișier privat), URL-ul sursă pentru
 * reîmprospătare, favoritele, istoricul de redare și identitatea
 * dispozitivului.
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
     * Istoric local „Cele mai vizionate”: pentru fiecare canal redat,
     * numărul de redări și momentul ultimei redări. Cheia e aceeași ca la
     * favorite (nume + adresă), deci supraviețuiește reîmprospătării listei.
     * Se salvează ca set de șiruri „cheie:număr:ultimaRedare”.
     */
    fun playHistory(): Map<String, PlayStat> {
        val raw = prefs.getStringSet(KEY_HISTORY, emptySet()) ?: emptySet()
        val result = mutableMapOf<String, PlayStat>()
        for (entry in raw) {
            val parts = entry.split(":")
            if (parts.size != 3) continue
            val count = parts[1].toIntOrNull() ?: continue
            val last = parts[2].toLongOrNull() ?: continue
            if (count > 0) result[parts[0]] = PlayStat(count, last)
        }
        return result
    }

    fun recordPlay(key: String) {
        val history = playHistory().toMutableMap()
        val old = history[key]
        history[key] = PlayStat(
            count = (old?.count ?: 0) + 1,
            lastPlayedAt = System.currentTimeMillis()
        )
        // Păstrăm doar cele mai relevante intrări, ca setul să nu crească la nesfârșit.
        val trimmed = history.entries
            .sortedWith(compareByDescending<Map.Entry<String, PlayStat>> { it.value.count }
                .thenByDescending { it.value.lastPlayedAt })
            .take(MAX_HISTORY_ENTRIES)
        val encoded = trimmed.mapTo(mutableSetOf()) {
            "${it.key}:${it.value.count}:${it.value.lastPlayedAt}"
        }
        prefs.edit().putStringSet(KEY_HISTORY, encoded).apply()
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    /**
     * Decalaj de sincronizare a subtitrării externe, memorat per titlu
     * (după nume, ca să supraviețuiască schimbării adresei/tokenului).
     * Pozitiv = traducerea apare mai devreme; negativ = mai târziu.
     * Implicit 0; intervalul e limitat la ±10 secunde în interfață.
     */
    fun subtitleOffsetMs(title: String): Long =
        prefs.getLong(subtitleOffsetKey(title), 0L)

    fun setSubtitleOffsetMs(title: String, offsetMs: Long) {
        prefs.edit()
            .putLong(subtitleOffsetKey(title), offsetMs.coerceIn(-10_000L, 10_000L))
            .apply()
    }

    private fun subtitleOffsetKey(title: String): String =
        "subtitle_offset_" + title.trim().lowercase().hashCode().toString()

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

    // ---------- cache ghid TV (EPG XMLTV) ----------

    private val epgFile = File(context.filesDir, "epg.xml")

    /** Ghidul salvat local (XML decomprimat), dacă există. */
    fun readEpgCache(): ByteArray? =
        if (epgFile.exists() && epgFile.length() > 0) {
            try { epgFile.readBytes() } catch (_: Exception) { null }
        } else null

    fun saveEpgCache(xml: ByteArray, sourceUrl: String) {
        try {
            epgFile.writeBytes(xml)
            prefs.edit()
                .putString(KEY_EPG_SOURCE, sourceUrl)
                .putLong(KEY_EPG_FETCHED_AT, System.currentTimeMillis())
                .apply()
        } catch (_: Exception) {
            // Cache-ul e opțional: ghidul rămâne în memorie pentru sesiune.
        }
    }

    fun epgSourceUrl(): String? = prefs.getString(KEY_EPG_SOURCE, null)

    fun epgFetchedAt(): Long = prefs.getLong(KEY_EPG_FETCHED_AT, 0L)

    /** Când a amânat utilizatorul actualizarea („Mai târziu”). */
    fun updateSnoozedAt(): Long = prefs.getLong(KEY_UPDATE_SNOOZED_AT, 0L)

    fun snoozeUpdate() {
        prefs.edit().putLong(KEY_UPDATE_SNOOZED_AT, System.currentTimeMillis()).apply()
    }

    // ---------- varianta clasică Smart TV: setări reale + ultimul canal ----------

    /** Indexul presetării de buffer (vezi ClassicLogic.BUFFER_PRESETS). */
    fun bufferPresetIndex(): Int = prefs.getInt(KEY_BUFFER_PRESET, 1)
    fun setBufferPresetIndex(index: Int) {
        prefs.edit().putInt(KEY_BUFFER_PRESET, index).apply()
    }

    /** 0 = ecran negru, 1 = imagine înghețată la schimbarea canalului. */
    fun switchTypeIndex(): Int = prefs.getInt(KEY_SWITCH_TYPE, 1)
    fun setSwitchTypeIndex(index: Int) {
        prefs.edit().putInt(KEY_SWITCH_TYPE, index).apply()
    }

    /** Reîncărcare automată listă la pornire + periodic (implicit Auto). */
    fun reloadOnStart(): Boolean = prefs.getBoolean(KEY_RELOAD_ON_START, true)
    fun setReloadOnStart(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RELOAD_ON_START, enabled).apply()
    }

    /** Indexul nuanței de temă albastru-argintiu. */
    fun themeShadeIndex(): Int = prefs.getInt(KEY_THEME_SHADE, 0)
    fun setThemeShadeIndex(index: Int) {
        prefs.edit().putInt(KEY_THEME_SHADE, index).apply()
    }

    /**
     * Butoane Stânga/Dreapta în listă: 0 pagini, 1 schimbă grupul.
     * Implicit 1 („Schimbă grupul”), ca în referința lui Manu:
     * telecomanda Thomson nu are taste colorate pentru grupuri.
     */
    fun lrButtonsIndex(): Int = prefs.getInt(KEY_LR_BUTTONS, 1)
    fun setLrButtonsIndex(index: Int) {
        prefs.edit().putInt(KEY_LR_BUTTONS, index).apply()
    }

    /** Ghidul TV (EPG) pornit/oprit din setări (implicit pornit). */
    fun epgEnabled(): Boolean = prefs.getBoolean(KEY_EPG_ENABLED, true)
    fun setEpgEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_EPG_ENABLED, enabled).apply()
    }

    /** Format imagine din discul circular: 0 Normal, 1 Umple, 2 Zoom. */
    fun aspectModeIndex(): Int = prefs.getInt(KEY_ASPECT_MODE, 0)
    fun setAspectModeIndex(index: Int) {
        prefs.edit().putInt(KEY_ASPECT_MODE, index).apply()
    }

    /** Rată de reîmprospătare afișaj automată după cadrajul canalului. */
    fun displayRefreshAuto(): Boolean =
        prefs.getBoolean(KEY_DISPLAY_REFRESH_AUTO, true)
    fun setDisplayRefreshAuto(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DISPLAY_REFRESH_AUTO, enabled).apply()
    }

    /** Culoarea textului EPG (index în ClassicLogic.EPG_TEXT_COLORS). */
    fun epgTextColorIndex(): Int = prefs.getInt(KEY_EPG_TEXT_COLOR, 0)
    fun setEpgTextColorIndex(index: Int) {
        prefs.edit().putInt(KEY_EPG_TEXT_COLOR, index).apply()
    }

    /** Pornire automată la boot/trezire (implicit pornită). */
    fun autostartOnBoot(): Boolean =
        prefs.getBoolean(KEY_AUTOSTART_ON_BOOT, true)
    fun setAutostartOnBoot(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOSTART_ON_BOOT, enabled).apply()
    }

    /** Când s-a reîncărcat lista ultima dată (0 = niciodată). */
    fun lastPlaylistReloadAt(): Long =
        prefs.getLong(KEY_LAST_PLAYLIST_RELOAD, 0L)
    fun markPlaylistReloaded() {
        prefs.edit()
            .putLong(KEY_LAST_PLAYLIST_RELOAD, System.currentTimeMillis())
            .apply()
    }

    /**
     * Canal de pornire pe TV: 0 = Info în buclă (implicit, cererea lui
     * Manu), 1 = ultimul canal redat.
     */
    fun startupChannelIndex(): Int = prefs.getInt(KEY_STARTUP_CHANNEL, 0)
    fun setStartupChannelIndex(index: Int) {
        prefs.edit().putInt(KEY_STARTUP_CHANNEL, index).apply()
    }

    /** Ultimul canal redat (cheie + grup), pentru pornire direct pe el. */
    fun lastChannelKey(): String? = prefs.getString(KEY_LAST_CHANNEL, null)
    fun lastChannelGroup(): String? = prefs.getString(KEY_LAST_GROUP, null)
    fun saveLastChannel(key: String, group: String) {
        prefs.edit()
            .putString(KEY_LAST_CHANNEL, key)
            .putString(KEY_LAST_GROUP, group)
            .apply()
    }

    companion object {
        private const val MAX_HISTORY_ENTRIES = 200
        private const val KEY_EPG_SOURCE = "epg_source"
        private const val KEY_EPG_FETCHED_AT = "epg_fetched_at"
        private const val KEY_UPDATE_SNOOZED_AT = "update_snoozed_at"
        private const val KEY_PLAYLIST_URL = "playlist_url"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_HISTORY = "play_history"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_SECRET = "device_secret"
        private const val KEY_OWNER_EMAIL = "owner_email"
        private const val KEY_APPROVED = "approved"
        private const val KEY_BUFFER_PRESET = "buffer_preset"
        private const val KEY_SWITCH_TYPE = "switch_type"
        private const val KEY_RELOAD_ON_START = "reload_on_start"
        private const val KEY_THEME_SHADE = "theme_shade"
        private const val KEY_EPG_ENABLED = "epg_enabled"
        private const val KEY_LR_BUTTONS = "lr_buttons"
        private const val KEY_LAST_CHANNEL = "last_channel_key"
        private const val KEY_LAST_GROUP = "last_channel_group"
        private const val KEY_ASPECT_MODE = "aspect_mode"
        private const val KEY_DISPLAY_REFRESH_AUTO = "display_refresh_auto"
        private const val KEY_EPG_TEXT_COLOR = "epg_text_color"
        private const val KEY_AUTOSTART_ON_BOOT = "autostart_on_boot"
        private const val KEY_LAST_PLAYLIST_RELOAD = "last_playlist_reload"
        private const val KEY_STARTUP_CHANNEL = "startup_channel"
        private val UUID_PATTERN = Regex(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$"
        )
    }
}
