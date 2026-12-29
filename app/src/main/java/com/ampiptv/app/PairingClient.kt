package com.ampiptv.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

sealed class PairingResult {
    data class Code(val code: String, val expiresAtMs: Long) : PairingResult()
    data class Playlist(val url: String) : PairingResult()
    object Waiting : PairingResult()
    object Expired : PairingResult()
    data class Error(val message: String) : PairingResult()
}

/**
 * Client de asociere TV prin cod, pe serverul Cloudflare existent.
 * Contract:
 *   POST /api/pairings                -> 201 { code, expiresAt }
 *   GET  /api/pairings/:code/playlist -> 202 așteptare, 200 { playlistUrl } o dată, 404 expirat
 * Identitatea dispozitivului se trimite în anteturile X-Device-Id / X-Device-Secret.
 * Apelurile sunt blocante: se rulează din fir de fundal.
 */
class PairingClient(private val store: Store) {

    fun createCode(): PairingResult {
        return try {
            val conn = open("${Config.SERVER_BASE_URL}/api/pairings", "POST")
            val code = conn.responseCode
            val body = readBody(conn)
            conn.disconnect()
            when {
                code == 201 || code == 200 -> {
                    val json = JSONObject(body)
                    val pairingCode = json.optString("code")
                    val expiresAt = json.optLong("expiresAt", 0L)
                    if (pairingCode.length == 6 && pairingCode.all { it.isDigit() }) {
                        PairingResult.Code(pairingCode, expiresAt)
                    } else {
                        PairingResult.Error("Serverul a trimis un cod invalid.")
                    }
                }
                code == 401 || code == 403 -> PairingResult.Error(
                    "Dispozitivul nu e aprobat sau abonamentul e inactiv. " +
                        "Verifică activarea în Setări sau vorbește cu administratorul."
                )
                code == 404 -> PairingResult.Error(
                    "Asocierea prin cod nu este activă pe server. " +
                        "Poți adăuga lista manual, cu butonul de mai jos."
                )
                else -> PairingResult.Error(
                    "Serverul a refuzat crearea codului (HTTP $code). " +
                        "Încearcă din nou sau adaugă lista manual."
                )
            }
        } catch (_: Exception) {
            PairingResult.Error(
                "Nu mă pot conecta la serverul de asociere. " +
                    "Verifică internetul sau adaugă lista manual."
            )
        }
    }

    fun pollPlaylist(code: String): PairingResult {
        return try {
            val conn = open("${Config.SERVER_BASE_URL}/api/pairings/$code/playlist", "GET")
            val status = conn.responseCode
            val body = readBody(conn)
            conn.disconnect()
            when (status) {
                202 -> PairingResult.Waiting
                200 -> {
                    val url = JSONObject(body).optString("playlistUrl")
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        PairingResult.Playlist(url)
                    } else {
                        PairingResult.Error("Lista primită nu are o adresă validă.")
                    }
                }
                404 -> PairingResult.Expired
                else -> PairingResult.Error("Serverul de asociere a răspuns cu HTTP $status.")
            }
        } catch (_: Exception) {
            // Eroare temporară de rețea: continuăm polling-ul până la expirare.
            PairingResult.Waiting
        }
    }

    private fun open(url: String, method: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = Config.HTTP_TIMEOUT_MS
        conn.readTimeout = Config.HTTP_TIMEOUT_MS
        conn.setRequestProperty("X-Device-Id", store.deviceId())
        conn.setRequestProperty("X-Device-Secret", store.deviceSecret())
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.0 (Android TV)")
        if (method == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
        }
        return conn
    }

    private fun readBody(conn: HttpURLConnection): String {
        val stream = try {
            conn.inputStream
        } catch (_: Exception) {
            conn.errorStream
        } ?: return ""
        return stream.bufferedReader(Charsets.UTF_8).readText()
    }
}
