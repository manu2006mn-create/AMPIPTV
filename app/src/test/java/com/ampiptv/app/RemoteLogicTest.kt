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
    fun `apasare lunga OK deschide meniul canalului unde are sens`() {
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
    fun `meniu rotund navigare geometrica pe cerc 8 butoane`() {
        // Ordinea pe cerc, de sus, în sensul acelor de ceasornic:
        // 0 Canale, 1 Grupuri, 2 Ghid TV, 3 Favorite, 4 Căutare,
        // 5 Subtitrări, 6 Audio, 7 Setări.
        val up = RemoteLogic.CircleDirection.UP
        val down = RemoteLogic.CircleDirection.DOWN
        val left = RemoteLogic.CircleDirection.LEFT
        val right = RemoteLogic.CircleDirection.RIGHT
        fun next(current: Int, direction: RemoteLogic.CircleDirection) =
            RemoteLogic.nextOnCircle(current, direction, 8)

        // Din butonul de sus: dreapta/stânga = vecinii de pe cerc,
        // jos = cel mai apropiat buton de dedesubt, sus = rămâne.
        assertEquals(1, next(0, right))
        assertEquals(7, next(0, left))
        assertEquals(1, next(0, down))
        assertEquals(0, next(0, up))
        // Din dreapta (Ghid TV): sus/jos = vecinii, stânga = înapoi
        // pe cerc, dreapta = rămâne (nu e nimic mai la dreapta).
        assertEquals(1, next(2, up))
        assertEquals(3, next(2, down))
        assertEquals(1, next(2, left))
        assertEquals(2, next(2, right))
        // Din jos (Căutare) și din stânga (Audio).
        assertEquals(3, next(4, up))
        assertEquals(4, next(4, down))
        assertEquals(5, next(4, left))
        assertEquals(3, next(4, right))
        assertEquals(7, next(6, up))
        assertEquals(5, next(6, down))
        assertEquals(6, next(6, left))
        assertEquals(7, next(6, right))
        // Parcurgerea completă a cercului cu Jos, pas cu pas.
        var current = 0
        val visited = mutableListOf(current)
        repeat(4) {
            current = next(current, down)
            visited += current
        }
        assertEquals(listOf(0, 1, 2, 3, 4), visited)
        // Pozițiile: primul buton sus, al treilea la dreapta.
        val positions = RemoteLogic.circlePositions(8)
        assertEquals(8, positions.size)
        assertTrue(kotlin.math.abs(positions[0].y + 1.0) < 1e-9)
        assertTrue(kotlin.math.abs(positions[2].x - 1.0) < 1e-9)
        // Index invalid / cerc gol: rămâne pe loc.
        assertEquals(0, RemoteLogic.nextOnCircle(0, down, 0))
    }

    @Test
    fun `in meniul rotund d-pad muta pe cerc ok confirma fara apasare lunga`() {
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
}
