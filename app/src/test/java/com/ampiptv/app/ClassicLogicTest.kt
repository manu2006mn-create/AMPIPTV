package com.ampiptv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicLogicTest {

    private fun ch(name: String, group: String) = Channel(
        name = name,
        url = "http://example.invalid/${name.hashCode()}",
        group = group,
        logo = null,
        tvgId = null,
        section = Section.LIVE
    )

    @Test
    fun `grupurile cu acelasi parinte se aduna cu total`() {
        val channels = listOf(
            ch("A", "România - Generale"),
            ch("B", "România - Sport"),
            ch("C", "România - Sport"),
            ch("D", "Germania"),
            ch("E", "Filme")
        )
        val entries = ClassicLogic.groupEntries(channels)
        assertEquals(listOf("România", "Germania", "Filme"), entries.map { it.name })
        assertEquals(3, entries[0].count)
        assertTrue(entries[0].isParent)
        assertEquals(
            listOf("România - Generale", "România - Sport"),
            entries[0].childGroups
        )
    }

    @Test
    fun `grup singur cu separator ramane cu numele complet`() {
        val entries = ClassicLogic.groupEntries(listOf(ch("A", "AMP - Filme")))
        assertEquals("AMP - Filme", entries.single().name)
        assertEquals(1, entries.single().count)
    }

    @Test
    fun `antete de subsectiune cu numerotare continua`() {
        val channels = listOf(
            ch("A", "România - Generale"),
            ch("B", "România - Sport"),
            ch("C", "România - Sport")
        )
        val entry = ClassicLogic.groupEntries(channels).single()
        val rows = ClassicLogic.buildRows(channels) {
            ClassicLogic.headerFor(entry, it)
        }
        assertEquals(
            listOf(
                ClassicLogic.ListRow.Header("Generale"),
                ClassicLogic.ListRow.Item(0),
                ClassicLogic.ListRow.Header("Sport"),
                ClassicLogic.ListRow.Item(1),
                ClassicLogic.ListRow.Item(2)
            ),
            rows
        )
    }

    @Test
    fun `fara antete cand e o singura subsectiune`() {
        val channels = listOf(ch("A", "Sport"), ch("B", "Sport"))
        val rows = ClassicLogic.buildRows(channels) { it.group }
        assertEquals(
            listOf(ClassicLogic.ListRow.Item(0), ClassicLogic.ListRow.Item(1)),
            rows
        )
    }

    @Test
    fun `insigna de calitate din nume`() {
        assertEquals("HD", ClassicLogic.qualityBadge("Pro TV HD"))
        assertEquals("fHD", ClassicLogic.qualityBadge("Digi Sport FHD"))
        assertEquals("fHD", ClassicLogic.qualityBadge("Film 1080p"))
        assertEquals("4K", ClassicLogic.qualityBadge("Nature 4K"))
        assertEquals("SD", ClassicLogic.qualityBadge("TVR SD"))
        assertNull(ClassicLogic.qualityBadge("Antena Stars"))
        // „HD” lipit de alt cuvânt nu e insignă.
        assertNull(ClassicLogic.qualityBadge("CHDTV"))
    }

    @Test
    fun `salt pe pagini si infasurare`() {
        assertEquals(15, ClassicLogic.pageIndex(0, 1, 15, 599))
        assertEquals(598, ClassicLogic.pageIndex(590, 1, 15, 599))
        assertEquals(0, ClassicLogic.pageIndex(10, -1, 15, 599))
        assertEquals(598, ClassicLogic.wrapIndex(0, -1, 599))
        assertEquals(0, ClassicLogic.wrapIndex(598, 1, 599))
    }

    @Test
    fun `salt la numar de canal`() {
        var number = 0
        number = ClassicLogic.appendDigit(number, 5, 599)!!
        number = ClassicLogic.appendDigit(number, 9, 599)!!
        number = ClassicLogic.appendDigit(number, 9, 599)!!
        assertEquals(599, number)
        assertEquals(598, ClassicLogic.numberToIndex(number, 599))
        assertNull(ClassicLogic.numberToIndex(600, 599))
        assertNull(ClassicLogic.appendDigit(0, 0, 599))
    }

    @Test
    fun `cautare fara diacritice, toate cuvintele`() {
        val channels = listOf(
            ch("Știri România HD", "România"),
            ch("Sport Total", "Sport"),
            ch("România Muzică", "România")
        )
        assertEquals(
            listOf("Știri România HD"),
            ClassicLogic.searchChannels(channels, "stiri romania").map { it.name }
        )
        assertEquals(2, ClassicLogic.searchChannels(channels, "romania").size)
        assertTrue(ClassicLogic.searchChannels(channels, "  ").isEmpty())
    }

    @Test
    fun `sortare A-Z fara diacritice la inceput`() {
        val sorted = ClassicLogic.sortAz(
            listOf(ch("Știri", "G"), ch("Antena", "G"), ch("Zebra", "G"))
        )
        assertEquals(listOf("Antena", "Știri", "Zebra"), sorted.map { it.name })
    }

    @Test
    fun `presetari buffer si optiuni circulare`() {
        assertTrue(ClassicLogic.BUFFER_PRESETS.all {
            it.minBufferMs <= it.maxBufferMs && it.playbackBufferMs > 0
        })
        // Pornire rapidă (1.2.9): implicitul „Mediu” pornește la
        // 500ms buffer și reia la 1000ms.
        val mediu = ClassicLogic.bufferPreset(1)
        assertEquals(500, mediu.playbackBufferMs)
        assertEquals(1_000, mediu.rebufferMs)
        assertTrue(mediu.label.contains("500 ms"))
        assertTrue(ClassicLogic.BUFFER_PRESETS.all {
            it.minBufferMs >= it.playbackBufferMs + it.rebufferMs
        })
        assertEquals(0, ClassicLogic.cycleIndex(3, 1, 4))
        assertEquals(3, ClassicLogic.cycleIndex(0, -1, 4))
        assertEquals(
            ClassicLogic.BUFFER_PRESETS.last(),
            ClassicLogic.bufferPreset(99)
        )
    }

    @Test
    fun `categoria adulti e filtrata din interfata`() {
        val channels = listOf(
            ch("A", "România"),
            ch("B", "XXX"),
            ch("C", "Adults 18+"),
            ch("D", "Filme 2026"),
            ch("E", "Sextet Muzică")
        )
        assertEquals(
            listOf("A", "D", "E"),
            ClassicLogic.filterAdult(channels).map { it.name }
        )
    }

    @Test
    fun `titlurile de catalog se afiseaza curat, fara URL sau token`() {
        val cleaned = ClassicLogic.cleanDisplayTitle(
            "Tom and Jerry: Magical Misadventures [28:13] - " +
                "r2-video?token=abc123"
        )
        assertEquals("Tom and Jerry: Magical Misadventures", cleaned.title)
        assertEquals("28:13", cleaned.durationLabel)
        assertFalse(cleaned.title.contains("token"))
        assertEquals(
            "Herbie Fully Loaded (2005)",
            ClassicLogic.cleanDisplayTitle("Herbie Fully Loaded (2005)").title
        )
        assertEquals(
            "Film",
            ClassicLogic.cleanDisplayTitle(
                "Film https://example.invalid/x.mp4?token=abc"
            ).title
        )
        assertEquals(
            "Pro TV HD",
            ClassicLogic.cleanDisplayTitle("Pro TV HD").title
        )
        // Sufix tehnic lipit fără „ - ” (poza lui Manu, listă clasică):
        // titlul rămâne curat, fără rută/query/token.
        val coco = ClassicLogic.cleanDisplayTitle(
            "Coco (2017) r2-video?token=<redacted>"
        )
        assertEquals("Coco (2017)", coco.title)
        assertFalse(coco.title.contains("r2-video"))
        assertFalse(coco.title.contains("token"))
        // Titlul de program EPG nu arată niciodată rută/token.
        assertEquals(
            "Canal",
            ClassicLogic.cleanProgrammeTitle("r2-video?token=<redacted>")
        )
        assertEquals(
            "Familia Barbapapa",
            ClassicLogic.cleanProgrammeTitle("Familia Barbapapa")
        )
    }

    @Test
    fun `modurile butoanelor stanga dreapta in lista`() {
        assertEquals(
            "Derulare rapidă (pagini)", ClassicLogic.lrButtonMode(0)
        )
        assertEquals("Schimbă grupul", ClassicLogic.lrButtonMode(1))
        assertEquals("Schimbă grupul", ClassicLogic.lrButtonMode(99))
    }

    @Test
    fun `ordinea grupurilor din lista e pastrata`() {
        val channels = listOf(
            ch("A", "Albania"), ch("B", "Grecia"), ch("C", "Radio România"),
            ch("D", "Filme 2026"), ch("E", "Filme 2025"), ch("F", "Albania")
        )
        assertEquals(
            listOf("Albania", "Grecia", "Radio România", "Filme 2026", "Filme 2025"),
            ClassicLogic.groupEntries(channels).map { it.name }
        )
    }

    @Test
    fun `liste mari - grupuri si cautare raman corecte`() {
        val channels = (1..5000).map { i ->
            ch("Canal $i", if (i <= 599) "România - Sport" else "USA - Filme")
        }
        val entries = ClassicLogic.groupEntries(channels)
        assertEquals(599, entries.first { it.name.startsWith("România") }.count)
        assertEquals(
            1,
            ClassicLogic.searchChannels(channels, "canal 4999").size
        )
    }

    // ---------- canale virtuale 24/7 ----------

    @Test
    fun `canalul virtual reincarca episodul urmator la final normal`() {
        val (action, count) = ClassicLogic.virtualEndAction(
            isVirtualChannel = true, playedSeconds = 25 * 60, quickEndCount = 2
        )
        assertEquals(ClassicLogic.VirtualEndAction.RELOAD_NEXT_EPISODE, action)
        assertEquals(0, count)
    }

    @Test
    fun `filmul din catalog nu reporneste singur la final`() {
        val (action, count) = ClassicLogic.virtualEndAction(
            isVirtualChannel = false, playedSeconds = 90 * 60, quickEndCount = 0
        )
        assertEquals(ClassicLogic.VirtualEndAction.STOP, action)
        assertEquals(0, count)
    }

    @Test
    fun `finalurile rapide repetate opresc bucla cu eroare`() {
        var count = 0
        var action = ClassicLogic.VirtualEndAction.RELOAD_NEXT_EPISODE
        repeat(ClassicLogic.VIRTUAL_MAX_QUICK_ENDS + 1) {
            val result = ClassicLogic.virtualEndAction(true, 5, count)
            action = result.first; count = result.second
        }
        assertEquals(ClassicLogic.VirtualEndAction.SHOW_ERROR, action)
    }

    @Test
    fun `parserul recunoaste canalul virtual dupa URL si marcaj`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 tvg-id="simsala-grimm.ampiptv" group-title="Desene Animate",Simsala Grimm
            https://exemplu.ro/canal/simsala-grimm?token=abc
            #EXTINF:-1 amp-virtual="1" group-title="Desene Animate",Alt Canal
            https://exemplu.ro/stream/alt
            #EXTINF:-1 group-title="Filme",Herbie Fully Loaded (2005)
            https://exemplu.ro/r2-video?key=Filme%2FHerbie.mp4
            #EXTINF:-1 group-title="Romania",Canal Live
            https://exemplu.ro/live.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(listOf(true, true, false, false),
            channels.map { it.isVirtualChannel })
    }

    @Test
    fun `offsetul de pornire virtual include intro-ul sarit`() {
        // Simsala Grimm: episodul următor începe la 0:46.
        assertEquals(46L, ClassicLogic.virtualStartOffsetSeconds(
            """{"sarireIntroSecunde":46,"acum":{"offsetSecunde":46}}"""))
        assertEquals(392L, ClassicLogic.virtualStartOffsetSeconds(
            """{"acum":{"offsetSecunde": 392}}"""))
        assertNull(ClassicLogic.virtualStartOffsetSeconds("{}"))
        assertNull(ClassicLogic.virtualStartOffsetSeconds("nu e json"))
    }

    @Test
    fun `finalul efectiv sare genericul de sfarsit`() {
        // Andersen Ep 02: intro 60 + efectiv, final 60 sărit.
        assertEquals(1500L, ClassicLogic.virtualPlaybackEndSeconds(
            """{"acum":{"offsetSecunde":60,"sfarsitRedareSecunde":1500}}"""))
        assertNull(ClassicLogic.virtualPlaybackEndSeconds("{}"))
        assertTrue(ClassicLogic.shouldAdvanceVirtual(1499, 1500))
        assertFalse(ClassicLogic.shouldAdvanceVirtual(1400, 1500))
        assertFalse(ClassicLogic.shouldAdvanceVirtual(2000, null))
    }

    @Test
    fun `url-ul virtual cu la fixeaza episodul si la media`() {
        // Andersen 2026-12-31: `la` doar la JSON dădea episodul vechi
        // la redirect; URL-ul media trebuie să poarte același `la`.
        assertEquals(
            "https://exemplu.ro/canal/povestitorul-andersen?token=abc" +
                "&la=2026-12-31T13%3A47%3A32Z",
            ClassicLogic.virtualUrlWithLa(
                "https://exemplu.ro/canal/povestitorul-andersen?token=abc",
                "2026-12-31T13:47:32Z"
            )
        )
        assertEquals(
            "https://exemplu.ro/canal/simsala-grimm" +
                "?la=2026-12-31T13%3A47%3A32Z",
            ClassicLogic.virtualUrlWithLa(
                "https://exemplu.ro/canal/simsala-grimm",
                "2026-12-31T13:47:32Z"
            )
        )
    }

    @Test
    fun `stanga dreapta schimba grupul circular cu favorite la final`() {
        val groups = listOf("General", "Sport", "Desene Animate")
        assertEquals(
            1, ClassicLogic.nextGroupIndex("General", groups, "Favorite", 1)
        )
        assertEquals(
            3, ClassicLogic.nextGroupIndex("Desene Animate", groups, "Favorite", 1)
        )
        assertEquals(
            0, ClassicLogic.nextGroupIndex("Favorite", groups, "Favorite", 1)
        )
        assertEquals(
            3, ClassicLogic.nextGroupIndex("General", groups, "Favorite", -1)
        )
        assertEquals(
            2, ClassicLogic.nextGroupIndex("Favorite", groups, "Favorite", -1)
        )
    }

    @Test
    fun `reincarcarea automata e scadenta doar pe auto dupa interval`() {
        val interval = 15L * 60 * 1000
        assertTrue(ClassicLogic.autoReloadDue(true, 0L, 1_000L, interval))
        assertFalse(
            ClassicLogic.autoReloadDue(true, 1_000L, 1_000L + interval - 1, interval)
        )
        assertTrue(
            ClassicLogic.autoReloadDue(true, 1_000L, 1_000L + interval, interval)
        )
        assertFalse(ClassicLogic.autoReloadDue(false, 0L, 9_999_999L, interval))
    }

    @Test
    fun `auto reload pastreaza canalul redat dupa cheie fara restart`() {
        // applyRefreshedChannels nu atinge playerul; indexul redat se
        // regăsește după cheie în lista nouă (ordinea poate diferi).
        val before = listOf(ch("A", "G"), ch("B", "G"), ch("C", "G"))
        val after = listOf(ch("C", "G"), ch("A", "G"), ch("B", "G"))
        val playingKey = before[1].favoriteKey
        assertEquals(2, ClassicLogic.indexOfKey(after, playingKey))
        // Canal dispărut: -1, redarea curentă nu e oprită forțat.
        assertEquals(-1, ClassicLogic.indexOfKey(after, "cheie-lipsa"))
    }

    @Test
    fun `fast zap adaptiv doar live obisnuit nu virtual nu film`() {
        val live = ClassicLogic.adaptiveStart(isLive = true, isVirtualChannel = false)
        assertEquals(1280, live?.maxWidth)
        assertEquals(720, live?.maxHeight)
        assertEquals(3_000_000, live?.maxBitrate)
        assertTrue((live?.rampDelayMs ?: 0L) > 0L)
        assertNull(ClassicLogic.adaptiveStart(isLive = true, isVirtualChannel = true))
        assertNull(ClassicLogic.adaptiveStart(isLive = false, isVirtualChannel = false))
    }

    @Test
    fun `preincarcare vecini urmator anterior circular`() {
        assertEquals(listOf(3, 1), ClassicLogic.neighborIndices(2, 5))
        assertEquals(listOf(1, 4), ClassicLogic.neighborIndices(0, 5))
        assertEquals(listOf(0, 3), ClassicLogic.neighborIndices(4, 5))
        assertEquals(listOf(1), ClassicLogic.neighborIndices(0, 2))
        assertTrue(ClassicLogic.neighborIndices(0, 1).isEmpty())
        assertTrue(ClassicLogic.shouldPrefetch(true, false, "https://exemplu.ro/live.m3u8"))
        assertFalse(ClassicLogic.shouldPrefetch(true, true, "https://exemplu.ro/canal/x.m3u8"))
        assertFalse(ClassicLogic.shouldPrefetch(false, false, "https://exemplu.ro/film.mp4"))
        assertFalse(ClassicLogic.shouldPrefetch(true, false, "https://exemplu.ro/flux.ts"))
    }

    @Test
    fun `preincarcare alege varianta hd si ultimul segment`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            hd.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080
            fhd.m3u8
        """.trimIndent()
        assertEquals(
            "https://exemplu.ro/hls/hd.m3u8",
            ClassicLogic.prefetchUriFromManifest(
                master, "https://exemplu.ro/hls/master.m3u8"
            )
        )
        val media = """
            #EXTM3U
            #EXTINF:6,
            seg1.ts
            #EXTINF:6,
            seg2.ts
        """.trimIndent()
        assertEquals(
            "https://exemplu.ro/hls/seg2.ts",
            ClassicLogic.prefetchUriFromManifest(
                media, "https://exemplu.ro/hls/hd.m3u8"
            )
        )
        assertNull(ClassicLogic.prefetchUriFromManifest("#EXTM3U", "https://exemplu.ro/x.m3u8"))
    }

    @Test
    fun `format imagine si culoare epg au optiuni reale`() {
        assertEquals("Normal", ClassicLogic.aspectMode(0))
        assertEquals("Umple ecranul", ClassicLogic.aspectMode(1))
        assertEquals("Zoom", ClassicLogic.aspectMode(99))
        assertEquals("Galben deschis", ClassicLogic.epgTextColor(0).label)
        assertTrue(ClassicLogic.EPG_TEXT_COLORS.all { it.argb != 0 })
    }

    @Test
    fun `pornirea TV alege Info implicit, altfel ultimul canal`() {
        val info = Channel(
            name = "Info",
            url = "http://example.invalid/info.mp4",
            group = "General",
            logo = null,
            tvgId = "ampiptv-info",
            section = Section.LIVE
        )
        val last = ch("Pro TV", "General")
        val channels = listOf(info, last)
        // Implicit (0 = Info): pornește pe Info, înainte de selecție.
        assertEquals(
            info,
            ClassicLogic.startupChannel(channels, 0, last.favoriteKey)
        )
        assertTrue(ClassicLogic.isInfoChannel(info))
        assertFalse(ClassicLogic.isInfoChannel(last))
        assertEquals("Info", ClassicLogic.startupChannelMode(0))
        // Modul „Ultimul canal”: exact comportamentul vechi.
        assertEquals(
            last,
            ClassicLogic.startupChannel(channels, 1, last.favoriteKey)
        )
        assertEquals("Ultimul canal", ClassicLogic.startupChannelMode(1))
        // Fără Info în listă: cade pe ultimul canal; fără niciunul, null.
        assertEquals(
            last,
            ClassicLogic.startupChannel(listOf(last), 0, last.favoriteKey)
        )
        assertNull(ClassicLogic.startupChannel(listOf(last), 0, null))
        assertNull(ClassicLogic.startupChannel(emptyList(), 0, null))
    }

    @Test
    fun `ecranul ramane treaz doar cat se reda video`() {
        // 2 = buffering, 3 = ready: screensaverul nu intră peste imagine.
        assertTrue(ClassicLogic.shouldKeepScreenOn(true, true, 3))
        assertTrue(ClassicLogic.shouldKeepScreenOn(true, true, 2))
        // Pauză, final/idle sau fără canal: comportament normal.
        assertFalse(ClassicLogic.shouldKeepScreenOn(true, false, 3))
        assertFalse(ClassicLogic.shouldKeepScreenOn(true, true, 4))
        assertFalse(ClassicLogic.shouldKeepScreenOn(true, true, 1))
        assertFalse(ClassicLogic.shouldKeepScreenOn(false, true, 3))
    }
}
