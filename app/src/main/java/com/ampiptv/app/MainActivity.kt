package com.ampiptv.app

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
 * AMPIPTV — aplicație nouă, o singură activitate, interfață de televizor
 * cu aceeași așezare ca aplicațiile IPTV moderne (referință SmartTV Club),
 * adaptată telecomenzii, dar cu branding propriu AMPIPTV și paletă
 * albastru-argintiu pe fundal aproape negru-albastru: meniu lateral cu
 * pastile (Acasă / Catalog / „+ Cont și listă” / Favorite / Căutare /
 * Ghid TV / Setări), Acasă cu hero compact, catalog cu grupuri plate,
 * player fullscreen cu overlay și Program EPG pe zile.
 *
 * Fluxul de activare e neschimbat și rămâne doar prin e-mail: e-mail →
 * aprobare din panoul administratorului → lista pusă din panou se încarcă
 * automat. Nu există adăugare manuală de playlist, Xtream, cod TV/QR sau
 * control parental în interfață. Navigare completă din telecomandă
 * (D-pad), focus albastru cu contur argintiu, clar vizibil.
 */
class MainActivity : AppCompatActivity() {

    private enum class Screen {
        ACTIVATION, WAITING,
        HOME, CATALOG, GROUP, GUIDE, FAVORITES, SEARCH, SETTINGS, PLAYER, BLOCKED
    }

    /** Secțiunea din meniul lateral, pentru indicatorul activ și Back. */
    private enum class Nav { HOME, CATALOG, GUIDE, FAVORITES, SEARCH, SETTINGS }

    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()
    /** Fir separat pentru EPG: descărcarea/parsarea ghidului nu blochează activarea. */
    private val epgIo = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // ---------- EPG (ghid TV XMLTV real) ----------
    @Volatile private var epg: EpgIndex? = null
    @Volatile private var epgStatus: String = "Ghidul TV se încarcă…"
    @Volatile private var epgLoading = false
    /** Adaptorul listei vizibile, reîmprospătat când sosește ghidul. */
    private var visibleAdapter: RecyclerView.Adapter<*>? = null
    private var guideStatusView: TextView? = null

    private var screen: Screen = Screen.ACTIVATION
    private var channels: List<Channel> = emptyList()
    private var favorites: MutableSet<String> = mutableSetOf()
    private var currentGroup: String? = null
    private var groupReturnNav: Nav = Nav.CATALOG
    private var searchQuery: String = ""

    private var pairingGeneration = 0
    private var player: ExoPlayer? = null
    private var playerList: List<Channel> = emptyList()
    private var playerIndex: Int = 0
    private var playerTitle: TextView? = null
    private var playerProgramme: TextView? = null
    private var playerGroupChip: TextView? = null
    private var playerLiveBadge: TextView? = null
    private var playerActionHint: TextView? = null
    private var playerLogoBox: LogoBox? = null
    private var playerPlayPauseButton: Button? = null
    private var playerFavoriteButton: Button? = null
    private var playerSeekBackButton: Button? = null
    private var playerSeekForwardButton: Button? = null
    /** Ziua afișată în panoul Program: -1 ieri, 0 azi, +1 mâine, +2. */
    private var programmeDayOffset = 0
    private var playerOverlay: View? = null
    /** Linia de ajutor din overlay se arată doar la prima deschidere. */
    private var playerHintShown = false
    private var programmePanel: View? = null
    private var playerFrame: FrameLayout? = null
    // Mini-player: aceeași instanță ExoPlayer, mutată între fullscreen și
    // bara mică de jos; redarea continuă la Back în listă.
    private var fullPlayerView: PlayerView? = null
    private var miniPlayerView: PlayerView? = null
    private var miniChannel: Channel? = null
    private var miniPlayPauseButton: Button? = null
    /** Actualizare descărcată, în așteptarea permisiunii de instalare. */
    private var pendingUpdateApk: File? = null
    private var updateDialogShown = false
    private var lastAccessCheckMs = 0L
    /** Verificare periodică a abonamentului în timpul folosirii (15 min). */
    private val accessCheckRunnable = object : Runnable {
        override fun run() {
            checkAccessInBackground()
            main.postDelayed(this, ACCESS_CHECK_INTERVAL_MS)
        }
    }
    private var playerReturn: Screen = Screen.HOME

    /** Ascunde overlay-ul cu numele canalului după câteva secunde de redare. */
    private val hideOverlayRunnable = Runnable {
        playerOverlay?.animate()?.alpha(0f)?.setDuration(300)?.withEndAction {
            playerOverlay?.visibility = View.GONE
        }?.start()
    }

    /** Canalul focalizat într-o listă, pentru tasta galbenă / F în afara playerului. */
    private var focusedChannel: Channel? = null
    private var focusedStar: TextView? = null

    // ---------- culori: aproape negru-albastru + albastru-argintiu ----------
    private val bg = Color.parseColor("#050B14")          // fundal aproape negru-albastru
    private val panel = Color.parseColor("#081222")       // meniu lateral / panouri
    private val separatorColor = Color.parseColor("#1C2E47")
    private val accent = Color.parseColor("#5AB0FF")      // albastru deschis
    private val silver = Color.parseColor("#C9D6E8")      // argintiu
    private val textMain = Color.parseColor("#F4F8FF")
    private val textDim = Color.parseColor("#9FB3C8")     // text secundar argintiu
    private val starDim = Color.parseColor("#6E87A6")

    /**
     * Scală de interfață pentru televizor: pe un ecran 1080p rândurile trebuie
     * să fie compacte (10-12 canale vizibile), indiferent de densitatea
     * raportată de stick (540dp, 720dp etc.). Toate dimensiunile dp/sp trec
     * prin această scală, ca proporțiile să rămână aceleași pe orice ecran.
     */
    private val uiScale: Float by lazy {
        val heightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        (heightDp / 780f).coerceIn(0.60f, 0.95f)
    }

    private fun dp(v: Int): Int = (v * uiScale * resources.displayMetrics.density).toInt()
    private fun sp(v: Float): Float = v * uiScale

    /** Înălțimea ecranului în dp reali (Thomson Fire TV: de obicei 540 sau 720). */
    private fun screenHeightDp(): Float =
        resources.displayMetrics.heightPixels / resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        favorites = store.favorites()
        val saved = store.readPlaylist()
        if (saved != null) {
            channels = M3uParser.parse(saved)
        }
        val email = store.ownerEmail()
        when {
            email.isNullOrBlank() -> showActivation()
            store.isApprovedCached() && channels.isNotEmpty() -> {
                showHome()
                syncPlaylistInBackground()
                loadEpgInBackground()
                checkForUpdate(manual = false)
                checkAccessInBackground()
                main.postDelayed(accessCheckRunnable, ACCESS_CHECK_INTERVAL_MS)
            }
            else -> showWaiting(email, registerFirst = false)
        }
    }

    override fun onResume() {
        super.onResume()
        // Revenire din setările de permisiune: continuă instalarea.
        val apk = pendingUpdateApk
        if (apk != null && canInstallPackages()) {
            pendingUpdateApk = null
            launchInstaller(apk)
        }
        // Revenire în prim-plan: reverifică abonamentul (throttle 60s).
        if (screen != Screen.BLOCKED && screen != Screen.ACTIVATION &&
            store.ownerEmail() != null &&
            System.currentTimeMillis() - lastAccessCheckMs > 60_000
        ) {
            checkAccessInBackground()
        }
    }

    override fun onDestroy() {
        pairingGeneration++
        releasePlayer()
        main.removeCallbacks(accessCheckRunnable)
        io.shutdownNow()
        epgIo.shutdownNow()
        super.onDestroy()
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
     * Logo AMPIPTV. Dacă resursa `ic_logo_full` există (logo-ul real,
     * decodat din logo/logo-ui.b64 în CI — vezi logo/WORKFLOW-LOGO.md),
     * se afișează imaginea completă, care conține deja textul AMP IPTV.
     * Fără resursă (build local), rămâne marcajul vectorial + wordmark.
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
        iconRes: Int? = null,
        primary: Boolean = false,
        onClick: () -> Unit
    ): Button =
        Button(this).apply {
            this.text = text
            textSize = sp(16f)
            setTextColor(textMain)
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(18), dp(10), dp(18), dp(10))
            minHeight = 0
            minimumHeight = 0
            setBackgroundResource(
                if (primary) R.drawable.primary_pill_bg else R.drawable.focusable_bg
            )
            isFocusable = true
            isFocusableInTouchMode = false
            if (iconRes != null) {
                setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0)
                compoundDrawablePadding = dp(10)
                compoundDrawableTintList = ColorStateList.valueOf(silver)
            }
            setOnClickListener { onClick() }
        }

    /** Buton mic, rotunjit, pentru pastila de acțiuni din antet. */
    private fun actionButton(text: String, description: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            contentDescription = description
            textSize = sp(15f)
            setTextColor(silver)
            isAllCaps = false
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setBackgroundResource(R.drawable.focusable_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            setOnClickListener { onClick() }
        }

    /**
     * Pastilă plutitoare cu acțiuni reale (reîmprospătare / setări / cont),
     * ca în referință, dar navigabilă cu D-pad pe televizor.
     */
    private fun topActionPill(includeAccount: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.chip_bg)
            setPadding(dp(6), dp(5), dp(6), dp(5))
            addView(actionButton("↻", "Reîmprospătează lista") {
                refreshPlaylistFromServer { refreshCurrentScreen() }
            })
            addView(actionButton("⚙", "Setări") { showSettings() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            })
            if (includeAccount) {
                addView(actionButton("Cont", "Cont și listă") { showAccountDialog() }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                })
            }
        }

    /** Dialogul „Cont și listă” deschis de butonul + din meniu. */
    private fun showAccountDialog() {
        val items = arrayOf("Reîmprospătează lista", "Ghid TV", "Setări")
        AlertDialog.Builder(this)
            .setTitle("Cont și listă")
            .setMessage(
                "E-mail cont: ${store.ownerEmail() ?: "—"}\n" +
                    "Lista: Lista din panou\n" +
                    "${channels.size} canale · ${groups().size} grupuri\n\n" +
                    "Activarea și lista se gestionează din panoul administratorului."
            )
            .setItems(items) { _, which ->
                when (which) {
                    0 -> refreshPlaylistFromServer { refreshCurrentScreen() }
                    1 -> showGuide()
                    2 -> showSettings()
                }
            }
            .setNegativeButton("Închide", null)
            .show()
    }

    /** Reîmprospătează lista de pe server (aceeași acțiune ca în Setări). */
    private fun refreshPlaylistFromServer(after: () -> Unit = {}) {
        toast("Reîmprospătez lista…")
        io.execute {
            val client = ActivationClient(store)
            when (val result = client.downloadPlaylist()) {
                is ActivationResult.Playlist -> {
                    val parsed = M3uParser.parse(result.content)
                    if (parsed.isNotEmpty()) {
                        store.savePlaylist(result.content, null)
                        main.post {
                            channels = parsed
                            toast("Listă actualizată: ${parsed.size} canale")
                            loadEpgInBackground()
                            after()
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
                                "Contactează administratorul."
                        )
                    }
                else ->
                    main.post { toast("Nu am putut actualiza lista. Verifică activarea.") }
            }
        }
    }

    /** Tab accent subliniat, ca „Canale” / „Canale (N)” din referință. */
    private fun accentTab(text: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        addView(label(text, 17f, accent, bold = true).apply {
            setPadding(dp(2), dp(4), dp(2), dp(6))
        })
        addView(View(this@MainActivity).apply {
            setBackgroundColor(accent)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
            )
        })
    }

    private fun horizontalSeparator(): View = View(this).apply {
        setBackgroundColor(separatorColor)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        )
    }

    private fun searchInput(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        textSize = sp(17f)
        setSingleLine(true)
        setTextColor(textMain)
        setHintTextColor(textDim)
        setBackgroundResource(R.drawable.input_bg)
        setPadding(dp(22), dp(14), dp(22), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun rootLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(bg)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun contentColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // Ancorat sus, cu margini sigure pentru overscan-ul TV: conținutul
        // nu are voie să fie centrat sau împins în afara ecranului.
        gravity = Gravity.TOP
        clipChildren = true
        clipToPadding = true
        setPadding(dp(26), dp(16), dp(30), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
    }

    private fun screenTitle(title: String, subtitle: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 34f, textMain, bold = true, maxLines = 1))
            if (subtitle.isNotEmpty()) {
                addView(label(subtitle, 14f, textDim).apply {
                    setPadding(0, dp(2), 0, dp(10))
                })
            }
        }

    private fun verticalList(): RecyclerView = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@MainActivity)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        setHasFixedSize(false)
        // Lista însăși nu fură focusul; rândurile/cardurile îl primesc.
        isFocusable = false
        clipToPadding = false
        setPadding(dp(4), dp(6), dp(4), dp(10))
    }

    /** Rând orizontal de carduri mari pentru TV (Acasă). */
    private fun horizontalCards(heightDp: Int): RecyclerView = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(
            this@MainActivity, RecyclerView.HORIZONTAL, false
        )
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)
        )
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }

    /** Antet de secțiune pe Acasă: titlu mare + indiciu de navigare. */
    private fun sectionHeader(title: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
            ).apply { topMargin = dp(8) }
            addView(label(title, 21f, textMain, bold = true, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            addView(label("◀  ▶", 14f, textDim))
        }

    private fun spinner(sizeDp: Int = 44): ProgressBar = ProgressBar(this).apply {
        indeterminateTintList = ColorStateList.valueOf(accent)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    /** Focalizează un element dintr-o listă (după revenirea din player etc.). */
    private fun focusListItem(list: RecyclerView, position: Int) {
        if (position < 0) return
        list.scrollToPosition(position)
        list.post {
            val holder = list.findViewHolderForAdapterPosition(position)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else {
                list.post {
                    list.findViewHolderForAdapterPosition(position)
                        ?.itemView?.requestFocus()
                }
            }
        }
    }

    // ---------- date derivate ----------
    /** Grupurile în ordinea din playlist, cu numărul de elemente. */
    private fun groups(): List<Pair<String, Int>> =
        channels.groupBy { it.group }.map { (name, items) -> name to items.size }

    private fun groupChannels(group: String): List<Channel> =
        channels.filter { it.group == group }

    /** Top canale din istoricul local, după număr de redări, apoi recență. */
    private fun mostWatched(limit: Int = 12): List<Pair<Channel, PlayStat>> {
        val history = store.playHistory()
        if (history.isEmpty()) return emptyList()
        return channels
            .distinctBy { it.favoriteKey }
            .mapNotNull { ch -> history[ch.favoriteKey]?.let { ch to it } }
            .sortedWith(
                compareByDescending<Pair<Channel, PlayStat>> { it.second.count }
                    .thenByDescending { it.second.lastPlayedAt }
            )
            .take(limit)
    }

    /**
     * Fără istoric: recomandări din listă — filme/desene întâi (cu
     * poster/logo pe carduri când există), apoi canale live.
     */
    private fun recommendations(limit: Int = 12): List<Channel> {
        val vod = channels.filter { it.section != Section.LIVE }
        val live = channels.filter { it.section == Section.LIVE }
        return (vod + live).distinctBy { it.favoriteKey }.take(limit)
    }

    private fun starText(channel: Channel): String =
        if (channel.favoriteKey in favorites) "★" else "☆"

    private fun starColor(channel: Channel): Int =
        if (channel.favoriteKey in favorites) accent else starDim

    /** Adaugă/scoate de la favorite; întoarce starea nouă. */
    private fun toggleFavorite(channel: Channel, announce: Boolean = true): Boolean {
        val nowFavorite = channel.favoriteKey !in favorites
        store.setFavorite(channel.favoriteKey, nowFavorite)
        favorites = store.favorites()
        if (announce) {
            toast(
                if (nowFavorite) "Adăugat la favorite: ${channel.name}"
                else "Scos de la favorite: ${channel.name}"
            )
        }
        return nowFavorite
    }

    // ---------- EPG: încărcare, cache, afișare ----------
    /**
     * Încarcă ghidul TV în fundal: întâi cache-ul local (afișare rapidă),
     * apoi descărcare dacă lipsește, e mai vechi de ~6 ore, sursa s-a
     * schimbat sau [force]. Sursa: url-tvg din playlist, altfel ghidul
     * public pentru România (vezi Epg.kt). Fără ghid, rândurile spun
     * onest „Program indisponibil”.
     */
    private fun loadEpgInBackground(force: Boolean = false) {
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

    private fun epgStatusText(index: EpgIndex, source: String?): String {
        val fetched = store.epgFetchedAt()
        val whenText = if (fetched > 0) {
            " · actualizat ${formatTime(fetched)}"
        } else ""
        return "Sursa: ${source?.let { Epg.sourceName(it) } ?: "—"}" +
            " · ${index.channelCount} canale în ghid$whenText"
    }

    private fun refreshEpgViews() {
        guideStatusView?.text = epgStatus
        visibleAdapter?.notifyDataSetChanged()
        if (screen == Screen.PLAYER) updatePlayerProgramme()
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    /** Subtitlul unui rând de canal: programul curent real, dacă există. */
    private fun epgSubtitle(channel: Channel, fallback: String): String {
        if (channel.section != Section.LIVE) return fallback
        val now = epg?.nowProgramme(channel) ?: return "Program indisponibil"
        return "▶ ${now.title} · până la ${formatTime(now.stopMs)}"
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

    /**
     * Verifică dacă există un build mai nou pe GitHub. La pornire e tăcut
     * (dialog doar dacă e ceva nou și nu a fost amânat recent); manual,
     * din Setări, spune și dacă ești la zi. Fără forțare.
     */
    private fun checkForUpdate(manual: Boolean) {
        if (!manual) {
            val snoozed = store.updateSnoozedAt()
            if (System.currentTimeMillis() - snoozed < 24L * 60 * 60 * 1000) return
        }
        if (manual) toast("Verific actualizările…")
        io.execute {
            val remote = try { UpdateChecker.fetchRemoteVersion() } catch (_: Exception) { null }
            main.post {
                when {
                    remote == null -> if (manual) {
                        toast("Nu am putut verifica actualizările. Verifică internetul.")
                    }
                    UpdateChecker.isNewer(remote, installedVersionCode()) -> {
                        if (!updateDialogShown && screen != Screen.PLAYER) {
                            showUpdateDialog(remote)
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
                    toast("Descărcarea actualizării a eșuat. Verifică internetul și încearcă din nou din Setări.")
                }
            }
        }
    }

    /** Îndrumare clară pentru permisiunea „instalare din surse necunoscute”. */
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
                    toast("Deschide manual: Setări → Aplicații → AMPIPTV → Instalare din surse necunoscute.")
                }
            }
            .setNegativeButton("Mai târziu", null)
            .show()
    }

    private fun launchInstaller(apk: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", apk
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast("Nu am putut porni instalatorul. Descarcă APK-ul din release-ul GitHub și instalează-l cu Downloader.")
        }
    }

    // ---------- activare cu e-mail + aprobare din panou (neschimbat) ----------
    private fun showActivation() {
        screen = Screen.ACTIVATION
        pairingGeneration++
        focusedChannel = null

        val root = rootLayout()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(64), dp(48), dp(64), dp(48))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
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
            layoutParams = LinearLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT)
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
        setScreenContent(root)
        emailInput.requestFocus()
    }

    private fun showWaiting(email: String, registerFirst: Boolean) {
        screen = Screen.WAITING
        focusedChannel = null
        val generation = ++pairingGeneration

        val root = rootLayout()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(64), dp(48), dp(64), dp(48))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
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
        val spinner = spinner(44).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(28)
        }
        content.addView(spinner)
        content.addView(label("Device ID: ${store.deviceId()}", 16f, textDim).apply {
            setPadding(0, dp(28), 0, dp(20))
        })
        val checkBtn = bigButton("Verifică acum") { showWaiting(email, registerFirst = false) }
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
                showHome()
            }
            content.addView(enterBtn, LinearLayout.LayoutParams(
                dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) })
        }

        root.addView(content)
        setScreenContent(root)
        checkBtn.requestFocus()

        io.execute { pollActivation(generation, email, registerFirst, title, status, spinner) }
    }

    /** Înregistrare + polling stare, ca vechea aplicație. Fir de fundal. */
    private fun pollActivation(
        generation: Int,
        email: String,
        registerFirst: Boolean,
        title: TextView,
        status: TextView,
        spinner: ProgressBar
    ) {
        val client = ActivationClient(store)
        var needRegister = registerFirst
        while (generation == pairingGeneration) {
            val result = if (needRegister) {
                needRegister = false
                client.register(email)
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
                        if (syncPlaylistOnce(client, generation, title, status, spinner)) return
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
                    // Serverul nu ne cunoaște încă: trimitem cererea.
                    needRegister = true
                    continue
                }
                ActivationResult.Revoked -> {
                    store.saveApproved(false)
                    main.post {
                        if (generation != pairingGeneration) return@post
                        title.text = "Acces dezactivat"
                        status.text = "Acest dispozitiv a fost dezactivat de administrator. " +
                            "Contactează administratorul; după reactivare accesul revine automat."
                    }
                    // Polling-ul continuă: la reactivare accesul revine singur.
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

    /**
     * Descarcă lista pusă de administrator în panou. Întoarce true dacă
     * am intrat în canale și polling-ul se poate opri.
     */
    private fun syncPlaylistOnce(
        client: ActivationClient,
        generation: Int,
        title: TextView,
        status: TextView,
        spinner: ProgressBar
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
                        channels = parsed
                        favorites = store.favorites()
                        toast("Listă încărcată: ${parsed.size} canale")
                        showHome()
                        loadEpgInBackground()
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
     * Verifică abonamentul pe server (pornire, periodic la 15 minute și
     * la revenirea în prim-plan). La expirare/dezactivare blochează
     * accesul; fără internet nu blochează (eroarea se ignoră).
     */
    private fun checkAccessInBackground() {
        if (screen == Screen.BLOCKED || screen == Screen.ACTIVATION) return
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
                            "Contactează administratorul."
                    )
                }
                else -> Unit // pending/eroare de rețea: nu blocăm din asta
            }
        }
    }

    /**
     * Blochează accesul la expirare/dezactivare: oprește redarea
     * (inclusiv mini-playerul), șterge lista cache locală și arată
     * ecranul de blocare cu e-mail + Device ID. Polling-ul de pe ecran
     * readuce accesul automat după reînnoirea din panou.
     */
    private fun blockAccess(titleText: String, message: String) {
        if (screen == Screen.BLOCKED) return
        releasePlayer()
        store.clearPlaylist()
        store.saveApproved(false)
        channels = emptyList()
        currentGroup = null
        showBlocked(titleText, message)
    }

    private fun showBlocked(titleText: String, message: String) {
        screen = Screen.BLOCKED
        focusedChannel = null
        val email = store.ownerEmail() ?: "—"
        val generation = ++pairingGeneration

        val root = rootLayout()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(64), dp(48), dp(64), dp(48))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        content.addView(logoView(44f))
        val title = label(titleText, 30f, textMain, bold = true).apply {
            setPadding(0, dp(32), 0, dp(10))
            gravity = Gravity.CENTER
        }
        content.addView(title)
        val status = label(
            "$message\n\nDupă reînnoire, canalele revin automat aici, " +
                "fără reinstalare.",
            19f, textDim
        ).apply { gravity = Gravity.CENTER }
        content.addView(status)
        val spinner = spinner(44).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(28)
        }
        content.addView(spinner)
        content.addView(label(
            "Cont: $email\nDevice ID: ${store.deviceId()}",
            16f, textDim
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(20))
        })
        val checkBtn = bigButton("Verifică acum") {
            showBlocked(titleText, message)
        }
        content.addView(checkBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val changeBtn = bigButton("Schimbă e-mailul") { showActivation() }
        content.addView(changeBtn, LinearLayout.LayoutParams(
            dp(480), ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        root.addView(content)
        setScreenContent(root)
        checkBtn.requestFocus()

        // Polling pe ecranul de blocare: reînnoirea din panou readuce
        // lista automat (pollActivation descarcă playlistul la activ).
        io.execute {
            pollActivation(generation, email, registerFirst = false, title, status, spinner)
        }
    }

    /** Reîmprospătare tăcută a listei de pe server, la pornire. */
    private fun syncPlaylistInBackground() {
        io.execute {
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
                            "Contactează administratorul."
                    )
                }
            } else if (status is ActivationResult.Active && status.accessActive) {
                val result = client.downloadPlaylist()
                if (result is ActivationResult.Playlist) {
                    val parsed = M3uParser.parse(result.content)
                    if (parsed.isNotEmpty()) {
                        store.savePlaylist(result.content, null)
                        main.post {
                            channels = parsed
                            loadEpgInBackground()
                            if (screen == Screen.HOME) showHome()
                            else if (screen == Screen.CATALOG) showCatalog()
                        }
                    }
                }
            }
        }
    }

    /**
     * Afișează un ecran cu listă; dacă mini-playerul redă, îl atașează jos
     * (video mic + nume + play/pauză + închidere), fără să fure focusul:
     * ajungi la el cu D-pad jos, după ultimul element din listă/meniu.
     */
    private fun setScreenContent(root: View) {
        val channel = miniChannel
        val exo = player
        if (channel == null || exo == null || screen == Screen.PLAYER) {
            setContentView(root)
            return
        }
        val frame = FrameLayout(this).apply { setBackgroundColor(bg) }
        // Rezervăm spațiu real sub conținut, ca mini-playerul să nu acopere
        // ultimul rând de carduri / lista de canale.
        root.setPadding(
            root.paddingLeft, root.paddingTop, root.paddingRight, dp(112)
        )
        frame.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        frame.addView(buildMiniPlayerBar(channel, exo), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(96),
            Gravity.BOTTOM
        ).apply { setMargins(dp(18), 0, dp(18), dp(12)) })
        setContentView(frame)
    }

    private fun buildMiniPlayerBar(channel: Channel, exo: ExoPlayer): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val miniView = PlayerView(this).apply {
            useController = false
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(84))
            setBackgroundColor(Color.BLACK)
        }
        miniPlayerView = miniView
        miniView.player = exo
        bar.addView(miniView)

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(14); marginEnd = dp(10) }
        }
        texts.addView(label(channel.name, 17f, textMain, bold = true, maxLines = 1))
        texts.addView(label(
            epgSubtitle(channel, channel.group), 13f, textDim, maxLines = 1
        ))
        bar.addView(texts)

        fun miniButton(text: String, action: () -> Unit): Button =
            bigButton(text, onClick = action).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
            }
        bar.addView(miniButton("Deschide") {
            play(playerList, playerIndex, playerReturn)
        })
        val playPause = miniButton(if (exo.playWhenReady) "Pauză" else "Redă") {
            toggleMiniPlayPause()
        }
        miniPlayPauseButton = playPause
        bar.addView(playPause)
        bar.addView(miniButton("Închide") { closeMiniPlayer() })
        return bar
    }

    private fun toggleMiniPlayPause() {
        val exo = player ?: return
        exo.playWhenReady = !exo.playWhenReady
        miniPlayPauseButton?.text = if (exo.playWhenReady) "Pauză" else "Redă"
    }

    /** Închide mini-playerul: oprește redarea și eliberează ExoPlayer-ul. */
    private fun closeMiniPlayer() {
        releasePlayer()
        refreshCurrentScreen()
    }

    private fun refreshCurrentScreen() {
        when (screen) {
            Screen.HOME -> showHome()
            Screen.CATALOG -> showCatalog()
            Screen.GUIDE -> showGuide()
            Screen.FAVORITES -> showFavorites()
            Screen.SEARCH -> showSearch()
            Screen.SETTINGS -> showSettings()
            Screen.GROUP -> {
                val group = currentGroup
                if (group != null) showGroup(group, groupReturnNav) else showHome()
            }
            else -> showHome()
        }
    }

    // ---------- meniu lateral: pastile, ca în referință, adaptat TV ----------
    private fun sidebar(active: Nav, focusActive: Boolean = true): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panel)
            setPadding(dp(16), dp(20), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(dp(228), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        bar.addView(logoView(21f).apply { setPadding(dp(8), 0, 0, dp(18)) })

        fun navButton(nav: Nav, title: String, icon: Int): Button {
            val isActive = nav == active
            return Button(this).apply {
                text = title
                textSize = sp(17f)
                setTextColor(if (isActive) textMain else silver)
                isAllCaps = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(18), dp(12), dp(14), dp(12))
                minHeight = 0
                minimumHeight = 0
                // Activ = pastilă închisă evidențiată; focus = albastru + contur argintiu.
                isSelected = isActive
                setBackgroundResource(R.drawable.nav_pill_bg)
                isFocusable = true
                isFocusableInTouchMode = false
                setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = dp(12)
                compoundDrawableTintList =
                    ColorStateList.valueOf(if (isActive) accent else silver)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
                setOnClickListener {
                    when (nav) {
                        Nav.HOME -> showHome()
                        Nav.CATALOG -> showCatalog()
                        Nav.GUIDE -> showGuide()
                        Nav.FAVORITES -> showFavorites()
                        Nav.SEARCH -> showSearch()
                        Nav.SETTINGS -> showSettings()
                    }
                }
                if (isActive && focusActive) post { requestFocus() }
            }
        }

        bar.addView(navButton(Nav.HOME, "Acasă", R.drawable.ic_home))
        bar.addView(navButton(Nav.CATALOG, "Catalog", R.drawable.ic_catalog))

        // Buton + mare circular: NU adaugă playlist/Xtream/cod TV; deschide
        // „Cont și listă” (cont e-mail, canale/grupuri, reîmprospătare,
        // Ghid TV, Setări). Eticheta de sub el se evidențiază la focus.
        val plusLabel = label("Cont și listă", 13f, textDim).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }
        val plus = Button(this).apply {
            text = "+"
            contentDescription = "Cont și listă"
            textSize = sp(30f)
            setTextColor(textMain)
            isAllCaps = false
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setBackgroundResource(R.drawable.circle_plus_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(dp(62), dp(62)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(4)
            }
            setOnClickListener { showAccountDialog() }
            setOnFocusChangeListener { _, hasFocus ->
                plusLabel.setTextColor(if (hasFocus) accent else textDim)
                plusLabel.setTypeface(
                    plusLabel.typeface,
                    if (hasFocus) Typeface.BOLD else Typeface.NORMAL
                )
            }
        }
        bar.addView(plus)
        bar.addView(plusLabel)

        bar.addView(navButton(Nav.FAVORITES, "Favorite", R.drawable.ic_favorite))
        bar.addView(navButton(Nav.SEARCH, "Căutare", R.drawable.ic_search))
        bar.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = dp(8); bottomMargin = dp(14)
                marginStart = dp(10); marginEnd = dp(10)
            }
        })
        bar.addView(navButton(Nav.GUIDE, "Ghid TV", R.drawable.ic_guide))
        bar.addView(navButton(Nav.SETTINGS, "Setări", R.drawable.ic_settings))
        return bar
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(separatorColor)
        layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun emptyState(
        symbol: String,
        title: String,
        message: String,
        buttonText: String? = null,
        imageRes: Int? = null,
        onButton: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(40), dp(24), dp(40), dp(24))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        if (imageRes != null) {
            addView(ImageView(this@MainActivity).apply {
                setImageResource(imageRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(170), dp(130)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            })
        } else {
            addView(label(symbol, 54f, accent).apply { gravity = Gravity.CENTER })
        }
        addView(label(title, 23f, textMain, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(6))
        })
        addView(label(message, 16f, textDim).apply { gravity = Gravity.CENTER })
        if (buttonText != null && onButton != null) {
            addView(
                bigButton(buttonText, primary = true, onClick = onButton),
                LinearLayout.LayoutParams(
                    dp(360), ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(22); gravity = Gravity.CENTER_HORIZONTAL }
            )
        }
    }

    // ---------- Acasă TV: hero complet + rânduri de carduri mari ----------
    // Înălțimi deterministe, calculate pentru ecranul TV (540/720dp) și
    // pentru spațiul rezervat mini-playerului: hero-ul și ambele rânduri
    // sunt vizibile fără scroll, nimic nu e împins în afara ecranului.
    private fun showHome() {
        screen = Screen.HOME
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.HOME))
        root.addView(divider())

        val content = contentColumn()
        val tallScreen = screenHeightDp() > 800f
        val hasMiniPlayer = miniChannel != null && player != null

        // Sus-dreapta: pastilă plutitoare cu acțiuni reale, înălțime fixă.
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            )
        }
        topRow.addView(label("Acasă", 24f, textMain, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        topRow.addView(topActionPill(includeAccount = true))
        content.addView(topRow)

        // Pastilă lată cu lista din panou (fără URL); deschide „Cont și listă”.
        content.addView(bigButton(
            "▦   Lista: Lista din panou · ${channels.size} canale · ${groups().size} grupuri"
        ) { showAccountDialog() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(8) })

        if (channels.isEmpty()) {
            content.addView(emptyState(
                "▦",
                "Nicio listă încărcată încă",
                "După aprobare, lista pusă de administrator apare automat aici.\n" +
                    "Poți reîmprospăta lista din „Cont și listă” sau din Setări.",
                "Mergi la Setări"
            ) { showSettings() })
            root.addView(content)
            setScreenContent(root)
            return
        }

        // Hero mare pentru TV: texte stânga, ilustrație TV/play dreapta,
        // buton mare focalizabil. Înălțime fixă, mai mică doar când
        // mini-playerul ocupă partea de jos a ecranului.
        val heroHeight = when {
            tallScreen -> 252
            hasMiniPlayer -> 156
            else -> 192
        }
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.hero_bg)
            setPadding(dp(30), dp(18), dp(30), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heroHeight)
            ).apply { topMargin = dp(12) }
        }
        val heroTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
            )
        }
        heroTexts.addView(label(
            "Toate canalele tale preferate într-o singură aplicație",
            if (tallScreen) 32f else 27f, textMain, bold = true, maxLines = 2
        ))
        heroTexts.addView(label(
            "Canale live, filme și desene din lista ta, cu ghid TV, " +
                "favorite și subtitrări în română.",
            15f, textDim, maxLines = 2
        ).apply { setPadding(0, dp(7), dp(20), dp(14)) })
        heroTexts.addView(bigButton("▶  Începe vizionarea", primary = true) {
            showCatalog()
        }.apply {
            gravity = Gravity.CENTER
            textSize = sp(17f)
            layoutParams = LinearLayout.LayoutParams(dp(320), dp(54))
        })
        hero.addView(heroTexts)
        hero.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_hero_tv)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = null
            layoutParams = LinearLayout.LayoutParams(
                dp(if (tallScreen) 300 else 238),
                dp(if (tallScreen) 208 else 150)
            )
        })
        content.addView(hero)

        // „Cele mai vizionate” din istoric; fără istoric, recomandări
        // (filme/desene întâi, cu poster/logo când există, apoi live).
        val watched = mostWatched()
        val cards: List<Pair<Channel, String>> = if (watched.isNotEmpty()) {
            watched.map { (ch, stat) ->
                ch to if (stat.count == 1) "▶ Vizualizat o dată"
                      else "▶ Vizualizat de ${stat.count} ori"
            }
        } else {
            recommendations().map { it to it.group }
        }
        content.addView(sectionHeader(
            if (watched.isNotEmpty()) "Cele mai vizionate" else "Recomandate pentru tine"
        ))
        val cardList = horizontalCards(if (tallScreen) 188 else 150).apply {
            adapter = CardAdapter(cards) { list, index ->
                play(list, index, Screen.HOME)
            }.also { visibleAdapter = it }
        }
        content.addView(cardList)

        // Grupuri ca carduri mari orizontale (Filme, Desene Animate etc.),
        // nu listă verticală înghesuită sub hero.
        content.addView(sectionHeader("Grupuri"))
        val groupCards = horizontalCards(if (tallScreen) 138 else 110).apply {
            adapter = GroupCardAdapter(groups()) { group ->
                showGroup(group, Nav.HOME)
            }
        }
        content.addView(groupCards)

        root.addView(content)
        setScreenContent(root)
    }

    // ---------- Catalog: titlu mare, tab Canale, căutare grup, rânduri plate ----------
    private fun showCatalog() {
        screen = Screen.CATALOG
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.CATALOG))
        root.addView(divider())

        val content = contentColumn()
        val allGroups = groups()
        content.addView(screenTitle("Catalog", ""))
        content.addView(accentTab("Canale"))
        content.addView(horizontalSeparator())

        val input = searchInput("Numele grupului")
        (input.layoutParams as LinearLayout.LayoutParams).topMargin = dp(14)
        content.addView(input)

        val groupList = verticalList().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        }
        fun refresh(query: String) {
            val q = query.trim().lowercase()
            val visible = if (q.isEmpty()) allGroups
                else allGroups.filter { it.first.lowercase().contains(q) }
            groupList.adapter = GroupAdapter(visible) { group ->
                showGroup(group, Nav.CATALOG)
            }
        }
        refresh("")
        content.addView(groupList)

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                refresh(s?.toString().orEmpty())
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })

        root.addView(content)
        setScreenContent(root)
    }

    // ---------- lista de canale dintr-un grup ----------
    private fun goBackFromGroup() {
        when (groupReturnNav) {
            Nav.HOME -> showHome()
            Nav.CATALOG -> showCatalog()
            Nav.SEARCH -> showSearch()
            Nav.GUIDE -> showGuide()
            Nav.FAVORITES -> showFavorites()
            Nav.SETTINGS -> showSettings()
        }
    }

    private fun showGroup(group: String, returnNav: Nav, focusKey: String? = null) {
        screen = Screen.GROUP
        focusedChannel = null
        currentGroup = group
        groupReturnNav = returnNav
        val items = groupChannels(group)

        val root = rootLayout()
        root.addView(sidebar(returnNav, focusActive = false))
        root.addView(divider())

        val content = contentColumn()
        // Antet: înapoi focusabil, titlul grupului, pastilă cu acțiuni reale.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(actionButton("‹", "Înapoi") { goBackFromGroup() }.apply {
            textSize = sp(24f)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(14) }
        }
        titles.addView(label(group, 30f, textMain, bold = true, maxLines = 1))
        titles.addView(label("${items.size} canale", 14f, textDim))
        header.addView(titles)
        header.addView(topActionPill(includeAccount = false))
        content.addView(header)
        content.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = dp(12); bottomMargin = dp(6)
            }
        })

        if (items.isEmpty()) {
            content.addView(emptyState(
                "▦", "Grup gol",
                "Acest grup nu conține canale în lista ta.",
                imageRes = R.drawable.ic_folder_outline
            ))
        } else {
            val list = verticalList().apply {
                adapter = ChannelAdapter(items, subtitleOf = { epgSubtitle(it, it.group) }) { l, i ->
                    play(l, i, Screen.GROUP)
                }.also { visibleAdapter = it }
            }
            content.addView(list)
            root.addView(content)
            setScreenContent(root)
            val focusIndex = if (focusKey != null) {
                items.indexOfFirst { it.favoriteKey == focusKey }
            } else 0
            focusListItem(list, if (focusIndex >= 0) focusIndex else 0)
            return
        }
        root.addView(content)
        setScreenContent(root)
    }

    // ---------- Ghid TV (EPG) ----------
    private fun showGuide(focusKey: String? = null) {
        screen = Screen.GUIDE
        focusedChannel = null
        val live = channels.filter { it.section == Section.LIVE }
            .distinctBy { it.favoriteKey }
        val items = if (live.isNotEmpty()) live else channels
        val root = rootLayout()
        root.addView(sidebar(Nav.GUIDE, focusActive = focusKey == null))
        root.addView(divider())

        val content = contentColumn()
        content.addView(screenTitle("Ghid TV", ""))
        content.addView(accentTab("Acum"))
        content.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(8)
        })
        val status = label(epgStatus, 13f, textDim).apply {
            setPadding(0, 0, 0, dp(10))
        }
        guideStatusView = status
        content.addView(status)
        if (items.isEmpty()) {
            content.addView(emptyState(
                "▦", "Nicio listă încărcată încă",
                "După aprobare, lista și ghidul TV apar automat aici."
            ))
            root.addView(content)
            setScreenContent(root)
            return
        }
        val list = verticalList().apply {
            adapter = ChannelAdapter(items, subtitleOf = { epgSubtitle(it, it.group) }) { l, i ->
                play(l, i, Screen.GUIDE)
            }.also { visibleAdapter = it }
        }
        content.addView(list)
        root.addView(content)
        setScreenContent(root)
        if (focusKey != null) {
            val index = items.indexOfFirst { it.favoriteKey == focusKey }
            if (index >= 0) focusListItem(list, index)
        }
        // Ghid vechi/lipsă: încearcă reîmprospătarea în fundal.
        loadEpgInBackground()
    }

    // ---------- Favorite ----------
    private fun showFavorites(focusKey: String? = null) {
        screen = Screen.FAVORITES
        focusedChannel = null
        val favs = channels.filter { it.favoriteKey in favorites }
        val root = rootLayout()
        root.addView(sidebar(Nav.FAVORITES, focusActive = focusKey == null))
        root.addView(divider())

        val content = contentColumn()
        content.addView(screenTitle("Favorite", ""))
        content.addView(accentTab("Canale (${favs.size})"))
        content.addView(horizontalSeparator())
        if (favs.isEmpty()) {
            content.addView(emptyState(
                "☆",
                "Nu ai favorite încă",
                "În player apasă tasta galbenă sau F ca să adaugi canalul curent,\n" +
                    "sau ține apăsat OK pe un canal din listă.",
                "Mergi la Catalog",
                imageRes = R.drawable.ic_favorite_empty
            ) { showCatalog() })
            root.addView(content)
            setScreenContent(root)
            return
        }
        val list = verticalList().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
            adapter = ChannelAdapter(favs, subtitleOf = { epgSubtitle(it, it.group) }) { l, i ->
                play(l, i, Screen.FAVORITES)
            }.also { visibleAdapter = it }
        }
        content.addView(list)
        root.addView(content)
        setScreenContent(root)
        if (focusKey != null) {
            val index = favs.indexOfFirst { it.favoriteKey == focusKey }
            if (index >= 0) focusListItem(list, index)
        }
    }

    // ---------- Căutare canale + grupuri ----------
    private fun showSearch() {
        screen = Screen.SEARCH
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.SEARCH, focusActive = false))
        root.addView(divider())

        val content = contentColumn()
        content.addView(screenTitle("Căutare", ""))
        content.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(14)
        })

        val input = searchInput("Canal sau grup de canale")
        if (searchQuery.isNotEmpty()) {
            input.setText(searchQuery)
            input.setSelection(searchQuery.length)
        }
        content.addView(input)

        val hint = label(
            "Scrie cel puțin 2 litere. Rezultatele apar automat, grupurile primele.",
            15f, textDim
        ).apply { setPadding(0, dp(14), 0, 0) }
        content.addView(hint)

        val results = verticalList().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        }
        content.addView(results)

        fun refresh(query: String) {
            searchQuery = query
            val q = query.trim().lowercase()
            if (q.length < 2) {
                hint.visibility = View.VISIBLE
                hint.text = "Scrie cel puțin 2 litere. Rezultatele apar automat, grupurile primele."
                results.adapter = SearchAdapter(emptyList()) { _, _ -> }
                return
            }
            val foundGroups = groups().filter { it.first.lowercase().contains(q) }.take(30)
            val foundChannels = channels
                .filter { it.name.lowercase().contains(q) }
                .take(300)
            if (foundGroups.isEmpty() && foundChannels.isEmpty()) {
                hint.visibility = View.VISIBLE
                hint.text = "Niciun rezultat pentru „${query.trim()}”."
                results.adapter = SearchAdapter(emptyList()) { _, _ -> }
                return
            }
            hint.visibility = View.GONE
            val items = mutableListOf<SearchItem>()
            if (foundGroups.isNotEmpty()) {
                items += SearchItem.Header("Grupuri")
                foundGroups.forEach { (name, count) -> items += SearchItem.Group(name, count) }
            }
            if (foundChannels.isNotEmpty()) {
                items += SearchItem.Header("Canale")
                foundChannels.forEachIndexed { index, ch ->
                    items += SearchItem.ChannelItem(ch, index)
                }
            }
            results.adapter = SearchAdapter(items) { list, index ->
                play(list, index, Screen.SEARCH)
            }.apply { channelResults = foundChannels }
                .also { visibleAdapter = it }
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                refresh(s?.toString().orEmpty())
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        refresh(searchQuery)

        root.addView(content)
        setScreenContent(root)
        input.requestFocus()
    }

    // ---------- Setări: rânduri plate, secțiuni, doar acțiuni reale ----------
    private fun showSettings() {
        screen = Screen.SETTINGS
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.SETTINGS))
        root.addView(divider())

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(36), dp(20))
        }
        content.addView(screenTitle("Setări", ""))

        fun sectionTitle(text: String) {
            content.addView(label(text, 13f, textDim, bold = true).apply {
                letterSpacing = 0.12f
                setPadding(dp(4), dp(18), 0, dp(6))
            })
        }

        // Rând închis plat: titlu, valoare argintie și chevron ›.
        // Fără acțiune = rând informativ, nefocusabil.
        fun settingRow(title: String, value: String?, action: (() -> Unit)? = null) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.row_bg)
                setPadding(dp(16), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(2) }
                if (action != null) {
                    isFocusable = true
                    isFocusableInTouchMode = false
                    setOnClickListener { action() }
                }
            }
            row.addView(label(title, 16f, textMain, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            if (!value.isNullOrEmpty()) {
                row.addView(label(value, 14f, textDim, maxLines = 1).apply {
                    setPadding(dp(12), 0, dp(8), 0)
                })
            }
            if (action != null) {
                row.addView(label("›", 22f, textDim))
            }
            content.addView(row)
            content.addView(horizontalSeparator().apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(16)
            })
        }

        sectionTitle("CONT")
        settingRow("E-mail cont", store.ownerEmail() ?: "—") { showAccountDialog() }
        settingRow(
            "Canale și versiune",
            "${channels.size} canale · ${groups().size} grupuri · AMPIPTV ${installedVersionName()}"
        )

        sectionTitle("LISTĂ ȘI ACTUALIZĂRI")
        settingRow("Reîmprospătează lista", "din panou") {
            refreshPlaylistFromServer { showSettings() }
        }
        settingRow("Verifică actualizări", "versiunea ${installedVersionName()}") {
            checkForUpdate(manual = true)
        }

        sectionTitle("GHID TV")
        settingRow("Starea ghidului", null)
        content.addView(label(epgStatus, 13f, textDim).apply {
            setPadding(dp(16), dp(2), dp(16), dp(8))
        })
        settingRow("Reîmprospătează ghidul TV (EPG)", null) {
            toast("Reîmprospătez ghidul TV…")
            loadEpgInBackground(force = true)
        }

        sectionTitle("DATE LOCALE")
        settingRow("Șterge istoricul „Cele mai vizionate”", null) {
            store.clearHistory()
            toast("Istoricul de redare a fost șters.")
        }
        settingRow("Șterge lista locală", null) {
            AlertDialog.Builder(this)
                .setTitle("Ștergi lista locală?")
                .setMessage("Canalele se șterg de pe acest dispozitiv și se descarcă din nou de pe server.")
                .setPositiveButton("Șterge") { _, _ ->
                    store.clearPlaylist()
                    channels = emptyList()
                    currentGroup = null
                    val email = store.ownerEmail()
                    if (email.isNullOrBlank()) showActivation()
                    else showWaiting(email, registerFirst = false)
                }
                .setNegativeButton("Renunță", null)
                .show()
        }

        sectionTitle("AJUTOR")
        settingRow("Tastele playerului", null) {
            AlertDialog.Builder(this)
                .setTitle("Tastele playerului")
                .setMessage(
                    "Sus / Jos: canalul anterior / următor.\n" +
                        "OK: arată overlay-ul și comenzile (redare/pauză, bară de progres).\n" +
                        "Pauză/Redare de pe telecomandă: pauză sau reluare.\n" +
                        "La filme/VOD: Stânga / Dreapta sar -10s / +10s.\n" +
                        "La canale live: Dreapta deschide Programul; tasta Ghid îl deschide oricând.\n" +
                        "În Program: Stânga / Dreapta schimbă ziua, Sus / Jos derulează, Back închide.\n" +
                        "MENU: Program / Subtitrări / Audio / Favorite / Pauză / canale / salt ±10s la VOD.\n" +
                        "CC (sau C): subtitrări. Tasta galbenă sau F: favorite.\n" +
                        "Back: înapoi la listă, cu mini-playerul pornit jos " +
                        "(Deschide revine fullscreen, Închide oprește).\n" +
                        "În liste, ține apăsat OK pe un canal pentru favorite."
                )
                .setPositiveButton("Am înțeles", null)
                .show()
        }

        scroll.addView(content)
        root.addView(scroll)
        setScreenContent(root)
    }

    // ---------- player fullscreen + mini-player (o singură instanță) ----------
    private fun play(list: List<Channel>, index: Int, returnTo: Screen) {
        if (list.isEmpty()) return
        val target = list[((index % list.size) + list.size) % list.size]
        // Același canal ca în mini-player: revenim fullscreen fără restart.
        val sameAsMini = player != null &&
            miniChannel?.favoriteKey == target.favoriteKey
        screen = Screen.PLAYER
        playerReturn = returnTo
        playerList = list
        playerIndex = index
        focusedChannel = null
        programmeDayOffset = 0
        // Desprinde suprafața mică; instanța ExoPlayer rămâne aceeași.
        miniPlayerView?.player = null
        miniPlayerView = null
        miniPlayPauseButton = null
        main.removeCallbacks(hideOverlayRunnable)

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerFrame = frame
        val playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            // Controller Media3 real: redare/pauză, -10s/+10s, bară de
            // progres cu ore (poziție/durată) la VOD. Fără butoane
            // următor/anterior decorative (o singură piesă în player;
            // schimbarea canalului e pe Sus/Jos și în MENU).
            useController = true
            controllerShowTimeoutMs = 3_500
            setShowFastForwardButton(true)
            setShowRewindButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
            // Subtitrare mare, albă pe fundal negru semi-transparent,
            // lizibilă de la distanță pe televizor.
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
        }
        frame.addView(playerView)

        // Overlay ca în referință, adaptat TV: chip grup + ÎN DIRECT,
        // logo + nume mare + program curent cu ora, bară de acțiuni
        // rotunjită. Butoanele sunt legate la acțiuni reale (click) și
        // aceleași acțiuni sunt pe taste + în MENU, pentru telecomandă;
        // nu fură focusul de la controllerul Media3.
        fun overlayAction(text: String, action: () -> Unit): Button =
            Button(this).apply {
                this.text = text
                textSize = sp(15f)
                setTextColor(textMain)
                isAllCaps = false
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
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
                ).apply { marginEnd = dp(8) }
                setOnClickListener { action() }
            }

        // Compact și translucid: un rând titlu + chip-uri, un rând de
        // butoane mari lizibile de la distanță; se ascunde automat.
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.overlay_bg)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(dp(18), dp(14), dp(18), 0) }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoBox = createLogoBox(50, 21f)
        titleRow.addView(logoBox.frame)
        val titleTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(14) }
        }
        val title = label("", 24f, textMain, bold = true, maxLines = 1)
        val programme = label("Program indisponibil", 15f, silver, maxLines = 1)
        titleTexts.addView(title)
        titleTexts.addView(programme)
        titleRow.addView(titleTexts)
        val groupChip = label("", 13f, silver, bold = true, maxLines = 1).apply {
            setBackgroundResource(R.drawable.chip_bg)
            setPadding(dp(14), dp(5), dp(14), dp(5))
        }
        val liveBadge = label("● ÎN DIRECT", 13f, accent, bold = true).apply {
            setBackgroundResource(R.drawable.chip_bg)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) }
        }
        titleRow.addView(groupChip)
        titleRow.addView(liveBadge)
        overlay.addView(titleRow)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        actions.addView(overlayAction("▲ Anterior") { startChannel(playerIndex - 1) })
        actions.addView(overlayAction("▼ Următor") { startChannel(playerIndex + 1) })
        val playPauseBtn = overlayAction("⏸ Pauză") { togglePlayerPlayPause() }
        actions.addView(playPauseBtn)
        val seekBackBtn = overlayAction("-10s") { seekBy(-10_000L) }
        val seekForwardBtn = overlayAction("+10s") { seekBy(10_000L) }
        actions.addView(seekBackBtn)
        actions.addView(seekForwardBtn)
        val favoriteBtn = overlayAction("☆ Favorite") { toggleFavoriteCurrent() }
        actions.addView(favoriteBtn)
        actions.addView(overlayAction("CC Subtitrări") {
            showTrackDialog(C.TRACK_TYPE_TEXT)
        })
        actions.addView(overlayAction("Audio") {
            showTrackDialog(C.TRACK_TYPE_AUDIO)
        })
        actions.addView(overlayAction("Program") { toggleProgrammePanel() })
        overlay.addView(actions)

        // Ajutor scurt doar la prima deschidere a playerului în sesiune.
        val hint = label("", 13f, textDim).apply {
            setPadding(0, dp(8), 0, 0)
            visibility = if (playerHintShown) View.GONE else View.VISIBLE
        }
        playerHintShown = true
        overlay.addView(hint)

        playerTitle = title
        playerProgramme = programme
        playerGroupChip = groupChip
        playerLiveBadge = liveBadge
        playerActionHint = hint
        playerLogoBox = logoBox
        playerPlayPauseButton = playPauseBtn
        playerFavoriteButton = favoriteBtn
        playerSeekBackButton = seekBackBtn
        playerSeekForwardButton = seekForwardBtn
        playerOverlay = overlay
        frame.addView(overlay)
        fullPlayerView = playerView
        setContentView(frame)

        val exo = player ?: ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build().also { player = it }
        playerView.player = exo
        if (sameAsMini) {
            updatePlayerOverlayInfo()
            showPlayerOverlay()
        } else {
            startChannel(playerIndex)
        }
        playerView.requestFocus()
    }

    /** Pauză/redare reală, din overlay, MENU sau tasta Play/Pauză. */
    private fun togglePlayerPlayPause() {
        val exo = player ?: return
        exo.playWhenReady = !exo.playWhenReady
        updatePlayerOverlayInfo()
        showPlayerOverlay()
    }

    /** Salt -10s/+10s la filme/VOD, limitat la durata cunoscută. */
    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val duration = exo.duration
        var target = exo.currentPosition + deltaMs
        if (target < 0L) target = 0L
        if (duration > 0L && target > duration) target = duration
        exo.seekTo(target)
        toast(if (deltaMs < 0) "-10 secunde" else "+10 secunde")
        showPlayerOverlay()
    }

    /** Actualizează chip grup, insigna live/VOD, logo, titlu și butoane. */
    private fun updatePlayerOverlayInfo() {
        val channel = playerList.getOrNull(playerIndex) ?: return
        val isLive = channel.section == Section.LIVE
        val star = if (channel.favoriteKey in favorites) "  ★" else ""
        playerTitle?.text = "${playerIndex + 1}. ${channel.name}$star"
        playerGroupChip?.text = channel.group
        playerLiveBadge?.text = when (channel.section) {
            Section.LIVE -> "● ÎN DIRECT"
            Section.MOVIES -> "FILM"
            Section.SERIES -> "SERIAL"
        }
        playerLogoBox?.bind(channel)
        playerFavoriteButton?.text =
            if (channel.favoriteKey in favorites) "★ Favorite" else "☆ Favorite"
        playerPlayPauseButton?.text =
            if (player?.playWhenReady == true) "⏸ Pauză" else "▶ Redă"
        // Saltul ±10s are sens la VOD; la live, Dreapta deschide Programul.
        playerSeekBackButton?.visibility = if (isLive) View.GONE else View.VISIBLE
        playerSeekForwardButton?.visibility = if (isLive) View.GONE else View.VISIBLE
        playerActionHint?.text = if (isLive) {
            "Sus/Jos: canal  ·  Dreapta sau Ghid: Program  ·  MENU: acțiuni  ·  " +
                "CC: subtitrări  ·  Galben/F: favorite  ·  Back: listă (mini-player)"
        } else {
            "Stânga/Dreapta: -10s/+10s  ·  Sus/Jos: anterior/următor  ·  " +
                "Ghid sau MENU: Program  ·  CC: subtitrări  ·  Galben/F: favorite"
        }
        updatePlayerProgramme()
    }

    private fun startChannel(index: Int) {
        val exo = player ?: return
        if (playerList.isEmpty()) return
        playerIndex = ((index % playerList.size) + playerList.size) % playerList.size
        val channel = playerList[playerIndex]
        miniChannel = channel
        // Istoric local pentru „Cele mai vizionate” de pe Acasă.
        store.recordPlay(channel.favoriteKey)
        programmeDayOffset = 0
        updatePlayerOverlayInfo()
        if (programmePanel?.visibility == View.VISIBLE) buildProgrammePanel()
        showPlayerOverlay()

        val headers = mutableMapOf<String, String>()
        channel.referer?.let { headers["Referer"] = it }
        val dataSource = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        channel.userAgent?.let { dataSource.setUserAgent(it) }
        val mediaItem = MediaItem.Builder()
            .setUri(channel.url)
            .apply {
                // Subtitrare externă română din playlist (filmele din
                // catalog): serverul o servește ca WebVTT protejat.
                // Selectată implicit; butonul CC / meniul Subtitrări o
                // arată ca „Română” și o poate opri („Fără subtitrare”).
                channel.subtitleUrl?.let { subtitleUrl ->
                    setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(
                                Uri.parse(subtitleUrl)
                            )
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
        if (channel.subtitleUrl != null) {
            // O subtitrare oprită manual la filmul anterior nu trebuie
            // să ascundă traducerea filmului nou din catalog.
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setPreferredTextLanguage("ro")
                .build()
        }
        exo.setMediaSource(
            DefaultMediaSourceFactory(dataSource).createMediaSource(mediaItem)
        )
        exo.prepare()
        exo.playWhenReady = true
    }

    /**
     * Arată numele canalului/programului, apoi îl ascunde automat după
     * ~4 secunde, ca imaginea să rămână curată. Reapare la OK/Info și la
     * schimbarea canalului.
     */
    /** Textul programului curent din overlay; onest fără EPG. */
    private fun updatePlayerProgramme() {
        val channel = playerList.getOrNull(playerIndex) ?: return
        val now = System.currentTimeMillis()
        val current = epg?.nowProgramme(channel, now)
        playerProgramme?.text = if (current == null) {
            if (channel.section == Section.LIVE) "Program indisponibil"
            else channel.group
        } else {
            "▶ ${current.title} · ${formatTime(current.startMs)}–" +
                formatTime(current.stopMs)
        }
    }

    private fun showPlayerOverlay() {
        updatePlayerProgramme()
        val overlay = playerOverlay ?: return
        main.removeCallbacks(hideOverlayRunnable)
        overlay.animate().cancel()
        overlay.visibility = View.VISIBLE
        overlay.alpha = 1f
        main.postDelayed(hideOverlayRunnable, 3_500)
    }

    /** Eliberare completă: fullscreen, mini-player și instanța ExoPlayer. */
    private fun releasePlayer() {
        main.removeCallbacks(hideOverlayRunnable)
        playerOverlay?.animate()?.cancel()
        fullPlayerView?.player = null
        miniPlayerView?.player = null
        player?.release()
        player = null
        miniChannel = null
        fullPlayerView = null
        miniPlayerView = null
        miniPlayPauseButton = null
        playerTitle = null
        playerProgramme = null
        playerOverlay = null
        playerGroupChip = null
        playerLiveBadge = null
        playerActionHint = null
        playerLogoBox = null
        playerPlayPauseButton = null
        playerFavoriteButton = null
        playerSeekBackButton = null
        playerSeekForwardButton = null
        programmePanel = null
        playerFrame = null
    }

    /**
     * Back din fullscreen: redarea continuă în mini-playerul de jos,
     * în ecranul din care s-a pornit. Se oprește doar la „Închide”.
     */
    private fun exitPlayer() {
        val lastKey = playerList.getOrNull(playerIndex)?.favoriteKey
        main.removeCallbacks(hideOverlayRunnable)
        playerOverlay?.animate()?.cancel()
        fullPlayerView?.player = null
        fullPlayerView = null
        playerTitle = null
        playerProgramme = null
        playerOverlay = null
        playerGroupChip = null
        playerLiveBadge = null
        playerActionHint = null
        playerLogoBox = null
        playerPlayPauseButton = null
        playerFavoriteButton = null
        playerSeekBackButton = null
        playerSeekForwardButton = null
        programmePanel = null
        playerFrame = null
        miniChannel = playerList.getOrNull(playerIndex)
        when (playerReturn) {
            Screen.GROUP -> {
                val group = currentGroup
                if (group != null) showGroup(group, groupReturnNav, focusKey = lastKey)
                else showHome()
            }
            Screen.FAVORITES -> showFavorites(focusKey = lastKey)
            Screen.GUIDE -> showGuide(focusKey = lastKey)
            Screen.SEARCH -> showSearch()
            else -> showHome()
        }
    }

    // ---------- panoul „Program”: zile ca pastile + carduri EPG pe ore ----------
    private fun toggleProgrammePanel() {
        val panel = programmePanel
        if (panel != null && panel.visibility == View.VISIBLE) {
            panel.visibility = View.GONE
            showPlayerOverlay()
        } else {
            buildProgrammePanel()
            programmePanel?.visibility = View.VISIBLE
            programmePanel?.requestFocus()
        }
    }

    /** Stânga/Dreapta cu panoul deschis: schimbă ziua (-1..+2). */
    private fun changeProgrammeDay(delta: Int) {
        val next = (programmeDayOffset + delta).coerceIn(-1, 2)
        if (next == programmeDayOffset) return
        programmeDayOffset = next
        buildProgrammePanel()
        programmePanel?.visibility = View.VISIBLE
        programmePanel?.requestFocus()
    }

    private fun buildProgrammePanel() {
        val frame = playerFrame ?: return
        val channel = playerList.getOrNull(playerIndex) ?: return
        programmePanel?.let { frame.removeView(it) }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }
        content.addView(label("Program", 24f, textMain, bold = true))
        content.addView(label(channel.name, 16f, silver, bold = true, maxLines = 1).apply {
            setPadding(0, dp(2), 0, dp(14))
        })

        // Zile ca pastile; ziua selectată e evidențiată cu accent.
        val dayPills = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dayFormat = SimpleDateFormat("EEE d MMM", Locale("ro"))
        for (offset in -1..2) {
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }
            val dayName = when (offset) {
                -1 -> "Ieri"
                0 -> "Azi"
                1 -> "Mâine"
                else -> dayFormat.format(cal.time)
            }
            val selected = offset == programmeDayOffset
            dayPills.addView(label(dayName, 14f,
                if (selected) textMain else textDim, bold = selected).apply {
                gravity = Gravity.CENTER
                setBackgroundResource(
                    if (selected) R.drawable.primary_pill_bg else R.drawable.chip_bg
                )
                setPadding(dp(16), dp(7), dp(16), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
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
        val dayProgrammes = epg?.programmesBetween(channel, dayStart, dayEnd).orEmpty()

        if (dayProgrammes.isEmpty()) {
            content.addView(label("Program indisponibil", 17f, textMain, bold = true))
            content.addView(label(
                "Ghidul TV nu are date pentru acest canal în ziua selectată. $epgStatus",
                14f, textDim
            ).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            // Carduri EPG pe ore pentru ziua selectată; cel curent e marcat.
            for (programme in dayProgrammes) {
                val isNow = programme.isNow(now)
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.card_bg)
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
                    programme.title, 16f,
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
            "Stânga/Dreapta: ziua  ·  Sus/Jos: derulare  ·  Back sau Ghid: închide",
            13f, textDim
        ).apply { setPadding(0, dp(14), 0, 0) })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.argb(232, 5, 11, 20))
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = FrameLayout.LayoutParams(
                dp(500), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
            addView(content)
        }
        programmePanel = scroll
        frame.addView(scroll)
    }

    // ---------- meniu player: program, subtitrări, audio ----------
    private fun showPlayerMenu() {
        val exo = player ?: return
        val channel = playerList.getOrNull(playerIndex)
        val isLive = channel?.section == Section.LIVE
        val hasText = trackOptions(C.TRACK_TYPE_TEXT).isNotEmpty()
        val hasAudio = trackOptions(C.TRACK_TYPE_AUDIO).size > 1
        // Toate acțiunile din overlay, navigabile cu telecomanda.
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Program" to { toggleProgrammePanel() }
        actions += (if (hasText) "Subtitrări"
            else "Subtitrări (fără subtitrări disponibile)") to {
            showTrackDialog(C.TRACK_TYPE_TEXT)
        }
        actions += (if (hasAudio) "Audio" else "Audio (o singură pistă)") to {
            showTrackDialog(C.TRACK_TYPE_AUDIO)
        }
        actions += "Favorite" to { toggleFavoriteCurrent() }
        actions += (if (exo.playWhenReady) "Pauză" else "Redă") to {
            togglePlayerPlayPause()
        }
        actions += "Canal anterior" to { startChannel(playerIndex - 1) }
        actions += "Canal următor" to { startChannel(playerIndex + 1) }
        if (!isLive) {
            actions += "-10 secunde" to { seekBy(-10_000L) }
            actions += "+10 secunde" to { seekBy(10_000L) }
        }
        AlertDialog.Builder(this)
            .setTitle(channel?.name ?: "Player")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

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

    /** Alege pista de subtitrare/audio; aplicare imediată prin Media3. */
    private fun showTrackDialog(trackType: Int) {
        val exo = player ?: return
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
                showPlayerOverlay()
            }
            .show()
    }

    private fun toggleFavoriteCurrent() {
        val channel = playerList.getOrNull(playerIndex) ?: return
        toggleFavorite(channel)
        updatePlayerOverlayInfo()
        showPlayerOverlay()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isFavoriteKey = event.keyCode == KeyEvent.KEYCODE_PROG_YELLOW ||
                event.keyCode == KeyEvent.KEYCODE_F ||
                event.keyCode == KeyEvent.KEYCODE_BOOKMARK
            if (screen == Screen.PLAYER) {
                val panelOpen = programmePanel?.visibility == View.VISIBLE
                val isLive = playerList.getOrNull(playerIndex)?.section == Section.LIVE
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        if (panelOpen) {
                            programmePanel?.visibility = View.GONE
                            showPlayerOverlay()
                        } else {
                            exitPlayer()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                        // Cu panoul deschis, Sus/Jos derulează programul zilei.
                        if (!panelOpen) {
                            startChannel(playerIndex - 1); return true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        if (!panelOpen) {
                            startChannel(playerIndex + 1); return true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        when {
                            // În Program: ziua anterioară.
                            panelOpen -> { changeProgrammeDay(-1); return true }
                            // La filme/VOD: salt -10s.
                            !isLive -> { seekBy(-10_000L); return true }
                            // La live: arată overlay-ul.
                            else -> { showPlayerOverlay(); return true }
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        when {
                            // În Program: ziua următoare.
                            panelOpen -> { changeProgrammeDay(1); return true }
                            // La filme/VOD: salt +10s.
                            !isLive -> { seekBy(10_000L); return true }
                            // La live: deschide Programul.
                            else -> { toggleProgrammePanel(); return true }
                        }
                    }
                    KeyEvent.KEYCODE_GUIDE -> {
                        // Ghid deschide/închide Programul oricând (live și VOD).
                        toggleProgrammePanel(); return true
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        showPlayerMenu(); return true
                    }
                    KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_C -> {
                        showTrackDialog(C.TRACK_TYPE_TEXT); return true
                    }
                    KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                        showTrackDialog(C.TRACK_TYPE_AUDIO); return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        togglePlayerPlayPause(); return true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!isLive) { seekBy(-10_000L); return true }
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!isLive) { seekBy(10_000L); return true }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_INFO -> {
                        // Arată temporar overlay-ul; comenzile (pauză,
                        // progres) rămân la controllerul Media3.
                        showPlayerOverlay()
                        updatePlayerOverlayInfo()
                    }
                    else -> if (isFavoriteKey) {
                        toggleFavoriteCurrent(); return true
                    }
                }
            } else if (event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE &&
                miniChannel != null
            ) {
                toggleMiniPlayPause(); return true
            } else if (isFavoriteKey && currentFocus !is EditText) {
                // Tasta galbenă / F funcționează și în liste, pe canalul focalizat.
                val channel = focusedChannel
                if (channel != null) {
                    toggleFavorite(channel)
                    focusedStar?.apply {
                        text = starText(channel)
                        setTextColor(starColor(channel))
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            Screen.PLAYER -> exitPlayer()
            Screen.GROUP -> goBackFromGroup()
            Screen.CATALOG, Screen.GUIDE, Screen.FAVORITES, Screen.SEARCH, Screen.SETTINGS -> showHome()
            Screen.ACTIVATION, Screen.WAITING, Screen.BLOCKED, Screen.HOME -> super.onBackPressed()
        }
    }

    // ---------- rânduri reutilizabile ----------
    /** Pătrat rotunjit cu logo; fără logo, inițiala canalului pe albastru. */
    private inner class LogoBox(val frame: FrameLayout) {
        val initial: TextView = frame.getChildAt(0) as TextView
        val image: ImageView = frame.getChildAt(1) as ImageView

        fun bind(channel: Channel) {
            initial.text = channel.name.trim().firstOrNull()
                ?.uppercase() ?: "?"
            image.setImageBitmap(null)
            image.tag = channel.logo
            val logoUrl = channel.logo
            if (!logoUrl.isNullOrBlank()) {
                LogoCache.load(logoUrl) { bmp ->
                    main.post {
                        if (image.tag == logoUrl) image.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun createLogoBox(sizeDp: Int, initialSp: Float): LogoBox {
        val frame = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.logo_bg)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
        frame.addView(label("", initialSp, silver, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        frame.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        return LogoBox(frame)
    }

    private inner class ChannelHolder(val row: LinearLayout) :
        RecyclerView.ViewHolder(row) {
        private val inner: LinearLayout = row.getChildAt(0) as LinearLayout
        val logoBox: LogoBox = LogoBox(inner.getChildAt(0) as FrameLayout)
        private val texts: LinearLayout = inner.getChildAt(1) as LinearLayout
        private val nameRow: LinearLayout = texts.getChildAt(0) as LinearLayout
        val name: TextView = nameRow.getChildAt(0) as TextView
        val hdBadge: TextView = nameRow.getChildAt(1) as TextView
        val subtitle: TextView = texts.getChildAt(1) as TextView
        val timeLabel: TextView = texts.getChildAt(2) as TextView
        val progress: LinearLayout = texts.getChildAt(3) as LinearLayout
        val star: TextView = inner.getChildAt(2) as TextView
    }

    private fun createChannelHolder(): ChannelHolder {
        // Rând plat mai înalt, cu separator fin jos; focus albastru + argintiu.
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        inner.addView(createLogoBox(64, 24f).frame)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(14) }
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(label("", 19f, textMain, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })
        nameRow.addView(label("HD", 11f, accent, bold = true).apply {
            setBackgroundResource(R.drawable.chip_bg)
            setPadding(dp(7), dp(1), dp(7), dp(1))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(9) }
        })
        texts.addView(nameRow)
        texts.addView(label("", 14f, textDim, maxLines = 1).apply {
            setPadding(0, dp(3), 0, 0)
        })
        texts.addView(label("", 12f, textDim, maxLines = 1).apply {
            visibility = View.GONE
            setPadding(0, dp(2), 0, 0)
        })
        // Bara de progres a programului curent (ascunsă fără EPG).
        val progress = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(separatorColor)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4)
            ).apply { topMargin = dp(5) }
        }
        progress.addView(View(this).apply {
            setBackgroundColor(accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f)
        })
        progress.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        })
        texts.addView(progress)
        inner.addView(texts)
        inner.addView(label("", 24f, starDim).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        row.addView(inner)
        row.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(94)
        })
        return ChannelHolder(row)
    }

    private fun bindChannel(
        holder: ChannelHolder,
        channel: Channel,
        subtitle: String,
        onClick: () -> Unit
    ) {
        holder.name.text = channel.name
        holder.hdBadge.visibility =
            if (channel.name.contains("HD", ignoreCase = true)) View.VISIBLE else View.GONE
        val nowProgramme = if (channel.section == Section.LIVE) {
            epg?.nowProgramme(channel)
        } else null
        if (nowProgramme != null) {
            holder.subtitle.text = "▶ ${nowProgramme.title}"
            holder.timeLabel.text =
                "${formatTime(nowProgramme.startMs)}–${formatTime(nowProgramme.stopMs)}"
            holder.timeLabel.visibility = View.VISIBLE
            val fraction = nowProgramme.progress(System.currentTimeMillis())
            holder.progress.visibility = View.VISIBLE
            (holder.progress.getChildAt(0).layoutParams as LinearLayout.LayoutParams)
                .weight = fraction
            (holder.progress.getChildAt(1).layoutParams as LinearLayout.LayoutParams)
                .weight = 1f - fraction
            holder.progress.requestLayout()
        } else {
            holder.subtitle.text = subtitle
            holder.timeLabel.visibility = View.GONE
            holder.progress.visibility = View.GONE
        }
        holder.star.text = starText(channel)
        holder.star.setTextColor(starColor(channel))
        holder.logoBox.bind(channel)
        holder.row.setOnClickListener { onClick() }
        holder.row.setOnLongClickListener {
            toggleFavorite(channel)
            holder.star.text = starText(channel)
            holder.star.setTextColor(starColor(channel))
            true
        }
        holder.row.setOnFocusChangeListener { view, hasFocus ->
            if (hasFocus) {
                focusedChannel = channel
                focusedStar = holder.star
            }
            val scale = if (hasFocus) 1.012f else 1f
            view.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
            view.translationZ = if (hasFocus) dp(4).toFloat() else 0f
        }
    }

    private inner class GroupHolder(val row: LinearLayout) :
        RecyclerView.ViewHolder(row) {
        private val inner: LinearLayout = row.getChildAt(0) as LinearLayout
        private val texts: LinearLayout = inner.getChildAt(1) as LinearLayout
        val name: TextView = texts.getChildAt(0) as TextView
        val count: TextView = texts.getChildAt(1) as TextView
    }

    private fun createGroupHolder(): GroupHolder {
        // Rând plat: folder outline, nume, „N elemente” dedesubt, separator fin.
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
        }
        inner.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_folder_outline)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(44))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(14) }
        }
        texts.addView(label("", 19f, textMain, bold = true, maxLines = 1))
        texts.addView(label("", 14f, textDim, maxLines = 1).apply {
            setPadding(0, dp(2), 0, 0)
        })
        inner.addView(texts)
        inner.addView(label("›", 24f, textDim))
        row.addView(inner)
        row.addView(horizontalSeparator().apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(84)
        })
        return GroupHolder(row)
    }

    private fun bindGroup(
        holder: GroupHolder,
        group: String,
        count: Int,
        onClick: () -> Unit
    ) {
        holder.name.text = group
        holder.count.text = if (count == 1) "1 element" else "$count elemente"
        holder.row.setOnClickListener { onClick() }
        holder.row.setOnFocusChangeListener { view, hasFocus ->
            if (hasFocus) {
                focusedChannel = null
                focusedStar = null
            }
            val scale = if (hasFocus) 1.012f else 1f
            view.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
            view.translationZ = if (hasFocus) dp(4).toFloat() else 0f
        }
    }

    // ---------- adaptoare liste ----------
    private inner class ChannelAdapter(
        private val items: List<Channel>,
        private val subtitleOf: (Channel) -> String,
        private val onPlay: (List<Channel>, Int) -> Unit
    ) : RecyclerView.Adapter<ChannelHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelHolder =
            createChannelHolder()

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ChannelHolder, position: Int) {
            val channel = items[position]
            bindChannel(holder, channel, subtitleOf(channel)) {
                onPlay(items, position)
            }
        }
    }

    private inner class GroupAdapter(
        private val items: List<Pair<String, Int>>,
        private val onPick: (String) -> Unit
    ) : RecyclerView.Adapter<GroupHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder =
            createGroupHolder()

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            val (group, count) = items[position]
            bindGroup(holder, group, count) { onPick(group) }
        }
    }

    /** Carduri mari de grupuri pe Acasă (Filme, Desene Animate etc.). */
    private inner class GroupCardAdapter(
        private val items: List<Pair<String, Int>>,
        private val onPick: (String) -> Unit
    ) : RecyclerView.Adapter<GroupCardAdapter.Holder>() {

        inner class Holder(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
            val name: TextView = card.getChildAt(1) as TextView
            val count: TextView = card.getChildAt(2) as TextView
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.card_bg)
                setPadding(dp(18), dp(12), dp(18), dp(12))
                isFocusable = true
                isFocusableInTouchMode = false
                layoutParams = RecyclerView.LayoutParams(
                    dp(232), ViewGroup.LayoutParams.MATCH_PARENT
                ).apply { marginEnd = dp(14) }
            }
            card.addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_folder_outline)
                scaleType = ImageView.ScaleType.FIT_START
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(36))
            })
            card.addView(label("", 19f, textMain, bold = true, maxLines = 1).apply {
                setPadding(0, dp(8), 0, dp(2))
            })
            card.addView(label("", 14f, textDim, maxLines = 1))
            return Holder(card)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (group, count) = items[position]
            holder.name.text = group
            holder.count.text =
                if (count == 1) "1 element" else "$count elemente"
            holder.card.setOnClickListener { onPick(group) }
            holder.card.setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) {
                    focusedChannel = null
                    focusedStar = null
                }
                val scale = if (hasFocus) 1.05f else 1f
                view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
                view.translationZ = if (hasFocus) dp(6).toFloat() else 0f
            }
        }
    }

    /** Carduri orizontale „Cele mai vizionate” / recomandări. */
    private inner class CardAdapter(
        private val items: List<Pair<Channel, String>>,
        private val onPlay: (List<Channel>, Int) -> Unit
    ) : RecyclerView.Adapter<CardAdapter.Holder>() {

        inner class Holder(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
            val logoBox: LogoBox = LogoBox(card.getChildAt(0) as FrameLayout)
            val name: TextView = card.getChildAt(1) as TextView
            val subtitle: TextView = card.getChildAt(2) as TextView
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val cardLayout = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundResource(R.drawable.card_bg)
                setPadding(dp(12), dp(10), dp(12), dp(8))
                isFocusable = true
                isFocusableInTouchMode = false
                layoutParams = RecyclerView.LayoutParams(
                    dp(178), ViewGroup.LayoutParams.MATCH_PARENT
                ).apply { marginEnd = dp(12) }
            }
            cardLayout.addView(createLogoBox(70, 26f).frame.apply {
                (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            })
            cardLayout.addView(label("", 16f, textMain, bold = true, maxLines = 2).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(2))
            })
            cardLayout.addView(label("", 12f, textDim, maxLines = 1).apply {
                gravity = Gravity.CENTER
            })
            return Holder(cardLayout)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (channel, subtitle) = items[position]
            holder.name.text = channel.name
            holder.subtitle.text = epg?.nowProgramme(channel)
                ?.let { "▶ ${it.title}" } ?: subtitle
            holder.logoBox.bind(channel)
            holder.card.setOnClickListener {
                onPlay(items.map { it.first }, position)
            }
            holder.card.setOnLongClickListener {
                toggleFavorite(channel)
                true
            }
            holder.card.setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) {
                    focusedChannel = channel
                    focusedStar = null
                }
                val scale = if (hasFocus) 1.06f else 1f
                view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
                view.translationZ = if (hasFocus) dp(6).toFloat() else 0f
            }
        }
    }

    /** Rezultate căutare: antete, grupuri și canale în aceeași listă. */
    private sealed class SearchItem {
        data class Header(val title: String) : SearchItem()
        data class Group(val name: String, val count: Int) : SearchItem()
        data class ChannelItem(val channel: Channel, val index: Int) : SearchItem()
    }

    private inner class SearchAdapter(
        private val items: List<SearchItem>,
        private val onPlay: (List<Channel>, Int) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        var channelResults: List<Channel> = emptyList()

        private inner class HeaderHolder(val view: TextView) :
            RecyclerView.ViewHolder(view)

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is SearchItem.Header -> 0
            is SearchItem.Group -> 1
            is SearchItem.ChannelItem -> 2
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int
        ): RecyclerView.ViewHolder = when (viewType) {
            0 -> HeaderHolder(label("", 17f, silver, bold = true).apply {
                setPadding(dp(4), dp(10), 0, dp(8))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            1 -> createGroupHolder()
            else -> createChannelHolder()
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is SearchItem.Header -> (holder as HeaderHolder).view.text = item.title
                is SearchItem.Group -> bindGroup(holder as GroupHolder, item.name, item.count) {
                    showGroup(item.name, Nav.SEARCH)
                }
                is SearchItem.ChannelItem -> bindChannel(
                    holder as ChannelHolder, item.channel,
                    epgSubtitle(item.channel, item.channel.group)
                ) {
                    onPlay(channelResults, item.index)
                }
            }
        }
    }

    companion object {
        private const val ACCESS_CHECK_INTERVAL_MS = 15L * 60 * 1000
        private val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}
