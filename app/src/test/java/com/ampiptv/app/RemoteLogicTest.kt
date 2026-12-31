package com.ampiptv.app

import com.ampiptv.app.RemoteLogic.Action
import com.ampiptv.app.RemoteLogic.Context
import com.ampiptv.app.RemoteLogic.Overlay
import com.ampiptv.app.RemoteLogic.RemoteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telecomanda reală Thomson a lui Manu: fără colorate, cifre, MENU/CC. */
class RemoteLogicTest {

    private fun ctx(
        overlay: Overlay = Overlay.NONE,
        isLive: Boolean = true,
        hasChannel: Boolean = true,
        searchInputFocused: Boolean = false
    ) = Context(overlay, isLive, hasChannel, searchInputFocused)

    @Test
    fun `indiciile sunt doar butoane existente pe Thomson`() {
        val hints = RemoteLogic.THOMSON_HINTS.joinToString(" ").lowercase()
        assertTrue(hints.contains("ok"))
        assertTrue(hints.contains("tv"))
        assertTrue(hints.contains("ch"))
        // Fără taste inexistente pe telecomanda lui.
        for (absent in listOf("roșu", "galben", "verde", "albastru", "cifre", "menu", "cc")) {
            assertFalse("indiciu greșit: $absent", hints.contains(absent))
        }
    }

    @Test
    fun `CH schimba canalul oriunde, sus urmator jos anterior`() {
        for (overlay in Overlay.values()) {
            assertEquals(
                Action.CHANNEL_NEXT,
                RemoteLogic.actionFor(RemoteKey.CHANNEL_UP, ctx(overlay))
            )
            assertEquals(
                Action.CHANNEL_PREVIOUS,
                RemoteLogic.actionFor(RemoteKey.CHANNEL_DOWN, ctx(overlay))
            )
        }
        assertEquals(1, RemoteLogic.channelDelta(RemoteKey.CHANNEL_UP))
        assertEquals(-1, RemoteLogic.channelDelta(RemoteKey.CHANNEL_DOWN))
    }

    @Test
    fun `butonul TV deschide grupuri, gear setari, back inchide`() {
        for (overlay in Overlay.values()) {
            assertEquals(
                Action.OPEN_GROUPS,
                RemoteLogic.actionFor(RemoteKey.TV_GUIDE, ctx(overlay))
            )
            assertEquals(
                Action.OPEN_SETTINGS,
                RemoteLogic.actionFor(RemoteKey.SETTINGS, ctx(overlay))
            )
            assertEquals(
                Action.BACK,
                RemoteLogic.actionFor(RemoteKey.BACK, ctx(overlay))
            )
        }
    }

    @Test
    fun `OK deschide lista in imagine si confirma in panouri`() {
        assertEquals(
            Action.OPEN_CHANNELS,
            RemoteLogic.actionFor(RemoteKey.OK, ctx(Overlay.NONE))
        )
        assertEquals(
            Action.CONFIRM,
            RemoteLogic.actionFor(RemoteKey.OK, ctx(Overlay.CHANNELS))
        )
        assertEquals(
            Action.CONFIRM,
            RemoteLogic.actionFor(RemoteKey.OK, ctx(Overlay.GROUPS))
        )
    }

    @Test
    fun `apasare lunga OK deschide discul in redare si actiuni in lista`() {
        assertTrue(RemoteLogic.longPressOkOpensMenu(ctx(Overlay.NONE)))
        assertTrue(RemoteLogic.longPressOkOpensMenu(ctx(Overlay.CHANNELS)))
        assertTrue(RemoteLogic.longPressOkOpensMenu(ctx(Overlay.SEARCH)))
        assertFalse(
            RemoteLogic.longPressOkOpensMenu(
                ctx(Overlay.SEARCH, searchInputFocused = true)
            )
        )
        assertFalse(RemoteLogic.longPressOkOpensMenu(ctx(Overlay.SETTINGS)))
        assertFalse(RemoteLogic.longPressOkOpensMenu(ctx(Overlay.GROUPS)))
    }

    @Test
    fun `d-pad in imagine si in lista, pagina stanga dreapta`() {
        assertEquals(
            Action.CHANNEL_PREVIOUS,
            RemoteLogic.actionFor(RemoteKey.DPAD_UP, ctx(Overlay.NONE))
        )
        assertEquals(
            Action.CHANNEL_NEXT,
            RemoteLogic.actionFor(RemoteKey.DPAD_DOWN, ctx(Overlay.NONE))
        )
        assertEquals(
            Action.OPEN_CHANNELS,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, ctx(Overlay.NONE))
        )
        assertEquals(
            Action.NAV_UP,
            RemoteLogic.actionFor(RemoteKey.DPAD_UP, ctx(Overlay.CHANNELS))
        )
        assertEquals(
            Action.PAGE_PREVIOUS,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, ctx(Overlay.CHANNELS))
        )
        assertEquals(
            Action.PAGE_NEXT,
            RemoteLogic.actionFor(RemoteKey.DPAD_RIGHT, ctx(Overlay.CHANNELS))
        )
        // În Setări stânga/dreapta schimbă valoarea, nu pagina.
        assertEquals(
            Action.SETTING_PREVIOUS,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, ctx(Overlay.SETTINGS))
        )
        assertEquals(
            Action.SETTING_NEXT,
            RemoteLogic.actionFor(RemoteKey.DPAD_RIGHT, ctx(Overlay.SETTINGS))
        )
    }

    @Test
    fun `setarea L R schimba grupul sau deruleaza pe pagini`() {
        val groups = ctx(Overlay.CHANNELS).copy(lrChangeGroups = true)
        assertEquals(
            Action.CHANGE_GROUP_PREVIOUS,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, groups)
        )
        assertEquals(
            Action.CHANGE_GROUP_NEXT,
            RemoteLogic.actionFor(RemoteKey.DPAD_RIGHT, groups)
        )
        // PgUp/PgDn rămân pagini și în modul „schimbă grupul”.
        assertEquals(
            Action.PAGE_NEXT,
            RemoteLogic.actionFor(RemoteKey.PAGE_DOWN, groups)
        )
        val pages = ctx(Overlay.CHANNELS)
        assertEquals(
            Action.PAGE_PREVIOUS,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, pages)
        )
    }

    @Test
    fun `la filme stanga dreapta sar 10 secunde`() {
        val film = ctx(Overlay.NONE, isLive = false)
        assertEquals(
            Action.SEEK_BACK,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, film)
        )
        assertEquals(
            Action.SEEK_FORWARD,
            RemoteLogic.actionFor(RemoteKey.DPAD_RIGHT, film)
        )
        assertEquals(
            Action.SEEK_BACK,
            RemoteLogic.actionFor(RemoteKey.MEDIA_REWIND, film)
        )
        assertEquals(
            Action.SEEK_FORWARD,
            RemoteLogic.actionFor(RemoteKey.MEDIA_FAST_FORWARD, film)
        )
    }

    @Test
    fun `tastele VOL si mute merg oriunde, pasul de volum e limitat`() {
        assertEquals(
            Action.VOLUME_UP,
            RemoteLogic.actionFor(RemoteKey.VOLUME_UP, ctx(Overlay.CHANNELS))
        )
        assertEquals(
            Action.VOLUME_DOWN,
            RemoteLogic.actionFor(RemoteKey.VOLUME_DOWN, ctx(Overlay.SETTINGS))
        )
        assertEquals(
            Action.VOLUME_MUTE,
            RemoteLogic.actionFor(RemoteKey.VOLUME_MUTE, ctx(Overlay.NONE))
        )
        assertEquals(55, RemoteLogic.volumePercentAfter(50, 1))
        assertEquals(45, RemoteLogic.volumePercentAfter(50, -1))
        assertEquals(100, RemoteLogic.volumePercentAfter(98, 1))
        assertEquals(0, RemoteLogic.volumePercentAfter(3, -1))
        // Sus/Jos ținut apăsat pe imagine = volum; în listă nu.
        assertEquals(1, RemoteLogic.longPressVolumeSteps(
            RemoteKey.DPAD_UP, ctx(Overlay.NONE)))
        assertEquals(-1, RemoteLogic.longPressVolumeSteps(
            RemoteKey.DPAD_DOWN, ctx(Overlay.NONE)))
        assertEquals(0, RemoteLogic.longPressVolumeSteps(
            RemoteKey.DPAD_UP, ctx(Overlay.CHANNELS)))
        assertEquals(0, RemoteLogic.longPressVolumeSteps(
            RemoteKey.DPAD_LEFT, ctx(Overlay.NONE)))
        assertEquals(8, RemoteLogic.volumeIndexForPercent(50, 15))
        assertEquals(15, RemoteLogic.volumeIndexForPercent(100, 15))
        assertEquals(0, RemoteLogic.volumeIndexForPercent(50, 0))
    }

    @Test
    fun `telecomenzile cu taste colorate raman echivalente`() {
        assertEquals(
            Action.SHOW_INFO,
            RemoteLogic.actionFor(RemoteKey.PROG_RED, ctx())
        )
        assertEquals(
            Action.TOGGLE_FAVORITE,
            RemoteLogic.actionFor(RemoteKey.PROG_YELLOW, ctx())
        )
        assertEquals(
            Action.OPEN_PROGRAMME,
            RemoteLogic.actionFor(RemoteKey.PROG_GREEN, ctx())
        )
        assertEquals(
            Action.OPEN_GROUPS,
            RemoteLogic.actionFor(RemoteKey.PROG_BLUE, ctx())
        )
        assertEquals(
            Action.OPEN_MENU,
            RemoteLogic.actionFor(RemoteKey.MENU, ctx())
        )
        assertEquals(
            Action.SUBTITLES,
            RemoteLogic.actionFor(RemoteKey.CAPTIONS, ctx())
        )
    }

    @Test
    fun `disc circular navigare geometrica centru si puncte cardinale`() {
        // 0 centru Setări, 1 sus Format, 2 dreapta Program,
        // 3 jos Play-Pauză, 4 stânga Audio (referința lui Manu).
        val up = RemoteLogic.CircleDirection.UP
        val down = RemoteLogic.CircleDirection.DOWN
        val left = RemoteLogic.CircleDirection.LEFT
        val right = RemoteLogic.CircleDirection.RIGHT
        val positions = RemoteLogic.playerDiscPositions()
        assertEquals(5, positions.size)
        fun next(current: Int, direction: RemoteLogic.CircleDirection) =
            RemoteLogic.nextOnCircle(current, direction, positions)

        // Din centru fiecare direcție ajunge la iconița ei.
        assertEquals(1, next(0, up))
        assertEquals(2, next(0, right))
        assertEquals(3, next(0, down))
        assertEquals(4, next(0, left))
        // Înapoi spre centru cu direcția opusă.
        assertEquals(0, next(1, down))
        assertEquals(0, next(2, left))
        assertEquals(0, next(3, up))
        assertEquals(0, next(4, right))
        // Pe margine, lateralul merge la vecinul cardinal.
        assertEquals(2, next(1, right))
        assertEquals(4, next(1, left))
        assertEquals(1, next(2, up))
        assertEquals(3, next(2, down))
        // Spre exterior rămâne pe loc.
        assertEquals(1, next(1, up))
        assertEquals(2, next(2, right))
        assertEquals(3, next(3, down))
        assertEquals(4, next(4, left))
        // OK scurt în redare rămâne lista clasică, nu discul.
        assertEquals(
            Action.OPEN_CHANNELS,
            RemoteLogic.actionFor(RemoteKey.OK, ctx(Overlay.NONE))
        )
    }

    @Test
    fun `in discul circular d-pad muta pe disc ok confirma fara apasare lunga`() {
        val round = ctx(Overlay.ROUND_MENU)
        assertEquals(
            Action.ROUND_MOVE_UP,
            RemoteLogic.actionFor(RemoteKey.DPAD_UP, round)
        )
        assertEquals(
            Action.ROUND_MOVE_DOWN,
            RemoteLogic.actionFor(RemoteKey.DPAD_DOWN, round)
        )
        assertEquals(
            Action.ROUND_MOVE_LEFT,
            RemoteLogic.actionFor(RemoteKey.DPAD_LEFT, round)
        )
        assertEquals(
            Action.ROUND_MOVE_RIGHT,
            RemoteLogic.actionFor(RemoteKey.DPAD_RIGHT, round)
        )
        assertEquals(Action.CONFIRM, RemoteLogic.actionFor(RemoteKey.OK, round))
        assertEquals(Action.BACK, RemoteLogic.actionFor(RemoteKey.BACK, round))
        // Apăsarea lungă pe OK nu se aplică în meniul rotund.
        assertFalse(RemoteLogic.longPressOkOpensMenu(round))
    }

    @Test
    fun `repetarile OK dupa deschiderea discului se inghit`() {
        // Apăsare lungă declanșată: repeat DOWN + eliberarea se înghit,
        // discul rămâne deschis (centrul nu se activează imediat).
        assertTrue(RemoteLogic.swallowOkAfterLongPress(true, true))
        // Apăsare scurtă sau nicio apăsare: OK funcționează normal.
        assertFalse(RemoteLogic.swallowOkAfterLongPress(true, false))
        assertFalse(RemoteLogic.swallowOkAfterLongPress(false, true))
        assertFalse(RemoteLogic.swallowOkAfterLongPress(false, false))
    }
}
