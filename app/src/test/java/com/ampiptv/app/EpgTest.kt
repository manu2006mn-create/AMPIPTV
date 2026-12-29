package com.ampiptv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class EpgTest {

    // „Acum” fix pentru teste: 2026-12-29 21:00 UTC.
    private val nowMs = Epg.parseXmltvTime("20261229210000 +0000")!!

    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <channel id="Antena.Stars.HD.ro">
            <display-name lang="ro">Antena Stars HD</display-name>
          </channel>
          <channel id="TVR.1.ro">
            <display-name lang="ro">TVR 1</display-name>
          </channel>
          <channel id="ProTV.ro">
            <display-name lang="ro">PRO TV</display-name>
          </channel>
          <!-- 23:00-23:59 București = 21:00-21:59 UTC, scris cu offset -0600 -->
          <programme channel="Antena.Stars.HD.ro" start="20261229150000 -0600" stop="20261229155959 -0600">
            <title lang="ro">Emisiunea &amp; prietenii</title>
            <desc lang="ro">Descriere de test.</desc>
          </programme>
          <programme channel="Antena.Stars.HD.ro" start="20261229160000 -0600" stop="20261229170000 -0600">
            <title lang="ro">Programul următor</title>
          </programme>
          <programme channel="TVR.1.ro" start="20261229203000 +0000" stop="20261229213000 +0000">
            <title lang="ro">Știrile TVR</title>
          </programme>
          <programme channel="ProTV.ro" start="20261220000000 +0000" stop="20261220010000 +0000">
            <title lang="ro">Program vechi, în afara ferestrei</title>
          </programme>
        </tv>
    """.trimIndent()

    private fun channel(name: String, tvgId: String?) = Channel(
        name = name, url = "https://exemplu.ro/x.m3u8", group = "General",
        logo = null, tvgId = tvgId, section = Section.LIVE
    )

    @Test
    fun `parseaza programe cu offset si entitati`() {
        val index = Epg.parse(xml, nowMs)
        assertEquals(3, index.channelCount)
        // Programul vechi e în afara ferestrei [-12h, +72h].
        assertEquals(3, index.programmeCount)
        val current = index.nowProgramme(channel("Antena Stars", "AntenaStars.ro"), nowMs)
        assertNotNull(current)
        assertEquals("Emisiunea & prietenii", current!!.title)
        assertEquals("Descriere de test.", current.description)
        assertEquals(nowMs, current.startMs)
        val next = index.nextProgramme(channel("Antena Stars", "AntenaStars.ro"), nowMs)
        assertEquals("Programul următor", next?.title)
    }

    @Test
    fun `potrivire dupa tvg-id exact si nume normalizat`() {
        val index = Epg.parse(xml, nowMs)
        // tvg-id exact
        assertNotNull(index.nowProgramme(channel("Alt nume", "TVR.1.ro"), nowMs))
        // fără tvg-id, nume cu diacritice/majuscule/sufix HD
        assertNotNull(index.nowProgramme(channel("ANTENA STARS HD", null), nowMs))
        // canal fără EPG: onest, nimic
        assertNull(index.nowProgramme(channel("Canal Necunoscut", "Necunoscut.ro"), nowMs))
        assertTrue(index.programmesFor(channel("Canal Necunoscut", null)).isEmpty())
    }

    @Test
    fun `progres si lista zilei`() {
        val index = Epg.parse(xml, nowMs)
        val ch = channel("Antena Stars", "AntenaStars.ro")
        val current = index.nowProgramme(ch, nowMs + 30 * 60 * 1000)!!
        val progress = current.progress(nowMs + 30 * 60 * 1000)
        assertTrue(progress in 0.49f..0.51f)
        val day = index.programmesBetween(ch, nowMs - 3600_000, nowMs + 3 * 3600_000)
        assertEquals(2, day.size)
    }

    @Test
    fun `ora xmltv fara offset si forme scurte`() {
        assertEquals(nowMs, Epg.parseXmltvTime("20261229210000"))
        assertEquals(nowMs, Epg.parseXmltvTime("202612292100"))
        assertEquals(nowMs, Epg.parseXmltvTime("20261229230000 +0200"))
        assertNull(Epg.parseXmltvTime("nu-i ora"))
        assertNull(Epg.parseXmltvTime(null))
    }

    @Test
    fun `normalizare fara diacritice si sufixe`() {
        assertEquals("antenastars", Epg.normalize("Antena.Stars.HD.ro"))
        assertEquals("antenastars", Epg.normalize("Antena Stars"))
        assertEquals("stiri", Epg.normalize("Știri"))
        assertEquals("protv", Epg.normalize("PRO TV"))
    }

    @Test
    fun `decomprima gzip`() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(xml.toByteArray(Charsets.UTF_8)) }
        val plain = Epg.gunzipIfNeeded(out.toByteArray())
        assertEquals(xml, String(plain, Charsets.UTF_8))
        assertEquals(xml, String(Epg.gunzipIfNeeded(xml.toByteArray()), Charsets.UTF_8))
    }

    @Test
    fun `url-tvg din antetul playlistului`() {
        val playlist = """
            #EXTM3U url-tvg="https://exemplu.ro/ghid.xml,https://exemplu.ro/ghid2.xml.gz"
            #EXTINF:-1 tvg-id="a",Canal
            https://exemplu.ro/a.m3u8
        """.trimIndent()
        assertEquals(
            listOf("https://exemplu.ro/ghid.xml", "https://exemplu.ro/ghid2.xml.gz"),
            M3uParser.epgUrls(playlist)
        )
        assertEquals(
            listOf("https://exemplu.ro/x.xml"),
            M3uParser.epgUrls("#EXTM3U x-tvg-url=\"https://exemplu.ro/x.xml\"\n")
        )
        assertTrue(M3uParser.epgUrls("#EXTM3U\n#EXTINF:-1,Canal\nhttps://exemplu.ro/a.m3u8").isEmpty())
        // Fără url-tvg: sursa publică de rezervă.
        assertEquals(listOf(Epg.FALLBACK_URL), Epg.sourcesFor("#EXTM3U\n"))
        assertEquals(
            listOf("https://exemplu.ro/ghid.xml", "https://exemplu.ro/ghid2.xml.gz"),
            Epg.sourcesFor(playlist)
        )
    }

    @Test
    fun `versiune actualizare`() {
        val remote = UpdateChecker.parseVersionJson(
            """{"versionCode": 3, "versionName": "1.2.0"}"""
        )
        assertNotNull(remote)
        assertEquals(3, remote!!.versionCode)
        assertEquals("1.2.0", remote.versionName)
        assertTrue(UpdateChecker.isNewer(remote, 2))
        assertTrue(!UpdateChecker.isNewer(remote, 3))
        assertNull(UpdateChecker.parseVersionJson("{}"))
    }
}
