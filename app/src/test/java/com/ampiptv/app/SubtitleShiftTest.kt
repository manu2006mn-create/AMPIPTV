package com.ampiptv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleShiftTest {

    private val vtt = """
        WEBVTT

        00:00:10.000 --> 00:00:12.500
        Salut!

        00:01:00.000 --> 00:01:02.000 align:center
        Altă replică
    """.trimIndent()

    @Test
    fun `offset pozitiv aduce traducerea mai devreme`() {
        val shifted = SubtitleShift.shiftWebVtt(vtt, 2_500L)
        assertTrue(shifted.contains("00:00:07.500 --> 00:00:10.000"))
        assertTrue(shifted.contains("00:00:57.500 --> 00:00:59.500"))
        assertTrue(shifted.contains("Salut!"))
    }

    @Test
    fun `offset negativ intarzie traducerea`() {
        val shifted = SubtitleShift.shiftWebVtt(vtt, -1_000L)
        assertTrue(shifted.contains("00:00:11.000 --> 00:00:13.500"))
    }

    @Test
    fun `timpii nu coboara sub zero`() {
        val shifted = SubtitleShift.shiftWebVtt(vtt, 20_000L)
        assertTrue(shifted.contains("00:00:00.000 --> 00:00:00.000"))
    }

    @Test
    fun `offset zero nu schimba nimic`() {
        assertEquals(vtt, SubtitleShift.shiftWebVtt(vtt, 0L))
    }
}
