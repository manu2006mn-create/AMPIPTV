package com.ampiptv.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * AMPIPTV — varianta clasică Smart TV (1.2.9), o singură activitate.
 *
 * Modelul cerut de Manu (video clasic tip Smart IPTV): imaginea canalului
 * e fullscreen în fundal tot timpul, fără ecran Acasă cu hero/carduri.
 * Lista de canale, grupurile și setările sunt panouri semi-transparente
 * închise peste imagine, în stânga, cu rânduri numerotate și selecția
 * marcată cu linii albastre sus/jos. La schimbarea canalului apare o bară
 * subțire jos (număr + nume + program EPG), ceasul sus-stânga și un
 * spinner centrat; overlay-ul dispare singur.
 *
 * Listele pot avea mii de canale (grupuri de sute/mii): parsarea se face
 * în fundal, listele sunt RecyclerView virtualizate cu bind ieftin (fără
 * logo-uri în rânduri), selecția e un index (nu focus per rând), EPG-ul
 * are cache de potrivire + căutare binară, căutarea e în fundal cu
 * debounce, iar saltul se poate face pe pagini sau la număr din meniu,
 * cu tastatura pe ecran (telecomanda Thomson a lui Manu nu are cifre,
 * taste colorate sau MENU/CC: OK, Back, TV, gear, CH, D-pad; vezi
 * RemoteLogic). OK scurt în redare deschide lista clasică; apăsarea
 * lungă pe OK deschide discul mic circular de setări din referința
 * lui Manu (Format sus, Program dreapta, Play-Pauză jos, Audio
 * stânga, Setări în centru), peste imagine, navigare D-pad geometrică.
 * În listă, apăsarea lungă pe OK deschide acțiunile canalului.
 *
 * Activarea rămâne doar prin e-mail + panoul administratorului, ca
 * înainte. Nu există adăugare de playlist, Xtream, cod TV, Premium, Lock
 * MAC sau control parental. O eventuală categorie de adulți din listă e
 * filtrată din interfață. Tema: albastru-argintiu, logo propriu, română.
 */
// OptIn pentru API-urile Media3 marcate @UnstableApi folosite aici
// (PlayerView.setKeepContentOnPlayerReset, DefaultMediaSourceFactory).
@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private enum class Screen { ACTIVATION, WAITING, BLOCKED, TV }

    /** Panoul semi-transparent deschis peste imagine (sau niciunul). */
    private enum class Overlay {
        NONE, CHANNELS, GROUPS, SETTINGS, SEARCH, PROGRAMME, ROUND_MENU
    }

    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()
    /** Fir separat pentru EPG: descărcarea/parsarea nu blochează redarea. */
    private val epgIo = Executors.newSingleThreadExecutor()
    /** Fir separat pentru preîncărcarea vecinilor (fast-zap). */
    private val prefetchIo = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var screen: Screen = Screen.ACTIVATION
    private var overlay: Overlay = Overlay.NONE

    // ---------- date: canale, grupuri, contextul listei curente ----------
    private var channels: List<Channel> = emptyList()
    private var channelsByGroup: Map<String, List<Channel>> = emptyMap()
    private var groupEntries: List<ClassicLogic.GroupEntry> = emptyList()
    private var favorites: MutableSet<String> = mutableSetOf()

    /**
     * Contextul listei curente (grup / toate / favorite / căutare):
     * canalele afișate, titlul din antet și intrarea de grup (pentru
     * antetele de subsecțiune), dacă există.
     */
    private class ListContext(
        val title: String,
        val items: List<Channel>,
        val entry: ClassicLogic.GroupEntry?
    )

    private var context: ListContext? = null
    /** Indexul canalului redat în contextul curent (-1 = nimic redat). */
    private var playingIndex: Int = -1
    /** Indexul selectat în lista de canale deschisă. */
    private var listSelection: Int = 0
    private var sortAz: Boolean = false

    // ---------- EPG ----------
    @Volatile private var epg: EpgIndex? = null
    @Volatile private var epgStatus: String = "Ghidul TV se încarcă…"
    @Volatile private var epgLoading = false

    // ---------- player ----------
    private var player: ExoPlayer? = null
    private var mediaLoadGeneration = 0
    // Timeout pornire redare: o reîncercare automată, apoi mesaj clar.
    private var playbackRetryCount = 0
    /** Finaluri suspect de rapide consecutive la canalul virtual curent. */
    private var virtualQuickEndCount = 0
    /** Secunda (ms) din episodul virtual la care trecem la următorul,
     *  înainte de genericul de final; null = fără sărit final. */
    private var virtualPlaybackEndMs: Long? = null
    private var virtualOutroRunnable: Runnable? = null
    /** Momentul încărcării episodului virtual curent; anti-bucla
     *  măsoară timpul real redat, nu poziția în fișier (intrarea
     *  aproape de final nu e o eroare, dar nici nu trebuie să
     *  mascheze o buclă de reîncărcări rapide). */
    private var virtualLoadStartedAtMs = 0L
    private var playbackTimeoutRunnable: Runnable? = null
    private var playbackFailureDialogShown = false
    // Măsurare pornire: momentul pregătirii media, pentru log-ul
    // „prima imagine după X ms”.
    private var mediaPrepareStartedAtMs: Long = 0L
    private var firstFrameLoggedForLoad: Boolean = true
    // Fast-zap: preîncărcare vecini + plafon adaptiv inițial.
    private var prefetchGeneration = 0
    private val prefetchedAtMs = mutableMapOf<String, Long>()
    private var adaptiveRampRunnable: Runnable? = null
    private var currentLoadPrefetched = false
    private var currentLoadAdaptive = false
    private var playlistSyncInFlight = false
    private var cachedSubtitleUrl: String? = null
    private var cachedSubtitleContent: String? = null
    private var programmeDayOffset = 0

    // ---------- vederi TV (construite o dată, peste imagine) ----------
    private var tvFrame: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var clockView: TextView? = null
    private var spinnerView: ProgressBar? = null
    private var infoBar: View? = null
    private var infoTitle: TextView? = null
    private var infoProgramme: TextView? = null
    private var infoProgressFill: View? = null
    private var infoProgressRest: View? = null
    private var numberJumpView: TextView? = null
    // Volum: DOAR volumul de sistem al televizorului
    // (AudioManager.STREAM_MUSIC), fără volum separat al playerului și
    // fără bară proprie — televizorul își arată singur bara, o singură
    // dată. Bara noastră + OSD-ul TV apăreau amândouă pe Thomson.
    // Sus/Jos ținut apăsat pe imagine = volum; scurt = canal.
    private var upDownPendingKey = 0
    private var upDownLongFired = false
    private val upDownLongRunnable = Runnable {
        if (upDownPendingKey != 0 && !upDownLongFired) {
            upDownLongFired = true
            adjustVolumeBySteps(
                RemoteLogic.longPressVolumeSteps(
                    remoteKeyOf(upDownPendingKey), remoteContext()))
            main.postDelayed(upDownRepeatRunnable, VOLUME_REPEAT_MS)
        }
    }
    private val upDownRepeatRunnable = object : Runnable {
        override fun run() {
            if (upDownPendingKey != 0 && upDownLongFired) {
                adjustVolumeBySteps(
                    RemoteLogic.longPressVolumeSteps(
                        remoteKeyOf(upDownPendingKey), remoteContext()))
                main.postDelayed(this, VOLUME_REPEAT_MS)
            }
        }
    }
    private var panelView: View? = null
    private var programmePanel: View? = null
    // Meniul principal rotund, peste imagine.
    private var roundMenuView: View? = null
    private var roundButtons: List<View> = emptyList()
    private var roundCenterLabel: TextView? = null
    private var roundSelection: Int = 0
    private var roundLabelPill: TextView? = null

    // Starea panourilor deschise (pentru taste + actualizări ieftine).
    private var channelAdapter: ClassicChannelAdapter? = null
    private var channelListView: RecyclerView? = null
    private var groupAdapter: ClassicGroupAdapter? = null
    private var groupListView: RecyclerView? = null
    private var groupSelection: Int = 0
    private var settingsAdapter: ClassicSettingsAdapter? = null
    private var settingsListView: RecyclerView? = null
    private var settingsSelection: Int = 0
    private var searchInputView: EditText? = null
    private var searchAdapter: ClassicChannelAdapter? = null
    private var searchListView: RecyclerView? = null
    private var searchResults: List<Channel> = emptyList()
    private var searchSelection: Int = 0
    private var searchGeneration = 0

    // Salt la număr de canal (tastatură pe ecran din meniu; cifrele de pe
    // telecomenzi care le au rămân echivalent, cu timeout).
    private var typedNumber: Int = 0
    private val numberJumpRunnable = Runnable { confirmNumberJump() }

    // Apăsare lungă pe OK (butonul central): meniul de acțiuni al canalului.
    private var okPressPending = false
    private var okLongFired = false
    private val okLongRunnable = Runnable {
        if (okPressPending && !okLongFired) {
            okLongFired = true
            showLongOkMenu()
        }
    }

    private var pairingGeneration = 0
    private var pendingUpdateApk: File? = null
    private var updateDialogShown = false
    private var lastAccessCheckMs = 0L
    private val accessCheckRunnable = object : Runnable {
        override fun run() {
            // Reîncărcare automată periodică (Auto): lista se aduce
            // singură, fără intervenție și fără oprirea redării;
            // verificarea de acces e inclusă în sincronizare.
            if (store.reloadOnStart()) {
                syncPlaylistInBackground()
            } else {
                checkAccessInBackground()
            }
            main.postDelayed(this, ACCESS_CHECK_INTERVAL_MS)
        }
    }

    /** Ascunde bara de info + ceasul după câteva secunde de redare curată. */
    private val hideInfoRunnable = Runnable {
        if (overlay == Overlay.NONE) {
            infoBar?.visibility = View.GONE
            clockView?.visibility = View.GONE
        }
    }

    /** Ceas + progres VOD/program, actualizate cât bara de info e vizibilă. */
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateClock()
            if (infoBar?.visibility == View.VISIBLE) updateInfoProgress()
            main.postDelayed(this, 1_000)
        }
    }

    // ---------- culori: panouri transparente incolore, ca referința clasică ----------
    private val bg = Color.parseColor("#050505")
    private val panelColor = Color.argb(140, 0, 0, 0) // transparent incolor, ca Smart IPTV clasic
    private val separatorColor = Color.argb(90, 255, 255, 255)
    private val silver = Color.parseColor("#E8E8E8")
    private val textMain = Color.parseColor("#FFFFFF")
    private val textDim = Color.parseColor("#D8D8D8")
    private val starDim = Color.parseColor("#AAAAAA")
    /** Accentul temei (nuanță albastru-argintiu aleasă în Setări). */
    private var accent: Int = ClassicLogic.THEME_SHADES[0].accentArgb

    /**
     * Scală de interfață TV: proporțiile rămân aceleași indiferent de
     * densitatea raportată de stick (540dp, 720dp etc.).
     */
    private val uiScale: Float by lazy {
        val heightDp = resources.displayMetrics.heightPixels /
            resources.displayMetrics.density
        (heightDp / 780f).coerceIn(0.60f, 0.95f)
    }

    private fun dp(v: Int): Int = (v * uiScale * resources.displayMetrics.density).toInt()
    private fun sp(v: Float): Float = v * uiScale

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Tastele VOL ale telecomenzii controlează volumul media al
        // sistemului (STREAM_MUSIC) — singurul volum al aplicației.
        setVolumeControlStream(AudioManager.STREAM_MUSIC)
        store = Store(this)
        favorites = store.favorites()
        // Actualizare automată: verificăm la fiecare pornire, indiferent
        // de ecran (activare, blocat sau canale); dacă există versiune
        // nouă se descarcă singură și pornește instalatorul.
        checkForUpdate(manual = false)
        accent = ClassicLogic.themeShade(store.themeShadeIndex()).accentArgb
        val email = store.ownerEmail()
        when {
            email.isNullOrBlank() -> showActivation()
            store.isApprovedCached() && store.hasPlaylist() -> {
                // Parsare în fundal: lista poate avea mii de canale și nu
                // are voie să înghețe pornirea.
                showLoading()
                io.execute {
                    val parsed = store.readPlaylist()
                        ?.let { M3uParser.parse(it) }
                        .orEmpty()
                    // Dispozitiv șters/dezactivat/expirat din panou:
                    // nu se mai redă nimic, nici canalele gratuite din
                    // lista cache. Eroare de rețea = lăsăm cache-ul.
                    val access = ActivationClient(store).status()
                    main.post {
                        if (screen == Screen.BLOCKED) return@post
                        if (blockIfAccessDenied(access)) return@post
                        setChannels(parsed)
                        if (channels.isEmpty()) {
                            showWaiting(email, registerFirst = false)
                        } else {
                            enterTv(autoplayLast = true)
                            if (store.reloadOnStart()) syncPlaylistInBackground()
                            loadEpgInBackground()
                            checkAccessInBackground()
                            main.postDelayed(
                                accessCheckRunnable, ACCESS_CHECK_INTERVAL_MS
                            )
                        }
                    }
                }
            }
            else -> showWaiting(email, registerFirst = false)
        }
    }

    override fun onPause() {
        // În fundal nu ținem ecranul treaz; la revenire se reface
        // dacă redarea continuă.
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        updateKeepScreenOn()
        val apk = pendingUpdateApk
        if (apk != null && canInstallPackages()) {
            pendingUpdateApk = null
            launchInstaller(apk)
        }
        if (screen == Screen.TV &&
            System.currentTimeMillis() - lastAccessCheckMs > 60_000
        ) {
            checkAccessInBackground()
        }
        // Revenire din fundal/trezire: lista se reîncarcă automat
        // dacă a trecut intervalul, fără să întrerupă redarea.
        if (screen == Screen.TV && ClassicLogic.autoReloadDue(
                store.reloadOnStart(), store.lastPlaylistReloadAt(),
                System.currentTimeMillis(), ACCESS_CHECK_INTERVAL_MS
            )
        ) {
            syncPlaylistInBackground()
        }
    }

    override fun onDestroy() {
        pairingGeneration++
        releasePlayer()
        main.removeCallbacks(accessCheckRunnable)
        main.removeCallbacks(tickRunnable)
        main.removeCallbacks(hideInfoRunnable)
        main.removeCallbacks(numberJumpRunnable)
        main.removeCallbacks(okLongRunnable)
        cancelPlaybackTimeout()
        io.shutdownNow()
        epgIo.shutdownNow()
        prefetchIo.shutdownNow()
        super.onDestroy()
    }

    /** Înlocuiește lista de canale și indexurile derivate (o singură trecere). */
    private fun setChannels(parsed: List<Channel>) {
        // Fără categorie de adulți în interfață, chiar dacă lista ar avea una.
        channels = ClassicLogic.filterAdult(parsed)
        channelsByGroup = ClassicLogic.indexByGroup(channels)
        groupEntries = ClassicLogic.groupEntries(channels)
    }

    // ---------- ajutoare UI ----------
    private fun label(
        text: String,
        sizeSp: Float,
        color: Int = textMain,
        bold: Boolean = false,
        maxLines: Int = 0
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = sp(sizeSp)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (maxLines > 0) {
            this.maxLines = maxLines
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    /**
     * Logo AMPIPTV propriu. Dacă resursa `ic_logo_full` există (logo-ul
     * real, decodat din logo/logo-ui.b64 în CI), se afișează imaginea
     * completă; altfel marcajul vectorial + wordmark albastru-argintiu.
     */
    private fun logoView(textSp: Float = 26f): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val fullLogoRes = resources.getIdentifier("ic_logo_full", "drawable", packageName)
        if (fullLogoRes != 0) {
            val size = dp((textSp * 2f).toInt())
            row.addView(ImageView(this).apply {
                setImageResource(fullLogoRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "AMPIPTV"
                layoutParams = LinearLayout.LayoutParams(size, size)
            })
            return row
        }
        val markSize = dp((textSp * 1.35f).toInt())
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            layoutParams = LinearLayout.LayoutParams(markSize, markSize)
                .apply { marginEnd = dp(10) }
        })
        val name = SpannableString("AMPIPTV").apply {
            setSpan(ForegroundColorSpan(silver), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(accent), 3, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row.addView(TextView(this).apply {
            text = name
            textSize = sp(textSp)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.04f
        })
        return row
    }

    private fun bigButton(
        text: String,
        primary: Boolean = false,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        this.text = text
        textSize = sp(16f)
        setTextColor(textMain)
        isAllCaps = false
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(10), dp(18), dp(10))
        minHeight = 0
        minimumHeight = 0
        setBackgroundResource(
            if (primary) R.drawable.primary_pill_bg else R.drawable.focusable_bg
        )
        isFocusable = true
        isFocusableInTouchMode = false
        setOnClickListener { onClick() }
    }

    private fun spinner(sizeDp: Int = 44): ProgressBar = ProgressBar(this).apply {
        indeterminateTintList = ColorStateList.valueOf(accent)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private var currentToast: Toast? = null

    private fun toast(msg: String) {
        // Fără coadă: un mesaj nou îl înlocuiește pe cel vechi, scurt.
        currentToast?.cancel()
        currentToast = Toast.makeText(this, msg, Toast.LENGTH_SHORT)
        currentToast?.show()
    }

    private fun rootLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    /** Ecran scurt de încărcare cât se parsează lista mare în fundal. */
    private fun showLoading() {
        screen = Screen.WAITING
        val root = rootLayout().apply { gravity = Gravity.CENTER }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        box.addView(logoView(40f))
        box.addView(spinner(48).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(30)
        })
        box.addView(label("Încarc lista de canale…", 17f, textDim).apply {
            setPadding(0, dp(18), 0, 0)
        })
        root.addView(box)
        setContentView(root)
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    private fun starText(channel: Channel): String =
        if (channel.favoriteKey in favorites) "★" else "☆"

    private fun starColor(channel: Channel): Int =
        if (channel.favoriteKey in favorites) accent else starDim

    private fun toggleFavorite(channel: Channel, announce: Boolean = true): Boolean {
        val nowFavorite = channel.favoriteKey !in favorites
        store.setFavorite(channel.favoriteKey, nowFavorite)
        favorites = store.favorites()
        if (announce) {
            toast(
                if (nowFavorite) "Adăugat la favorite: ${displayName(channel)}"
                else "Scos de la favorite: ${displayName(channel)}"
            )
        }
        return nowFavorite
    }

    /** Numele curat de afișat (fără sufixe URL/token), vezi ClassicLogic. */
    private fun displayName(channel: Channel): String =
        ClassicLogic.cleanDisplayTitle(channel.name).title

    /** Programul curent real din EPG, dacă ghidul e pornit și are date. */
    private fun epgNow(channel: Channel): EpgProgramme? {
        if (!store.epgEnabled() || channel.section != Section.LIVE) return null
        return epg?.nowProgramme(channel)
    }

    // ---------- EPG: încărcare în fundal, cache, încălzire potriviri ----------
    private fun loadEpgInBackground(force: Boolean = false) {
        if (!store.epgEnabled()) {
            epgStatus = "Ghidul TV (EPG) este oprit din Setări."
            return
        }
        if (epgLoading && !force) return
        epgLoading = true
        epgIo.execute {
            try {
                val sources = Epg.sourcesFor(store.readPlaylist())
                val cachedSource = store.epgSourceUrl()
                val cacheAge = System.currentTimeMillis() - store.epgFetchedAt()
                val cacheUsable = cachedSource != null && cachedSource in sources
                if (epg == null && cacheUsable) {
                    store.readEpgCache()?.let { xml ->
                        val index = Epg.parse(String(xml, Charsets.UTF_8))
                        if (index.programmeCount > 0) {
                            epg = index
                            epgStatus = epgStatusText(index, cachedSource)
                            warmEpgCache(index)
                            main.post { refreshEpgViews() }
                        }
                    }
                }
                val fresh = cacheUsable && cacheAge in 0 until Epg.MAX_AGE_MS
                if (!force && fresh && epg != null) return@execute

                var lastError: Exception? = null
                for (source in sources) {
                    try {
                        val xml = Epg.downloadXml(source)
                        val index = Epg.parse(String(xml, Charsets.UTF_8))
                        if (index.programmeCount == 0) {
                            lastError = IllegalStateException("ghid gol")
                            continue
                        }
                        store.saveEpgCache(xml, source)
                        epg = index
                        epgStatus = epgStatusText(index, source)
                        warmEpgCache(index)
                        main.post { refreshEpgViews() }
                        return@execute
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                if (epg == null) {
                    epgStatus = "Ghidul TV nu a putut fi descărcat. " +
                        "Verifică internetul; canalele merg în continuare."
                    main.post { refreshEpgViews() }
                }
                lastError?.let { /* detaliile nu se loghează: sursa poate fi din playlist */ }
            } finally {
                epgLoading = false
            }
        }
    }

    /**
     * Încălzește cache-ul de potrivire EPG pentru toate canalele, pe firul
     * de fundal: derularea rapidă prin mii de rânduri nu mai normalizează
     * nimic în bind, lookup-ul devine O(1).
     */
    private fun warmEpgCache(index: EpgIndex) {
        for (channel in channels) {
            if (channel.section == Section.LIVE) index.channelIdFor(channel)
        }
    }

    private fun epgStatusText(index: EpgIndex, source: String?): String {
        val fetched = store.epgFetchedAt()
        val whenText = if (fetched > 0) " · actualizat ${formatTime(fetched)}" else ""
        return "Sursa: ${source?.let { Epg.sourceName(it) } ?: "—"}" +
            " · ${index.channelCount} canale în ghid$whenText"
    }

    private fun refreshEpgViews() {
        channelAdapter?.notifyDataSetChanged()
        if (screen == Screen.TV) updateInfoBar()
        if (overlay == Overlay.SETTINGS) settingsAdapter?.notifyDataSetChanged()
    }

    // ---------- actualizare din aplicație ----------
    private fun installedVersionCode(): Int = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION") info.versionCode
        }
    } catch (_: Exception) { 0 }

    private fun installedVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    private var autoUpdateStarted = false

    private fun checkForUpdate(manual: Boolean) {
        if (!manual && autoUpdateStarted) return
        if (manual) toast("Verific actualizările…")
        io.execute {
            val remote = try {
                UpdateChecker.fetchRemoteVersion()
            } catch (_: Exception) { null }
            main.post {
                when {
                    remote == null -> if (manual) {
                        toast("Nu am putut verifica actualizările. Verifică internetul.")
                    }
                    UpdateChecker.isNewer(remote, installedVersionCode()) -> {
                        // Automat, fără descărcare manuală: descarcă și
                        // pornește instalatorul (Android cere doar
                        // confirmarea finală de instalare, o apăsare).
                        if (!autoUpdateStarted) {
                            autoUpdateStarted = true
                            toast("Actualizare nouă ${remote.versionName}: o descarc automat…")
                            downloadAndInstallUpdate()
                        }
                    }
                    manual -> toast(
                        "Ești la zi: AMPIPTV ${installedVersionName()} " +
                            "este cea mai nouă versiune."
                    )
                }
            }
        }
    }

    private fun showUpdateDialog(remote: UpdateChecker.RemoteVersion) {
        updateDialogShown = true
        AlertDialog.Builder(this)
            .setTitle("Actualizare disponibilă")
            .setMessage(
                "Există o versiune nouă AMPIPTV ${remote.versionName} " +
                    "(acum ai ${installedVersionName()}).\n\n" +
                    "Apasă „Actualizează” ca să descarc și să pornesc instalarea. " +
                    "Dacă Android refuză instalarea peste versiunea veche " +
                    "(semnătură diferită între build-uri de test), dezinstalează " +
                    "întâi versiunea veche, apoi instalează din nou."
            )
            .setPositiveButton("Actualizează") { _, _ ->
                updateDialogShown = false
                downloadAndInstallUpdate()
            }
            .setNegativeButton("Mai târziu") { _, _ ->
                updateDialogShown = false
                store.snoozeUpdate()
            }
            .setOnCancelListener {
                updateDialogShown = false
                store.snoozeUpdate()
            }
            .show()
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            packageManager.canRequestPackageInstalls()

    private fun downloadAndInstallUpdate() {
        val target = File(File(cacheDir, "updates"), UpdateChecker.APK_FILE_NAME)
        val progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(accent)
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Descarc actualizarea…")
            .setView(progress)
            .setCancelable(false)
            .show()
        io.execute {
            try {
                UpdateChecker.downloadApk(target) { percent ->
                    main.post {
                        if (percent >= 0) {
                            progress.isIndeterminate = false
                            progress.progress = percent
                        }
                    }
                }
                main.post {
                    dialog.dismiss()
                    if (canInstallPackages()) {
                        launchInstaller(target)
                    } else {
                        pendingUpdateApk = target
                        showInstallPermissionDialog()
                    }
                }
            } catch (_: Exception) {
                main.post {
                    dialog.dismiss()
                    toast(
                        "Descărcarea actualizării a eșuat. Verifică internetul " +
                            "și încearcă din nou din Setări."
                    )
                }
            }
        }
    }

    private fun showInstallPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle("Permisiune de instalare")
            .setMessage(
                "Actualizarea e descărcată, dar Android cere permisiunea ca " +
                    "AMPIPTV să instaleze aplicații.\n\n" +
                    "Apasă „Deschide setările”, activează „Permite din această " +
                    "sursă” pentru AMPIPTV, apoi revino aici: instalarea pornește " +
                    "automat. Dacă nu pornește, apasă din nou „Verifică " +
                    "actualizări” în Setări."
            )
            .setPositiveButton("Deschide setările") { _, _ ->
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    toast(
                        "Deschide manual: Setări → Aplicații → AMPIPTV → " +
                            "Instalare din surse necunoscute."
                    )
                }
            }
            .setNegativeButton("Mai târziu", null)
            .show()
    }

    private fun launchInstaller(apk: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast(
                "Nu am putut porni instalatorul. Descarcă APK-ul din " +
                    "release-ul GitHub și instalează-l cu Downloader."
            )
        }
    }

    // ---------- activare cu e-mail + aprobare din panou (neschimbat) ----------
    private fun centeredColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(64), dp(48), dp(64), dp(48))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun showActivation() {
        screen = Screen.ACTIVATION
        overlay = Overlay.NONE
        pairingGeneration++

        val root = rootLayout()
        val content = centeredColumn()
        content.addView(logoView(44f))
        content.addView(label("Activare", 28f, textMain, bold = true).apply {
            setPadding(0, dp(28), 0, dp(8))
        })
        content.addView(label(
            "Introdu adresa ta de e-mail. Cererea ajunge la administrator, " +
                "care îți aprobă accesul și îți pune lista de canale.",
            19f, textDim
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(28))
        })
        val emailInput = EditText(this).apply {
            hint = "adresa@email.com"
            textSize = sp(19f)
            setSingleLine(true)
            setTextColor(textMain)
            setHintTextColor(textDim)
            setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            store.ownerEmail()?.let { setText(it) }
            layoutParams = LinearLayout.LayoutParams(
                dp(560), ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        content.addView(emailInput)
        val sendBtn = bigButton("Trimite cererea de activare", primary = true) {
            val email = emailInput.text.toString().trim().lowercase()
            if (!EMAIL_PATTERN.matches(email)) {
                toast("Introdu o adresă de e-mail validă.")
            } else {
                store.saveOwnerEmail(email)
                showWaiting(email, registerFirst = true)
            }
        }
        content.addView(sendBtn, LinearLayout.LayoutParams(
            dp(560), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(18) })
        content.addView(label("Device ID: ${store.deviceId()}", 15f, textDim).apply {
            setPadding(0, dp(28), 0, 0)
        })

        root.addView(content)
        setContentView(root)
        emailInput.requestFocus()
    }

    private fun showWaiting(email: String, registerFirst: Boolean, reactivate: Boolean = false) {
        screen = Screen.WAITING
        overlay = Overlay.NONE
        val generation = ++pairingGeneration

        val root = rootLayout()
        val content = centeredColumn()
        content.addView(logoView(44f))
        val title = label("În așteptarea aprobării", 30f, textMain, bold = true).apply {
            setPadding(0, dp(32), 0, dp(10))
        }
        content.addView(title)
        val status = label(
            "Cererea pentru $email a fost trimisă administratorului.\n" +
                "După aprobare, lista de canale se încarcă automat aici.",
            19f, textDim
        ).apply { gravity = Gravity.CENTER }
        content.addView(status)
        val spin = spinner(44).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(28)
        }
        content.addView(spin)
        content.addView(label("Device ID: ${store.deviceId()}", 16f, textDim).apply {
            setPadding(0, dp(28), 0, dp(20))
        })
        val checkBtn = bigButton("Verifică acum") {
            showWaiting(email, registerFirst = false)
        }
        content.addView(checkBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val changeBtn = bigButton("Schimbă e-mailul") { showActivation() }
        content.addView(changeBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })
        if (store.isApprovedCached() && channels.isNotEmpty()) {
            val enterBtn = bigButton("Intră la canale") {
                pairingGeneration++
                enterTv(autoplayLast = true)
            }
            content.addView(enterBtn, LinearLayout.LayoutParams(
                dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) })
        }

        root.addView(content)
        setContentView(root)
        checkBtn.requestFocus()

        io.execute { pollActivation(generation, email, registerFirst, title, status, spin, reactivate) }
    }

    /** Înregistrare + polling stare, ca vechea aplicație. Fir de fundal. */
    private fun pollActivation(
        generation: Int,
        email: String,
        registerFirst: Boolean,
        title: TextView,
        status: TextView,
        spin: ProgressBar,
        reactivate: Boolean = false
    ) {
        val client = ActivationClient(store)
        var needRegister = registerFirst
        var useReactivate = reactivate
        while (generation == pairingGeneration) {
            val result = if (needRegister) {
                needRegister = false
                client.register(email, reactivate = useReactivate)
            } else {
                client.status()
            }
            when (result) {
                is ActivationResult.Active -> {
                    if (!result.accessActive) {
                        store.saveApproved(false)
                        main.post {
                            if (generation != pairingGeneration) return@post
                            title.text = "Abonament expirat"
                            status.text = "Abonamentul a expirat sau este inactiv. " +
                                "Contactează administratorul pentru reînnoire; " +
                                "după reînnoire accesul revine automat."
                        }
                    } else {
                        store.saveApproved(true)
                        main.post {
                            if (generation != pairingGeneration) return@post
                            title.text = "Aprobat!"
                            status.text = "Încarc lista de canale pusă de administrator…"
                        }
                        if (syncPlaylistOnce(client, generation, title, status, spin)) return
                    }
                }
                ActivationResult.Pending -> {
                    store.saveApproved(false)
                    main.post {
                        if (generation != pairingGeneration) return@post
                        title.text = "În așteptarea aprobării"
                        status.text = "Cererea pentru $email e la administrator.\n" +
                            "După aprobare, lista de canale se încarcă automat aici."
                    }
                }
                ActivationResult.UnknownDevice -> {
                    // Dispozitiv/cont șters din panou: cerem reactivarea
                    // automat, cu e-mailul salvat; administratorul aprobă.
                    needRegister = true
                    useReactivate = true
                    main.post {
                        if (generation != pairingGeneration) return@post
                        title.text = "Reactivare cont"
                        status.text = "Dispozitivul nu mai există în panou. " +
                            "Am trimis cererea de reactivare pentru $email; " +
                            "după aprobarea administratorului canalele revin automat."
                    }
                    continue
                }
                ActivationResult.Revoked -> {
                    store.saveApproved(false)
                    main.post {
                        if (generation != pairingGeneration) return@post
                        title.text = "Acces dezactivat"
                        status.text = "Acest dispozitiv a fost dezactivat de administrator. " +
                            "Apasă „Reactivează contul” ca să trimiți cererea; " +
                            "după aprobarea administratorului accesul revine automat."
                    }
                }
                is ActivationResult.Error -> main.post {
                    if (generation != pairingGeneration) return@post
                    status.text = result.message + "\nReîncerc automat…"
                }
                else -> Unit
            }
            try {
                Thread.sleep(Config.ACTIVATION_POLL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** Descarcă lista pusă de administrator în panou (parsare în fundal). */
    private fun syncPlaylistOnce(
        client: ActivationClient,
        generation: Int,
        title: TextView,
        status: TextView,
        spin: ProgressBar
    ): Boolean {
        return when (val result = client.downloadPlaylist()) {
            is ActivationResult.Playlist -> {
                val parsed = M3uParser.parse(result.content)
                if (parsed.isEmpty()) {
                    main.post {
                        if (generation != pairingGeneration) return@post
                        status.text = "Lista primită de la administrator nu conține canale. " +
                            "Reîncerc automat…"
                    }
                    false
                } else {
                    store.savePlaylist(result.content, null)
                    main.post {
                        if (generation != pairingGeneration) return@post
                        setChannels(parsed)
                        favorites = store.favorites()
                        toast("Listă încărcată: ${channels.size} canale")
                        enterTv(autoplayLast = true)
                        loadEpgInBackground()
                        main.removeCallbacks(accessCheckRunnable)
                        main.postDelayed(accessCheckRunnable, ACCESS_CHECK_INTERVAL_MS)
                    }
                    true
                }
            }
            ActivationResult.WaitingPlaylist -> {
                main.post {
                    if (generation != pairingGeneration) return@post
                    title.text = "Aprobat!"
                    status.text = "Administratorul îți pune lista de canale. " +
                        "Apare aici automat, fără să faci nimic."
                }
                false
            }
            is ActivationResult.Active -> {
                store.saveApproved(false)
                main.post {
                    if (generation != pairingGeneration) return@post
                    title.text = "Abonament expirat"
                    status.text = "Abonamentul a expirat sau este inactiv. " +
                        "Contactează administratorul pentru reînnoire."
                }
                false
            }
            ActivationResult.Revoked -> {
                store.saveApproved(false)
                main.post {
                    if (generation != pairingGeneration) return@post
                    title.text = "Acces dezactivat"
                    status.text = "Acest dispozitiv a fost dezactivat de administrator. " +
                        "Contactează administratorul."
                }
                false
            }
            is ActivationResult.Error -> {
                main.post {
                    if (generation != pairingGeneration) return@post
                    status.text = result.message + "\nReîncerc automat…"
                }
                false
            }
            else -> false
        }
    }

    /**
     * True dacă accesul e refuzat (șters/dezactivat/expirat/în așteptare)
     * și ecranul de blocare cu „Reactivează contul” a fost arătat.
     * Eroarea de rețea nu blochează.
     */
    private fun blockIfAccessDenied(result: ActivationResult): Boolean {
        return when (result) {
            is ActivationResult.Active -> {
                if (result.accessActive) false else {
                    blockAccess(
                        "Abonament expirat",
                        "Abonamentul a expirat sau este inactiv. " +
                            "Apasă „Reactivează contul” pentru cerere nouă."
                    ); true
                }
            }
            ActivationResult.Revoked -> {
                blockAccess(
                    "Acces dezactivat",
                    "Acest dispozitiv a fost dezactivat de administrator. " +
                        "Apasă „Reactivează contul” pentru cerere nouă."
                ); true
            }
            ActivationResult.UnknownDevice -> {
                blockAccess(
                    "Cont șters din panou",
                    "Dispozitivul sau contul a fost șters din panoul " +
                        "administratorului. Apasă „Reactivează contul” " +
                        "ca să trimiți cererea cu e-mailul tău, fără reinstalare."
                ); true
            }
            ActivationResult.Pending -> {
                blockAccess(
                    "În așteptarea aprobării",
                    "Cererea de activare/reactivare e la administrator."
                ); true
            }
            else -> false
        }
    }

    /** Verifică abonamentul pe server; la expirare/dezactivare blochează. */
    private fun checkAccessInBackground() {
        if (screen != Screen.TV) return
        if (store.ownerEmail().isNullOrBlank()) return
        lastAccessCheckMs = System.currentTimeMillis()
        io.execute {
            when (val result = ActivationClient(store).status()) {
                is ActivationResult.Active -> {
                    if (!result.accessActive) {
                        main.post {
                            blockAccess(
                                "Abonament expirat",
                                "Abonamentul a expirat sau este inactiv. " +
                                    "Contactează administratorul pentru reînnoire."
                            )
                        }
                    }
                }
                ActivationResult.Revoked -> main.post {
                    blockAccess(
                        "Acces dezactivat",
                        "Acest dispozitiv a fost dezactivat de administrator. " +
                            "Apasă „Reactivează contul” pentru cerere nouă."
                    )
                }
                ActivationResult.UnknownDevice -> main.post {
                    blockAccess(
                        "Cont șters din panou",
                        "Dispozitivul sau contul a fost șters din panoul " +
                            "administratorului. Apasă „Reactivează contul” " +
                            "ca să trimiți cererea cu e-mailul tău, fără reinstalare."
                    )
                }
                ActivationResult.Pending -> main.post {
                    blockAccess(
                        "În așteptarea aprobării",
                        "Cererea de activare/reactivare e la administrator."
                    )
                }
                else -> Unit // eroare de rețea: nu blocăm din asta
            }
        }
    }

    /** Blochează accesul: oprește redarea, șterge lista cache, arată blocarea. */
    private fun blockAccess(titleText: String, message: String) {
        if (screen == Screen.BLOCKED) return
        releasePlayer()
        main.removeCallbacks(tickRunnable)
        main.removeCallbacks(accessCheckRunnable)
        store.clearPlaylist()
        store.saveApproved(false)
        setChannels(emptyList())
        context = null
        playingIndex = -1
        showBlocked(titleText, message)
    }

    private fun showBlocked(titleText: String, message: String) {
        screen = Screen.BLOCKED
        overlay = Overlay.NONE
        val email = store.ownerEmail() ?: "—"
        val generation = ++pairingGeneration

        val root = rootLayout()
        val content = centeredColumn()
        content.addView(logoView(44f))
        val title = label(titleText, 30f, textMain, bold = true).apply {
            setPadding(0, dp(32), 0, dp(10))
            gravity = Gravity.CENTER
        }
        content.addView(title)
        val status = label(
            "$message\n\nDupă aprobare, canalele revin automat aici, " +
                "fără reinstalare.",
            19f, textDim
        ).apply { gravity = Gravity.CENTER }
        content.addView(status)
        val spin = spinner(44).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(28)
        }
        content.addView(spin)
        content.addView(label(
            "Cont: $email\nDevice ID: ${store.deviceId()}",
            16f, textDim
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(20))
        })
        val reactivateBtn = bigButton("Reactivează contul", primary = true) {
            val savedEmail = store.ownerEmail()
            if (savedEmail.isNullOrBlank()) {
                showActivation()
            } else {
                showWaiting(savedEmail, registerFirst = true, reactivate = true)
            }
        }
        content.addView(reactivateBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val checkBtn = bigButton("Verifică acum") { showBlocked(titleText, message) }
        content.addView(checkBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })
        val changeBtn = bigButton("Schimbă e-mailul") { showActivation() }
        content.addView(changeBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        root.addView(content)
        setContentView(root)
        reactivateBtn.requestFocus()

        io.execute {
            pollActivation(generation, email, registerFirst = false, title, status, spin)
        }
    }

    /**
     * Reîmprospătare tăcută a listei de pe server la pornire (dacă setarea
     * e pornită). Parsarea e în fundal; redarea curentă nu se întrerupe.
     */
    private fun syncPlaylistInBackground() {
        if (playlistSyncInFlight) return
        playlistSyncInFlight = true
        io.execute {
            try {
            val client = ActivationClient(store)
            val status = client.status()
            if (status is ActivationResult.Active && !status.accessActive) {
                main.post {
                    blockAccess(
                        "Abonament expirat",
                        "Abonamentul a expirat sau este inactiv. " +
                            "Contactează administratorul pentru reînnoire."
                    )
                }
            } else if (status is ActivationResult.Revoked) {
                main.post {
                    blockAccess(
                        "Acces dezactivat",
                        "Acest dispozitiv a fost dezactivat de administrator. " +
                            "Apasă „Reactivează contul” pentru cerere nouă."
                    )
                }
            } else if (status is ActivationResult.UnknownDevice) {
                main.post {
                    blockAccess(
                        "Cont șters din panou",
                        "Dispozitivul sau contul a fost șters din panoul " +
                            "administratorului. Apasă „Reactivează contul” " +
                            "ca să trimiți cererea cu e-mailul tău, fără reinstalare."
                    )
                }
            } else if (status is ActivationResult.Pending) {
                main.post {
                    blockAccess(
                        "În așteptarea aprobării",
                        "Cererea de activare/reactivare e la administrator."
                    )
                }
            } else if (status is ActivationResult.Active && status.accessActive) {
                val result = client.downloadPlaylist()
                if (result is ActivationResult.Playlist) {
                    val parsed = M3uParser.parse(result.content)
                    if (parsed.isNotEmpty()) {
                        store.savePlaylist(result.content, null)
                        store.markPlaylistReloaded()
                        main.post {
                            applyRefreshedChannels(parsed)
                            loadEpgInBackground()
                        }
                    }
                }
            }
            } finally {
                playlistSyncInFlight = false
            }
        }
    }

    /** Reîmprospătează manual lista din panou (Setări / meniu). */
    private fun refreshPlaylistFromServer() {
        toast("Reîmprospătez lista…")
        io.execute {
            when (val result = ActivationClient(store).downloadPlaylist()) {
                is ActivationResult.Playlist -> {
                    val parsed = M3uParser.parse(result.content)
                    if (parsed.isNotEmpty()) {
                        store.savePlaylist(result.content, null)
                        store.markPlaylistReloaded()
                        main.post {
                            applyRefreshedChannels(parsed)
                            toast("Listă actualizată: ${channels.size} canale")
                            loadEpgInBackground()
                        }
                    } else {
                        main.post { toast("Lista de pe server nu conține canale.") }
                    }
                }
                ActivationResult.WaitingPlaylist ->
                    main.post { toast("Administratorul nu a pus încă lista.") }
                is ActivationResult.Error ->
                    main.post { toast(result.message) }
                is ActivationResult.Active ->
                    main.post {
                        blockAccess(
                            "Abonament expirat",
                            "Abonamentul a expirat sau este inactiv. " +
                                "Contactează administratorul pentru reînnoire."
                        )
                    }
                ActivationResult.Revoked ->
                    main.post {
                        blockAccess(
                            "Acces dezactivat",
                            "Acest dispozitiv a fost dezactivat de administrator. " +
                                "Apasă „Reactivează contul” pentru cerere nouă."
                        )
                    }
                ActivationResult.UnknownDevice ->
                    main.post {
                        blockAccess(
                            "Cont șters din panou",
                            "Dispozitivul sau contul a fost șters din panoul " +
                                "administratorului. Apasă „Reactivează contul” " +
                                "ca să trimiți cererea cu e-mailul tău, fără reinstalare."
                        )
                    }
                else ->
                    main.post { toast("Nu am putut actualiza lista. Verifică activarea.") }
            }
        }
    }

    /**
     * Aplică o listă nouă fără să întrerupă redarea curentă: playerul
     * nu e atins deloc, contextul se reconstruiește după titlu/grup,
     * canalul redat și selecția se regăsesc după cheie. Dacă un canal
     * a dispărut din listă, imaginea continuă până alege utilizatorul
     * altul (indexul redat devine -1, fără oprire forțată).
     */
    private fun applyRefreshedChannels(parsed: List<Channel>) {
        val playingKey = currentChannel()?.favoriteKey
        val selectedKey = context?.items?.getOrNull(listSelection)?.favoriteKey
        val oldTitle = context?.title
        val oldEntryName = context?.entry?.name
        setChannels(parsed)
        if (screen != Screen.TV) return
        val entry = groupEntries.firstOrNull { it.name == oldEntryName }
        context = when {
            entry != null -> ListContext(
                entry.name,
                ClassicLogic.channelsForEntry(entry, channelsByGroup),
                entry
            )
            oldTitle == ALL_CHANNELS_TITLE -> allChannelsContext()
            oldTitle == FAVORITES_TITLE -> favoritesContext()
            else -> context
        }
        if (sortAz) {
            context?.let {
                context = ListContext(it.title, ClassicLogic.sortAz(it.items), it.entry)
            }
        }
        playingIndex = ClassicLogic.indexOfKey(context?.items.orEmpty(), playingKey)
        listSelection = ClassicLogic.indexOfKey(context?.items.orEmpty(), selectedKey)
            .takeIf { it >= 0 } ?: playingIndex.coerceAtLeast(0)
        when (overlay) {
            Overlay.CHANNELS -> openChannelList()
            Overlay.GROUPS -> openGroups()
            Overlay.SETTINGS -> settingsAdapter?.notifyDataSetChanged()
            else -> Unit
        }
        updateInfoBar()
    }

    // ---------- ecranul TV clasic: imagine fullscreen + overlay-uri ----------
    private fun allChannelsContext(): ListContext = ListContext(
        ALL_CHANNELS_TITLE,
        ClassicLogic.allChannelsGrouped(groupEntries, channelsByGroup),
        null
    )

    private fun favoritesContext(): ListContext = ListContext(
        FAVORITES_TITLE,
        channels.filter { it.favoriteKey in favorites },
        null
    )

    private fun currentChannel(): Channel? =
        context?.items?.getOrNull(playingIndex)

    /**
     * Intră în varianta clasică: imaginea fullscreen în fundal. La
     * pornire redă direct canalul Info în buclă (implicit; setarea
     * „Canal de pornire” poate alege ultimul canal memorat), înainte
     * de alegerea programului: OK scurt deschide lista clasică, OK
     * lung discul rotund. Dacă nu există canal de pornire, deschide
     * lista de canale peste fundalul cu logo.
     */
    private fun enterTv(autoplayLast: Boolean) {
        screen = Screen.TV
        overlay = Overlay.NONE
        sortAz = false
        buildTvFrame()
        main.removeCallbacks(tickRunnable)
        main.post(tickRunnable)

        // Contextul inițial: grupul canalului de pornire, altfel
        // primul grup.
        val startupChannel = if (autoplayLast) {
            ClassicLogic.startupChannel(
                channels,
                store.startupChannelIndex(),
                store.lastChannelKey()
            )
        } else {
            null
        }
        val entry = when {
            startupChannel != null -> groupEntries.firstOrNull {
                startupChannel.group in it.childGroups
            }
            else -> groupEntries.firstOrNull()
        }
        context = if (entry != null) {
            ListContext(
                entry.name,
                ClassicLogic.channelsForEntry(entry, channelsByGroup),
                entry
            )
        } else {
            allChannelsContext()
        }
        val startupIndex = ClassicLogic.indexOfKey(
            context!!.items, startupChannel?.favoriteKey
        )
        if (autoplayLast && startupIndex >= 0) {
            playingIndex = startupIndex
            listSelection = startupIndex
            startChannel(startupIndex)
        } else {
            playingIndex = -1
            listSelection = 0
            openChannelList()
        }
    }

    /** Construiește cadrul TV: player fullscreen, ceas, spinner, bară info. */
    private fun buildTvFrame() {
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        tvFrame = frame

        // Fundal cu logo, vizibil până pornește primul canal.
        val backdrop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        backdrop.addView(logoView(52f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
        backdrop.addView(label(
            "OK: lista de canale · Ține OK apăsat: setări circulare", 16f, textDim
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
        frame.addView(backdrop)

        val view = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            // Fără controller Media3: comenzile clasice sunt pe taste +
            // bara de info subțire de jos (compactă, translucidă).
            useController = false
            resizeMode = aspectResizeMode(store.aspectModeIndex())
            setKeepContentOnPlayerReset(store.switchTypeIndex() == 1)
            subtitleView?.apply {
                setStyle(
                    CaptionStyleCompat(
                        Color.WHITE, Color.argb(170, 0, 0, 0),
                        Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        Color.BLACK, null
                    )
                )
                setFractionalTextSize(0.06f)
                setBottomPaddingFraction(0.07f)
            }
            setOnClickListener {
                if (overlay == Overlay.NONE) openChannelList()
            }
        }
        playerView = view
        frame.addView(view)
        player?.let { view.player = it }

        // Ceas sus-stânga, ca în varianta clasică.
        val clock = label("", 20f, textMain, bold = true).apply {
            setBackgroundColor(Color.argb(95, 0, 0, 0))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(dp(18), dp(14), 0, 0) }
            visibility = View.GONE
        }
        clockView = clock
        frame.addView(clock)

        // Spinner centrat la încărcarea canalului.
        val spin = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(accent)
            layoutParams = FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER)
            visibility = View.GONE
        }
        spinnerView = spin
        frame.addView(spin)

        // Numărul tastat pentru saltul la canal, mare, sus-dreapta.
        val numberView = label("", 44f, textMain, bold = true).apply {
            setBackgroundColor(Color.argb(110, 0, 0, 0))
            setPadding(dp(20), dp(8), dp(20), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(0, dp(14), dp(18), 0) }
            visibility = View.GONE
        }
        numberJumpView = numberView
        frame.addView(numberView)

        frame.addView(buildInfoBar())
        setContentView(frame)
        frame.isFocusable = true
        frame.isFocusableInTouchMode = false
        frame.requestFocus()
        updateClock()
    }

    /** Procentul curent al volumului media al sistemului. */
    private fun currentVolumePercent(audio: AudioManager): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 0
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return 0
        return (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 + max / 2) / max
    }

    /**
     * Ridică/coboară DOAR volumul de sistem (STREAM_MUSIC) cu pași
     * de 5%. FLAG_SHOW_UI lasă televizorul să-și arate singura bară;
     * aplicația nu desenează una proprie, ca să nu apară două.
     */
    private fun adjustVolumeBySteps(steps: Int) {
        if (steps == 0) return
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val targetPercent = RemoteLogic.volumePercentAfter(
            currentVolumePercent(audio), steps)
        audio.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            RemoteLogic.volumeIndexForPercent(targetPercent, max),
            AudioManager.FLAG_SHOW_UI)
    }

    /** Tasta mute de pe telecomandă: oprește/pornește sunetul. */
    private fun toggleVolumeMute() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE,
            AudioManager.FLAG_SHOW_UI)
    }

    /**
     * Bara clasică subțire de jos: număr + nume (+ insignă, stea), programul
     * EPG curent și grupul; dedesubt o linie de progres (program live sau
     * poziție la film). Butoane mici pentru atingere; telecomanda folosește
     * tastele. Dispare singură după câteva secunde.
     */
    private fun buildInfoBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(145, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            visibility = View.GONE
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(10))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        val title = label("", 22f, textMain, bold = true, maxLines = 1)
        val programme = label(
            "", 15f, ClassicLogic.epgTextColor(store.epgTextColorIndex()).argb,
            maxLines = 1
        )
        texts.addView(title)
        texts.addView(programme)
        row.addView(texts)

        fun infoButton(text: String, action: () -> Unit): Button =
            Button(this).apply {
                this.text = text
                textSize = sp(14f)
                setTextColor(silver)
                isAllCaps = false
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(7), dp(14), dp(7))
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setBackgroundResource(R.drawable.focusable_bg)
                isFocusable = false
                isFocusableInTouchMode = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
                setOnClickListener { action() }
            }
        row.addView(infoButton("◎ Setări circulare") { showPlayerMenu() })
        row.addView(infoButton("Canale") { openChannelList() })
        row.addView(infoButton("Grupuri") { openGroups() })
        row.addView(infoButton("Program") { toggleProgrammePanel() })
        row.addView(infoButton("⚙ Setări") { openSettings() })
        bar.addView(row)

        // Linie subțire de progres, accent albastru-argintiu.
        val progress = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(separatorColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
            )
        }
        val fill = View(this).apply {
            setBackgroundColor(accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f)
        }
        val rest = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        progress.addView(fill)
        progress.addView(rest)
        bar.addView(progress)

        infoBar = bar
        infoTitle = title
        infoProgramme = programme
        infoProgressFill = fill
        infoProgressRest = rest
        return bar
    }

    private fun updateClock() {
        clockView?.text = formatTime(System.currentTimeMillis())
    }

    /** Arată bara de info + ceasul; dispar singure dacă nu e panou deschis. */
    private fun showInfoBar() {
        updateInfoBar()
        updateClock()
        infoBar?.visibility = View.VISIBLE
        clockView?.visibility = View.VISIBLE
        main.removeCallbacks(hideInfoRunnable)
        if (overlay == Overlay.NONE) {
            main.postDelayed(hideInfoRunnable, INFO_BAR_MS)
        }
    }

    private fun updateInfoBar() {
        val channel = currentChannel() ?: run {
            infoTitle?.text = "AMPIPTV"
            infoProgramme?.text = "OK: lista de canale · Ține OK: setări circulare"
            return
        }
        val badge = ClassicLogic.qualityBadge(channel.name)
            ?.let { "  [$it]" }.orEmpty()
        val star = if (channel.favoriteKey in favorites) "  ★" else ""
        val display = ClassicLogic.cleanDisplayTitle(channel.name)
        infoTitle?.text = "${playingIndex + 1}. ${display.title}$badge$star"
        infoProgramme?.setTextColor(
            ClassicLogic.epgTextColor(store.epgTextColorIndex()).argb
        )
        val now = epgNow(channel)
        infoProgramme?.text = when {
            now != null -> "▶ ${ClassicLogic.cleanProgrammeTitle(now.title)} · ${formatTime(now.startMs)}–" +
                "${formatTime(now.stopMs)} · ${channel.group}"
            channel.section == Section.LIVE ->
                "Program indisponibil · ${channel.group}"
            channel.subtitleUrl != null ->
                "${channel.group} · subtitrare română (în listă, ține OK: acțiuni)" +
                    (display.durationLabel?.let { " · $it" } ?: "")
            display.durationLabel != null ->
                "${channel.group} · ${display.durationLabel}"
            else -> channel.group
        }
        updateInfoProgress()
    }

    private fun updateInfoProgress() {
        val channel = currentChannel() ?: return
        val fraction = when {
            channel.section != Section.LIVE -> {
                val exo = player
                val duration = exo?.duration ?: 0L
                if (exo != null && duration > 0) {
                    (exo.currentPosition.toFloat() / duration.toFloat())
                        .coerceIn(0f, 1f)
                } else 0f
            }
            else -> epgNow(channel)
                ?.progress(System.currentTimeMillis()) ?: 0f
        }
        (infoProgressFill?.layoutParams as? LinearLayout.LayoutParams)?.weight = fraction
        (infoProgressRest?.layoutParams as? LinearLayout.LayoutParams)?.weight =
            1f - fraction
        infoProgressFill?.setBackgroundColor(accent)
        infoBar?.requestLayout()
    }

    private fun setSpinnerVisible(visible: Boolean) {
        spinnerView?.indeterminateTintList = ColorStateList.valueOf(accent)
        spinnerView?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    // ---------- panouri semi-transparente peste imagine ----------
    /** Înălțimea unui rând: ~15 canale vizibile pe ecranul TV. */
    private fun classicRowHeightPx(): Int {
        val available = resources.displayMetrics.heightPixels - dp(150)
        return (available / 15).coerceIn(dp(34), dp(54))
    }

    private fun panelWidthPx(): Int =
        (resources.displayMetrics.widthPixels * 0.52f).toInt()

    /**
     * Panou clasic în stânga, peste imagine: antet (stea + titlu + ceas),
     * conținutul (listă) și indiciile telecomenzii Thomson jos.
     */
    private fun buildPanel(
        title: String,
        content: View,
        footer: View?,
        headerStar: Boolean = true
    ): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panelColor)
            layoutParams = FrameLayout.LayoutParams(
                panelWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        if (headerStar) {
            header.addView(label("★", 20f, accent).apply {
                setPadding(0, 0, dp(10), 0)
            })
        }
        header.addView(label(title, 23f, textMain, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        header.addView(label(
            formatTime(System.currentTimeMillis()), 17f, silver, bold = true
        ))
        panel.addView(header)
        panel.addView(View(this).apply {
            setBackgroundColor(accent)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
        })
        panel.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        if (footer != null) panel.addView(footer)
        return panel
    }

    /**
     * Indicii + butoane vizibile pentru telecomanda reală Thomson
     * (fără taste colorate/cifre/MENU/CC): acțiunile sunt și în meniul
     * de la apăsarea lungă pe OK, navigabil cu D-pad.
     */
    private fun remoteHintsFooter(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(12))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun actionButton(text: String, action: () -> Unit) {
            row.addView(Button(this).apply {
                this.text = text
                textSize = sp(14f)
                setTextColor(silver)
                isAllCaps = false
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                isFocusable = false
                isFocusableInTouchMode = false
                setBackgroundResource(R.drawable.focusable_bg)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { action() }
            })
        }
        actionButton("◎ Setări circulare") { showPlayerMenu() }
        actionButton("TV Grupuri") { openGroups() }
        actionButton("⚙ Setări") { openSettings() }
        actionButton("Căutare") { openSearch() }
        box.addView(row)
        box.addView(label(
            "OK: listă / redă  ·  În redare ține OK: setări circulare  ·  " +
                "În listă ține OK: acțiuni canal  ·  " +
                "Back: închide  ·  ◀ ▶: " +
                (if (store.lrButtonsIndex() == 1) "schimbă grupul"
                else "pagină") +
                "  ·  CH▲▼: canal",
            13f, textDim, maxLines = 2
        ).apply { setPadding(dp(6), dp(8), dp(6), 0) })
        return box
    }

    /** Deschide un panou peste imagine (înlocuiește panoul anterior). */
    private fun showPanel(panel: View, newOverlay: Overlay) {
        val frame = tvFrame ?: return
        panelView?.let { frame.removeView(it) }
        programmePanel?.let { frame.removeView(it) }
        programmePanel = null
        removeRoundMenuView()
        panelView = panel
        overlay = newOverlay
        frame.addView(panel)
        main.removeCallbacks(hideInfoRunnable)
        // Antetul panoului are ceasul lui; bara de info revine la închidere.
        infoBar?.visibility = View.GONE
        clockView?.visibility = View.GONE
        tvFrame?.requestFocus()
    }

    /** Închide panoul fără să oprească redarea (Back în varianta clasică). */
    private fun closePanel() {
        panelView?.let { tvFrame?.removeView(it) }
        panelView = null
        programmePanel?.let { tvFrame?.removeView(it) }
        programmePanel = null
        removeRoundMenuView()
        overlay = Overlay.NONE
        channelAdapter = null
        channelListView = null
        groupAdapter = null
        groupListView = null
        settingsAdapter = null
        settingsListView = null
        searchAdapter = null
        searchListView = null
        searchInputView = null
        tvFrame?.requestFocus()
        showInfoBar()
    }

    private fun classicList(): RecyclerView = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@MainActivity)
        isFocusable = false
        isFocusableInTouchMode = false
        // Derulare rapidă prin mii de rânduri: fără animații de item.
        itemAnimator = null
        setHasFixedSize(true)
    }

    // ---------- lista de canale clasică ----------
    private fun openChannelList() {
        val ctx = context ?: allChannelsContext().also { context = it }
        if (listSelection !in ctx.items.indices) {
            listSelection = playingIndex.coerceIn(0, (ctx.items.size - 1).coerceAtLeast(0))
        }
        val rows = ClassicLogic.buildRows(ctx.items) { channel ->
            if (sortAz) null else ClassicLogic.headerFor(ctx.entry, channel)
        }
        val list = classicList()
        val adapter = ClassicChannelAdapter(
            items = ctx.items,
            rows = rows,
            selection = { listSelection },
            playing = { playingIndex },
            onPick = { index ->
                listSelection = index
                startChannel(index)
                closePanel()
            },
            onLongPick = { index ->
                listSelection = index
                ctx.items.getOrNull(index)?.let { channel ->
                    showChannelActions(channel, index, fromSearch = false)
                }
            }
        )
        list.adapter = adapter
        channelAdapter = adapter
        channelListView = list

        val content: View = if (ctx.items.isEmpty()) {
            label(
                when (ctx.title) {
                    FAVORITES_TITLE -> "Nu ai favorite încă.\n" +
                        "Ține OK apăsat pe un canal și alege „Adaugă la favorite”."
                    else -> "Acest grup nu conține canale în lista ta."
                },
                17f, textDim
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(30), dp(30), dp(30), dp(30))
            }
        } else {
            list
        }
        val title = if (sortAz) "${ctx.title}  ·  A-Z" else ctx.title
        showPanel(buildPanel(title, content, remoteHintsFooter()), Overlay.CHANNELS)
        scrollChannelListToSelection()
    }

    private fun scrollChannelListToSelection() {
        val adapter = channelAdapter ?: return
        val list = channelListView ?: return
        val rowPos = adapter.rowPositionFor(listSelection)
        if (rowPos < 0) return
        (list.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(rowPos, classicRowHeightPx() * 6)
    }

    /** Mută selecția în lista de canale și redesenează doar rândurile atinse. */
    private fun moveListSelection(newIndex: Int) {
        val ctx = context ?: return
        if (ctx.items.isEmpty()) return
        val old = listSelection
        listSelection = newIndex.coerceIn(0, ctx.items.size - 1)
        val adapter = channelAdapter ?: return
        adapter.notifySelectionChanged(old, listSelection)
        val rowPos = adapter.rowPositionFor(listSelection)
        val list = channelListView ?: return
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (rowPos < first + 1 || rowPos > last - 1) {
            manager.scrollToPositionWithOffset(rowPos, classicRowHeightPx() * 6)
        }
    }

    // ---------- grupuri clasice (țări, categorii filme, Favorite la final) ----------
    private fun openGroups() {
        // Selecția pornește pe grupul curent (sau Favorite), ca în clasic.
        groupSelection = when (context?.title) {
            FAVORITES_TITLE -> groupEntries.size
            else -> groupEntries.indexOfFirst { it.name == context?.title }
                .takeIf { it >= 0 } ?: groupSelection
        }
        val list = classicList()
        // Favorite e ultimul rând din listă, ca în video; „Toate canalele”
        // e rândul fix de jos, sub listă.
        val favoriteCount = channels.count { it.favoriteKey in favorites }
        val adapter = ClassicGroupAdapter(
            entries = groupEntries,
            favoriteCount = favoriteCount,
            selection = { groupSelection },
            currentTitle = { context?.title },
            onPick = { index -> pickGroup(index) }
        )
        list.adapter = adapter
        groupAdapter = adapter
        groupListView = list
        if (groupSelection !in 0..groupEntries.size) groupSelection = 0

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val allRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            isClickable = true
            setOnClickListener { pickGroup(ALL_GROUP_INDEX) }
        }
        allRow.addView(label("★", 17f, accent).apply { setPadding(0, 0, dp(12), 0) })
        allRow.addView(label(ALL_CHANNELS_TITLE, 18f, textMain, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        allRow.addView(label("${channels.size} canale", 15f, textDim))
        footer.addView(View(this).apply {
            setBackgroundColor(separatorColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            )
        })
        footer.addView(allRow)
        footer.addView(remoteHintsFooter())

        showPanel(buildPanel("Grupuri", list, footer), Overlay.GROUPS)
        val manager = list.layoutManager as? LinearLayoutManager
        manager?.scrollToPositionWithOffset(
            groupSelection.coerceAtMost(groupEntries.size),
            classicRowHeightPx() * 6
        )
    }

    private fun moveGroupSelection(newIndex: Int) {
        val old = groupSelection
        // Ultimul index selectabil e Favorite, după toate grupurile.
        groupSelection = newIndex.coerceIn(0, groupEntries.size)
        groupAdapter?.notifySelectionChanged(old, groupSelection)
        val manager = groupListView?.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (groupSelection < first + 1 || groupSelection > last - 1) {
            manager.scrollToPositionWithOffset(
                groupSelection, classicRowHeightPx() * 6
            )
        }
    }

    /** Alege un grup (sau Favorite / Toate) și deschide lista lui de canale. */
    private fun pickGroup(index: Int) {
        val playingKey = currentChannel()?.favoriteKey
        sortAz = false
        context = when {
            index == ALL_GROUP_INDEX -> allChannelsContext()
            index >= groupEntries.size -> favoritesContext()
            else -> {
                val entry = groupEntries[index]
                ListContext(
                    entry.name,
                    ClassicLogic.channelsForEntry(entry, channelsByGroup),
                    entry
                )
            }
        }
        playingIndex = ClassicLogic.indexOfKey(context!!.items, playingKey)
        listSelection = playingIndex.coerceAtLeast(0)
        openChannelList()
    }

    /**
     * Mod clasic „Change Groups”: ◀ ▶ în lista de canale trece la
     * grupul anterior/următor (Favorite la final, circular).
     */
    private fun switchGroupBy(delta: Int) {
        if (groupEntries.isEmpty()) return
        val next = ClassicLogic.nextGroupIndex(
            context?.title, groupEntries.map { it.name },
            FAVORITES_TITLE, delta
        )
        pickGroup(next)
        toast(context?.title ?: "")
    }

    // ---------- setări clasice: doar setări reale, ◀ ▶ ----------
    private class SettingRow(
        val title: String,
        val value: () -> String,
        val onLeftRight: ((Int) -> Unit)? = null,
        val onOk: (() -> Unit)? = null
    )

    private fun settingRows(): List<SettingRow> = listOf(
        SettingRow(
            title = "Mărime buffer",
            value = {
                ClassicLogic.bufferPreset(store.bufferPresetIndex()).label
            },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.bufferPresetIndex(), delta, ClassicLogic.BUFFER_PRESETS.size
                )
                store.setBufferPresetIndex(next)
                applyBufferSetting()
            }
        ),
        SettingRow(
            title = "Schimbare canal",
            value = { ClassicLogic.switchType(store.switchTypeIndex()) },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.switchTypeIndex(), delta, ClassicLogic.SWITCH_TYPES.size
                )
                store.setSwitchTypeIndex(next)
                playerView?.setKeepContentOnPlayerReset(next == 1)
            }
        ),
        SettingRow(
            title = "Format imagine",
            value = { ClassicLogic.aspectMode(store.aspectModeIndex()) },
            onLeftRight = { delta -> cycleAspectMode(delta) }
        ),
        SettingRow(
            title = "Rată de reîmprospătare afișaj",
            value = { if (store.displayRefreshAuto()) "Auto" else "Oprit" },
            onLeftRight = {
                val enabled = !store.displayRefreshAuto()
                store.setDisplayRefreshAuto(enabled)
                if (!enabled) resetDisplayRefreshRate()
            }
        ),
        SettingRow(
            title = "Pistă audio",
            value = { "Alege" },
            onOk = { showTrackDialog(C.TRACK_TYPE_AUDIO) }
        ),
        SettingRow(
            title = "Subtitrări",
            value = { "Alege" },
            onOk = { showTrackDialog(C.TRACK_TYPE_TEXT) }
        ),
        SettingRow(
            title = "Butoane Stânga/Dreapta în listă",
            value = { ClassicLogic.lrButtonMode(store.lrButtonsIndex()) },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.lrButtonsIndex(), delta,
                    ClassicLogic.LR_BUTTON_MODES.size
                )
                store.setLrButtonsIndex(next)
            }
        ),
        SettingRow(
            title = "Reîncărcare listă la pornire",
            value = { if (store.reloadOnStart()) "Auto" else "Oprit" },
            onLeftRight = {
                val enabled = !store.reloadOnStart()
                store.setReloadOnStart(enabled)
                if (enabled) syncPlaylistInBackground()
            }
        ),
        SettingRow(
            title = "Pornire automată la boot/trezire",
            value = { if (store.autostartOnBoot()) "Pornită" else "Oprită" },
            onLeftRight = {
                store.setAutostartOnBoot(!store.autostartOnBoot())
            }
        ),
        SettingRow(
            title = "Canal de pornire",
            value = {
                ClassicLogic.startupChannelMode(store.startupChannelIndex())
            },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.startupChannelIndex(), delta,
                    ClassicLogic.STARTUP_CHANNEL_MODES.size
                )
                store.setStartupChannelIndex(next)
            }
        ),
        SettingRow(
            title = "Culoare temă",
            value = {
                ClassicLogic.themeShade(store.themeShadeIndex()).label
            },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.themeShadeIndex(), delta, ClassicLogic.THEME_SHADES.size
                )
                store.setThemeShadeIndex(next)
                accent = ClassicLogic.themeShade(next).accentArgb
                // Redesenează panoul cu noua nuanță (linii de selecție etc.).
                openSettings()
            }
        ),
        SettingRow(
            title = "Culoare text EPG",
            value = {
                ClassicLogic.epgTextColor(store.epgTextColorIndex()).label
            },
            onLeftRight = { delta ->
                val next = ClassicLogic.cycleIndex(
                    store.epgTextColorIndex(), delta,
                    ClassicLogic.EPG_TEXT_COLORS.size
                )
                store.setEpgTextColorIndex(next)
                channelAdapter?.notifyDataSetChanged()
                updateInfoBar()
            }
        ),
        SettingRow(
            title = "Ghid TV (EPG)",
            value = {
                if (store.epgEnabled()) "Pornit" else "Oprit"
            },
            onLeftRight = {
                val enabled = !store.epgEnabled()
                store.setEpgEnabled(enabled)
                if (enabled) {
                    toast("Reîmprospătez ghidul TV…")
                    loadEpgInBackground(force = true)
                } else {
                    epgStatus = "Ghidul TV (EPG) este oprit din Setări."
                }
                channelAdapter?.notifyDataSetChanged()
                updateInfoBar()
            },
            onOk = {
                if (store.epgEnabled()) {
                    toast("Reîmprospătez ghidul TV…")
                    loadEpgInBackground(force = true)
                } else {
                    toast("Ghidul TV este oprit. Pornește-l cu ◀ ▶.")
                }
            }
        ),
        // Nivelul doi din discul circular: navigarea, fără a aglomera discul.
        SettingRow(
            title = "Canale",
            value = { "${channels.size} canale" },
            onOk = {
                listSelection = playingIndex.coerceAtLeast(0)
                openChannelList()
            }
        ),
        SettingRow(
            title = "Grupuri",
            value = { "${groupEntries.size} grupuri" },
            onOk = { openGroups() }
        ),
        SettingRow(
            title = "Favorite",
            value = {
                "${channels.count { it.favoriteKey in favorites }} favorite"
            },
            onOk = {
                sortAz = false
                val playingKey = currentChannel()?.favoriteKey
                context = favoritesContext()
                playingIndex = ClassicLogic.indexOfKey(context!!.items, playingKey)
                listSelection = playingIndex.coerceAtLeast(0)
                openChannelList()
            }
        ),
        SettingRow(
            title = "Căutare",
            value = { "caută canal" },
            onOk = { openSearch() }
        ),
        SettingRow(
            title = "Sincronizare traducere",
            value = {
                val channel = currentChannel()
                if (channel?.subtitleUrl != null) {
                    subtitleOffsetLabel(store.subtitleOffsetMs(channel.name))
                } else {
                    "fără traducere externă"
                }
            },
            onLeftRight = { delta ->
                adjustSubtitleOffset(delta * 500L)
            },
            onOk = { showSubtitleSyncDialog() }
        ),
        SettingRow(
            title = "Cont / activare e-mail",
            value = { store.ownerEmail() ?: "—" },
            onOk = { showAccountDialog() }
        ),
        SettingRow(
            title = "Informații dispozitiv / ajutor",
            value = { "AMPIPTV ${installedVersionName()}" },
            onOk = { showDeviceInfoDialog() }
        ),
        SettingRow(
            title = "Reîncarcă lista acum",
            value = { lastReloadLabel() },
            onOk = { refreshPlaylistFromServer() }
        ),
        SettingRow(
            title = "Verifică actualizări",
            value = { "versiunea ${installedVersionName()}" },
            onOk = { checkForUpdate(manual = true) }
        ),
        SettingRow(
            title = "Ajutor taste",
            value = { "telecomandă" },
            onOk = { showHelpDialog() }
        )
    )

    /** Data/ora ultimei reîncărcări a listei, ca în referință. */
    private fun lastReloadLabel(): String {
        val at = store.lastPlaylistReloadAt()
        if (at <= 0L) return "niciodată"
        return SimpleDateFormat("dd.MM HH:mm", Locale("ro")).format(Date(at))
    }

    /** Modul Media3 pentru formatul de imagine ales. */
    private fun aspectResizeMode(index: Int): Int = when (
        index.coerceIn(0, ClassicLogic.ASPECT_MODES.lastIndex)
    ) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    /** Schimbă formatul imaginii (disc sus / Setări), memorat. */
    private fun cycleAspectMode(delta: Int) {
        val next = ClassicLogic.cycleIndex(
            store.aspectModeIndex(), delta, ClassicLogic.ASPECT_MODES.size
        )
        store.setAspectModeIndex(next)
        playerView?.resizeMode = aspectResizeMode(next)
    }

    private fun resetDisplayRefreshRate() {
        try {
            val attrs = window.attributes
            attrs.preferredRefreshRate = 0f
            window.attributes = attrs
        } catch (_: Exception) {
            // Afișajul nu acceptă schimbarea: rămâne rata sistemului.
        }
    }

    /**
     * Panoul de Setări ca în referința lui Manu: dreptunghi
     * semitransparent închis, centrat peste imagine, rânduri
     * etichetă stânga / valoare deschisă dreapta cu ◀ ▶, rândul
     * selectat subliniat sus/jos (albastru-argintiu AMPIPTV).
     */
    private fun buildSettingsPanel(content: View, footer: View): View {
        val widthPx = (resources.displayMetrics.widthPixels * 0.64f).toInt()
        val heightPx = (resources.displayMetrics.heightPixels * 0.84f).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(panelColor)
                setStroke(dp(2), silver)
                cornerRadius = dp(4).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                widthPx, heightPx, Gravity.CENTER
            )
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(10))
        }
        header.addView(label("Setări", 23f, textMain, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        header.addView(label(
            formatTime(System.currentTimeMillis()), 17f, silver, bold = true
        ))
        panel.addView(header)
        panel.addView(View(this).apply {
            setBackgroundColor(accent)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
        })
        panel.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        panel.addView(footer)
        return panel
    }

    private fun openSettings() {
        val rows = settingRows()
        if (settingsSelection !in rows.indices) settingsSelection = 0
        val list = classicList()
        val adapter = ClassicSettingsAdapter(
            rows = rows,
            selection = { settingsSelection },
            onPick = { index ->
                settingsSelection = index
                settingsAdapter?.notifyDataSetChanged()
                rows.getOrNull(index)?.onOk?.invoke()
                    ?: rows.getOrNull(index)?.onLeftRight?.invoke(1)
                settingsAdapter?.notifyDataSetChanged()
            },
            onLeftRight = { index, delta ->
                settingsSelection = index
                changeSetting(index, delta)
            }
        )
        list.adapter = adapter
        settingsAdapter = adapter
        settingsListView = list

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        footer.addView(label(epgStatus, 13f, textDim, maxLines = 2).apply {
            setPadding(dp(20), dp(8), dp(20), dp(2))
        })
        footer.addView(label(
            "Sus/Jos: alege  ·  ◀ ▶: schimbă  ·  OK: deschide  ·  Back: închide",
            14f, silver
        ).apply { setPadding(dp(20), dp(4), dp(20), dp(14)) })

        showPanel(
            buildSettingsPanel(list, footer),
            Overlay.SETTINGS
        )
        (list.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(settingsSelection, classicRowHeightPx() * 4)
    }

    private fun moveSettingsSelection(newIndex: Int) {
        val rows = settingRows()
        val old = settingsSelection
        settingsSelection = newIndex.coerceIn(0, rows.size - 1)
        settingsAdapter?.notifySelectionChanged(old, settingsSelection)
        val manager = settingsListView?.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (settingsSelection < first + 1 || settingsSelection > last - 1) {
            manager.scrollToPositionWithOffset(
                settingsSelection, classicRowHeightPx() * 4
            )
        }
    }

    private fun changeSetting(index: Int, delta: Int) {
        val row = settingRows().getOrNull(index) ?: return
        row.onLeftRight?.invoke(delta)
        settingsAdapter?.notifyDataSetChanged()
    }

    private fun activateSetting(index: Int) {
        val row = settingRows().getOrNull(index) ?: return
        if (row.onOk != null) {
            row.onOk.invoke()
        } else {
            row.onLeftRight?.invoke(1)
        }
        settingsAdapter?.notifyDataSetChanged()
    }

    /**
     * Aplică mărimea bufferului real în Media3: playerul se recreează cu
     * noul DefaultLoadControl, păstrând canalul, poziția și starea.
     */
    private fun applyBufferSetting() {
        val exo = player ?: return
        val channel = currentChannel()
        val position = exo.currentPosition.coerceAtLeast(0L)
        val playWhenReady = exo.playWhenReady
        exo.release()
        player = null
        playerView?.player = null
        ensurePlayer()
        if (channel != null && playingIndex >= 0) {
            loadChannelMedia(channel, position, playWhenReady)
        }
    }

    private fun showAccountDialog() {
        AlertDialog.Builder(this)
            .setTitle("Cont și listă")
            .setMessage(
                "E-mail cont: ${store.ownerEmail() ?: "—"}\n" +
                    "Lista: Lista din panou\n" +
                    "${channels.size} canale · ${groupEntries.size} grupuri\n" +
                    "Device ID: ${store.deviceId()}\n\n" +
                    "Activarea și lista se gestionează din panoul administratorului."
            )
            .setPositiveButton("Reîmprospătează lista") { _, _ ->
                refreshPlaylistFromServer()
            }
            .setNegativeButton("Închide", null)
            .show()
    }

    private fun showDeviceInfoDialog() {
        AlertDialog.Builder(this)
            .setTitle("Informații dispozitiv")
            .setMessage(
                "Dispozitiv: ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                    "AMPIPTV: ${installedVersionName()} " +
                    "(cod ${installedVersionCode()})\n" +
                    "Canale: ${channels.size} · Grupuri: ${groupEntries.size}\n" +
                    "E-mail cont: ${store.ownerEmail() ?: "—"}\n" +
                    "Device ID: ${store.deviceId()}"
            )
            .setPositiveButton("Am înțeles", null)
            .show()
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle("Tastele telecomenzii Thomson")
            .setMessage(
                "OK (butonul central): lista de canale; în listă, OK pe " +
                    "canal îl redă și închide lista.\n" +
                    "Ține OK apăsat în redare: discul mic circular de " +
                    "setări (Format sus, Program dreapta, Play-Pauză " +
                    "jos, Audio stânga, Setări în centru). D-pad-ul " +
                    "mută selecția pe disc, OK alege, Back închide " +
                    "fără să oprească redarea.\n" +
                    "Ține OK apăsat pe un canal din listă: acțiuni cu " +
                    "Favorite, Program (EPG), Info, Grupuri, A-Z, " +
                    "Căutare, salt la număr, Subtitrări și " +
                    "Sincronizare traducere.\n" +
                    "Back (săgeata): închide panoul, redarea continuă.\n" +
                    "Sus/Jos în imagine: canalul anterior/următor; în " +
                    "listă: navigare. Stânga/Dreapta în listă schimbă " +
                    "grupul (setare implicită); la filme: −10s/+10s.\n" +
                    "CH▲/CH▼: canalul următor/anterior, oriunde.\n" +
                    "Butonul TV: Grupuri. Rotița ⚙: Setări (dacă sistemul " +
                    "o deschide pe ale lui, Setările sunt în centrul " +
                    "discului de la apăsarea lungă pe OK).\n" +
                    "Căutarea și saltul la număr folosesc tastatura de " +
                    "pe ecran, din meniu."
            )
            .setPositiveButton("Am înțeles", null)
            .show()
    }

    // ---------- căutare rapidă (fundal + debounce) ----------
    private fun openSearch() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val input = EditText(this).apply {
            hint = "Canal sau grup de canale"
            textSize = sp(18f)
            setSingleLine(true)
            setTextColor(textMain)
            setHintTextColor(textDim)
            setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(20), dp(13), dp(20), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(12), dp(16), dp(8)) }
        }
        searchInputView = input
        box.addView(input)

        val list = classicList()
        val adapter = ClassicChannelAdapter(
            items = searchResults,
            rows = searchResults.indices.map { ClassicLogic.ListRow.Item(it) },
            selection = { searchSelection },
            playing = { -1 },
            onPick = { index -> pickSearchResult(index) },
            onLongPick = { index ->
                searchSelection = index
                searchResults.getOrNull(index)?.let {
                    showChannelActions(it, index, fromSearch = true)
                }
            }
        )
        list.adapter = adapter
        searchAdapter = adapter
        searchListView = list
        box.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val footer = label(
            "Scrie cel puțin 2 litere · Jos: rezultate · OK: redă · Back: închide",
            14f, silver
        ).apply { setPadding(dp(20), dp(8), dp(20), dp(14)) }

        showPanel(buildPanel("Căutare", box, footer, headerStar = false), Overlay.SEARCH)

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                scheduleSearch(s?.toString().orEmpty())
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        input.requestFocus()
        showOnScreenKeyboard(input)
    }

    /** Tastatura pe ecran (telecomanda Thomson nu are cifre/litere). */
    private fun showOnScreenKeyboard(input: EditText) {
        input.postDelayed({
            val imm = getSystemService(INPUT_METHOD_SERVICE)
                as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 250)
    }

    /** Căutare cu debounce 250ms, filtrare în fundal (mii de canale). */
    private fun scheduleSearch(query: String) {
        val generation = ++searchGeneration
        main.postDelayed({
            if (generation != searchGeneration || overlay != Overlay.SEARCH) {
                return@postDelayed
            }
            if (query.trim().length < 2) {
                searchResults = emptyList()
                searchSelection = 0
                refreshSearchAdapter()
                return@postDelayed
            }
            val snapshot = channels
            io.execute {
                val found = ClassicLogic.searchChannels(snapshot, query)
                main.post {
                    if (generation != searchGeneration ||
                        overlay != Overlay.SEARCH
                    ) {
                        return@post
                    }
                    searchResults = found
                    searchSelection = 0
                    refreshSearchAdapter()
                }
            }
        }, 250)
    }

    private fun refreshSearchAdapter() {
        val list = searchListView ?: return
        val adapter = ClassicChannelAdapter(
            items = searchResults,
            rows = searchResults.indices.map { ClassicLogic.ListRow.Item(it) },
            selection = { searchSelection },
            playing = { -1 },
            onPick = { index -> pickSearchResult(index) },
            onLongPick = { index ->
                searchSelection = index
                searchResults.getOrNull(index)?.let {
                    showChannelActions(it, index, fromSearch = true)
                }
            }
        )
        list.adapter = adapter
        searchAdapter = adapter
    }

    private fun moveSearchSelection(newIndex: Int) {
        if (searchResults.isEmpty()) return
        val old = searchSelection
        searchSelection = newIndex.coerceIn(0, searchResults.size - 1)
        searchAdapter?.notifySelectionChanged(old, searchSelection)
        val manager = searchListView?.layoutManager as? LinearLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (searchSelection < first + 1 || searchSelection > last - 1) {
            manager.scrollToPositionWithOffset(
                searchSelection, classicRowHeightPx() * 6
            )
        }
    }

    private fun pickSearchResult(index: Int) {
        if (index !in searchResults.indices) return
        sortAz = false
        context = ListContext("Căutare", searchResults, null)
        listSelection = index
        startChannel(index)
        closePanel()
    }

    // ---------- acțiuni clasice: Info, Favorite, A-Z, meniu ----------
    /** Info: bara de info + programul curent, peste imagine. */
    private fun showInfo() {
        if (overlay != Overlay.NONE && overlay != Overlay.PROGRAMME) {
            closePanel()
        }
        showInfoBar()
        val channel = currentChannel() ?: return
        val now = epgNow(channel)
        if (now != null) {
            toast(
                "${ClassicLogic.cleanProgrammeTitle(now.title)} · ${formatTime(now.startMs)}–${formatTime(now.stopMs)}"
            )
        }
    }

    /** Favorite pe canalul selectat în listă sau pe cel redat. */
    private fun favoriteKeyAction() {
        val channel = when (overlay) {
            Overlay.CHANNELS -> context?.items?.getOrNull(listSelection)
            Overlay.SEARCH -> searchResults.getOrNull(searchSelection)
            else -> currentChannel()
        } ?: return
        toggleFavorite(channel)
        channelAdapter?.notifyDataSetChanged()
        searchAdapter?.notifyDataSetChanged()
        updateInfoBar()
    }

    /** A-Z: sortează alfabetic lista curentă (sau revine la ordinea listei). */
    private fun toggleSortAz() {
        val ctx = context ?: return
        val playingKey = currentChannel()?.favoriteKey
        val selectedKey = ctx.items.getOrNull(listSelection)?.favoriteKey
        sortAz = !sortAz
        val items = if (sortAz) {
            ClassicLogic.sortAz(ctx.items)
        } else if (ctx.entry != null) {
            ClassicLogic.channelsForEntry(ctx.entry, channelsByGroup)
        } else if (ctx.title == ALL_CHANNELS_TITLE) {
            ClassicLogic.allChannelsGrouped(groupEntries, channelsByGroup)
        } else if (ctx.title == FAVORITES_TITLE) {
            channels.filter { it.favoriteKey in favorites }
        } else {
            ctx.items
        }
        context = ListContext(ctx.title, items, ctx.entry)
        playingIndex = ClassicLogic.indexOfKey(items, playingKey)
        listSelection = ClassicLogic.indexOfKey(items, selectedKey)
            .takeIf { it >= 0 } ?: playingIndex.coerceAtLeast(0)
        toast(if (sortAz) "Sortare A-Z pornită" else "Ordinea din listă")
        if (overlay == Overlay.CHANNELS || overlay == Overlay.GROUPS) {
            openChannelList()
        }
    }

    // ---------- discul mic circular de setări (referința lui Manu) ----------
    /**
     * Discul mic circular cerut de Manu („când țin apăsat mult pe OK
     * se deschide setările. Circular rotund”): peste imaginea
     * fullscreen, în centru, un disc semitransparent închis cu
     * iconițe pe margine — Format/aspect sus, Program/ceas dreapta,
     * Play-Pauză jos, Audio/muzică stânga — și cheia de Setări în
     * centru, selectată inițial cu inel deschis. OK scurt rămâne
     * lista clasică; discul se deschide cu apăsare lungă pe OK în
     * redare (telecomanda Thomson nu are MENU), din butonul
     * „◎ Setări circulare” sau cu MENU unde există. Canale/Grupuri/
     * Ghid/Favorite/Căutare/Subtitrări sunt în panoul Setări (nivelul
     * doi), ca discul să rămână mic ca în poză. D-pad geometric
     * (RemoteLogic.nextOnCircle pe playerDiscPositions), Back închide
     * fără să oprească redarea.
     */
    private class RoundEntry(
        val label: String,
        val iconRes: Int,
        val keepOpen: Boolean = false,
        val action: () -> Unit
    )

    /**
     * Intrările discului: 0 centru Setări, 1 sus Format, 2 dreapta
     * Program, 3 jos Play-Pauză, 4 stânga Audio. Etichetele sunt
     * dinamice (formatul curent, Redare/Pauză după stare).
     */
    private fun roundEntries(): List<RoundEntry> = listOf(
        RoundEntry("Setări", R.drawable.ic_wrench) { openSettings() },
        RoundEntry(
            "Format: ${ClassicLogic.aspectMode(store.aspectModeIndex())}",
            R.drawable.ic_aspect, keepOpen = true
        ) { cycleAspectMode(1) },
        RoundEntry("Program", R.drawable.ic_clock) {
            showInfoBar()
            toggleProgrammePanel()
        },
        RoundEntry(
            if (player?.playWhenReady == true) "Pauză" else "Redare",
            R.drawable.ic_play_pause, keepOpen = true
        ) {
            if (currentChannel() == null) {
                toast("Pornește întâi un canal.")
            } else {
                togglePlayPause()
            }
        },
        RoundEntry("Audio", R.drawable.ic_music) {
            showInfoBar()
            showTrackDialog(C.TRACK_TYPE_AUDIO)
        }
    )

    private fun showPlayerMenu() {
        // Tasta MENU / butonul, cu discul deja deschis: îl închide.
        if (overlay == Overlay.ROUND_MENU) {
            closePanel()
            return
        }
        val frame = tvFrame ?: return
        val entries = roundEntries()
        // Ca în poză: centrul (Setări) e selectat la deschidere.
        roundSelection = 0

        // Discul înlocuiește panoul deschis, ca panourile între ele.
        panelView?.let { frame.removeView(it) }
        panelView = null
        programmePanel?.let { frame.removeView(it) }
        programmePanel = null
        removeRoundMenuView()
        main.removeCallbacks(hideInfoRunnable)
        infoBar?.visibility = View.GONE
        clockView?.visibility = View.GONE

        val widthPx = resources.displayMetrics.widthPixels
        val heightPx = resources.displayMetrics.heightPixels
        val minDim = minOf(widthPx, heightPx).toFloat()
        val centerX = widthPx / 2f
        val centerY = heightPx / 2f
        // Disc mic, ca în referință (~30% din înălțimea ecranului).
        val discSize = (minDim * 0.30f).toInt()
        val centerButtonSize = (discSize * 0.40f).toInt()
        val edgeButtonSize = (discSize * 0.26f).toInt()
        val radius = discSize * 0.335f

        val root = FrameLayout(this).apply {
            // Fără întunecare pe tot ecranul: imaginea rămâne vizibilă.
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true
            // Atingere în afara discului: închide, redarea continuă.
            setOnClickListener { closePanel() }
        }

        // Discul semitransparent închis, centrat.
        val disc = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(145, 0, 0, 0))
                setStroke(dp(2), Color.argb(160, 255, 255, 255))
            }
            layoutParams = FrameLayout.LayoutParams(
                discSize, discSize, Gravity.TOP or Gravity.START
            ).apply {
                leftMargin = (centerX - discSize / 2f).toInt()
                topMargin = (centerY - discSize / 2f).toInt()
            }
            isClickable = true
            setOnClickListener { /* atinge discul: nu închide */ }
        }
        root.addView(disc)

        // Iconițele: centru + cele patru puncte cardinale.
        val positions = RemoteLogic.playerDiscPositions()
        val buttons = ArrayList<View>(entries.size)
        for ((index, entry) in entries.withIndex()) {
            val size = if (index == 0) centerButtonSize else edgeButtonSize
            val button = FrameLayout(this).apply {
                contentDescription = entry.label
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = true
                layoutParams = FrameLayout.LayoutParams(
                    size, size, Gravity.TOP or Gravity.START
                ).apply {
                    leftMargin = (centerX + positions[index].x * radius -
                        size / 2f).toInt()
                    topMargin = (centerY + positions[index].y * radius -
                        size / 2f).toInt()
                }
                setOnClickListener {
                    roundSelection = index
                    refreshRoundMenuSelection(animate = false)
                    activateRoundEntry(index)
                }
            }
            button.addView(ImageView(this).apply {
                setImageResource(entry.iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                val iconSize = (size * 0.58f).toInt()
                layoutParams = FrameLayout.LayoutParams(
                    iconSize, iconSize, Gravity.CENTER
                )
            })
            buttons += button
            root.addView(button)
        }
        roundButtons = buttons

        // Eticheta selecției, mică, sub disc (română, clară).
        val pill = label("", 16f, textMain, bold = true, maxLines = 1).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.argb(145, 0, 0, 0))
                setStroke(dp(1), separatorColor)
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(20), dp(7), dp(20), dp(7))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = (centerY + discSize / 2f + dp(14)).toInt()
            }
        }
        roundLabelPill = pill
        root.addView(pill)

        val hint = label(
            "D-pad: navighează · OK: alege · Back: închide",
            13f, silver, maxLines = 1
        ).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(110, 0, 0, 0))
            setPadding(dp(16), dp(5), dp(16), dp(5))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(18) }
        }
        root.addView(hint)

        roundMenuView = root
        overlay = Overlay.ROUND_MENU
        frame.addView(root)
        refreshRoundMenuSelection(animate = false)
        tvFrame?.requestFocus()
    }

    /** Scoate vederea discului circular (fără să schimbe overlay-ul). */
    private fun removeRoundMenuView() {
        roundMenuView?.let { tvFrame?.removeView(it) }
        roundMenuView = null
        roundButtons = emptyList()
        roundCenterLabel = null
        roundLabelPill = null
    }

    /**
     * Focusul pe disc: iconița selectată are inel deschis gros și
     * fundal gri transparent (centrul, ca în poză); eticheta ei
     * apare în pastila de sub disc.
     */
    private fun refreshRoundMenuSelection(animate: Boolean) {
        val entries = roundEntries()
        for ((index, button) in roundButtons.withIndex()) {
            val selected = index == roundSelection
            button.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (selected) Color.argb(190, 70, 70, 70)
                    else Color.TRANSPARENT
                )
                setStroke(
                    if (selected) dp(3) else 0,
                    if (selected) Color.parseColor("#FFFFFF") else Color.TRANSPARENT
                )
            }
            button.elevation = if (selected) dp(8).toFloat() else 0f
            val scale = if (selected) 1.10f else 1f
            if (animate) {
                button.animate().scaleX(scale).scaleY(scale)
                    .setDuration(110L).start()
            } else {
                button.scaleX = scale
                button.scaleY = scale
            }
            val box = button as? FrameLayout ?: continue
            (box.getChildAt(0) as? ImageView)?.apply {
                setImageResource(entries[index].iconRes)
                setColorFilter(if (selected) textMain else silver)
            }
            button.contentDescription = entries[index].label
        }
        roundLabelPill?.text = entries.getOrNull(roundSelection)?.label.orEmpty()
    }

    /** D-pad pe disc: selecția sare la iconița cea mai apropiată în direcție. */
    private fun moveRoundSelection(direction: RemoteLogic.CircleDirection) {
        val next = RemoteLogic.nextOnCircle(
            roundSelection, direction, RemoteLogic.playerDiscPositions()
        )
        if (next != roundSelection) {
            roundSelection = next
            refreshRoundMenuSelection(animate = true)
        }
    }

    /**
     * OK pe o iconiță din disc: Format și Play-Pauză rămân pe disc
     * (efect imediat, eticheta se actualizează); celelalte închid
     * discul și deschid funcția lor, redarea continuă.
     */
    private fun activateRoundEntry(index: Int) {
        val entry = roundEntries().getOrNull(index) ?: return
        roundSelection = index
        if (entry.keepOpen) {
            entry.action()
            refreshRoundMenuSelection(animate = false)
            return
        }
        removeRoundMenuView()
        overlay = Overlay.NONE
        entry.action()
    }


    // ---------- meniul canalului: apăsare lungă pe OK ----------
    /** Canalul vizat de apăsarea lungă OK, după panoul deschis. */
    private fun showLongOkMenu() {
        when (overlay) {
            Overlay.CHANNELS -> {
                val channel = context?.items?.getOrNull(listSelection)
                if (channel != null) {
                    showChannelActions(channel, listSelection, fromSearch = false)
                } else {
                    showPlayerMenu()
                }
            }
            Overlay.SEARCH -> {
                val channel = searchResults.getOrNull(searchSelection)
                if (channel != null && currentFocus !is EditText) {
                    showChannelActions(channel, searchSelection, fromSearch = true)
                } else {
                    showPlayerMenu()
                }
            }
            else -> {
                // În redare, apăsarea lungă pe OK = discul circular
                // de setări (cererea lui Manu), nu acțiunile canalului.
                showPlayerMenu()
            }
        }
    }

    /** Pornește canalul ales din meniu, dacă nu e deja cel redat. */
    private fun ensurePlaying(index: Int, fromSearch: Boolean) {
        if (fromSearch) {
            pickSearchResult(index)
        } else if (index != playingIndex) {
            startChannel(index)
            closePanel()
        } else if (overlay != Overlay.NONE) {
            // Același canal/film: nu-l repornim, doar închidem panoul.
            closePanel()
        }
    }

    /**
     * Acțiunile canalului, navigabile cu D-pad + OK, fără taste colorate:
     * Favorite, Program (EPG), Info, Grupuri, A-Z, Căutare, salt la număr,
     * Subtitrări, Sincronizare traducere, Setări.
     */
    private fun showChannelActions(
        channel: Channel,
        index: Int,
        fromSearch: Boolean
    ) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "◎ Setări circulare (disc)" to { showPlayerMenu() }
        actions += (if (channel.favoriteKey in favorites) {
            "★ Scoate de la favorite"
        } else {
            "☆ Adaugă la favorite"
        }) to {
            toggleFavorite(channel)
            channelAdapter?.notifyDataSetChanged()
            searchAdapter?.notifyDataSetChanged()
            updateInfoBar()
        }
        actions += "Program (EPG)" to {
            ensurePlaying(index, fromSearch)
            programmeDayOffset = 0
            buildProgrammePanel()
        }
        actions += "Info" to { showChannelInfo(channel) }
        actions += "Grupuri" to { openGroups() }
        actions += "Sortare A-Z" to { toggleSortAz() }
        actions += "Căutare" to { openSearch() }
        actions += "Salt la număr de canal" to { showNumberJumpDialog() }
        actions += "Subtitrări" to {
            ensurePlaying(index, fromSearch)
            main.postDelayed({ showTrackDialog(C.TRACK_TYPE_TEXT) }, 700)
        }
        if (channel.subtitleUrl != null) {
            actions += ("Sincronizare traducere (" +
                subtitleOffsetLabel(store.subtitleOffsetMs(channel.name)) +
                ")") to {
                ensurePlaying(index, fromSearch)
                showSubtitleSyncDialog()
            }
        }
        actions += "Audio" to {
            ensurePlaying(index, fromSearch)
            main.postDelayed({ showTrackDialog(C.TRACK_TYPE_AUDIO) }, 700)
        }
        actions += "Setări" to { openSettings() }
        AlertDialog.Builder(this)
            .setTitle(displayName(channel))
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    /** Info canal selectat: grup, programul curent și următorul din EPG. */
    private fun showChannelInfo(channel: Channel) {
        val now = epgNow(channel)
        val message = buildString {
            append("Grup: ${channel.group}")
            ClassicLogic.qualityBadge(channel.name)?.let { append("  [$it]") }
            if (channel.favoriteKey in favorites) append("\n★ La favorite")
            if (now != null) {
                append(
                    "\n\nAcum: ${ClassicLogic.cleanProgrammeTitle(now.title)} " +
                        "(${formatTime(now.startMs)}–${formatTime(now.stopMs)})"
                )
                now.description?.takeIf { it.isNotBlank() }
                    ?.let { append("\n$it") }
            } else if (channel.section == Section.LIVE) {
                append("\n\nProgram indisponibil în ghidul TV.")
            }
            if (channel.subtitleUrl != null) {
                append("\nSubtitrare română disponibilă.")
            }
        }
        AlertDialog.Builder(this)
            .setTitle(displayName(channel))
            .setMessage(message)
            .setPositiveButton("Am înțeles", null)
            .show()
    }

    /**
     * Salt la număr de canal cu tastatura pe ecran (telecomanda Thomson
     * nu are cifre): număr din lista curentă, OK = saltă.
     */
    private fun showNumberJumpDialog() {
        val size = context?.items?.size ?: 0
        if (size == 0) {
            toast("Nu există canale în lista aceasta.")
            return
        }
        val input = EditText(this).apply {
            hint = "Număr canal (1–$size)"
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = sp(20f)
            setSingleLine(true)
            setTextColor(textMain)
            setHintTextColor(textDim)
            setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(20), dp(13), dp(20), dp(13))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Salt la număr de canal")
            .setMessage("Lista curentă are $size canale.")
            .setView(input)
            .setPositiveButton("Saltă") { _, _ ->
                val number = input.text.toString().trim().toIntOrNull()
                if (number == null) {
                    toast("Scrie un număr între 1 și $size.")
                } else {
                    jumpToNumber(number)
                }
            }
            .setNegativeButton("Anulează", null)
            .create()
        dialog.show()
        input.requestFocus()
        showOnScreenKeyboard(input)
    }

    /** Saltă la numărul (de la 1) din lista curentă. */
    private fun jumpToNumber(number: Int) {
        val size = context?.items?.size ?: return
        val index = ClassicLogic.numberToIndex(number, size)
        if (index == null) {
            toast("Canalul $number nu există în lista aceasta ($size canale).")
            return
        }
        if (overlay == Overlay.CHANNELS) {
            moveListSelection(index)
        } else {
            startChannel(index)
            closePanel()
        }
    }

    /** CH▲/CH▼: schimbă canalul oriunde, fără să închidă panoul deschis. */
    private fun changeChannelBy(delta: Int) {
        val ctx = context
        if (ctx == null || ctx.items.isEmpty() || playingIndex < 0) {
            openChannelList()
            return
        }
        val next = ClassicLogic.wrapIndex(playingIndex, delta, ctx.items.size)
        startChannel(next)
        if (overlay == Overlay.CHANNELS) {
            moveListSelection(next)
        }
    }

    // ---------- player: o instanță, imaginea rămâne în fundal ----------
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val preset = ClassicLogic.bufferPreset(store.bufferPresetIndex())
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                preset.minBufferMs,
                preset.maxBufferMs,
                preset.playbackBufferMs,
                preset.rebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()
        // Fără volum separat al playerului: mereu 100% intern, nivelul
        // auzit e doar volumul de sistem al televizorului.
        exo.volume = 1f
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateKeepScreenOn()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updateKeepScreenOn()
                when (playbackState) {
                    Player.STATE_BUFFERING -> setSpinnerVisible(true)
                    Player.STATE_READY -> {
                        cancelPlaybackTimeout()
                        playbackRetryCount = 0
                        setSpinnerVisible(false)
                        scheduleAdaptiveRamp()
                        scheduleNeighborPrefetch()
                    }
                    Player.STATE_ENDED -> {
                        cancelPlaybackTimeout()
                        setSpinnerVisible(false)
                        handlePlaybackEnded()
                    }
                    // IDLE apare și la schimbarea sursei: nu anulăm
                    // timeout-ul încercării care tocmai pornește.
                    Player.STATE_IDLE -> setSpinnerVisible(false)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackFailure()
            }

            override fun onRenderedFirstFrame() {
                // Măsurare pornire canal: de la pregătirea media până
                // la prima imagine randată (o dată per încărcare).
                if (!firstFrameLoggedForLoad && mediaPrepareStartedAtMs > 0L) {
                    firstFrameLoggedForLoad = true
                    val elapsedMs =
                        System.currentTimeMillis() - mediaPrepareStartedAtMs
                    Log.i(
                        "AMPIPTV",
                        "Prima imagine după $elapsedMs ms " +
                            "(buffer pornire " +
                            "${ClassicLogic.bufferPreset(store.bufferPresetIndex()).playbackBufferMs} ms, " +
                            "preîncărcat=$currentLoadPrefetched, " +
                            "adaptiv=$currentLoadAdaptive)"
                    )
                }
                scheduleAdaptiveRamp()
                scheduleNeighborPrefetch()
            }

            override fun onTracksChanged(tracks: Tracks) {
                // Rată de reîmprospătare Auto: afișajul urmează
                // cadrajul canalului (25/50 Hz etc.), dacă e pornită.
                if (!store.displayRefreshAuto()) return
                val frameRate = tracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                    ?.getTrackFormat(0)?.frameRate ?: return
                if (frameRate > 0f) applyDisplayRefreshRate(frameRate)
            }
        })
        player = exo
        playerView?.player = exo
        return exo
    }

    /** Pornește canalul [index] din contextul curent; bara info + spinner. */
    private fun startChannel(index: Int) {
        val ctx = context ?: return
        if (ctx.items.isEmpty()) return
        playingIndex = ClassicLogic.wrapIndex(index, 0, ctx.items.size)
        listSelection = playingIndex
        playbackRetryCount = 0
        prefetchGeneration++
        cancelAdaptiveRamp()
        virtualQuickEndCount = 0
        virtualPlaybackEndMs = null
        cancelVirtualOutroCheck()
        playbackFailureDialogShown = false
        val channel = ctx.items[playingIndex]
        // Info e canal de pornire, nu program ales: nu suprascrie
        // ultimul canal real și nu intră în istoricul de vizionare.
        if (!ClassicLogic.isInfoChannel(channel)) {
            store.saveLastChannel(channel.favoriteKey, channel.group)
            store.recordPlay(channel.favoriteKey)
        }
        programmeDayOffset = 0
        ensurePlayer()
        playerView?.setKeepContentOnPlayerReset(store.switchTypeIndex() == 1)
        setSpinnerVisible(true)
        // Cu panou deschis (ex. CH în listă) bara de info nu acoperă panoul.
        if (overlay == Overlay.NONE || overlay == Overlay.PROGRAMME) {
            showInfoBar()
        } else {
            updateInfoBar()
        }
        if (overlay == Overlay.PROGRAMME) buildProgrammePanel()
        loadChannelMedia(channel, startPositionMs = 0L, playWhenReady = true)
    }

    private fun togglePlayPause() {
        val exo = player ?: return
        exo.playWhenReady = !exo.playWhenReady
        updateKeepScreenOn()
        toast(if (exo.playWhenReady) "Redare" else "Pauză")
        if (overlay == Overlay.NONE) showInfoBar()
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val duration = exo.duration
        var target = exo.currentPosition + deltaMs
        if (target < 0L) target = 0L
        if (duration > 0L && target > duration) target = duration
        exo.seekTo(target)
        toast(if (deltaMs < 0) "-10 secunde" else "+10 secunde")
        showInfoBar()
    }

    /**
     * Final de redare. La canalele virtuale 24/7 (Simsala Grimm & co.)
     * reîncărcăm automat același URL de canal: serverul redirecționează
     * la episodul care rulează acum, deci trece singur la episodul
     * următor, fără intervenția utilizatorului. Filmele din catalog și
     * canalele obișnuite se opresc la final, ca înainte. Protecție
     * anti-buclă în ClassicLogic.virtualEndAction.
     */
    private fun handlePlaybackEnded() {
        val channel = currentChannel() ?: return
        if (screen != Screen.TV) return
        // Timp real de la încărcarea episodului, nu poziția în fișier:
        // la intrarea aproape de final poziția e mare deși s-a redat
        // puțin, iar o buclă de avansuri rapide ar trece neobservată.
        val playedSeconds = if (channel.isVirtualChannel &&
            virtualLoadStartedAtMs > 0L
        ) {
            (System.currentTimeMillis() - virtualLoadStartedAtMs) / 1000L
        } else {
            (player?.currentPosition ?: 0L) / 1000L
        }
        val (action, nextCount) = ClassicLogic.virtualEndAction(
            channel.isVirtualChannel, playedSeconds, virtualQuickEndCount
        )
        virtualQuickEndCount = nextCount
        when (action) {
            ClassicLogic.VirtualEndAction.STOP -> Unit
            ClassicLogic.VirtualEndAction.RELOAD_NEXT_EPISODE -> {
                playbackRetryCount = 0
                setSpinnerVisible(true)
                if (overlay == Overlay.NONE) showInfoBar()
                loadChannelMedia(channel, startPositionMs = 0L,
                    playWhenReady = true, virtualAdvance = true)
            }
            ClassicLogic.VirtualEndAction.SHOW_ERROR -> {
                // Reîncărcările au eșuat repetat: mesaj clar cu
                // Reîncearcă (dialogul existent), fără buclă infinită.
                virtualQuickEndCount = 0
                playbackRetryCount = 1
                handlePlaybackFailure()
            }
        }
    }

    /** Programează timeout-ul de pornire pentru încercarea curentă. */
    private fun schedulePlaybackTimeout() {
        cancelPlaybackTimeout()
        val channel = currentChannel() ?: return
        val runnable = Runnable {
            if (currentChannel() == channel &&
                player?.playbackState != Player.STATE_READY
            ) {
                handlePlaybackFailure()
            }
        }
        playbackTimeoutRunnable = runnable
        main.postDelayed(runnable, PLAYBACK_TIMEOUT_MS)
    }

    private fun cancelPlaybackTimeout() {
        playbackTimeoutRunnable?.let { main.removeCallbacks(it) }
        playbackTimeoutRunnable = null
    }

    /**
     * Film/canal care nu pornește: o reîncercare automată, apoi mesaj
     * clar cu opțiuni, fără spinner la nesfârșit.
     */
    private fun handlePlaybackFailure() {
        cancelPlaybackTimeout()
        val channel = currentChannel()
        if (channel == null || screen != Screen.TV) {
            setSpinnerVisible(false)
            return
        }
        if (playbackRetryCount < 1) {
            playbackRetryCount++
            // Reîncercare internă, fără toast repetat peste imagine;
            // spinner-ul arată încărcarea.
            setSpinnerVisible(true)
            loadChannelMedia(
                channel,
                startPositionMs = player?.currentPosition
                    ?.coerceAtLeast(0L) ?: 0L,
                playWhenReady = true
            )
            return
        }
        setSpinnerVisible(false)
        if (overlay == Overlay.NONE) showInfoBar()
        if (playbackFailureDialogShown) return
        playbackFailureDialogShown = true
        AlertDialog.Builder(this)
            .setTitle("Nu a pornit: ${displayName(channel)}")
            .setMessage(
                "Redarea nu a pornit nici după reîncercare. Poate fi " +
                    "internetul, formatul fișierului sau serverul. " +
                    "Încearcă din nou sau alege alt titlu din listă."
            )
            .setPositiveButton("Reîncearcă") { _, _ ->
                playbackFailureDialogShown = false
                playbackRetryCount = 0
                setSpinnerVisible(true)
                loadChannelMedia(channel, 0L, playWhenReady = true)
            }
            .setNeutralButton("Lista de canale") { _, _ ->
                playbackFailureDialogShown = false
                listSelection = playingIndex.coerceAtLeast(0)
                openChannelList()
            }
            .setNegativeButton("Închide") { _, _ ->
                playbackFailureDialogShown = false
            }
            .show()
    }

    /**
     * Încarcă media cu subtitrarea externă deplasată după reglajul memorat
     * per titlu (Media3 nu are offset direct: timpii WebVTT sunt deplasați
     * și fișierul e servit local, vezi SubtitleShift).
     */
    private fun loadChannelMedia(
        channel: Channel,
        startPositionMs: Long,
        playWhenReady: Boolean,
        subtitlesDisabled: Boolean = false,
        virtualAdvance: Boolean = false
    ) {
        // Canal virtual 24/7 la pornire/reîncărcare: cerem serverului
        // secunda curentă din episod (intro sărit inclus, ex. Simsala
        // Grimm începe episodul următor la 0:46) și facem seek acolo.
        // Fragmentul #t din redirect nu e respectat de ExoPlayer.
        if (channel.isVirtualChannel && startPositionMs == 0L) {
            ensurePlayer()
            schedulePlaybackTimeout()
            setSpinnerVisible(true)
            val generation = ++mediaLoadGeneration
            // Momentul de program e fixat O DATĂ și folosit și la
            // JSON (offset), și la URL-ul media (redirect spre
            // episod). Înainte, `la` mergea doar la JSON: la granița
            // dintre episoade redirectul evaluat „acum” dădea tot
            // episodul vechi, cu seek-ul episodului următor, și
            // următorul episod nu pornea (Andersen, 2026-12-31).
            // La trecerea automată cerem programul de peste 2 secunde,
            // ca serverul să dea episodul următor, nu cel care se
            // termină; la pornire, momentul curent.
            val laIso = java.text.SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US
            ).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(java.util.Date(
                System.currentTimeMillis() +
                    if (virtualAdvance) 2000L else 0L))
            val mediaUrl = ClassicLogic.virtualUrlWithLa(channel.url, laIso)
            io.execute {
                var endSeconds: Long? = null
                val offsetSeconds = try {
                    val separator = if (mediaUrl.contains('?')) "&" else "?"
                    val json = java.net.URL(
                        mediaUrl + separator + "format=json"
                    ).openConnection().apply {
                        connectTimeout = 5_000
                        readTimeout = 5_000
                    }.getInputStream().bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    endSeconds =
                        ClassicLogic.virtualPlaybackEndSeconds(json)
                    ClassicLogic.virtualStartOffsetSeconds(json)
                } catch (_: Exception) {
                    null
                }
                main.post {
                    if (generation != mediaLoadGeneration) return@post
                    if (currentChannel() != channel) return@post
                    virtualPlaybackEndMs = endSeconds?.times(1000L)
                    virtualLoadStartedAtMs = System.currentTimeMillis()
                    loadChannelMediaAt(
                        channel, (offsetSeconds ?: 0L) * 1000L,
                        playWhenReady, subtitlesDisabled,
                        mediaUrlOverride = mediaUrl
                    )
                    scheduleVirtualOutroCheck(channel)
                }
            }
            return
        }
        loadChannelMediaAt(channel, startPositionMs, playWhenReady,
            subtitlesDisabled)
    }

    /** Urmărește finalul efectiv al episodului virtual: la genericul
     *  de final sărit trece automat la episodul următor. */
    private fun scheduleVirtualOutroCheck(channel: Channel) {
        cancelVirtualOutroCheck()
        if (virtualPlaybackEndMs == null) return
        val runnable = object : Runnable {
            override fun run() {
                if (currentChannel() != channel || screen != Screen.TV) {
                    return
                }
                val positionSeconds =
                    (player?.currentPosition ?: 0L) / 1000L
                val endSeconds = virtualPlaybackEndMs?.div(1000L)
                if (player?.isPlaying == true &&
                    ClassicLogic.shouldAdvanceVirtual(
                        positionSeconds, endSeconds)
                ) {
                    virtualPlaybackEndMs = null
                    handlePlaybackEnded()
                    return
                }
                main.postDelayed(this, 500L)
            }
        }
        virtualOutroRunnable = runnable
        main.postDelayed(runnable, 500L)
    }

    private fun cancelVirtualOutroCheck() {
        virtualOutroRunnable?.let { main.removeCallbacks(it) }
        virtualOutroRunnable = null
    }

    private fun loadChannelMediaAt(
        channel: Channel,
        startPositionMs: Long,
        playWhenReady: Boolean,
        subtitlesDisabled: Boolean = false,
        mediaUrlOverride: String? = null
    ) {
        ensurePlayer()
        schedulePlaybackTimeout()
        val subtitleUrl = channel.subtitleUrl
        val offsetMs = if (subtitleUrl != null) {
            store.subtitleOffsetMs(channel.name)
        } else 0L
        if (subtitleUrl == null || offsetMs == 0L) {
            prepareMedia(
                channel,
                subtitleUri = subtitleUrl?.let { Uri.parse(it) },
                startPositionMs, playWhenReady, subtitlesDisabled,
                mediaUrlOverride
            )
            return
        }
        val generation = ++mediaLoadGeneration
        io.execute {
            val shiftedUri = try {
                val content = if (cachedSubtitleUrl == subtitleUrl) {
                    cachedSubtitleContent
                } else {
                    val downloaded = java.net.URL(subtitleUrl)
                        .openConnection()
                        .apply {
                            connectTimeout = 10_000
                            readTimeout = 10_000
                            channel.userAgent?.let {
                                setRequestProperty("User-Agent", it)
                            }
                            channel.referer?.let {
                                setRequestProperty("Referer", it)
                            }
                        }
                        .getInputStream()
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    cachedSubtitleUrl = subtitleUrl
                    cachedSubtitleContent = downloaded
                    downloaded
                }
                if (content == null) null else {
                    val file = File(cacheDir, "subtitle-shifted.vtt")
                    file.writeText(
                        SubtitleShift.shiftWebVtt(content, offsetMs),
                        Charsets.UTF_8
                    )
                    Uri.fromFile(file)
                }
            } catch (_: Exception) {
                null
            }
            main.post {
                if (generation != mediaLoadGeneration) return@post
                if (currentChannel() != channel) return@post
                prepareMedia(
                    channel,
                    subtitleUri = shiftedUri ?: Uri.parse(subtitleUrl),
                    startPositionMs, playWhenReady, subtitlesDisabled,
                    mediaUrlOverride
                )
            }
        }
    }

    private fun prepareMedia(
        channel: Channel,
        subtitleUri: Uri?,
        startPositionMs: Long,
        playWhenReady: Boolean,
        subtitlesDisabled: Boolean,
        mediaUrlOverride: String? = null
    ) {
        val exo = ensurePlayer()
        val headers = mutableMapOf<String, String>()
        channel.referer?.let { headers["Referer"] = it }
        // Timeout-uri HTTP pentru pornire rapidă (1.2.9): conectare
        // 4s, citire 10s; un server blocat nu ține spinnerul la
        // nesfârșit (înainte: implicitele Media3 8s/8s).
        val dataSource = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(4_000)
            .setReadTimeoutMs(10_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        channel.userAgent?.let { dataSource.setUserAgent(it) }
        val mediaItem = MediaItem.Builder()
            // La canalele virtuale URL-ul poartă `la` fixat, ca
            // redirectul să dea același episod ca JSON-ul de offset.
            .setUri(mediaUrlOverride ?: channel.url)
            .apply {
                subtitleUri?.let { uri ->
                    setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(uri)
                                .setMimeType(MimeTypes.TEXT_VTT)
                                .setLanguage("ro")
                                .setLabel("Română")
                                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                .build()
                        )
                    )
                }
            }
            .build()
        // Pornire adaptivă fast-zap: live obișnuit pornește cel mult
        // HD, apoi plafonul se ridică (scheduleAdaptiveRamp) și
        // playerul urcă la Full HD dacă sursa îl oferă. Filmele și
        // canalele virtuale nu sunt plafonate.
        val adaptive = ClassicLogic.adaptiveStart(
            channel.section == Section.LIVE, channel.isVirtualChannel
        )
        currentLoadAdaptive = adaptive != null
        currentLoadPrefetched = prefetchedAtMs[channel.url]?.let {
            System.currentTimeMillis() - it < 120_000L
        } == true
        cancelAdaptiveRamp()
        val trackBuilder = exo.trackSelectionParameters.buildUpon()
        if (adaptive != null) {
            trackBuilder
                .setMaxVideoSize(adaptive.maxWidth, adaptive.maxHeight)
                .setMaxVideoBitrate(adaptive.maxBitrate)
        } else {
            trackBuilder
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMaxVideoBitrate(Int.MAX_VALUE)
        }
        if (channel.subtitleUrl != null) {
            trackBuilder
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitlesDisabled)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setPreferredTextLanguage("ro")
        }
        exo.trackSelectionParameters = trackBuilder.build()
        // Clipul Info (30s, fără sunet) rulează în buclă până alege
        // Manu un program; orice alt canal oprește repetarea.
        exo.repeatMode = if (ClassicLogic.isInfoChannel(channel)) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
        mediaPrepareStartedAtMs = System.currentTimeMillis()
        firstFrameLoggedForLoad = false
        exo.setMediaSource(
            DefaultMediaSourceFactory(dataSource).createMediaSource(mediaItem),
            startPositionMs
        )
        exo.prepare()
        exo.playWhenReady = playWhenReady
        updateKeepScreenOn()
    }

    /**
     * Ține ecranul treaz cât se redă video, ca screensaverul
     * Fire TV/Android TV să nu intre peste imagine (ceasul jos-dreapta
     * din poza lui Manu era screensaverul sistemului, nu overlay-ul
     * nostru, care e sus-stânga și dispare după 4 secunde). La
     * pauză/final/ieșire flag-ul se scoate.
     */
    private fun updateKeepScreenOn() {
        val exo = player
        val keep = exo != null && ClassicLogic.shouldKeepScreenOn(
            hasChannel = currentChannel() != null,
            playWhenReady = exo.playWhenReady,
            playbackState = exo.playbackState
        )
        if (keep) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        playerView?.keepScreenOn = keep
    }

    /** Eticheta reglajului de sincronizare, fără ambiguitate. */
    private fun subtitleOffsetLabel(offsetMs: Long): String {
        val seconds = offsetMs / 1000.0
        val formatted = String.format(Locale("ro"), "%+.1f", seconds)
            .replace(".0", "")
        return when {
            offsetMs > 0 -> "$formatted s (mai devreme)"
            offsetMs < 0 -> "$formatted s (mai târziu)"
            else -> "0 s (fără decalaj)"
        }
    }

    /** Reglează sincronizarea traducerii cu [deltaMs], memorat per titlu. */
    private fun adjustSubtitleOffset(deltaMs: Long) {
        val exo = player ?: run {
            toast("Pornește întâi un film cu traducere externă.")
            return
        }
        val channel = currentChannel() ?: return
        if (channel.subtitleUrl == null) {
            toast("Filmul acesta nu are traducere externă de sincronizat.")
            return
        }
        val newOffset = (store.subtitleOffsetMs(channel.name) + deltaMs)
            .coerceIn(-10_000L, 10_000L)
        store.setSubtitleOffsetMs(channel.name, newOffset)
        val subtitlesDisabled = exo.trackSelectionParameters
            .disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        loadChannelMedia(
            channel,
            startPositionMs = exo.currentPosition.coerceAtLeast(0L),
            playWhenReady = exo.playWhenReady,
            subtitlesDisabled = subtitlesDisabled
        )
        toast("Traducerea: ${subtitleOffsetLabel(newOffset)}")
    }

    /**
     * Dialogul „Sincronizare traducere”: mai devreme +0,5s / mai târziu
     * −0,5s, interval −10s…+10s, resetare, memorat per titlu.
     */
    private fun showSubtitleSyncDialog() {
        val channel = currentChannel()
        if (channel?.subtitleUrl == null) {
            toast("Filmul acesta nu are traducere externă de sincronizat.")
            return
        }
        val valueLabel = label("", 19f, textMain, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(14))
        }
        fun refreshLabel() {
            valueLabel.text = "Traducerea acum: " +
                subtitleOffsetLabel(store.subtitleOffsetMs(channel.name))
        }
        refreshLabel()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(16))
            addView(label(
                "Dacă traducerea vine după dialog, apasă „mai devreme” " +
                    "până se potrivește. Reglajul se memorează pentru " +
                    "filmul acesta.",
                15f, textDim
            ).apply { gravity = Gravity.CENTER })
            addView(valueLabel)
            addView(bigButton("◀  Traducere mai devreme  (+0,5s)", primary = true) {
                adjustSubtitleOffset(500L)
                refreshLabel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
                ).apply { bottomMargin = dp(10) }
            })
            addView(bigButton("Traducere mai târziu  (−0,5s)  ▶") {
                adjustSubtitleOffset(-500L)
                refreshLabel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
                ).apply { bottomMargin = dp(10) }
            })
            addView(bigButton("Resetare la 0") {
                adjustSubtitleOffset(-store.subtitleOffsetMs(channel.name))
                refreshLabel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
                )
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Sincronizare traducere")
            .setView(box)
            .setNegativeButton("Închide", null)
            .show()
    }

    // ---------- fast-zap: adaptiv + preîncărcare vecini ----------

    private fun cancelAdaptiveRamp() {
        adaptiveRampRunnable?.let { main.removeCallbacks(it) }
        adaptiveRampRunnable = null
    }

    /**
     * După prima imagine, ridică plafonul adaptiv: playerul poate
     * urca la Full HD. Nu repornește redarea, doar selecția de pistă.
     */
    private fun scheduleAdaptiveRamp() {
        if (!currentLoadAdaptive || adaptiveRampRunnable != null) return
        val channel = currentChannel() ?: return
        val runnable = Runnable {
            adaptiveRampRunnable = null
            if (currentChannel() != channel) return@Runnable
            val exo = player ?: return@Runnable
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMaxVideoBitrate(Int.MAX_VALUE)
                .build()
            Log.i("AMPIPTV", "Plafon adaptiv ridicat (Full HD permis)")
        }
        adaptiveRampRunnable = runnable
        main.postDelayed(
            runnable,
            ClassicLogic.adaptiveStart(true, false)?.rampDelayMs ?: 2_500L
        )
    }

    private fun applyDisplayRefreshRate(frameRate: Float) {
        try {
            val attrs = window.attributes
            if (kotlin.math.abs(attrs.preferredRefreshRate - frameRate) > 0.5f) {
                attrs.preferredRefreshRate = frameRate
                window.attributes = attrs
            }
        } catch (_: Exception) {
            // Afișajul nu acceptă schimbarea: rămâne rata sistemului.
        }
    }

    /**
     * Preîncarcă vecinii (următor/anterior) după ce canalul curent
     * rulează: doar manifest HLS + primul/ultimul segment, cu limită
     * de mărime, secvențial, fără player secundar — deci fără audio
     * dublu, fără decodor în plus și fără scurgeri. Încălzește
     * DNS/TLS/CDN ca schimbarea să pornească mai repede.
     */
    private fun scheduleNeighborPrefetch() {
        val ctx = context ?: return
        val current = currentChannel() ?: return
        if (!ClassicLogic.shouldPrefetch(
                current.section == Section.LIVE,
                current.isVirtualChannel, current.url
            )
        ) {
            return
        }
        val neighbors = ClassicLogic.neighborIndices(playingIndex, ctx.items.size)
            .mapNotNull { ctx.items.getOrNull(it) }
            .filter {
                ClassicLogic.shouldPrefetch(
                    it.section == Section.LIVE, it.isVirtualChannel, it.url
                )
            }
        if (neighbors.isEmpty()) return
        val generation = prefetchGeneration
        main.postDelayed({
            if (generation != prefetchGeneration) return@postDelayed
            if (player?.playbackState != Player.STATE_READY) return@postDelayed
            prefetchIo.execute {
                for (neighbor in neighbors) {
                    if (generation != prefetchGeneration) break
                    val recent = prefetchedAtMs[neighbor.url]?.let {
                        System.currentTimeMillis() - it < 60_000L
                    } == true
                    if (recent) continue
                    if (prefetchHlsNeighbor(neighbor)) {
                        prefetchedAtMs[neighbor.url] =
                            System.currentTimeMillis()
                        Log.i(
                            "AMPIPTV",
                            "Vecin preîncărcat: ${displayName(neighbor)}"
                        )
                    }
                }
            }
        }, 1_200L)
    }

    /** Încălzește manifestul + un segment; true dacă a răspuns. */
    private fun prefetchHlsNeighbor(channel: Channel): Boolean {
        return try {
            val manifest = httpGetText(channel, channel.url, 256 * 1024)
                ?: return false
            var uri = ClassicLogic.prefetchUriFromManifest(manifest, channel.url)
                ?: return true
            // Master playlist: încălzim și varianta aleasă, apoi segmentul.
            if (uri.substringBefore('?').endsWith(".m3u8", true)) {
                val variant = httpGetText(channel, uri, 256 * 1024)
                if (variant != null) {
                    uri = ClassicLogic.prefetchUriFromManifest(variant, uri)
                        ?: return true
                }
            }
            httpGetRange(channel, uri, 256 * 1024)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openPrefetchConnection(
        channel: Channel,
        url: String
    ): java.net.HttpURLConnection =
        (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 2_500
            readTimeout = 2_500
            instanceFollowRedirects = true
            channel.userAgent?.let { setRequestProperty("User-Agent", it) }
            channel.referer?.let { setRequestProperty("Referer", it) }
        }

    private fun httpGetText(
        channel: Channel,
        url: String,
        maxBytes: Int
    ): String? {
        val connection = openPrefetchConnection(channel, url)
        try {
            if (connection.responseCode !in 200..299) return null
            val buffer = ByteArray(maxBytes)
            var total = 0
            connection.inputStream.use { input ->
                while (total < maxBytes) {
                    val read = input.read(buffer, total, maxBytes - total)
                    if (read < 0) break
                    total += read
                }
            }
            return String(buffer, 0, total, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun httpGetRange(channel: Channel, url: String, maxBytes: Int) {
        val connection = openPrefetchConnection(channel, url)
        try {
            connection.setRequestProperty("Range", "bytes=0-${maxBytes - 1}")
            if (connection.responseCode !in 200..299) return
            val buffer = ByteArray(16 * 1024)
            var total = 0
            connection.inputStream.use { input ->
                while (total < maxBytes) {
                    val read = input.read(
                        buffer, 0, minOf(buffer.size, maxBytes - total)
                    )
                    if (read < 0) break
                    total += read
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun releasePlayer() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView?.keepScreenOn = false
        prefetchGeneration++
        cancelAdaptiveRamp()
        main.removeCallbacks(hideInfoRunnable)
        playerView?.player = null
        player?.release()
        player = null
        setSpinnerVisible(false)
    }

    // ---------- panoul Program (EPG pe zile), peste imagine ----------
    private fun toggleProgrammePanel() {
        if (overlay == Overlay.PROGRAMME) {
            closePanel()
        } else {
            if (currentChannel() == null) {
                toast("Pornește întâi un canal pentru programul EPG.")
                return
            }
            programmeDayOffset = 0
            buildProgrammePanel()
        }
    }

    private fun changeProgrammeDay(delta: Int) {
        val next = (programmeDayOffset + delta).coerceIn(-1, 2)
        if (next == programmeDayOffset) return
        programmeDayOffset = next
        buildProgrammePanel()
    }

    private fun buildProgrammePanel() {
        val frame = tvFrame ?: return
        val channel = currentChannel() ?: return
        panelView?.let { frame.removeView(it) }
        panelView = null
        removeRoundMenuView()
        programmePanel?.let { frame.removeView(it) }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }
        content.addView(label("Program", 24f, textMain, bold = true))
        content.addView(label(displayName(channel), 16f, silver, bold = true, maxLines = 1).apply {
            setPadding(0, dp(2), 0, dp(14))
        })

        val dayPills = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dayFormat = SimpleDateFormat("EEE d MMM", Locale("ro"))
        for (offset in -1..2) {
            val cal = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, offset)
            }
            val dayName = when (offset) {
                -1 -> "Ieri"
                0 -> "Azi"
                1 -> "Mâine"
                else -> dayFormat.format(cal.time)
            }
            val selected = offset == programmeDayOffset
            dayPills.addView(label(
                dayName, 14f, if (selected) textMain else textDim, bold = selected
            ).apply {
                gravity = Gravity.CENTER
                setBackgroundResource(
                    if (selected) R.drawable.primary_pill_bg else R.drawable.chip_bg
                )
                setPadding(dp(16), dp(7), dp(16), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                isClickable = true
                setOnClickListener {
                    programmeDayOffset = offset
                    buildProgrammePanel()
                }
            })
        }
        content.addView(dayPills)
        val selectedCal = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, programmeDayOffset)
        }
        content.addView(label(
            SimpleDateFormat("EEEE, d MMMM", Locale("ro")).format(selectedCal.time),
            13f, textDim
        ).apply { setPadding(0, dp(10), 0, dp(12)) })

        val now = System.currentTimeMillis()
        val dayStartCal = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, programmeDayOffset)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val dayStart = dayStartCal.timeInMillis
        val dayEnd = (dayStartCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        val dayProgrammes = if (store.epgEnabled()) {
            epg?.programmesBetween(channel, dayStart, dayEnd).orEmpty()
        } else {
            emptyList()
        }

        if (dayProgrammes.isEmpty()) {
            content.addView(label("Program indisponibil", 17f, textMain, bold = true))
            content.addView(label(
                "Ghidul TV nu are date pentru acest canal în ziua selectată. $epgStatus",
                14f, textDim
            ).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            for (programme in dayProgrammes) {
                val isNow = programme.isNow(now)
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.argb(90, 0, 0, 0))
                    setPadding(dp(16), dp(11), dp(16), dp(11))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                card.addView(label(
                    (if (isNow) "● ACUM  ·  " else "") +
                        "${formatTime(programme.startMs)}–${formatTime(programme.stopMs)}",
                    13f, accent, bold = true
                ))
                card.addView(label(
                    ClassicLogic.cleanProgrammeTitle(programme.title), 16f,
                    if (isNow) textMain else silver, bold = isNow, maxLines = 2
                ).apply { setPadding(0, dp(3), 0, 0) })
                programme.description?.takeIf { it.isNotBlank() }?.let { desc ->
                    card.addView(label(desc, 13f, textDim, maxLines = 2).apply {
                        setPadding(0, dp(3), 0, 0)
                    })
                }
                content.addView(card)
            }
        }
        content.addView(label(
            "Stânga/Dreapta: ziua  ·  Sus/Jos: derulare  ·  Back: închide",
            13f, textDim
        ).apply { setPadding(0, dp(14), 0, 0) })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(panelColor)
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                panelWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
            addView(content)
        }
        programmePanel = scroll
        overlay = Overlay.PROGRAMME
        infoBar?.visibility = View.GONE
        frame.addView(scroll)
        clockView?.visibility = View.VISIBLE
        updateClock()
        tvFrame?.requestFocus()
    }

    // ---------- piste subtitrări / audio ----------
    private data class TrackOption(
        val label: String,
        val groupIndex: Int,
        val trackIndex: Int,
        val selected: Boolean
    )

    private fun trackOptions(trackType: Int): List<TrackOption> {
        val exo = player ?: return emptyList()
        val options = mutableListOf<TrackOption>()
        val groups = exo.currentTracks.groups
        for ((groupIndex, group) in groups.withIndex()) {
            if (group.type != trackType) continue
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                val format = group.getTrackFormat(trackIndex)
                val languageName = format.language?.let { code ->
                    Locale(code).getDisplayLanguage(Locale("ro"))
                        .replaceFirstChar { it.uppercase(Locale("ro")) }
                        .ifBlank { code }
                }
                val base = format.label?.ifBlank { null }
                    ?: languageName
                    ?: "Pistă ${options.size + 1}"
                val suffix = format.language
                    ?.takeIf { format.label != null }
                    ?.let { " ($it)" }.orEmpty()
                options += TrackOption(
                    label = base + suffix,
                    groupIndex = groupIndex,
                    trackIndex = trackIndex,
                    selected = group.isTrackSelected(trackIndex)
                )
            }
        }
        return options
    }

    private fun showTrackDialog(trackType: Int) {
        val exo = player ?: run {
            toast("Pornește întâi un canal.")
            return
        }
        val isText = trackType == C.TRACK_TYPE_TEXT
        val options = trackOptions(trackType)
        if (options.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(if (isText) "Subtitrări" else "Audio")
                .setMessage(
                    if (isText) "Fără subtitrări disponibile pentru acest canal."
                    else "Nu există piste audio alternative pentru acest canal."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val labels = mutableListOf<String>()
        if (isText) labels += "Fără subtitrare"
        labels += options.map { if (it.selected) "✓ ${it.label}" else it.label }
        AlertDialog.Builder(this)
            .setTitle(if (isText) "Subtitrări" else "Audio")
            .setItems(labels.toTypedArray()) { _, which ->
                val builder = exo.trackSelectionParameters.buildUpon()
                if (isText && which == 0) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    toast("Subtitrări oprite")
                } else {
                    val option = options[if (isText) which - 1 else which]
                    val group = exo.currentTracks.groups[option.groupIndex]
                    builder.setTrackTypeDisabled(trackType, false)
                    builder.clearOverridesOfType(trackType)
                    builder.addOverride(
                        TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
                    )
                    toast(
                        if (isText) "Subtitrare: ${option.label}"
                        else "Audio: ${option.label}"
                    )
                }
                exo.trackSelectionParameters = builder.build()
                showInfoBar()
            }
            .show()
    }

    // ---------- salt la număr de canal din telecomandă ----------
    private fun typeDigit(digit: Int) {
        val size = context?.items?.size ?: return
        val next = ClassicLogic.appendDigit(typedNumber, digit, size) ?: return
        typedNumber = next
        numberJumpView?.text = typedNumber.toString()
        numberJumpView?.visibility = View.VISIBLE
        main.removeCallbacks(numberJumpRunnable)
        main.postDelayed(numberJumpRunnable, NUMBER_JUMP_MS)
    }

    private fun confirmNumberJump() {
        val number = typedNumber
        typedNumber = 0
        numberJumpView?.visibility = View.GONE
        if (number != 0) jumpToNumber(number)
    }

    private fun cancelNumberJump() {
        typedNumber = 0
        numberJumpView?.visibility = View.GONE
        main.removeCallbacks(numberJumpRunnable)
    }

    // ---------- taste telecomandă (Thomson reală + echivalente) ----------
    /** Traduce keycode-ul Android în tasta logică din [RemoteLogic]. */
    private fun remoteKeyOf(keyCode: Int): RemoteLogic.RemoteKey = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> RemoteLogic.RemoteKey.DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> RemoteLogic.RemoteKey.DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> RemoteLogic.RemoteKey.DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteLogic.RemoteKey.DPAD_RIGHT
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteLogic.RemoteKey.OK
        KeyEvent.KEYCODE_BACK -> RemoteLogic.RemoteKey.BACK
        KeyEvent.KEYCODE_CHANNEL_UP -> RemoteLogic.RemoteKey.CHANNEL_UP
        KeyEvent.KEYCODE_CHANNEL_DOWN -> RemoteLogic.RemoteKey.CHANNEL_DOWN
        // Butonul TV/ghid: firmware-ul Thomson îl poate livra ca GUIDE,
        // TV sau TV_CONTENTS_MENU; toate deschid Grupuri, coerent cu
        // indiciul de pe ecran. (TV_INPUT e sursa de intrare, nu-l luăm.)
        KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV,
        KeyEvent.KEYCODE_TV_CONTENTS_MENU -> RemoteLogic.RemoteKey.TV_GUIDE
        // Rotița ⚙ de setări, dacă sistemul o livrează aplicației.
        KeyEvent.KEYCODE_SETTINGS -> RemoteLogic.RemoteKey.SETTINGS
        KeyEvent.KEYCODE_MENU -> RemoteLogic.RemoteKey.MENU
        KeyEvent.KEYCODE_SEARCH -> RemoteLogic.RemoteKey.SEARCH
        KeyEvent.KEYCODE_INFO -> RemoteLogic.RemoteKey.INFO
        KeyEvent.KEYCODE_BOOKMARK -> RemoteLogic.RemoteKey.BOOKMARK
        KeyEvent.KEYCODE_CAPTIONS -> RemoteLogic.RemoteKey.CAPTIONS
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> RemoteLogic.RemoteKey.AUDIO_TRACK
        KeyEvent.KEYCODE_PROG_RED -> RemoteLogic.RemoteKey.PROG_RED
        KeyEvent.KEYCODE_PROG_GREEN -> RemoteLogic.RemoteKey.PROG_GREEN
        KeyEvent.KEYCODE_PROG_YELLOW -> RemoteLogic.RemoteKey.PROG_YELLOW
        KeyEvent.KEYCODE_PROG_BLUE -> RemoteLogic.RemoteKey.PROG_BLUE
        KeyEvent.KEYCODE_PAGE_UP -> RemoteLogic.RemoteKey.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> RemoteLogic.RemoteKey.PAGE_DOWN
        KeyEvent.KEYCODE_MEDIA_REWIND -> RemoteLogic.RemoteKey.MEDIA_REWIND
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
            RemoteLogic.RemoteKey.MEDIA_FAST_FORWARD
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteLogic.RemoteKey.PLAY_PAUSE
        KeyEvent.KEYCODE_F -> RemoteLogic.RemoteKey.KEY_F
        KeyEvent.KEYCODE_A -> RemoteLogic.RemoteKey.KEY_A
        KeyEvent.KEYCODE_C -> RemoteLogic.RemoteKey.KEY_C
        KeyEvent.KEYCODE_VOLUME_UP -> RemoteLogic.RemoteKey.VOLUME_UP
        KeyEvent.KEYCODE_VOLUME_DOWN -> RemoteLogic.RemoteKey.VOLUME_DOWN
        KeyEvent.KEYCODE_VOLUME_MUTE -> RemoteLogic.RemoteKey.VOLUME_MUTE
        else -> RemoteLogic.RemoteKey.OTHER
    }

    private fun remoteContext(): RemoteLogic.Context = RemoteLogic.Context(
        overlay = when (overlay) {
            Overlay.NONE -> RemoteLogic.Overlay.NONE
            Overlay.CHANNELS -> RemoteLogic.Overlay.CHANNELS
            Overlay.GROUPS -> RemoteLogic.Overlay.GROUPS
            Overlay.SETTINGS -> RemoteLogic.Overlay.SETTINGS
            Overlay.SEARCH -> RemoteLogic.Overlay.SEARCH
            Overlay.PROGRAMME -> RemoteLogic.Overlay.PROGRAMME
            Overlay.ROUND_MENU -> RemoteLogic.Overlay.ROUND_MENU
        },
        isLive = currentChannel()?.section == Section.LIVE,
        hasChannel = currentChannel() != null,
        searchInputFocused = currentFocus is EditText,
        lrChangeGroups = store.lrButtonsIndex() == 1
    )

    private fun isOkKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    /** OK scurt: listă în imagine, redă canalul selectat în panouri. */
    private fun performShortOk() {
        if (typedNumber > 0) {
            main.removeCallbacks(numberJumpRunnable)
            confirmNumberJump()
            return
        }
        when (overlay) {
            Overlay.CHANNELS -> {
                if (context?.items?.isNotEmpty() == true) {
                    startChannel(listSelection)
                    closePanel()
                }
            }
            Overlay.SEARCH -> {
                if (currentFocus !is EditText && searchResults.isNotEmpty()) {
                    pickSearchResult(searchSelection)
                }
            }
            Overlay.NONE -> {
                listSelection = playingIndex.coerceAtLeast(0)
                openChannelList()
            }
            Overlay.ROUND_MENU -> activateRoundEntry(roundSelection)
            else -> Unit
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (screen != Screen.TV) {
            return super.dispatchKeyEvent(event)
        }
        val key = event.keyCode

        // Apăsarea lungă tocmai a deschis discul: înghite repetările și
        // eliberarea aceleiași apăsări, ca centrul (Setări) să nu se
        // activeze imediat. Discul rămâne deschis până la OK nou/Back.
        if (isOkKey(key) &&
            RemoteLogic.swallowOkAfterLongPress(okPressPending, okLongFired)
        ) {
            if (event.action == KeyEvent.ACTION_UP) {
                main.removeCallbacks(okLongRunnable)
                okPressPending = false
                okLongFired = false
            }
            return true
        }

        // Repetările OK (tasta ținută apăsată) nu activează nimic în
        // lanț: o apăsare = o singură acțiune, următoarea cere apăsare nouă.
        if (isOkKey(key) && event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount > 0 && !okPressPending
        ) {
            return true
        }

        // OK: scurt = lista/confirmă; lung în redare = disc circular,
        // lung în listă = acțiunile canalului.
        if (isOkKey(key) &&
            RemoteLogic.longPressOkOpensMenu(remoteContext())
        ) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        okPressPending = true
                        okLongFired = false
                        main.removeCallbacks(okLongRunnable)
                        main.postDelayed(okLongRunnable, OK_LONG_PRESS_MS)
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    main.removeCallbacks(okLongRunnable)
                    val wasPending = okPressPending
                    val wasLong = okLongFired
                    okPressPending = false
                    okLongFired = false
                    if (wasPending && !wasLong) performShortOk()
                    return true
                }
            }
        }
        // Sus/Jos pe imagine: apăsare scurtă = canal sus/jos (la
        // eliberare), ținut apăsat = volum de sistem sus/jos,
        // repetat cât tasta rămâne apăsată. În panouri Sus/Jos
        // navighează normal, fără întârziere.
        if ((key == KeyEvent.KEYCODE_DPAD_UP ||
                key == KeyEvent.KEYCODE_DPAD_DOWN) &&
            overlay == Overlay.NONE
        ) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        upDownPendingKey = key
                        upDownLongFired = false
                        main.removeCallbacks(upDownLongRunnable)
                        main.removeCallbacks(upDownRepeatRunnable)
                        main.postDelayed(
                            upDownLongRunnable, UP_DOWN_LONG_PRESS_MS)
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    main.removeCallbacks(upDownLongRunnable)
                    main.removeCallbacks(upDownRepeatRunnable)
                    val wasPending = upDownPendingKey == key
                    val wasLong = upDownLongFired
                    upDownPendingKey = 0
                    upDownLongFired = false
                    if (wasPending && !wasLong) {
                        changeChannelBy(
                            if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                    }
                    return true
                }
            }
        }
        if (event.action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        val isLive = currentChannel()?.section == Section.LIVE
        val pageSize = 15

        // Cifre (doar telecomenzi care le au; Thomson folosește meniul
        // „Salt la număr de canal” cu tastatura pe ecran).
        if (key in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 &&
            (overlay == Overlay.NONE || overlay == Overlay.CHANNELS) &&
            currentFocus !is EditText
        ) {
            typeDigit(key - KeyEvent.KEYCODE_0)
            return true
        }
        if (typedNumber > 0 && isOkKey(key)) {
            main.removeCallbacks(numberJumpRunnable)
            confirmNumberJump()
            return true
        }

        // Taste globale, decise de RemoteLogic (testat unitar).
        when (RemoteLogic.actionFor(remoteKeyOf(key), remoteContext())) {
            RemoteLogic.Action.BACK -> {
                cancelNumberJump()
                if (overlay != Overlay.NONE) closePanel() else confirmExit()
                return true
            }
            RemoteLogic.Action.CHANNEL_NEXT -> {
                // În imagine D-pad Jos e tot canal următor; CH la fel,
                // dar CH merge și cu panoul deschis, fără să-l închidă.
                if (key == KeyEvent.KEYCODE_CHANNEL_UP ||
                    overlay == Overlay.NONE
                ) {
                    changeChannelBy(1)
                    return true
                }
            }
            RemoteLogic.Action.CHANNEL_PREVIOUS -> {
                if (key == KeyEvent.KEYCODE_CHANNEL_DOWN ||
                    overlay == Overlay.NONE
                ) {
                    changeChannelBy(-1)
                    return true
                }
            }
            RemoteLogic.Action.OPEN_GROUPS -> {
                openGroups(); return true
            }
            RemoteLogic.Action.OPEN_SETTINGS -> {
                openSettings(); return true
            }
            RemoteLogic.Action.OPEN_MENU -> {
                showPlayerMenu(); return true
            }
            RemoteLogic.Action.OPEN_SEARCH -> {
                openSearch(); return true
            }
            RemoteLogic.Action.SHOW_INFO -> {
                showInfo(); return true
            }
            RemoteLogic.Action.TOGGLE_FAVORITE -> {
                favoriteKeyAction(); return true
            }
            RemoteLogic.Action.OPEN_PROGRAMME -> {
                // Dreapta în imagine (live) sau tasta verde la alți clienți.
                if (key == KeyEvent.KEYCODE_PROG_GREEN ||
                    overlay == Overlay.NONE
                ) {
                    toggleProgrammePanel(); return true
                }
            }
            RemoteLogic.Action.SUBTITLES -> {
                showTrackDialog(C.TRACK_TYPE_TEXT); return true
            }
            RemoteLogic.Action.AUDIO -> {
                showTrackDialog(C.TRACK_TYPE_AUDIO); return true
            }
            RemoteLogic.Action.PLAY_PAUSE -> {
                togglePlayPause(); return true
            }
            RemoteLogic.Action.VOLUME_UP -> {
                adjustVolumeBySteps(1); return true
            }
            RemoteLogic.Action.VOLUME_DOWN -> {
                adjustVolumeBySteps(-1); return true
            }
            RemoteLogic.Action.VOLUME_MUTE -> {
                toggleVolumeMute(); return true
            }
            else -> Unit
        }

        when (overlay) {
            Overlay.CHANNELS -> {
                val size = context?.items?.size ?: 0
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        moveListSelection(
                            ClassicLogic.wrapIndex(listSelection, -1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveListSelection(
                            ClassicLogic.wrapIndex(listSelection, 1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> {
                        if (key == KeyEvent.KEYCODE_DPAD_LEFT &&
                            store.lrButtonsIndex() == 1
                        ) {
                            switchGroupBy(-1)
                        } else {
                            moveListSelection(
                                ClassicLogic.pageIndex(
                                    listSelection, -1, pageSize, size
                                )
                            )
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        if (key == KeyEvent.KEYCODE_DPAD_RIGHT &&
                            store.lrButtonsIndex() == 1
                        ) {
                            switchGroupBy(1)
                        } else {
                            moveListSelection(
                                ClassicLogic.pageIndex(
                                    listSelection, 1, pageSize, size
                                )
                            )
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (size > 0) {
                            startChannel(listSelection)
                            closePanel()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_A -> {
                        toggleSortAz(); return true
                    }
                }
            }
            Overlay.GROUPS -> {
                val size = groupEntries.size + 1 // + Favorite la final
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        moveGroupSelection(
                            ClassicLogic.wrapIndex(groupSelection, -1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveGroupSelection(
                            ClassicLogic.wrapIndex(groupSelection, 1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> {
                        moveGroupSelection(
                            ClassicLogic.pageIndex(groupSelection, -1, pageSize, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        moveGroupSelection(
                            ClassicLogic.pageIndex(groupSelection, 1, pageSize, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        pickGroup(groupSelection); return true
                    }
                }
            }
            Overlay.SETTINGS -> {
                val size = settingRows().size
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        moveSettingsSelection(
                            ClassicLogic.wrapIndex(settingsSelection, -1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveSettingsSelection(
                            ClassicLogic.wrapIndex(settingsSelection, 1, size)
                        ); return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        changeSetting(settingsSelection, -1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        changeSetting(settingsSelection, 1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        activateSetting(settingsSelection); return true
                    }
                }
            }
            Overlay.SEARCH -> {
                val inputFocused = currentFocus is EditText
                when (key) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (inputFocused) {
                            searchInputView?.clearFocus()
                            tvFrame?.requestFocus()
                            moveSearchSelection(searchSelection)
                        } else {
                            moveSearchSelection(
                                ClassicLogic.wrapIndex(
                                    searchSelection, 1, searchResults.size
                                )
                            )
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (!inputFocused && searchSelection <= 0) {
                            searchInputView?.requestFocus()
                        } else if (!inputFocused) {
                            moveSearchSelection(searchSelection - 1)
                        } else {
                            return super.dispatchKeyEvent(event)
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_PAGE_DOWN -> {
                        if (!inputFocused) {
                            moveSearchSelection(
                                ClassicLogic.pageIndex(
                                    searchSelection, 1, pageSize, searchResults.size
                                )
                            )
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_PAGE_UP -> {
                        if (!inputFocused) {
                            moveSearchSelection(
                                ClassicLogic.pageIndex(
                                    searchSelection, -1, pageSize, searchResults.size
                                )
                            )
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (!inputFocused && searchResults.isNotEmpty()) {
                            pickSearchResult(searchSelection)
                            return true
                        }
                    }
                }
            }
            Overlay.PROGRAMME -> {
                when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        changeProgrammeDay(-1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        changeProgrammeDay(1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        programmePanel?.scrollBy(0, -classicRowHeightPx() * 4)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        programmePanel?.scrollBy(0, classicRowHeightPx() * 4)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        openChannelList(); return true
                    }
                }
            }
            Overlay.ROUND_MENU -> {
                // Navigare geometrică pe disc; OK alege, Back (global,
                // mai sus) închide fără să oprească redarea. Apăsarea
                // lungă pe OK nu se aplică aici (RemoteLogic).
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        moveRoundSelection(RemoteLogic.CircleDirection.UP)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveRoundSelection(RemoteLogic.CircleDirection.DOWN)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        moveRoundSelection(RemoteLogic.CircleDirection.LEFT)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        moveRoundSelection(RemoteLogic.CircleDirection.RIGHT)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.repeatCount == 0) {
                            activateRoundEntry(roundSelection)
                        }
                        return true
                    }
                }
            }
            Overlay.NONE -> {
                val size = context?.items?.size ?: 0
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (size > 0 && playingIndex >= 0) {
                            startChannel(
                                ClassicLogic.wrapIndex(playingIndex, -1, size)
                            )
                        } else {
                            openChannelList()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (size > 0 && playingIndex >= 0) {
                            startChannel(
                                ClassicLogic.wrapIndex(playingIndex, 1, size)
                            )
                        } else {
                            openChannelList()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!isLive && currentChannel() != null) {
                            seekBy(-10_000L)
                        } else {
                            // Stânga deschide lista de canale (clasic).
                            listSelection = playingIndex.coerceAtLeast(0)
                            openChannelList()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!isLive && currentChannel() != null) {
                            seekBy(10_000L)
                        } else {
                            toggleProgrammePanel()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        // OK deschide lista de canale (clasic).
                        listSelection = playingIndex.coerceAtLeast(0)
                        openChannelList()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!isLive) { seekBy(-10_000L); return true }
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!isLive) { seekBy(10_000L); return true }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun confirmExit() {
        AlertDialog.Builder(this)
            .setTitle("Ieși din AMPIPTV?")
            .setMessage("Redarea se oprește. La revenire pornește ultimul canal.")
            .setPositiveButton("Ieși") { _, _ -> finish() }
            .setNegativeButton("Rămâi", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            screen == Screen.TV && overlay != Overlay.NONE -> closePanel()
            screen == Screen.TV -> confirmExit()
            else -> super.onBackPressed()
        }
    }

    // ---------- adaptoare clasice: bind ieftin, selecție cu linii albastre ----------
    /**
     * Rând clasic: linie albastră sus + jos când e selectat, fundal ușor
     * mai deschis. Fără focus per rând: selecția e un index, derularea
     * prin mii de canale rămâne rapidă.
     */
    private fun classicRowShell(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, classicRowHeightPx()
            )
        }
        shell.addView(View(this).apply {
            setBackgroundColor(accent)
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
        })
        shell.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        shell.addView(View(this).apply {
            setBackgroundColor(accent)
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
        })
        return shell
    }

    private fun bindSelectionLines(shell: LinearLayout, selected: Boolean) {
        val top = shell.getChildAt(0)
        val bottom = shell.getChildAt(2)
        top.setBackgroundColor(accent)
        bottom.setBackgroundColor(accent)
        top.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        bottom.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        shell.setBackgroundColor(
            if (selected) Color.argb(64, 255, 255, 255) else Color.TRANSPARENT
        )
    }

    /** Lista de canale: număr, stea, nume + insignă, program EPG în dreapta. */
    private inner class ClassicChannelAdapter(
        private val items: List<Channel>,
        private val rows: List<ClassicLogic.ListRow>,
        private val selection: () -> Int,
        private val playing: () -> Int,
        private val onPick: (Int) -> Unit,
        private val onLongPick: (Int) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rowPosByChannel = IntArray(items.size) { -1 }.also { array ->
            rows.forEachIndexed { rowPos, row ->
                if (row is ClassicLogic.ListRow.Item) {
                    array[row.channelIndex] = rowPos
                }
            }
        }

        fun rowPositionFor(channelIndex: Int): Int =
            rowPosByChannel.getOrElse(channelIndex) { -1 }

        fun notifySelectionChanged(oldIndex: Int, newIndex: Int) {
            rowPositionFor(oldIndex).takeIf { it >= 0 }?.let { notifyItemChanged(it) }
            rowPositionFor(newIndex).takeIf { it >= 0 }?.let { notifyItemChanged(it) }
        }

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is ClassicLogic.ListRow.Header) 0 else 1

        override fun getItemCount(): Int = rows.size

        private inner class HeaderHolder(val shell: LinearLayout) :
            RecyclerView.ViewHolder(shell) {
            val title: TextView =
                (shell.getChildAt(1) as LinearLayout).getChildAt(0) as TextView
        }

        private inner class ChannelHolder(val shell: LinearLayout) :
            RecyclerView.ViewHolder(shell) {
            private val inner = shell.getChildAt(1) as LinearLayout
            val number: TextView = inner.getChildAt(0) as TextView
            val star: TextView = inner.getChildAt(1) as TextView
            val name: TextView = inner.getChildAt(2) as TextView
            val badge: TextView = inner.getChildAt(3) as TextView
            val programme: TextView = inner.getChildAt(4) as TextView
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int
        ): RecyclerView.ViewHolder {
            val shell = classicRowShell()
            val inner = shell.getChildAt(1) as LinearLayout
            if (viewType == 0) {
                // Rând-antet de subsecțiune (Generale, Sport, Documentare…).
                inner.addView(label("", 16f, accent, bold = true, maxLines = 1).apply {
                    letterSpacing = 0.06f
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                })
                return HeaderHolder(shell)
            }
            inner.addView(label("", 16f, textDim, maxLines = 1).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    dp(58), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("", 17f, starDim).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    dp(34), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("", 18f, textMain, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f
                )
            })
            inner.addView(label("", 12f, accent, bold = true).apply {
                setBackgroundResource(R.drawable.chip_bg)
                setPadding(dp(7), dp(1), dp(7), dp(1))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
            })
            // Programul EPG curent, text accent, în dreapta numelui.
            inner.addView(label("", 15f, accent, maxLines = 1).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = dp(14) }
            })
            return ChannelHolder(shell)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is ClassicLogic.ListRow.Header -> {
                    val header = holder as HeaderHolder
                    header.title.text = row.title
                    header.title.setTextColor(accent)
                    bindSelectionLines(header.shell, selected = false)
                    header.shell.setBackgroundColor(Color.argb(40, 255, 255, 255))
                }
                is ClassicLogic.ListRow.Item -> {
                    val channelHolder = holder as ChannelHolder
                    val channel = items[row.channelIndex]
                    val selected = row.channelIndex == selection()
                    val isPlaying = row.channelIndex == playing()
                    bindSelectionLines(channelHolder.shell, selected)
                    channelHolder.number.text = (row.channelIndex + 1).toString()
                    channelHolder.number.setTextColor(
                        if (isPlaying) accent else textDim
                    )
                    channelHolder.star.text = starText(channel)
                    channelHolder.star.setTextColor(starColor(channel))
                    val display = ClassicLogic.cleanDisplayTitle(channel.name)
                    channelHolder.name.text = display.title
                    channelHolder.name.setTextColor(
                        if (selected || isPlaying) textMain else silver
                    )
                    channelHolder.name.setTypeface(
                        channelHolder.name.typeface,
                        if (selected || isPlaying) Typeface.BOLD else Typeface.NORMAL
                    )
                    val badge = ClassicLogic.qualityBadge(channel.name)
                    channelHolder.badge.text = badge.orEmpty()
                    channelHolder.badge.setTextColor(accent)
                    channelHolder.badge.visibility =
                        if (badge != null) View.VISIBLE else View.GONE
                    // Bind ieftin: EPG din cache O(1), fără logo, fără regex greu.
                    channelHolder.programme.text = epgNow(channel)?.title
                        ?.let { ClassicLogic.cleanProgrammeTitle(it) }
                        ?: display.durationLabel
                        ?: if (channel.section == Section.LIVE) "" else channel.group
                    channelHolder.programme.setTextColor(
                        ClassicLogic.epgTextColor(store.epgTextColorIndex()).argb
                    )
                    channelHolder.shell.setOnClickListener {
                        onPick(row.channelIndex)
                    }
                    channelHolder.shell.setOnLongClickListener {
                        onLongPick(row.channelIndex)
                        true
                    }
                }
            }
        }
    }

    /** Grupuri: număr, stea, nume, „N canale” în dreapta; Favorite la final. */
    private inner class ClassicGroupAdapter(
        private val entries: List<ClassicLogic.GroupEntry>,
        private val favoriteCount: Int,
        private val selection: () -> Int,
        private val currentTitle: () -> String?,
        private val onPick: (Int) -> Unit
    ) : RecyclerView.Adapter<ClassicGroupAdapter.Holder>() {

        private inner class Holder(val shell: LinearLayout) :
            RecyclerView.ViewHolder(shell) {
            private val inner = shell.getChildAt(1) as LinearLayout
            val number: TextView = inner.getChildAt(0) as TextView
            val star: TextView = inner.getChildAt(1) as TextView
            val name: TextView = inner.getChildAt(2) as TextView
            val count: TextView = inner.getChildAt(3) as TextView
        }

        fun notifySelectionChanged(oldIndex: Int, newIndex: Int) {
            if (oldIndex in 0 until itemCount) notifyItemChanged(oldIndex)
            if (newIndex in 0 until itemCount) notifyItemChanged(newIndex)
        }

        override fun getItemCount(): Int = entries.size + 1 // + Favorite

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val shell = classicRowShell()
            val inner = shell.getChildAt(1) as LinearLayout
            inner.addView(label("", 16f, textDim, maxLines = 1).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    dp(58), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("", 17f, starDim).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    dp(34), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("", 18f, textMain, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            inner.addView(label("", 15f, textDim, maxLines = 1).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(12) }
            })
            return Holder(shell)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val isFavoriteRow = position >= entries.size
            val name = if (isFavoriteRow) FAVORITES_TITLE else entries[position].name
            val count = if (isFavoriteRow) favoriteCount else entries[position].count
            val selected = position == selection()
            val isCurrent = name == currentTitle()
            bindSelectionLines(holder.shell, selected)
            holder.number.text = (position + 1).toString()
            holder.number.setTextColor(if (isCurrent) accent else textDim)
            holder.star.text = if (isCurrent || isFavoriteRow) "★" else "☆"
            holder.star.setTextColor(
                if (isCurrent || isFavoriteRow) accent else starDim
            )
            holder.name.text = name
            holder.name.setTextColor(if (selected || isCurrent) textMain else silver)
            holder.name.setTypeface(
                holder.name.typeface,
                if (selected || isCurrent) Typeface.BOLD else Typeface.NORMAL
            )
            holder.count.text = if (count == 1) "1 canal" else "$count canale"
            holder.shell.setOnClickListener { onPick(position) }
        }
    }

    /** Setări: etichetă stânga, valoare dreapta cu ◀ ▶, linii albastre. */
    private inner class ClassicSettingsAdapter(
        private val rows: List<SettingRow>,
        private val selection: () -> Int,
        private val onPick: (Int) -> Unit,
        private val onLeftRight: (Int, Int) -> Unit
    ) : RecyclerView.Adapter<ClassicSettingsAdapter.Holder>() {

        private inner class Holder(val shell: LinearLayout) :
            RecyclerView.ViewHolder(shell) {
            private val inner = shell.getChildAt(1) as LinearLayout
            val title: TextView = inner.getChildAt(0) as TextView
            val left: TextView = inner.getChildAt(1) as TextView
            val value: TextView = inner.getChildAt(2) as TextView
            val right: TextView = inner.getChildAt(3) as TextView
        }

        fun notifySelectionChanged(oldIndex: Int, newIndex: Int) {
            if (oldIndex in rows.indices) notifyItemChanged(oldIndex)
            if (newIndex in rows.indices) notifyItemChanged(newIndex)
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val shell = classicRowShell()
            val inner = shell.getChildAt(1) as LinearLayout
            inner.addView(label("", 18f, textMain, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            inner.addView(label("◀", 16f, accent, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("", 16f, silver, maxLines = 1).apply {
                gravity = Gravity.END
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    dp(300), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            inner.addView(label("▶", 16f, accent, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(4), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            return Holder(shell)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val selected = position == selection()
            bindSelectionLines(holder.shell, selected)
            holder.title.text = row.title
            holder.title.setTextColor(if (selected) textMain else silver)
            holder.title.setTypeface(
                holder.title.typeface,
                if (selected) Typeface.BOLD else Typeface.NORMAL
            )
            holder.value.text = row.value()
            // Valoare deschisă în dreapta, ca în referință
            // (albastru-argintiu AMPIPTV, nu galben).
            holder.value.setTextColor(
                if (selected) Color.parseColor("#FFFFFF")
                else Color.parseColor("#FFE9A8")
            )
            val arrowsVisible = row.onLeftRight != null
            holder.left.visibility = if (arrowsVisible) View.VISIBLE else View.INVISIBLE
            holder.right.visibility = if (arrowsVisible) View.VISIBLE else View.INVISIBLE
            holder.left.setTextColor(accent)
            holder.right.setTextColor(accent)
            holder.left.setOnClickListener { onLeftRight(position, -1) }
            holder.right.setOnClickListener { onLeftRight(position, 1) }
            holder.shell.setOnClickListener { onPick(position) }
        }
    }

    companion object {
        private const val ACCESS_CHECK_INTERVAL_MS = 5L * 60 * 1000
        private const val INFO_BAR_MS = 4_000L
        private const val NUMBER_JUMP_MS = 1_800L
        private const val OK_LONG_PRESS_MS = 600L
        private const val UP_DOWN_LONG_PRESS_MS = 450L
        private const val VOLUME_REPEAT_MS = 180L
        private const val PLAYBACK_TIMEOUT_MS = 25_000L
        private const val ALL_GROUP_INDEX = -1
        private const val ALL_CHANNELS_TITLE = "Toate canalele"
        private const val FAVORITES_TITLE = "Favorite"
        private val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}
