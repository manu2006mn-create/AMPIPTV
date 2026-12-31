package com.ampiptv.app

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Actualizare din interiorul aplicației (Android TV).
 *
 * Mecanism de versiune, simplu și fără secrete: la fiecare lansare se
 * cresc împreună `versionCode`/`versionName` din `app/build.gradle.kts`
 * și fișierul `version-android.json` din rădăcina repo-ului (același
 * commit). Aplicația citește fișierul de pe GitHub (raw) și compară
 * `versionCode`-ul cu cel instalat; dacă e mai mare, oferă descărcarea
 * APK-ului universal din release-ul de test și pornirea instalatorului.
 *
 * Atenție semnătură: build-urile CI actuale sunt semnate cu cheia debug
 * generată în CI, care se poate schimba între build-uri. Dacă Android
 * refuză instalarea peste versiunea veche („semnătură incompatibilă”),
 * trebuie dezinstalată întâi versiunea veche — până când proiectul
 * trece la un keystore stabil păstrat ca secret în GitHub Actions
 * (vezi README). Nu se generează și nu se urcă secrete din aplicație.
 */
object UpdateChecker {

    // Întâi fișierul din release (generat automat dacă workflow-ul pregătit
    // e instalat manual), altfel cel din repo, crescut manual la lansare.
    val VERSION_URLS = listOf(
        "https://github.com/manu2006mn-create/AMPIPTV/releases/download/" +
            "test-aplicatie-noua/version-android.json",
        "https://raw.githubusercontent.com/manu2006mn-create/AMPIPTV/main/version-android.json"
    )
    // Fișierul de update depinde de variantă: standard descarcă
    // AMPIPTV-universal.apk, legacy (Android TV 9) descarcă
    // AMPIPTV-legacy.apk, ca televizorul vechi să nu primească pachetul
    // pe care instalatorul lui îl refuză.
    val APK_FILE_NAME: String = BuildConfig.UPDATE_APK_FILE_NAME
    val APK_URL: String =
        "https://github.com/manu2006mn-create/AMPIPTV/releases/download/" +
            "test-aplicatie-noua/" + APK_FILE_NAME

    data class RemoteVersion(val versionCode: Int, val versionName: String)

    /** Citește {"versionCode":3,"versionName":"1.2.0"} fără dependențe. */
    fun parseVersionJson(json: String): RemoteVersion? {
        val code = Regex(""""versionCode"\s*:\s*(\d+)""")
            .find(json)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val name = Regex(""""versionName"\s*:\s*"([^"]*)"""")
            .find(json)?.groupValues?.get(1)?.ifBlank { null } ?: code.toString()
        return RemoteVersion(code, name)
    }

    fun isNewer(remote: RemoteVersion, installedVersionCode: Int): Boolean =
        remote.versionCode > installedVersionCode

    /** Descarcă fișierul de versiune. Rulează pe fir de fundal. */
    fun fetchRemoteVersion(): RemoteVersion? {
        for (url in VERSION_URLS) {
            fetchVersionFrom(url)?.let { return it }
        }
        return null
    }

    private fun fetchVersionFrom(url: String): RemoteVersion? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.2 (Android TV)")
        conn.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            return parseVersionJson(text)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Descarcă APK-ul universal în cache-ul privat al aplicației.
     * [onProgress] primește 0..100 sau -1 dacă mărimea e necunoscută.
     * Rulează pe fir de fundal.
     */
    fun downloadApk(target: File, onProgress: (Int) -> Unit) {
        target.parentFile?.mkdirs()
        val conn = URL(APK_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.2 (Android TV)")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(
                            if (total > 0) ((done * 100) / total).toInt() else -1
                        )
                    }
                }
            }
            if (done == 0L) throw IllegalStateException("Fișier gol")
        } finally {
            conn.disconnect()
        }
    }
}
