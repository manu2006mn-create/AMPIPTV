package com.ampiptv.app

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Maparea telecomenzii reale a lui Manu (Thomson, poză 2026-12-30):
 * NU are taste colorate, NU are cifre, NU are MENU/CC. Are inel D-pad
 * cu OK central, Back, Home, buton TV, rotiță de setări (gear),
 * VOL +/−, mute și CH sus/jos.
 *
 * Logică pură, testabilă unitar: MainActivity traduce keycode-urile
 * Android (`KeyEvent.KEYCODE_*`) în [RemoteKey], iar aici decidem
 * acțiunea după panoul deschis. Telecomenzile altor clienți, cu taste
 * colorate/cifre/MENU/CC, continuă să meargă ca echivalente, dar
 * indiciile de pe ecran sunt pentru telecomanda Thomson.
 */
object RemoteLogic {

    /** Tastă logică, tradusă în MainActivity din keycode-uri Android. */
    enum class RemoteKey {
        DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, OK, BACK,
        CHANNEL_UP, CHANNEL_DOWN,
        /** Butonul TV / ghid de pe telecomandă. */
        TV_GUIDE,
        /** Rotița de setări (gear), dacă sistemul o livrează aplicației. */
        SETTINGS,
        MENU, SEARCH, INFO, BOOKMARK, CAPTIONS, AUDIO_TRACK,
        PROG_RED, PROG_GREEN, PROG_YELLOW, PROG_BLUE,
        PAGE_UP, PAGE_DOWN, MEDIA_REWIND, MEDIA_FAST_FORWARD,
        PLAY_PAUSE, KEY_F, KEY_A, KEY_C,
        VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE, OTHER
    }

    enum class Overlay { NONE, CHANNELS, GROUPS, SETTINGS, SEARCH, PROGRAMME, ROUND_MENU }

    enum class Action {
        NONE, OPEN_CHANNELS, CONFIRM, BACK,
        NAV_UP, NAV_DOWN, PAGE_PREVIOUS, PAGE_NEXT,
        CHANNEL_NEXT, CHANNEL_PREVIOUS,
        OPEN_GROUPS, OPEN_PROGRAMME, OPEN_SETTINGS, OPEN_MENU,
        OPEN_SEARCH, SHOW_INFO, TOGGLE_FAVORITE, TOGGLE_SORT_AZ,
        SUBTITLES, AUDIO, PLAY_PAUSE, SEEK_BACK, SEEK_FORWARD,
        VOLUME_UP, VOLUME_DOWN, VOLUME_MUTE,
        ROUND_MOVE_UP, ROUND_MOVE_DOWN, ROUND_MOVE_LEFT, ROUND_MOVE_RIGHT,
        PROGRAMME_DAY_PREVIOUS, PROGRAMME_DAY_NEXT,
        PROGRAMME_SCROLL_UP, PROGRAMME_SCROLL_DOWN,
        SETTING_PREVIOUS, SETTING_NEXT,
        CHANGE_GROUP_PREVIOUS, CHANGE_GROUP_NEXT
    }

    data class Context(
        val overlay: Overlay,
        val isLive: Boolean,
        val hasChannel: Boolean,
        val searchInputFocused: Boolean = false,
        /** Setarea clasică L/R: true = stânga/dreapta schimbă grupul. */
        val lrChangeGroups: Boolean = false
    )

    /** Indiciile afișate pe ecran: doar butoane care există pe Thomson. */
    val THOMSON_HINTS = listOf(
        "OK Listă",
        "Ține OK apăsat: Setări circulare",
        "TV Grupuri",
        "⚙ Setări",
        "CH Canal",
        "Ține ▲▼ apăsat: Volum"
    )

    /** Pasul de volum la o apăsare stânga/dreapta sau VOL +/−. */
    const val VOLUME_STEP_PERCENT = 5

    /** Procentul de volum după [steps] pași, între 0 și 100. */
    fun volumePercentAfter(currentPercent: Int, steps: Int): Int =
        (currentPercent + steps * VOLUME_STEP_PERCENT).coerceIn(0, 100)

    /** Indexul de volum al sistemului pentru un procent dat. */
    fun volumeIndexForPercent(percent: Int, maxIndex: Int): Int {
        if (maxIndex <= 0) return 0
        return ((percent.coerceIn(0, 100) * maxIndex + 50) / 100)
            .coerceIn(0, maxIndex)
    }

    /**
     * Sus/Jos ținut apăsat pe imagine = volum: Sus ridică, Jos
     * coboară, câte un pas la fiecare repetare cât tasta e ținută.
     * Apăsarea scurtă Sus/Jos rămâne canal sus/jos (actionFor).
     * Doar fără panou deschis; în listă/setări/disc Sus/Jos navighează.
     */
    fun longPressVolumeSteps(key: RemoteKey, ctx: Context): Int =
        if (ctx.overlay != Overlay.NONE) 0 else when (key) {
            RemoteKey.DPAD_UP -> 1
            RemoteKey.DPAD_DOWN -> -1
            else -> 0
        }

    /** CH▲ = canalul următor (+1), CH▼ = canalul anterior (−1). */
    fun channelDelta(key: RemoteKey): Int = when (key) {
        RemoteKey.CHANNEL_UP -> 1
        RemoteKey.CHANNEL_DOWN -> -1
        else -> 0
    }

    /**
     * Apăsarea lungă pe OK: în redare (fără panou) deschide discul mic
     * circular de setări din referința lui Manu; în lista de canale /
     * căutare deschide acțiunile canalului selectat. OK scurt rămâne
     * lista clasică în redare și confirmare în panouri. În
     * Setări/Grupuri/disc OK e confirmare simplă, fără întârziere.
     */
    fun longPressOkOpensMenu(ctx: Context): Boolean = when (ctx.overlay) {
        Overlay.NONE, Overlay.CHANNELS -> true
        Overlay.SEARCH -> !ctx.searchInputFocused
        // În meniul rotund OK e confirmare simplă, fără apăsare lungă.
        Overlay.ROUND_MENU -> false
        else -> false
    }

    /**
     * După ce apăsarea lungă a deschis discul, repetările (repeat DOWN)
     * și eliberarea aceleiași apăsări se înghit: altfel centrul discului
     * (Setări) s-ar activa imediat și discul n-ar rămâne deschis.
     */
    fun swallowOkAfterLongPress(pressPending: Boolean, longFired: Boolean): Boolean =
        pressPending && longFired

    // ---------- discul mic circular de setări (clasic) ----------

    /** Direcția D-pad pe cercul meniului rotund. */
    enum class CircleDirection { UP, DOWN, LEFT, RIGHT }

    /** Poziție pe cercul unitate (x dreapta, y jos, ca pe ecran). */
    data class CirclePoint(val x: Double, val y: Double)

    /**
     * Pozițiile butoanelor pe cerc, în sensul acelor de ceasornic,
     * începând de sus (primul buton e sus, ca în meniul clasic rotund).
     */
    fun circlePositions(count: Int): List<CirclePoint> {
        if (count <= 0) return emptyList()
        return (0 until count).map { index ->
            val angle = -PI / 2 + index * 2 * PI / count
            CirclePoint(cos(angle), sin(angle))
        }
    }

    /**
     * Navigare geometrică pe cerc: din butonul curent, direcția D-pad
     * mută selecția la butonul CEL MAI APROPIAT aflat în direcția aceea
     * (proiecție pozitivă pe direcție, distanță euclidiană minimă).
     * La egalitate preferăm proiecția mai mare, apoi partea de sus/dreapta
     * (determinist). Dacă nu există niciun buton în direcția aceea
     * (ex. Sus din butonul de sus), selecția rămâne pe loc.
     */
    fun nextOnCircle(
        current: Int,
        direction: CircleDirection,
        positions: List<CirclePoint>
    ): Int {
        if (current !in positions.indices) return current
        val (dx, dy) = when (direction) {
            CircleDirection.UP -> 0.0 to -1.0
            CircleDirection.DOWN -> 0.0 to 1.0
            CircleDirection.LEFT -> -1.0 to 0.0
            CircleDirection.RIGHT -> 1.0 to 0.0
        }
        val from = positions[current]
        var best = current
        var bestDistance = Double.MAX_VALUE
        var bestProjection = -1.0
        var bestTieBreak = Double.NEGATIVE_INFINITY
        for ((index, point) in positions.withIndex()) {
            if (index == current) continue
            val vx = point.x - from.x
            val vy = point.y - from.y
            val projection = vx * dx + vy * dy
            if (projection <= 1e-9) continue
            val distance = hypot(vx, vy)
            // La egalitate: mișcările verticale preferă dreapta,
            // cele orizontale preferă susul.
            val tieBreak = if (dx == 0.0) point.x else -point.y
            val better = distance < bestDistance - 1e-9 ||
                (kotlin.math.abs(distance - bestDistance) <= 1e-9 &&
                    (projection > bestProjection + 1e-9 ||
                        (kotlin.math.abs(projection - bestProjection) <= 1e-9 &&
                            tieBreak > bestTieBreak)))
            if (better) {
                best = index
                bestDistance = distance
                bestProjection = projection
                bestTieBreak = tieBreak
            }
        }
        return best
    }

    /**
     * Pozițiile discului mic circular de setări (referința lui Manu):
     * 0 = centru (Setări/cheie), 1 = sus (Format), 2 = dreapta
     * (Program/ceas), 3 = jos (Play-Pauză), 4 = stânga (Audio).
     * Navigarea geometrică [nextOnCircle] merge neschimbată pe ele:
     * din centru fiecare direcție ajunge la iconița ei, iar spre
     * centru te întorci cu direcția opusă.
     */
    fun playerDiscPositions(): List<CirclePoint> = listOf(
        CirclePoint(0.0, 0.0),
        CirclePoint(0.0, -1.0),
        CirclePoint(1.0, 0.0),
        CirclePoint(0.0, 1.0),
        CirclePoint(-1.0, 0.0)
    )

    /** Ca mai sus, pentru [count] butoane dispuse cu [circlePositions]. */
    fun nextOnCircle(current: Int, direction: CircleDirection, count: Int): Int =
        nextOnCircle(current, direction, circlePositions(count))

    fun actionFor(key: RemoteKey, ctx: Context): Action {
        // Taste valabile oriunde, inclusiv cu panou deschis.
        when (key) {
            RemoteKey.BACK -> return Action.BACK
            // CH schimbă canalul oriunde, fără să închidă panoul.
            RemoteKey.CHANNEL_UP -> return Action.CHANNEL_NEXT
            RemoteKey.CHANNEL_DOWN -> return Action.CHANNEL_PREVIOUS
            // Butonul TV/ghid deschide Grupuri (alegere coerentă cu
            // indiciul de pe ecran); Programul EPG e în meniul lung OK.
            RemoteKey.TV_GUIDE -> return Action.OPEN_GROUPS
            RemoteKey.SETTINGS -> return Action.OPEN_SETTINGS
            RemoteKey.MENU -> return Action.OPEN_MENU
            RemoteKey.SEARCH -> return Action.OPEN_SEARCH
            // Echivalente pentru telecomenzi cu taste colorate (alți clienți).
            RemoteKey.PROG_RED, RemoteKey.INFO -> return Action.SHOW_INFO
            RemoteKey.PROG_YELLOW, RemoteKey.BOOKMARK ->
                return Action.TOGGLE_FAVORITE
            RemoteKey.PROG_GREEN -> return Action.OPEN_PROGRAMME
            RemoteKey.PROG_BLUE -> return Action.OPEN_GROUPS
            RemoteKey.CAPTIONS -> return Action.SUBTITLES
            RemoteKey.AUDIO_TRACK -> return Action.AUDIO
            RemoteKey.PLAY_PAUSE ->
                return if (ctx.hasChannel) Action.PLAY_PAUSE else Action.NONE
            // VOL +/− și mute de pe telecomandă: volum oriunde pe
            // ecranul TV, cu bara verticală clasică pe imagine.
            RemoteKey.VOLUME_UP -> return Action.VOLUME_UP
            RemoteKey.VOLUME_DOWN -> return Action.VOLUME_DOWN
            RemoteKey.VOLUME_MUTE -> return Action.VOLUME_MUTE
            RemoteKey.KEY_F ->
                return if (ctx.searchInputFocused) Action.NONE
                else Action.TOGGLE_FAVORITE
            RemoteKey.KEY_C ->
                return if (ctx.searchInputFocused) Action.NONE
                else Action.SUBTITLES
            else -> Unit
        }

        return when (ctx.overlay) {
            Overlay.CHANNELS, Overlay.GROUPS, Overlay.SETTINGS -> when (key) {
                RemoteKey.DPAD_UP -> Action.NAV_UP
                RemoteKey.DPAD_DOWN -> Action.NAV_DOWN
                RemoteKey.DPAD_LEFT, RemoteKey.PAGE_UP -> when {
                    ctx.overlay == Overlay.SETTINGS &&
                        key == RemoteKey.DPAD_LEFT -> Action.SETTING_PREVIOUS
                    ctx.overlay == Overlay.CHANNELS && ctx.lrChangeGroups &&
                        key == RemoteKey.DPAD_LEFT ->
                        Action.CHANGE_GROUP_PREVIOUS
                    else -> Action.PAGE_PREVIOUS
                }
                RemoteKey.DPAD_RIGHT, RemoteKey.PAGE_DOWN -> when {
                    ctx.overlay == Overlay.SETTINGS &&
                        key == RemoteKey.DPAD_RIGHT -> Action.SETTING_NEXT
                    ctx.overlay == Overlay.CHANNELS && ctx.lrChangeGroups &&
                        key == RemoteKey.DPAD_RIGHT -> Action.CHANGE_GROUP_NEXT
                    else -> Action.PAGE_NEXT
                }
                RemoteKey.OK -> Action.CONFIRM
                RemoteKey.KEY_A ->
                    if (ctx.overlay == Overlay.CHANNELS) Action.TOGGLE_SORT_AZ
                    else Action.NONE
                else -> Action.NONE
            }
            Overlay.SEARCH -> when (key) {
                RemoteKey.DPAD_UP, RemoteKey.DPAD_DOWN,
                RemoteKey.PAGE_UP, RemoteKey.PAGE_DOWN, RemoteKey.OK ->
                    Action.CONFIRM // navigarea fină rămâne în MainActivity
                else -> Action.NONE
            }
            Overlay.PROGRAMME -> when (key) {
                RemoteKey.DPAD_LEFT -> Action.PROGRAMME_DAY_PREVIOUS
                RemoteKey.DPAD_RIGHT -> Action.PROGRAMME_DAY_NEXT
                RemoteKey.DPAD_UP -> Action.PROGRAMME_SCROLL_UP
                RemoteKey.DPAD_DOWN -> Action.PROGRAMME_SCROLL_DOWN
                RemoteKey.OK -> Action.OPEN_CHANNELS
                else -> Action.NONE
            }
            Overlay.ROUND_MENU -> when (key) {
                RemoteKey.DPAD_UP -> Action.ROUND_MOVE_UP
                RemoteKey.DPAD_DOWN -> Action.ROUND_MOVE_DOWN
                RemoteKey.DPAD_LEFT -> Action.ROUND_MOVE_LEFT
                RemoteKey.DPAD_RIGHT -> Action.ROUND_MOVE_RIGHT
                RemoteKey.OK -> Action.CONFIRM
                else -> Action.NONE
            }
            Overlay.NONE -> when (key) {
                // Sus/Jos în imagine: canal anterior/următor (clasic).
                RemoteKey.DPAD_UP -> Action.CHANNEL_PREVIOUS
                RemoteKey.DPAD_DOWN -> Action.CHANNEL_NEXT
                // Stânga/dreapta pe imagine rămân ca în clasic:
                // lista / programul la live, salt ±10s la filme.
                // Volumul e pe Sus/Jos ȚINUT apăsat (apăsarea scurtă
                // Sus/Jos schimbă canalul), cu bară verticală pe
                // ecran — vezi longPressVolumeSteps.
                RemoteKey.DPAD_LEFT ->
                    if (!ctx.isLive && ctx.hasChannel) Action.SEEK_BACK
                    else Action.OPEN_CHANNELS
                RemoteKey.DPAD_RIGHT ->
                    if (!ctx.isLive && ctx.hasChannel) Action.SEEK_FORWARD
                    else Action.OPEN_PROGRAMME
                RemoteKey.OK -> Action.OPEN_CHANNELS
                RemoteKey.MEDIA_REWIND ->
                    if (!ctx.isLive) Action.SEEK_BACK else Action.NONE
                RemoteKey.MEDIA_FAST_FORWARD ->
                    if (!ctx.isLive) Action.SEEK_FORWARD else Action.NONE
                else -> Action.NONE
            }
        }
    }
}
