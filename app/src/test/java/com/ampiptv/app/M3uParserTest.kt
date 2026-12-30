package com.ampiptv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3uParserTest {

    @Test
    fun `parseaza atribute si pastreaza ordinea`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 tvg-id="a1" tvg-name="Canal Unu" tvg-logo="https://exemplu.ro/a.png" group-title="România",Canal Unu HD
            https://exemplu.ro/a.m3u8
            #EXTINF:-1 group-title="Sport",Canal Doi
            https://exemplu.ro/b.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(2, channels.size)
        assertEquals("Canal Unu HD", channels[0].name)
        assertEquals("a1", channels[0].tvgId)
        assertEquals("https://exemplu.ro/a.png", channels[0].logo)
        assertEquals("România", channels[0].group)
        assertEquals(Section.LIVE, channels[0].section)
        assertEquals("Canal Doi", channels[1].name)
        assertEquals("Sport", channels[1].group)
    }

    @Test
    fun `nume cu virgula si atribute cu virgula in ghilimele`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 group-title="Filme, Acțiune",Film, partea a doua
            https://exemplu.ro/film.mp4
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(1, channels.size)
        assertEquals("Film, partea a doua", channels[0].name)
        assertEquals("Filme, Acțiune", channels[0].group)
        assertEquals(Section.MOVIES, channels[0].section)
    }

    @Test
    fun `clasifica filme si seriale`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 group-title="VOD Movies",Un Film
            https://exemplu.ro/f.mkv
            #EXTINF:-1 group-title="Seriale",Serialul Meu S01E03
            https://exemplu.ro/s.mp4
            #EXTINF:-1 group-title="General",Alt Serial S02 E10
            https://exemplu.ro/s2.m3u8
            #EXTINF:-1 group-title="Știri",Canal Live
            https://exemplu.ro/live.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(Section.MOVIES, channels[0].section)
        assertEquals(Section.SERIES, channels[1].section)
        assertEquals(Section.SERIES, channels[2].section)
        assertEquals(Section.LIVE, channels[3].section)
    }

    @Test
    fun `extgrp si extvlcopt`() {
        val content = """
            #EXTM3U
            #EXTINF:-1,Canal cu anteturi
            #EXTGRP:Documentare
            #EXTVLCOPT:http-user-agent=AgentTest/1.0
            #EXTVLCOPT:http-referrer=https://exemplu.ro/
            https://exemplu.ro/c.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(1, channels.size)
        assertEquals("Documentare", channels[0].group)
        assertEquals("AgentTest/1.0", channels[0].userAgent)
        assertEquals("https://exemplu.ro/", channels[0].referer)
    }

    @Test
    fun `fallback tvg-name si grup general`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 tvg-name="Doar Nume TVG",
            https://exemplu.ro/d.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals("Doar Nume TVG", channels[0].name)
        assertEquals("General", channels[0].group)
        assertNull(channels[0].logo)
    }

    @Test
    fun `subtitrare externa din atribut si din sub-file`() {
        val content = """
            #EXTM3U
            #EXTINF:-1 tvg-logo="https://exemplu.ro/herbie.jpg" group-title="Filme" subtitles="https://exemplu.ro/r2-subtitle?key=herbie&token=abc",Herbie Fully Loaded (2005)
            #EXTVLCOPT:sub-file=https://exemplu.ro/r2-subtitle?key=herbie&token=abc
            https://exemplu.ro/herbie.mp4
            #EXTINF:-1 group-title="Filme",Film doar cu sub-file
            #EXTVLCOPT:sub-file=https://exemplu.ro/film.ro.vtt
            https://exemplu.ro/film.mp4
            #EXTINF:-1 group-title="Filme" subtitles="cale/locala.srt",Film fara subtitrare valida
            https://exemplu.ro/alt.mp4
            #EXTINF:-1 group-title="România",Canal Live
            https://exemplu.ro/live.m3u8
        """.trimIndent()
        val channels = M3uParser.parse(content)
        assertEquals(4, channels.size)
        assertEquals(
            "https://exemplu.ro/r2-subtitle?key=herbie&token=abc",
            channels[0].subtitleUrl
        )
        assertEquals(Section.MOVIES, channels[0].section)
        assertEquals("https://exemplu.ro/film.ro.vtt", channels[1].subtitleUrl)
        assertNull(channels[2].subtitleUrl)
        assertNull(channels[3].subtitleUrl)
    }

    @Test
    fun `lista goala sau invalida`() {
        assertEquals(0, M3uParser.parse("").size)
        assertEquals(0, M3uParser.parse("#EXTM3U\n#EXTINF:-1,Fara URL\n").size)
    }
}
