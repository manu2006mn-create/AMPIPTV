package com.ampiptv.app

enum class Section { LIVE, MOVIES, SERIES }

data class Channel(
    val name: String,
    val url: String,
    val group: String,
    val logo: String?,
    val tvgId: String?,
    val section: Section,
    val userAgent: String? = null,
    val referer: String? = null,
    /** Subtitrare externă (WebVTT) din atributul `subtitles="..."` sau
     *  din `#EXTVLCOPT:sub-file=...`, pentru filmele din catalog. */
    val subtitleUrl: String? = null,
    /** Canal virtual 24/7 (episoade în buclă de pe serverul nostru):
     *  la finalul episodului aplicația reîncarcă același URL și
     *  serverul dă episodul următor. Filmele nu au acest marcaj. */
    val isVirtualChannel: Boolean = false
) {
    /** Cheie stabilă pentru favorite, fără a depinde doar de tvg-id. */
    val favoriteKey: String get() = (name.lowercase() + "|" + url).hashCode().toString()
}

/**
 * Parser M3U robust, fără dependențe Android (testabil unitar).
 * - atribute #EXTINF: tvg-id, tvg-name, tvg-logo, group-title, subtitles
 *   (cu sau fără ghilimele)
 * - numele canalului: după prima virgulă aflată în afara ghilimelelor
 * - #EXTGRP ca grup implicit, #EXTVLCOPT pentru User-Agent/Referer și
 *   sub-file (subtitrare externă)
 * - ordinea din playlist este păstrată
 */
object M3uParser {

    private val attrRegex = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|([^\s,]+))""")
    private val episodeRegex = Regex("""(?i)\bS\d{1,2}\s?E\d{1,3}\b""")

    fun parse(content: String): List<Channel> {
        val channels = mutableListOf<Channel>()
        var pendingAttrs: Map<String, String> = emptyMap()
        var pendingName: String? = null
        var pendingGroup: String? = null
        var pendingUserAgent: String? = null
        var pendingReferer: String? = null
        var pendingSubtitleUrl: String? = null
        var hasPending = false

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val rest = line.substringAfter(':', "")
                    val comma = commaOutsideQuotes(rest)
                    val head = if (comma >= 0) rest.substring(0, comma) else rest
                    pendingName = if (comma >= 0) rest.substring(comma + 1).trim() else null
                    pendingAttrs = attrRegex.findAll(head).associate { m ->
                        m.groupValues[1].lowercase() to
                            (m.groupValues[2].ifEmpty { m.groupValues[3] })
                    }
                    pendingGroup = null
                    pendingUserAgent = null
                    pendingReferer = null
                    pendingSubtitleUrl = null
                    hasPending = true
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    pendingGroup = line.substringAfter(':').trim()
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val opt = line.substringAfter(':').trim()
                    val key = opt.substringBefore('=').trim().lowercase()
                    val value = opt.substringAfter('=', "").trim()
                    when (key) {
                        "http-user-agent" -> pendingUserAgent = value
                        "http-referrer", "http-referer" -> pendingReferer = value
                        "sub-file" -> pendingSubtitleUrl = value
                    }
                }
                line.startsWith("#") -> Unit // alte directive: ignorate
                else -> {
                    val url = line
                    if (!hasPending) {
                        // URL fără #EXTINF: îl păstrăm cu nume derivat din adresă.
                        channels += makeChannel(
                            name = url.substringAfterLast('/').substringBefore('?')
                                .ifBlank { "Canal" },
                            url = url, attrs = emptyMap(), group = null,
                            userAgent = null, referer = null, subtitleUrl = null
                        )
                    } else {
                        val name = pendingName?.ifBlank { null }
                            ?: pendingAttrs["tvg-name"]?.ifBlank { null }
                            ?: "Canal"
                        channels += makeChannel(
                            name = name, url = url, attrs = pendingAttrs,
                            group = pendingGroup,
                            userAgent = pendingUserAgent, referer = pendingReferer,
                            subtitleUrl = pendingSubtitleUrl
                        )
                    }
                    hasPending = false
                    pendingAttrs = emptyMap()
                    pendingName = null
                    pendingGroup = null
                    pendingUserAgent = null
                    pendingReferer = null
                    pendingSubtitleUrl = null
                }
            }
        }
        return channels
    }

    private fun makeChannel(
        name: String,
        url: String,
        attrs: Map<String, String>,
        group: String?,
        userAgent: String?,
        referer: String?,
        subtitleUrl: String?
    ): Channel {
        val finalGroup = attrs["group-title"]?.ifBlank { null }
            ?: group?.ifBlank { null }
            ?: "General"
        return Channel(
            name = name,
            url = url,
            group = finalGroup,
            logo = attrs["tvg-logo"]?.ifBlank { null },
            tvgId = attrs["tvg-id"]?.ifBlank { null },
            section = classify(name, finalGroup, url),
            userAgent = userAgent,
            referer = referer,
            // Atributul din #EXTINF are prioritate; #EXTVLCOPT:sub-file
            // e rezerva. Doar adrese http(s), ca playerul să nu primească
            // căi locale sau valori goale din playlisturi străine.
            subtitleUrl = listOf(attrs["subtitles"], attrs["subtitle"], subtitleUrl)
                .firstOrNull { candidate ->
                    val value = candidate?.trim().orEmpty()
                    value.startsWith("http://", true) ||
                        value.startsWith("https://", true)
                }?.trim(),
            // Marcaj explicit din playlist (amp-virtual="1") sau ruta
            // cunoscută a canalelor virtuale de pe server: /canal/<id>.
            isVirtualChannel = attrs["amp-virtual"]?.trim()?.lowercase()
                in setOf("1", "true", "yes", "da") ||
                isVirtualChannelUrl(url)
        )
    }

    /** Separare Live / Filme / Seriale după grup, nume și extensie. */
    fun classify(name: String, group: String, url: String): Section {
        val g = group.lowercase()
        val n = name.lowercase()
        val path = url.substringBefore('?').lowercase()
        val isVodFile = path.endsWith(".mp4") || path.endsWith(".mkv") ||
            path.endsWith(".avi") || path.endsWith(".mov") || path.endsWith(".wmv")

        val seriesWords = listOf("seriale", "series", "serial", "sezon", "season")
        val movieWords = listOf("filme", "movies", "movie", "film", "vod", "cinema")

        if (episodeRegex.containsMatchIn(name)) return Section.SERIES
        if (seriesWords.any { g.contains(it) }) return Section.SERIES
        if (movieWords.any { g.contains(it) }) return Section.MOVIES
        if (isVodFile) {
            return if (seriesWords.any { n.contains(it) }) Section.SERIES else Section.MOVIES
        }
        return Section.LIVE
    }

    private val virtualChannelPath =
        Regex("(?i)^/canal/[a-z0-9-]+(\\.m3u8)?$")

    /** URL de canal virtual 24/7: http(s) cu calea /canal/<id>. */
    fun isVirtualChannelUrl(url: String): Boolean {
        val value = url.trim()
        if (!value.startsWith("http://", true) &&
            !value.startsWith("https://", true)
        ) return false
        val afterScheme = value.substringAfter("://")
        val path = "/" + afterScheme.substringAfter('/', "")
            .substringBefore('?').substringBefore('#')
        return virtualChannelPath.matches(path)
    }

    /**
     * Adresele ghidului TV (XMLTV) din antetul `#EXTM3U`:
     * `url-tvg`, `x-tvg-url` sau `tvg-url`. Valoarea poate conține mai
     * multe adrese separate prin virgulă; le întoarcem pe cele http(s),
     * în ordine, fără duplicate.
     */
    fun epgUrls(content: String): List<String> {
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            if (!line.startsWith("#EXTM3U", ignoreCase = true)) return emptyList()
            val attrs = attrRegex.findAll(line).associate { m ->
                m.groupValues[1].lowercase() to
                    (m.groupValues[2].ifEmpty { m.groupValues[3] })
            }
            val raw = attrs["url-tvg"] ?: attrs["x-tvg-url"] ?: attrs["tvg-url"]
                ?: return emptyList()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
                .distinct()
        }
        return emptyList()
    }

    private fun commaOutsideQuotes(s: String): Int {
        var inQuotes = false
        for (i in s.indices) {
            when (s[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) return i
            }
        }
        return -1
    }
}
