package com.ampiptv.app

import java.net.URI
import java.text.Normalizer

/**
 * Logică pură pentru varianta clasică Smart TV (fără dependențe Android,
 * testabilă unitar): grupuri/părinți din grupurile reale din playlist,
 * rânduri-antet de subsecțiune, insignă de calitate din nume, presetări
 * de buffer, nuanțe de temă albastru-argintiu, salt pe pagini, salt la
 * număr de canal, căutare rapidă și sortare A-Z.
 *
 * Listele pot avea mii de canale (grupuri de sute/mii, ca în video-ul
 * lui Manu): toate funcțiile de aici sunt O(n) sau mai bune și nu fac
 * muncă grea per rând afișat.
 */
object ClassicLogic {

    // ---------- canalul Info de pornire (doar TV) ----------

    /** tvg-id-ul canalului Info, prima intrare din lista servită. */
    const val INFO_TVG_ID = "ampiptv-info"

    /** Setare „Canal de pornire”: 0 = Info (implicit), 1 = ultimul canal. */
    val STARTUP_CHANNEL_MODES = listOf("Info", "Ultimul canal")

    fun startupChannelMode(index: Int): String =
        STARTUP_CHANNEL_MODES[index.coerceIn(0, STARTUP_CHANNEL_MODES.lastIndex)]

    fun isInfoChannel(channel: Channel?): Boolean =
        channel?.tvgId?.trim()?.lowercase() == INFO_TVG_ID

    /**
     * Canalul cu care pornește aplicația TV: Info în buclă (implicit,
     * cererea lui Manu) dacă există în listă, altfel ultimul canal
     * memorat; în modul „Ultimul canal” exact ca înainte. Null = lista
     * se deschide fără redare automată.
     */
    fun startupChannel(
        channels: List<Channel>,
        modeIndex: Int,
        lastChannelKey: String?
    ): Channel? {
        if (modeIndex == 0) {
            channels.firstOrNull { isInfoChannel(it) }?.let { return it }
        }
        return channels.firstOrNull { it.favoriteKey == lastChannelKey }
    }

    // ---------- canale virtuale 24/7: episodul următor automat ----------

    /** Sub atâtea secunde redate, un „final” e suspect (buclă de eroare). */
    const val VIRTUAL_QUICK_END_SECONDS = 60L

    /** Câte finaluri rapide consecutive tolerăm înainte de mesaj de eroare. */
    const val VIRTUAL_MAX_QUICK_ENDS = 3

    enum class VirtualEndAction { RELOAD_NEXT_EPISODE, STOP, SHOW_ERROR }

    /**
     * Decizia la finalul redării unui canal virtual. Episodul normal
     * (redat cel puțin [VIRTUAL_QUICK_END_SECONDS]) reîncarcă URL-ul
     * canalului și serverul dă episodul următor; filmele și canalele
     * obișnuite se opresc ca înainte. Finalurile suspect de rapide
     * (serverul dă mereu un episod aproape terminat / fișier stricat)
     * sunt numărate: după [VIRTUAL_MAX_QUICK_ENDS] consecutive arătăm
     * eroarea cu Reîncearcă, nu învârtim la nesfârșit.
     * Întoarce acțiunea și noul contor de finaluri rapide.
     */
    private val virtualOffsetRegex = Regex("\"offsetSecunde\"\\s*:\\s*(\\d+)")

    /**
     * Secunda de pornire în fișier din răspunsul JSON al canalului
     * virtual (intro sărit + offsetul curent din program), sau null
     * dacă răspunsul nu e valid. Aplicația face seek aici, pentru că
     * fragmentul #t din redirect nu e respectat de player.
     */
    fun virtualStartOffsetSeconds(json: String): Long? =
        virtualOffsetRegex.find(json)?.groupValues?.get(1)?.toLongOrNull()
            ?.coerceIn(0L, 86_400L)

    private val virtualEndRegex =
        Regex("\"sfarsitRedareSecunde\"\\s*:\\s*(\\d+)")

    /** Secunda din fișier la care se trece la episodul următor
     *  (înainte de genericul de final sărit), din JSON-ul canalului. */
    fun virtualPlaybackEndSeconds(json: String): Long? =
        virtualEndRegex.find(json)?.groupValues?.get(1)?.toLongOrNull()
            ?.coerceIn(0L, 86_400L)

    /** A ajuns redarea la finalul efectiv al episodului virtual? */
    fun shouldAdvanceVirtual(positionSeconds: Long,
                             endSeconds: Long?): Boolean =
        endSeconds != null && endSeconds > 0 &&
            positionSeconds >= endSeconds - 1

    /**
     * URL-ul canalului virtual cu momentul de program fixat (`la`).
     * Același `la` trebuie folosit și la cererea JSON (offset), și la
     * URL-ul media (redirect spre episod): altfel, la granița dintre
     * episoade, JSON-ul dă episodul următor, dar redirectul evaluat
     * „acum” dă tot episodul vechi și seek-ul cade în episodul greșit
     * (Andersen pe Thomson, 2026-12-31: următorul episod nu pornea).
     */
    fun virtualUrlWithLa(url: String, laIso: String): String {
        val separator = if (url.contains('?')) "&" else "?"
        return url + separator + "la=" +
            java.net.URLEncoder.encode(laIso, "UTF-8")
    }

    fun virtualEndAction(
        isVirtualChannel: Boolean,
        playedSeconds: Long,
        quickEndCount: Int
    ): Pair<VirtualEndAction, Int> {
        if (!isVirtualChannel) return VirtualEndAction.STOP to 0
        if (playedSeconds >= VIRTUAL_QUICK_END_SECONDS) {
            return VirtualEndAction.RELOAD_NEXT_EPISODE to 0
        }
        val next = quickEndCount + 1
        return if (next > VIRTUAL_MAX_QUICK_ENDS) {
            VirtualEndAction.SHOW_ERROR to next
        } else {
            VirtualEndAction.RELOAD_NEXT_EPISODE to next
        }
    }

    // ---------- grupuri și subsecțiuni reale din playlist ----------

    /** Un grup din panoul de grupuri: grup simplu sau părinte cu subgrupuri. */
    data class GroupEntry(
        val name: String,
        val count: Int,
        /** Grupurile reale din playlist care compun intrarea (1 sau mai multe). */
        val childGroups: List<String>
    ) {
        val isParent: Boolean get() = childGroups.size > 1
    }

    private val groupSeparators = listOf(" | ", " » ", " - ", " – ", ": ", " / ")

    /**
     * Împarte numele unui grup real în (părinte, subsecțiune), dacă are
     * separator: „România - Sport” -> („România”, „Sport”). Fără separator
     * întoarce (grup, null). Nu inventăm categorii: folosim doar ce e în listă.
     */
    fun splitGroup(group: String): Pair<String, String?> {
        val trimmed = group.trim()
        for (sep in groupSeparators) {
            val idx = trimmed.indexOf(sep)
            if (idx > 0 && idx + sep.length < trimmed.length) {
                return trimmed.substring(0, idx).trim() to
                    trimmed.substring(idx + sep.length).trim()
            }
        }
        return trimmed to null
    }

    /**
     * Intrările din panoul de grupuri, în ordinea din playlist, cu număr
     * de canale. Grupurile reale cu același părinte și subsecțiuni
     * („România - Generale”, „România - Sport”, …) se adună într-o singură
     * intrare-părinte („România”, total), iar subsecțiunile devin
     * rânduri-antet în lista de canale. Un grup singur cu separator rămâne
     * afișat cu numele lui complet.
     */
    fun groupEntries(channels: List<Channel>): List<GroupEntry> {
        // Numărăm o singură dată, în ordinea primei apariții.
        val counts = LinkedHashMap<String, Int>()
        for (channel in channels) {
            counts[channel.group] = (counts[channel.group] ?: 0) + 1
        }
        // Părinți cu cel puțin două subgrupuri reale distincte.
        val childrenByParent = LinkedHashMap<String, MutableList<String>>()
        for (group in counts.keys) {
            val (parent, sub) = splitGroup(group)
            if (sub != null) {
                childrenByParent.getOrPut(parent) { mutableListOf() } += group
            }
        }
        val parents = childrenByParent.filterValues { it.size > 1 }

        val entries = mutableListOf<GroupEntry>()
        val emittedParents = mutableSetOf<String>()
        for ((group, count) in counts) {
            val (parent, sub) = splitGroup(group)
            val children = if (sub != null) parents[parent] else null
            if (children != null) {
                if (emittedParents.add(parent)) {
                    entries += GroupEntry(
                        name = parent,
                        count = children.sumOf { counts[it] ?: 0 },
                        childGroups = children.toList()
                    )
                }
            } else {
                entries += GroupEntry(group, count, listOf(group))
            }
        }
        return entries
    }

    /**
     * Canalele unei intrări, grupate pe subsecțiuni (ordinea grupurilor
     * copil, în interior ordinea din playlist), ca antetele să nu se repete.
     */
    fun channelsForEntry(
        entry: GroupEntry,
        channelsByGroup: Map<String, List<Channel>>
    ): List<Channel> =
        entry.childGroups.flatMap { channelsByGroup[it].orEmpty() }

    /** Toate canalele, grupate pe grupuri în ordinea din playlist. */
    fun allChannelsGrouped(
        entries: List<GroupEntry>,
        channelsByGroup: Map<String, List<Channel>>
    ): List<Channel> = entries.flatMap { channelsForEntry(it, channelsByGroup) }

    /** Indexul canalelor pe grup, construit o singură dată per listă. */
    fun indexByGroup(channels: List<Channel>): Map<String, List<Channel>> {
        val map = LinkedHashMap<String, MutableList<Channel>>()
        for (channel in channels) {
            map.getOrPut(channel.group) { mutableListOf() } += channel
        }
        return map
    }

    // ---------- rânduri cu antete de subsecțiune ----------

    /** Rând din lista clasică: antet de subsecțiune sau canal (index în listă). */
    sealed class ListRow {
        data class Header(val title: String) : ListRow()
        data class Item(val channelIndex: Int) : ListRow()
    }

    /**
     * Construiește rândurile listei: antet înaintea fiecărei subsecțiuni,
     * doar dacă există cel puțin două subsecțiuni distincte (altfel antetul
     * ar repeta titlul panoului). Numerotarea canalelor rămâne continuă,
     * peste antete. [headerOf] întoarce subsecțiunea unui canal sau null.
     */
    fun buildRows(
        channels: List<Channel>,
        headerOf: (Channel) -> String?
    ): List<ListRow> {
        val headers = channels.map(headerOf)
        val distinct = headers.filterNotNull().distinct()
        if (distinct.size < 2) {
            return channels.indices.map { ListRow.Item(it) }
        }
        val rows = ArrayList<ListRow>(channels.size + distinct.size)
        var lastHeader: String? = null
        for ((index, header) in headers.withIndex()) {
            if (header != null && header != lastHeader) {
                rows += ListRow.Header(header)
                lastHeader = header
            }
            rows += ListRow.Item(index)
        }
        return rows
    }

    /** Subsecțiunea afișată ca antet pentru un canal din [entry]. */
    fun headerFor(entry: GroupEntry?, channel: Channel): String? {
        if (entry == null || !entry.isParent) {
            // „Toate canalele”: antetul e grupul real (sau părintele lui).
            if (entry == null) return splitGroup(channel.group).first
            return null
        }
        return splitGroup(channel.group).second ?: channel.group
    }

    // ---------- insignă de calitate din nume ----------

    private val qualityPatterns = listOf(
        "4K" to Regex("""(?i)(?<![A-Za-z0-9])(4K|UHD|2160p?)(?![A-Za-z0-9])"""),
        "fHD" to Regex("""(?i)(?<![A-Za-z0-9])(FHD|FULL\s?HD|1080p?)(?![A-Za-z0-9])"""),
        "HD" to Regex("""(?i)(?<![A-Za-z0-9])(HD|720p?)(?![A-Za-z0-9])"""),
        "SD" to Regex("""(?i)(?<![A-Za-z0-9])(SD|576p?|480p?)(?![A-Za-z0-9])""")
    )

    /** Insigna HD/fHD/SD/4K dedusă din numele canalului, sau null. */
    fun qualityBadge(name: String): String? {
        for ((badge, pattern) in qualityPatterns) {
            if (pattern.containsMatchIn(name)) return badge
        }
        return null
    }

    // ---------- setări reale: buffer, schimbare canal, temă ----------

    /**
     * Presetare de buffer aplicată real în Media3 (DefaultLoadControl):
     * min/max buffer, buffer pentru pornire și pentru reluare după blocaj.
     */
    data class BufferPreset(
        val label: String,
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val playbackBufferMs: Int,
        val rebufferMs: Int
    )

    // Buffer de pornire/reluare mic (1.2.9, fast-zap): imaginea apare
    // repede, min/max rămân generoase pentru stabilitate după pornire.
    // Implicitul e „Mediu”: pornire la 500ms buffer, reluare la 1000ms.
    // Eticheta arată milisecundele, ca în referința clasică a lui Manu.
    val BUFFER_PRESETS = listOf(
        BufferPreset("Rapid · 350 ms", 5_000, 15_000, 350, 700),
        BufferPreset("Mediu · 500 ms", 15_000, 30_000, 500, 1_000),
        BufferPreset("Mare · 1000 ms", 30_000, 60_000, 1_000, 2_000),
        BufferPreset("Foarte mare · 2000 ms", 60_000, 120_000, 2_000, 4_000)
    )

    fun bufferPreset(index: Int): BufferPreset =
        BUFFER_PRESETS[index.coerceIn(0, BUFFER_PRESETS.lastIndex)]

    /** Tipul de schimbare a canalului: ecran negru sau imagine înghețată. */
    val SWITCH_TYPES = listOf("Ecran negru", "Imagine înghețată")

    fun switchType(index: Int): String =
        SWITCH_TYPES[index.coerceIn(0, SWITCH_TYPES.lastIndex)]

    /** Nuanță de temă albastru-argintiu: nume + culoare accent (ARGB). */
    data class ThemeShade(val label: String, val accentArgb: Int)

    val THEME_SHADES = listOf(
        ThemeShade("Incolor", 0xFFF2F2F2.toInt()),
        ThemeShade("Albastru intens", 0xFF2E7CF6.toInt()),
        ThemeShade("Albastru gheață", 0xFF7FC4FF.toInt()),
        ThemeShade("Argintiu albastru", 0xFFA8C6E8.toInt())
    )

    fun themeShade(index: Int): ThemeShade =
        THEME_SHADES[index.coerceIn(0, THEME_SHADES.lastIndex)]

    /** Următorul index dintr-o listă de opțiuni, circular (◀ ▶ în setări). */
    fun cycleIndex(current: Int, delta: Int, size: Int): Int {
        if (size <= 0) return 0
        return ((current + delta) % size + size) % size
    }

    // ---------- navigare rapidă în liste mari ----------

    /** Salt pe pagină: mută selecția cu o pagină întreagă, limitat la listă. */
    fun pageIndex(current: Int, deltaPages: Int, pageSize: Int, size: Int): Int {
        if (size <= 0) return 0
        val page = pageSize.coerceAtLeast(1)
        return (current + deltaPages * page).coerceIn(0, size - 1)
    }

    /** Selecția următoare cu înfășurare la capete (Sus/Jos în listă). */
    fun wrapIndex(current: Int, delta: Int, size: Int): Int {
        if (size <= 0) return 0
        return ((current + delta) % size + size) % size
    }

    /**
     * Acumulează cifrele tastate pe telecomandă pentru saltul la număr de
     * canal (numerotare de la 1). Întoarce numărul format sau null dacă
     * cifra ar depăși mărimea listei și nu poate duce nicăieri.
     */
    fun appendDigit(current: Int, digit: Int, size: Int): Int? {
        if (digit !in 0..9 || size <= 0) return null
        val next = current * 10 + digit
        if (next == 0) return null
        // Acceptăm și numere care încă pot crește spre un canal valid
        // (ex. „5” urmat de „99” într-o listă de 599), dar nu peste listă
        // dacă deja nu mai poate fi prefix al unui număr valid.
        if (next > size && next / 10 > size) return null
        return next
    }

    /** Indexul (de la 0) pentru numărul tastat, sau null dacă e în afara listei. */
    fun numberToIndex(number: Int, size: Int): Int? =
        if (number in 1..size) number - 1 else null


    // ---------- titluri curate de afișat (fără URL/token) ----------

    /** Titlu de afișat + durată separată, curățate de sufixe brute. */
    data class DisplayTitle(val title: String, val durationLabel: String?)

    private val durationPattern =
        Regex("""\[(\d{1,2}:\d{2}(?::\d{2})?)\]""")
    private val urlSuffixPattern = Regex(
        """(?i)\s+-\s+\S*(?:\?|token=|://|/|\.(?:mp4|mkv|m3u8|avi|mov))\S*.*$"""
    )
    private val bareUrlPattern = Regex("""(?i)https?://\S+""")
    private val tokenPattern = Regex("""(?i)\S*token=\S+""")
    // Sufix tehnic lipit de titlu fără „ - ” (ex. „Coco (2017)
    // r2-video?token=…” afișat de playerele clasice): tot ce urmează
    // după primul fragment de tip rută/token/query dispare din afișare.
    private val technicalSuffixPattern = Regex(
        """(?i)(?:\s+[-–·|]\s*|\s+)(?:\S*(?:r2-(?:video|poster|subtitle)|token=|://)\S*|\S+\?\S*=\S*).*$"""
    )
    private val queryPattern = Regex("""\?\S+""")
    private val fileExtPattern =
        Regex("""(?i)\.(mp4|mkv|m3u8|avi|mov|wmv|ts)$""")
    private val displayTitleCache = HashMap<String, DisplayTitle>()

    /**
     * Curăță numele afișat în listă/info: scoate sufixele brute de
     * URL/token (ex. „Titlu [28:13] - r2-video?token=…” -> „Titlu”,
     * durata „28:13” separat), fără să atingă numele intern folosit
     * pentru favorite/sincronizare. Rezultatul e cache-uit pentru
     * derularea rapidă prin mii de rânduri.
     */
    fun cleanDisplayTitle(raw: String): DisplayTitle {
        displayTitleCache[raw]?.let { return it }
        val duration = durationPattern.find(raw)?.groupValues?.get(1)
        var title = raw
            .replace(durationPattern, " ")
            .replace(urlSuffixPattern, "")
            .replace(technicalSuffixPattern, "")
            .replace(bareUrlPattern, " ")
            .replace(tokenPattern, " ")
            .replace(queryPattern, "")
            .replace("%20", " ")
            .trim()
            .replace(fileExtPattern, "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', '·', '|')
        if (title.isBlank()) title = "Canal"
        val result = DisplayTitle(title, duration)
        if (displayTitleCache.size > 2000) displayTitleCache.clear()
        displayTitleCache[raw] = result
        return result
    }

    /**
     * Titlul programului EPG de afișat: playerele clasice arată uneori
     * numele fluxului (rută + token) în locul programului pentru
     * titlurile din catalog; în aplicația noastră nu afișăm niciodată
     * URL/token, doar titlul curat.
     */
    fun cleanProgrammeTitle(raw: String): String =
        cleanDisplayTitle(raw).title

    // ---------- butoane Stânga/Dreapta în lista de canale ----------

    /**
     * Ca în modelul clasic („L/R Buttons in Ch List”): 0 = derulare
     * rapidă pe pagini, 1 = schimbă grupul. Alegerea e a utilizatorului,
     * din Setările clasice.
     */
    val LR_BUTTON_MODES = listOf(
        "Derulare rapidă (pagini)",
        "Schimbă grupul"
    )

    fun lrButtonMode(index: Int): String =
        LR_BUTTON_MODES[index.coerceIn(0, LR_BUTTON_MODES.lastIndex)]

    // ---------- fără categorie adulți în interfață ----------

    private val adultPattern = Regex(
        """(?i)(?<![A-Za-z0-9])(XXX|18\+|adult|adults|porn|porno|erotic|erotica|sex)(?![A-Za-z0-9])"""
    )

    /**
     * Grup/categorie de adulți (XXX etc.). Manu nu pune programe de adulți
     * și nu vrea control parental: dacă lista din panou ar conține totuși
     * o astfel de categorie, o filtrăm complet din interfață.
     */
    fun isAdultGroup(group: String): Boolean = adultPattern.containsMatchIn(group)

    /** Scoate canalele din grupuri de adulți; restul rămâne în ordinea listei. */
    fun filterAdult(channels: List<Channel>): List<Channel> =
        channels.filterNot { isAdultGroup(it.group) }

    // ---------- căutare și sortare ----------

    /** Normalizare pentru căutare: fără diacritice/majuscule. */
    fun normalizeForSearch(raw: String): String {
        val decomposed = Normalizer.normalize(raw.trim().lowercase(), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{Mn}+"), "")
    }

    /**
     * Căutare rapidă în mii de canale: potrivire pe nume normalizat
     * (fără diacritice), toate cuvintele trebuie să apară. Se rulează în
     * fundal, cu debounce; rezultatele sunt limitate pentru afișare.
     */
    fun searchChannels(
        channels: List<Channel>,
        query: String,
        limit: Int = 1000
    ): List<Channel> {
        val words = normalizeForSearch(query).split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val result = ArrayList<Channel>()
        for (channel in channels) {
            val name = normalizeForSearch(channel.name)
            if (words.all { name.contains(it) }) {
                result += channel
                if (result.size >= limit) break
            }
        }
        return result
    }

    /** Sortare A-Z după nume normalizat (fără diacritice la început). */
    fun sortAz(channels: List<Channel>): List<Channel> =
        channels.sortedBy { normalizeForSearch(it.name) }

    // ---------- fast-zap: pornire adaptivă + preîncărcare vecini ----------

    /** Plafon inițial de calitate pentru pornire rapidă live. */
    data class AdaptiveStart(
        val maxWidth: Int,
        val maxHeight: Int,
        val maxBitrate: Int,
        val rampDelayMs: Long
    )

    /**
     * La canalele live obișnuite pornim pe variantă cel mult HD
     * (1280×720, 3 Mbps) ca prima imagine să apară repede, apoi după
     * [AdaptiveStart.rampDelayMs] plafonul se ridică și playerul urcă
     * singur la Full HD dacă sursa îl oferă. Filmele/VOD și canalele
     * virtuale nu sunt plafonate (seek/auto-advance neatins).
     */
    fun adaptiveStart(isLive: Boolean, isVirtualChannel: Boolean): AdaptiveStart? =
        if (isLive && !isVirtualChannel) {
            AdaptiveStart(1280, 720, 3_000_000, 2_500L)
        } else {
            null
        }

    /** Vecinii de preîncărcat: următorul întâi, apoi anteriorul. */
    fun neighborIndices(current: Int, size: Int): List<Int> {
        if (size <= 1 || current !in 0 until size) return emptyList()
        return listOf(wrapIndex(current, 1, size), wrapIndex(current, -1, size))
            .filter { it != current }
            .distinct()
    }

    /**
     * Preîncărcăm doar vecini live HLS obișnuiți: fără canale virtuale
     * (programul lor e pe server), fără filme și fără fluxuri continue
     * fără manifest (ar descărca la nesfârșit).
     */
    fun shouldPrefetch(
        isLive: Boolean,
        isVirtualChannel: Boolean,
        url: String
    ): Boolean {
        if (!isLive || isVirtualChannel) return false
        val value = url.trim().lowercase()
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            return false
        }
        val path = value.substringBefore('?').substringBefore('#')
        return path.endsWith(".m3u8") || path.contains("/playlist") ||
            value.contains("output=m3u8") || value.contains("type=m3u8")
    }

    /**
     * Din manifestul HLS alege URI-ul de încălzit: la master playlist
     * varianta cu bitrate cel mai apropiat sub 3 Mbps (cea pe care o
     * alege pornirea adaptivă), altfel ultimul segment din media
     * playlist (live edge). Rezolvă relativ la [baseUrl].
     */
    fun prefetchUriFromManifest(manifest: String, baseUrl: String): String? {
        val lines = manifest.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.toList()
        var bestVariant: String? = null
        var bestBandwidth = -1L
        var lowestVariant: String? = null
        var lowestBandwidth = Long.MAX_VALUE
        var lastSegment: String? = null
        var pendingBandwidth: Long? = null
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) -> {
                    pendingBandwidth = Regex("(?i)BANDWIDTH=(\\d+)")
                        .find(line)?.groupValues?.get(1)?.toLongOrNull()
                }
                line.startsWith("#") -> Unit
                else -> {
                    val bandwidth = pendingBandwidth
                    if (bandwidth != null) {
                        if (bandwidth < lowestBandwidth) {
                            lowestBandwidth = bandwidth
                            lowestVariant = line
                        }
                        if (bandwidth in 1..3_000_000 && bandwidth > bestBandwidth) {
                            bestBandwidth = bandwidth
                            bestVariant = line
                        }
                        pendingBandwidth = null
                    } else {
                        lastSegment = line
                    }
                }
            }
        }
        val chosen = bestVariant ?: lowestVariant ?: lastSegment ?: return null
        return try {
            URI(baseUrl).resolve(chosen).toString()
        } catch (_: Exception) {
            chosen.takeIf {
                it.startsWith("http://", true) || it.startsWith("https://", true)
            }
        }
    }

    // ---------- setări clasice suplimentare (reale) ----------

    /** Formate de imagine din discul circular (sus). */
    val ASPECT_MODES = listOf("Normal", "Umple ecranul", "Zoom")

    fun aspectMode(index: Int): String =
        ASPECT_MODES[index.coerceIn(0, ASPECT_MODES.lastIndex)]

    /** Culori pentru textul EPG (galben deschis implicit, ca referința clasică). */
    data class EpgTextColor(val label: String, val argb: Int)

    val EPG_TEXT_COLORS = listOf(
        EpgTextColor("Galben deschis", 0xFFFFE9A8.toInt()),
        EpgTextColor("Argintiu", 0xFFE8E8E8.toInt()),
        EpgTextColor("Alb", 0xFFFFFFFF.toInt()),
        EpgTextColor("Albastru gheață", 0xFFBFE3FF.toInt())
    )

    fun epgTextColor(index: Int): EpgTextColor =
        EPG_TEXT_COLORS[index.coerceIn(0, EPG_TEXT_COLORS.lastIndex)]

    /**
     * Grupul următor/anterior pentru ◀ ▶ în listă (modul „Schimbă
     * grupul”): grupurile reale + Favorite la final, circular.
     * Întoarce indexul în [groupNames] sau groupNames.size = Favorite.
     */
    fun nextGroupIndex(
        currentTitle: String?,
        groupNames: List<String>,
        favoritesTitle: String,
        delta: Int
    ): Int {
        val total = groupNames.size + 1
        val current = when (currentTitle) {
            favoritesTitle -> groupNames.size
            else -> groupNames.indexOfFirst { it == currentTitle }
        }
        return if (current < 0) {
            if (delta > 0) 0 else total - 1
        } else {
            wrapIndex(current, delta, total)
        }
    }

    /**
     * Reîncărcarea automată a listei e scadentă? (la pornire se face
     * mereu dacă e pe Auto; periodic doar după interval.)
     */
    fun autoReloadDue(
        enabled: Boolean,
        lastReloadMs: Long,
        nowMs: Long,
        intervalMs: Long
    ): Boolean = enabled &&
        (lastReloadMs <= 0L || nowMs - lastReloadMs >= intervalMs)

    /**
     * Ecranul rămâne treaz cât timp se redă video (sau se încarcă
     * pentru redare): fără asta, screensaverul Fire TV intră peste
     * imagine deși canalul continuă să funcționeze (bug raportat de
     * Manu). La pauză/final/fără canal, comportamentul normal revine.
     * [playbackState]: 2 = buffering, 3 = ready (Player.STATE_*).
     */
    fun shouldKeepScreenOn(
        hasChannel: Boolean,
        playWhenReady: Boolean,
        playbackState: Int
    ): Boolean = hasChannel && playWhenReady &&
        (playbackState == 2 || playbackState == 3)

    /** Indexul ultimului canal memorat în listă, sau -1 dacă nu mai există. */
    fun indexOfKey(channels: List<Channel>, key: String?): Int {
        if (key.isNullOrBlank()) return -1
        return channels.indexOfFirst { it.favoriteKey == key }
    }
}
