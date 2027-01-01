package com.ampiptv.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

sealed class ActivationResult {
    /** Cererea e la administrator, în așteptarea aprobării. */
    object Pending : ActivationResult()

    /** Dispozitiv aprobat; [accessActive] spune dacă abonamentul e activ. */
    data class Active(val accessActive: Boolean) : ActivationResult()

    object Revoked : ActivationResult()
    object UnknownDevice : ActivationResult()

    /** Lista pusă de administrator în panou, descărcată de pe server. */
    data class Playlist(val content: String) : ActivationResult()

    /** Aprobat, dar administratorul nu a pus încă lista. */
    object WaitingPlaylist : ActivationResult()

    data class Error(val message: String) : ActivationResult()
}

/**
 * Activarea ca înainte, pe serverul existent:
 *   POST /api/device/register  { deviceId, deviceSecret, deviceName,
 *                                ownerEmail, platform, mac }
 *     -> cererea apare în panoul administratorului, cu e-mailul utilizatorului
 *   GET  /api/device/status?deviceId=…  (antet X-Device-Secret)
 *     -> { status: "pending" } sau { status: "active", accessActive, … }
 * Apelurile sunt blocante: se rulează din fir de fundal.
 */
class ActivationClient(private val store: Store) {

    /**
     * Înregistrare / cerere de reactivare. Cu [reactivate]=true (butonul
     * „Reactivează contul” sau dispozitiv șters din panou) serverul pune
     * dispozitivul dezactivat ori rămas fără client înapoi în așteptarea
     * aprobării administratorului; fără aprobare nu se dă acces.
     */
    fun register(email: String, reactivate: Boolean = false): ActivationResult {
        return try {
            val conn = open("${Config.SERVER_BASE_URL}/api/device/register", "POST")
            val body = JSONObject().apply {
                put("deviceId", store.deviceId())
                put("deviceSecret", store.deviceSecret())
                put("deviceName", "AMPIPTV")
                put("ownerEmail", email.trim().lowercase())
                put("platform", "android-tv")
                put("mac", "")
                if (reactivate) put("reactivate", true)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val text = readBody(conn)
            conn.disconnect()
            when (status) {
                200, 201 -> {
                    val json = JSONObject(text)
                    when (json.optString("status")) {
                        "active" -> status()
                        "revoked" -> ActivationResult.Revoked
                        else -> ActivationResult.Pending
                    }
                }
                400 -> ActivationResult.Error(
                    JSONObject(text).optString("error", "Datele de activare nu sunt valide.")
                )
                409 -> ActivationResult.Error(
                    "Acest dispozitiv e deja înregistrat cu altă cheie. " +
                        "Spune-i administratorului Device ID-ul de pe ecran."
                )
                else -> ActivationResult.Error(
                    "Serverul a refuzat cererea de activare (HTTP $status). Încearcă din nou."
                )
            }
        } catch (_: Exception) {
            ActivationResult.Error(
                "Nu mă pot conecta la serverul de activare. Verifică internetul și încearcă din nou."
            )
        }
    }

    fun status(): ActivationResult {
        return try {
            val id = URLEncoder.encode(store.deviceId(), "UTF-8")
            val conn = open("${Config.SERVER_BASE_URL}/api/device/status?deviceId=$id", "GET")
            val status = conn.responseCode
            val text = readBody(conn)
            conn.disconnect()
            val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
            when {
                status == 200 && json.optString("status") == "active" ->
                    ActivationResult.Active(json.optBoolean("accessActive", false))
                status == 200 -> ActivationResult.Pending
                status == 403 && json.optString("status") == "revoked" ->
                    ActivationResult.Revoked
                status == 401 -> ActivationResult.UnknownDevice
                // Clientul asociat a fost șters din panou: ca dispozitivul
                // șters, se poate cere reactivarea din aplicație.
                status == 404 -> ActivationResult.UnknownDevice
                else -> ActivationResult.Error(
                    "Serverul de activare a răspuns cu HTTP $status. Încearcă din nou."
                )
            }
        } catch (_: Exception) {
            ActivationResult.Error(
                "Nu mă pot conecta la serverul de activare. Verifică internetul."
            )
        }
    }

    /**
     * Lista pusă de administrator în panou, ca la vechea aplicație:
     * GET /api/device/playlist?deviceId=… (antet X-Device-Secret)
     *   200 text M3U, 202 încă fără listă / în așteptare, 403 expirat/revocat.
     */
    fun downloadPlaylist(): ActivationResult {
        return try {
            val id = URLEncoder.encode(store.deviceId(), "UTF-8")
            val conn = open("${Config.SERVER_BASE_URL}/api/device/playlist?deviceId=$id", "GET")
            val status = conn.responseCode
            val text = readBody(conn)
            conn.disconnect()
            when {
                status == 200 && text.contains("#EXTM3U") ->
                    ActivationResult.Playlist(text)
                status == 202 -> ActivationResult.WaitingPlaylist
                status == 401 -> ActivationResult.UnknownDevice
                status == 403 -> {
                    val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
                    if (json.optString("status") == "revoked") ActivationResult.Revoked
                    else ActivationResult.Active(accessActive = false)
                }
                else -> ActivationResult.Error(
                    "Serverul a răspuns cu HTTP $status la descărcarea listei."
                )
            }
        } catch (_: Exception) {
            ActivationResult.Error(
                "Nu mă pot conecta la server pentru listă. Verifică internetul."
            )
        }
    }

    private fun open(url: String, method: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = Config.HTTP_TIMEOUT_MS
        conn.readTimeout = Config.HTTP_TIMEOUT_MS
        conn.setRequestProperty("X-Device-Secret", store.deviceSecret())
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.0 (Android TV)")
        if (method == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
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
