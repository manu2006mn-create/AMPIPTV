package com.ampiptv.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/** Un program din ghidul TV (XMLTV), cu ore în epoch millis (UTC intern). */
data class EpgProgramme(
    val channelId: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val description: String?
) {
    fun isNow(nowMs: Long): Boolean = nowMs in startMs until stopMs

    /** Fracția scursă din program (0..1), pentru bara de progres. */
    fun progress(nowMs: Long): Float {
        val span = stopMs - startMs
        if (span <= 0) return 0f
        return ((nowMs - startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Index EPG în memorie: programe grupate pe canalul XMLTV, sortate după
 * ora de început, plus hărți de potrivire (id exact, id normalizat, nume
 * afișat normalizat) către canalele din playlist.
 */
class EpgIndex(
    private val programmesByChannel: Map<String, List<EpgProgramme>>,
    private val channelIdByExact: Map<String, String>,
    private val channelIdByNormalized: Map<String, String>,
    val channelCount: Int,
    val programmeCount: Int
) {
    /**
     * Cache de potrivire canal playlist -> canal XMLTV. Lista clasică
     * derulează rapid prin mii de canale: după prima potrivire (încălzită
     * în fundal la încărcarea ghidului), lookup-ul din bind e O(1), fără
     * normalizări/regex per rând.
     */
    private val matchCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val noMatch = "\u0000none"

    /** Canalul XMLTV potrivit pentru un canal din playlist, dacă există. */
    fun channelIdFor(channel: Channel): String? {
        val cacheKey = (channel.tvgId ?: "") + "|" + channel.name
        matchCache[cacheKey]?.let { return if (it == noMatch) null else it }
        val result = channelIdForUncached(channel)
        matchCache[cacheKey] = result ?: noMatch
        return result
    }

    private fun channelIdForUncached(channel: Channel): String? {
        val tvgId = channel.tvgId?.trim()?.lowercase()
        if (!tvgId.isNullOrEmpty()) {
            channelIdByExact[tvgId]?.let { return it }
        }
        // Potrivire după nume normalizat / tvg-id normalizat:
        // fără diacritice, majuscule, punctuație sau sufixe HD/UHD etc.
        val keys = listOfNotNull(
            channel.tvgId?.let { Epg.normalize(it) },
            Epg.normalize(channel.name)
        )
        for (key in keys) {
            if (key.isNotEmpty()) channelIdByNormalized[key]?.let { return it }
        }
        return null
    }

    fun programmesFor(channel: Channel): List<EpgProgramme> {
        val id = channelIdFor(channel) ?: return emptyList()
        return programmesByChannel[id].orEmpty()
    }

    /** Programul curent, prin căutare binară în programele sortate. */
    fun nowProgramme(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgramme? {
        val list = programmesFor(channel)
        var lo = 0
        var hi = list.size - 1
        var candidate: EpgProgramme? = null
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val programme = list[mid]
            if (programme.startMs <= nowMs) {
                candidate = programme
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return candidate?.takeIf { it.isNow(nowMs) }
    }

    fun nextProgramme(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgramme? {
        val list = programmesFor(channel)
        var lo = 0
        var hi = list.size - 1
        var candidate: EpgProgramme? = null
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val programme = list[mid]
            if (programme.startMs > nowMs) {
                candidate = programme
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return candidate
    }

    /** Programele care se suprapun cu intervalul dat (de ex. ziua locală). */
    fun programmesBetween(channel: Channel, fromMs: Long, toMs: Long): List<EpgProgramme> =
        programmesFor(channel).filter { it.stopMs > fromMs && it.startMs < toMs }
}

/**
 * EPG real XMLTV.
 *
 * Sursa, în ordine:
 * 1. antetul playlistului M3U (`url-tvg` / `x-tvg-url` / `tvg-url` din
 *    `#EXTM3U`), dacă administratorul a pus unul în lista din panou;
 * 2. altfel ghidul public gratuit pentru România de la epgshare01
 *    (proiect comunitar, fișier XMLTV .gz regenerat zilnic):
 *    https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz
 *    Verificat la 2026-12-29: răspunde 200, ~370 de canale românești,
 *    programe cu offset de fus orar. Ghidurile gata făcute iptv-org
 *    (iptv-org.github.io/epg/…) nu mai sunt publicate din 2023 (404),
 *    deci nu sunt folosite. Fără credențiale, fără surse piratate.
 *
 * Parsarea e un scaner XML simplu, fără dependențe Android (testabil
 * unitar), gândit pentru fișiere mari: ține doar programele din
 * fereastra [-12h, +72h] față de acum, ca memoria să rămână mică.
 */
object Epg {

    const val FALLBACK_URL =
        "https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz"
    const val FALLBACK_NAME = "ghid public epgshare01 (România)"
    const val PLAYLIST_SOURCE_NAME = "ghidul din playlist (url-tvg)"

    /** Reîmprospătare la pornire dacă ghidul salvat e mai vechi de atât. */
    const val MAX_AGE_MS = 6L * 60 * 60 * 1000

    private const val WINDOW_PAST_MS = 12L * 60 * 60 * 1000
    private const val WINDOW_FUTURE_MS = 72L * 60 * 60 * 1000
    private const val MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024
    private const val MAX_XML_BYTES = 96 * 1024 * 1024

    /** Sursele de încercat, în ordine, pentru un playlist dat. */
    fun sourcesFor(playlistContent: String?): List<String> {
        val fromPlaylist = playlistContent?.let { M3uParser.epgUrls(it) }.orEmpty()
        return if (fromPlaylist.isNotEmpty()) fromPlaylist else listOf(FALLBACK_URL)
    }

    fun sourceName(url: String): String =
        if (url == FALLBACK_URL) FALLBACK_NAME else PLAYLIST_SOURCE_NAME

    /**
     * Normalizare pentru potrivire: fără diacritice/majuscule/punctuație,
     * fără sufix de țară (.ro etc.) și fără sufixe HD/UHD/FHD/SD/4K.
     * Ex.: „Antena.Stars.HD.ro”, „Antena Stars” și „antena stars hd”
     * ajung toate „antenastars”.
     */
    fun normalize(raw: String): String {
        var s = raw.trim().lowercase()
        s = s.replace("&amp;", " and ").replace("&", " and ")
        // Sufix de țară tip .ro / .hu la finalul id-ului.
        s = s.replace(Regex("""\.[a-z]{2}$"""), "")
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (c in decomposed) {
            when {
                c in 'a'..'z' || c in '0'..'9' -> sb.append(c)
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                else -> Unit // punctuație/spații: eliminate
            }
        }
        var result = sb.toString()
        var changed = true
        while (changed) {
            changed = false
            for (suffix in listOf("uhd", "fhd", "hd", "sd", "4k")) {
                if (result.endsWith(suffix) && result.length > suffix.length + 2) {
                    result = result.dropLast(suffix.length)
                    changed = true
                }
            }
        }
        return result
    }

    /**
     * Ora XMLTV: „20261229150000 -0600” (cu offset), fără offset (UTC,
     * conform specificației) sau forme scurte „202612291500”.
     * Întoarce epoch millis sau null dacă nu se poate citi.
     */
    fun parseXmltvTime(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split(Regex("""\s+"""))
        val digits = parts[0].filter { it.isDigit() }
        if (digits.length < 12) return null
        fun num(from: Int, len: Int): Int? =
            digits.substring(from, from + len).toIntOrNull()
        val year = num(0, 4) ?: return null
        val month = num(4, 2) ?: return null
        val day = num(6, 2) ?: return null
        val hour = num(8, 2) ?: return null
        val minute = num(10, 2) ?: return null
        val second = if (digits.length >= 14) num(12, 2) ?: 0 else 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 ||
            minute !in 0..59 || second !in 0..60
        ) return null

        var offsetMinutes = 0
        val offsetRaw = parts.getOrNull(1)?.trim().orEmpty()
        if (offsetRaw.isNotEmpty()) {
            val sign = when {
                offsetRaw.startsWith("-") -> -1
                offsetRaw.startsWith("+") -> 1
                else -> return null
            }
            val offsetDigits = offsetRaw.drop(1).filter { it.isDigit() }
            if (offsetDigits.length < 3) return null
            val padded = offsetDigits.padStart(4, '0')
            val oh = padded.substring(0, 2).toIntOrNull() ?: return null
            val om = padded.substring(2, 4).toIntOrNull() ?: return null
            offsetMinutes = sign * (oh * 60 + om)
        }

        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(year, month - 1, day, hour, minute, second)
        // Ora scrisă e în fusul offset-ului: UTC = ora scrisă - offset.
        return cal.timeInMillis - offsetMinutes * 60_000L
    }

    /** Parsează un document XMLTV întreg și construiește indexul. */
    fun parse(xml: String, nowMs: Long = System.currentTimeMillis()): EpgIndex {
        val windowStart = nowMs - WINDOW_PAST_MS
        val windowEnd = nowMs + WINDOW_FUTURE_MS

        val displayNames = mutableMapOf<String, MutableList<String>>()
        val programmes = mutableMapOf<String, MutableList<EpgProgramme>>()

        var currentChannelId: String? = null
        var currentProgramme: ProgrammeBuilder? = null
        // Eticheta al cărei text îl colectăm acum (display-name/title/desc).
        var captureTag: String? = null
        val captureText = StringBuilder()

        var i = 0
        val n = xml.length
        while (i < n) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) break
            if (captureTag != null && lt > i) {
                captureText.append(xml, i, lt)
            }
            // Comentarii / CDATA / declarații: sărite, dar textul CDATA
            // contează dacă suntem în interiorul unei etichete capturate.
            if (xml.startsWith("<!--", lt)) {
                val end = xml.indexOf("-->", lt + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            if (xml.startsWith("<![CDATA[", lt)) {
                val end = xml.indexOf("]]>", lt + 9)
                if (captureTag != null) {
                    captureText.append(xml, lt + 9, if (end < 0) n else end)
                }
                i = if (end < 0) n else end + 3
                continue
            }
            val gt = findTagEnd(xml, lt)
            if (gt < 0) break
            val inside = xml.substring(lt + 1, gt).trim()
            i = gt + 1
            if (inside.isEmpty() || inside.startsWith("?") || inside.startsWith("!")) {
                continue
            }
            val closing = inside.startsWith("/")
            val selfClosing = !closing && inside.endsWith("/")
            val body = inside.removePrefix("/").removeSuffix("/").trim()
            val tag = body.substringBefore(' ').substringBefore('\t')
                .substringBefore('\n').lowercase()
            val attrsText = body.substring(tag.length)

            when {
                closing -> {
                    when (tag) {
                        "display-name" -> {
                            val id = currentChannelId
                            if (id != null && captureTag == tag) {
                                val name = decodeEntities(captureText.toString()).trim()
                                if (name.isNotEmpty()) {
                                    displayNames.getOrPut(id) { mutableListOf() } += name
                                }
                            }
                            captureTag = null
                        }
                        "title" -> {
                            if (captureTag == tag) {
                                currentProgramme?.title =
                                    decodeEntities(captureText.toString()).trim()
                            }
                            captureTag = null
                        }
                        "desc" -> {
                            if (captureTag == tag) {
                                val desc = decodeEntities(captureText.toString()).trim()
                                if (desc.isNotEmpty()) {
                                    currentProgramme?.description = desc.take(400)
                                }
                            }
                            captureTag = null
                        }
                        "channel" -> currentChannelId = null
                        "programme" -> {
                            val p = currentProgramme
                            currentProgramme = null
                            if (p != null) {
                                val start = p.startMs
                                val stop = p.stopMs
                                val title = p.title
                                if (start != null && stop != null && stop > start &&
                                    !title.isNullOrBlank() &&
                                    stop > windowStart && start < windowEnd
                                ) {
                                    programmes.getOrPut(p.channelId) { mutableListOf() } +=
                                        EpgProgramme(
                                            p.channelId, start, stop, title, p.description
                                        )
                                }
                            }
                        }
                    }
                }
                tag == "channel" -> {
                    currentChannelId = attr(attrsText, "id")?.let { decodeEntities(it) }
                    if (selfClosing) currentChannelId = null
                }
                tag == "programme" -> {
                    val channelId = attr(attrsText, "channel")?.let { decodeEntities(it) }
                    currentProgramme = if (channelId.isNullOrBlank()) null else
                        ProgrammeBuilder(
                            channelId = channelId,
                            startMs = parseXmltvTime(attr(attrsText, "start")),
                            stopMs = parseXmltvTime(attr(attrsText, "stop"))
                        )
                    if (selfClosing) currentProgramme = null
                }
                tag == "display-name" && currentChannelId != null && !selfClosing -> {
                    captureTag = tag
                    captureText.setLength(0)
                }
                tag == "title" && currentProgramme != null && !selfClosing -> {
                    // Doar primul titlu contează (pot exista mai multe limbi).
                    if (currentProgramme?.title.isNullOrBlank()) {
                        captureTag = tag
                        captureText.setLength(0)
                    }
                }
                tag == "desc" && currentProgramme != null && !selfClosing -> {
                    if (currentProgramme?.description.isNullOrBlank()) {
                        captureTag = tag
                        captureText.setLength(0)
                    }
                }
            }
        }

        val sorted = programmes.mapValues { (_, list) ->
            list.sortedBy { it.startMs }
        }
        val byExact = mutableMapOf<String, String>()
        val byNormalized = mutableMapOf<String, String>()
        val allIds = (sorted.keys + displayNames.keys)
        for (id in allIds) {
            byExact.putIfAbsent(id.lowercase(), id)
            val normalizedId = normalize(id)
            if (normalizedId.isNotEmpty()) byNormalized.putIfAbsent(normalizedId, id)
            for (name in displayNames[id].orEmpty()) {
                val normalizedName = normalize(name)
                if (normalizedName.isNotEmpty()) {
                    byNormalized.putIfAbsent(normalizedName, id)
                }
            }
        }
        return EpgIndex(
            programmesByChannel = sorted,
            channelIdByExact = byExact,
            channelIdByNormalized = byNormalized,
            channelCount = allIds.size,
            programmeCount = sorted.values.sumOf { it.size }
        )
    }

    private class ProgrammeBuilder(
        val channelId: String,
        val startMs: Long?,
        val stopMs: Long?
    ) {
        var title: String? = null
        var description: String? = null
    }

    /** Sfârșitul etichetei, ținând cont de ghilimelele atributelor. */
    private fun findTagEnd(xml: String, lt: Int): Int {
        var quote: Char? = null
        var i = lt + 1
        while (i < xml.length) {
            val c = xml[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return i
            }
            i++
        }
        return -1
    }

    private fun attr(attrsText: String, name: String): String? {
        // Atributele XMLTV sunt simple: nume="valoare" sau nume='valoare'.
        var searchFrom = 0
        while (true) {
            val idx = attrsText.indexOf(name, searchFrom, ignoreCase = true)
            if (idx < 0) return null
            val beforeOk = idx == 0 || attrsText[idx - 1].isWhitespace()
            var j = idx + name.length
            while (j < attrsText.length && attrsText[j].isWhitespace()) j++
            if (beforeOk && j < attrsText.length && attrsText[j] == '=') {
                j++
                while (j < attrsText.length && attrsText[j].isWhitespace()) j++
                if (j < attrsText.length && (attrsText[j] == '"' || attrsText[j] == '\'')) {
                    val quote = attrsText[j]
                    val end = attrsText.indexOf(quote, j + 1)
                    if (end >= 0) return attrsText.substring(j + 1, end)
                }
                return null
            }
            searchFrom = idx + name.length
        }
    }

    fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '&') {
                val semi = text.indexOf(';', i + 1)
                if (semi in (i + 1)..(i + 10)) {
                    val entity = text.substring(i + 1, semi)
                    val decoded: String? = when (entity) {
                        "amp" -> "&"
                        "lt" -> "<"
                        "gt" -> ">"
                        "quot" -> "\""
                        "apos" -> "'"
                        else -> {
                            val code = when {
                                entity.startsWith("#x", ignoreCase = true) ->
                                    entity.drop(2).toIntOrNull(16)
                                entity.startsWith("#") ->
                                    entity.drop(1).toIntOrNull()
                                else -> null
                            }
                            code?.takeIf { it in 1..0x10FFFF }
                                ?.let { String(Character.toChars(it)) }
                        }
                    }
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    // ---------- descărcare + decomprimare ----------

    /**
     * Descarcă ghidul (XML sau XML.GZ) și întoarce octeții XML.
     * Rulează pe fir de fundal. Adresa nu se loghează (poate fi din
     * playlist, cu parametri proprii).
     */
    fun downloadXml(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AMPIPTV/1.1 (Android TV)")
        // Fără gzip de transport: decomprimăm noi fișierul .gz, dacă e cazul.
        conn.setRequestProperty("Accept-Encoding", "identity")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val raw = readCapped(conn.inputStream, MAX_DOWNLOAD_BYTES)
            return gunzipIfNeeded(raw)
        } finally {
            conn.disconnect()
        }
    }

    /** Decomprimă dacă octeții sunt gzip (magic 1f 8b), altfel îi lasă. */
    fun gunzipIfNeeded(raw: ByteArray): ByteArray {
        val isGzip = raw.size >= 2 &&
            raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
        if (!isGzip) return raw
        return readCapped(GZIPInputStream(ByteArrayInputStream(raw)), MAX_XML_BYTES)
    }

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray {
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (out.size() + read > maxBytes) {
                    throw IllegalStateException("Ghidul TV e prea mare.")
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}
