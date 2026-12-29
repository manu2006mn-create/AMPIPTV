package com.ampiptv.app

import android.content.res.ColorStateList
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
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/**
 * AMPIPTV — aplicație nouă, o singură activitate, interfață de televizor
 * în stilul aplicațiilor IPTV moderne (structură echivalentă, branding
 * propriu AMPIPTV): temă albastru profund cu argintiu, meniu lateral
 * (Acasă / Catalog / Favorite / Căutare / Setări), „Cele mai vizionate”
 * din istoricul local, grupuri de canale, liste compacte, player fullscreen.
 *
 * Fluxul de activare e neschimbat: e-mail → aprobare din panoul
 * administratorului → lista pusă din panou se încarcă automat. Adăugarea
 * manuală și codul TV/QR sunt doar opțiuni secundare, în Setări.
 * Navigare completă din telecomandă (D-pad), focus albastru deschis cu
 * contur argintiu, clar vizibil.
 */
class MainActivity : AppCompatActivity() {

    private enum class Screen {
        ACTIVATION, WAITING, PAIRING,
        HOME, CATALOG, GROUP, FAVORITES, SEARCH, SETTINGS, PLAYER
    }

    /** Secțiunea din meniul lateral, pentru indicatorul activ și Back. */
    private enum class Nav { HOME, CATALOG, FAVORITES, SEARCH, SETTINGS }

    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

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
    private var playerOverlay: View? = null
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

    // ---------- culori: albastru profund + argintiu ----------
    private val bg = Color.parseColor("#071426")          // fundal albastru profund
    private val panel = Color.parseColor("#0C1E38")       // meniu lateral / panouri
    private val accent = Color.parseColor("#4FA3FF")      // albastru deschis
    private val silver = Color.parseColor("#C9D6E8")      // argintiu
    private val textMain = Color.parseColor("#F4F8FF")
    private val textDim = Color.parseColor("#A9BCD4")     // text secundar argintiu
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
            }
            else -> showWaiting(email, registerFirst = false)
        }
    }

    override fun onDestroy() {
        pairingGeneration++
        releasePlayer()
        io.shutdownNow()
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

    private fun bigButton(text: String, iconRes: Int? = null, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = sp(16f)
            setTextColor(textMain)
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = 0
            minimumHeight = 0
            setBackgroundResource(R.drawable.focusable_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            if (iconRes != null) {
                setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0)
                compoundDrawablePadding = dp(10)
            }
            setOnClickListener { onClick() }
        }

    private fun searchInput(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        textSize = sp(16f)
        setSingleLine(true)
        setTextColor(textMain)
        setHintTextColor(textDim)
        setBackgroundResource(R.drawable.input_bg)
        setPadding(dp(14), dp(9), dp(14), dp(9))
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
        setPadding(dp(22), dp(18), dp(22), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
    }

    private fun screenTitle(title: String, subtitle: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 27f, textMain, bold = true))
            addView(label(subtitle, 14f, textDim).apply {
                setPadding(0, dp(2), 0, dp(12))
            })
        }

    private fun verticalList(): RecyclerView = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@MainActivity)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        setHasFixedSize(false)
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

    /** Fără istoric: recomandări din listă (întâi canalele live). */
    private fun recommendations(limit: Int = 12): List<Channel> {
        val live = channels.filter { it.section == Section.LIVE }
        val source = if (live.isNotEmpty()) live else channels
        return source.distinctBy { it.favoriteKey }.take(limit)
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
        val sendBtn = bigButton("Trimite cererea de activare") {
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
        setContentView(root)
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
                            title.text = "Abonament inactiv sau expirat"
                            status.text = "Dispozitivul e aprobat, dar abonamentul nu e activ. " +
                                "Vorbește cu administratorul."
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
                        spinner.visibility = View.GONE
                        title.text = "Acces dezactivat"
                        status.text = "Acest dispozitiv a fost dezactivat de administrator."
                    }
                    return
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
                    title.text = "Abonament inactiv sau expirat"
                    status.text = "Vorbește cu administratorul pentru reactivare."
                }
                false
            }
            ActivationResult.Revoked -> {
                store.saveApproved(false)
                main.post {
                    if (generation != pairingGeneration) return@post
                    spinner.visibility = View.GONE
                    title.text = "Acces dezactivat"
                    status.text = "Acest dispozitiv a fost dezactivat de administrator."
                }
                true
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

    /** Reîmprospătare tăcută a listei de pe server, la pornire. */
    private fun syncPlaylistInBackground() {
        io.execute {
            val client = ActivationClient(store)
            val status = client.status()
            if (status is ActivationResult.Active && status.accessActive) {
                val result = client.downloadPlaylist()
                if (result is ActivationResult.Playlist) {
                    val parsed = M3uParser.parse(result.content)
                    if (parsed.isNotEmpty()) {
                        store.savePlaylist(result.content, null)
                        main.post {
                            channels = parsed
                            if (screen == Screen.HOME) showHome()
                            else if (screen == Screen.CATALOG) showCatalog()
                        }
                    }
                }
            }
        }
    }

    // ---------- ecran asociere (opțiune secundară, din Setări) ----------
    private fun showPairing() {
        screen = Screen.PAIRING
        focusedChannel = null
        val generation = ++pairingGeneration

        val root = rootLayout()

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(48), dp(36), dp(48), dp(36))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        left.addView(logoView(40f))
        left.addView(label("Codul tău TV", 20f, textDim).apply {
            setPadding(0, dp(18), 0, dp(4))
        })
        val codeView = label("------", 64f, textMain, bold = true).apply {
            letterSpacing = 0.15f
        }
        left.addView(codeView)
        val qrView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(240), dp(240)).apply {
                topMargin = dp(16)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        left.addView(qrView)
        val status = label("Generez codul…", 17f, textDim).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        left.addView(status)
        val spinner = spinner(40)
        left.addView(spinner)

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(48), dp(56), dp(40))
            setBackgroundColor(panel)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        right.addView(label("Adaugă lista ta", 32f, textMain, bold = true))
        right.addView(label(
            "1. Scanează codul QR cu telefonul\n\n" +
                "2. Introdu codul TV pe pagina care se deschide\n\n" +
                "3. Lipește linkul listei tale M3U și apasă Trimite\n\n" +
                "Canalele apar aici automat, în câteva secunde.",
            19f, textDim
        ).apply { setPadding(0, dp(24), 0, dp(28)) })

        val manualBtn = bigButton("Adaugă manual linkul listei (M3U)") { showManualDialog() }
        right.addView(manualBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val newCodeBtn = bigButton("Generează alt cod") { showPairing() }
        right.addView(newCodeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })
        if (channels.isNotEmpty()) {
            val backBtn = bigButton("Înapoi la canale") {
                pairingGeneration++
                showHome()
            }
            right.addView(backBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) })
        }

        root.addView(left)
        root.addView(right)
        setContentView(root)
        manualBtn.requestFocus()

        startPairing(generation, codeView, qrView, status, spinner)
    }

    private fun startPairing(
        generation: Int,
        codeView: TextView,
        qrView: ImageView,
        status: TextView,
        spinner: ProgressBar
    ) {
        io.execute {
            val client = PairingClient(store)
            when (val result = client.createCode()) {
                is PairingResult.Code -> {
                    main.post {
                        if (generation != pairingGeneration) return@post
                        codeView.text = result.code
                        qrView.setImageBitmap(Qr.bitmap(Config.mobilePageUrl(result.code)))
                        status.text = "Scanează cu telefonul și adaugă lista ta. " +
                            "Codul e valabil 10 minute."
                    }
                    pollPairing(generation, client, result.code, status, spinner)
                }
                is PairingResult.Error -> main.post {
                    if (generation != pairingGeneration) return@post
                    spinner.visibility = View.GONE
                    status.text = result.message
                }
                else -> main.post {
                    if (generation != pairingGeneration) return@post
                    spinner.visibility = View.GONE
                    status.text = "Nu am putut genera codul. Adaugă lista manual."
                }
            }
        }
    }

    private fun pollPairing(
        generation: Int,
        client: PairingClient,
        code: String,
        status: TextView,
        spinner: ProgressBar
    ) {
        val deadline = System.currentTimeMillis() + Config.PAIRING_TIMEOUT_MS
        while (generation == pairingGeneration && System.currentTimeMillis() < deadline) {
            when (val result = client.pollPlaylist(code)) {
                is PairingResult.Playlist -> {
                    main.post {
                        if (generation != pairingGeneration) return@post
                        status.text = "Listă primită! O încarc…"
                    }
                    loadPlaylistFromUrl(result.url, generation)
                    return
                }
                PairingResult.Expired -> {
                    main.post {
                        if (generation != pairingGeneration) return@post
                        spinner.visibility = View.GONE
                        status.text = "Codul a expirat. Apasă „Generează alt cod”."
                    }
                    return
                }
                is PairingResult.Error -> {
                    main.post {
                        if (generation != pairingGeneration) return@post
                        status.text = result.message
                    }
                }
                else -> Unit // Waiting: continuăm
            }
            try {
                Thread.sleep(Config.PAIRING_POLL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
        main.post {
            if (generation != pairingGeneration) return@post
            spinner.visibility = View.GONE
            status.text = "Codul a expirat. Apasă „Generează alt cod”."
        }
    }

    private fun showManualDialog() {
        val input = EditText(this).apply {
            hint = "https://…/lista.m3u"
            textSize = sp(16f)
            setSingleLine(true)
            store.playlistUrl()?.let { setText(it) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Linkul listei M3U")
            .setMessage("Lipește sau scrie adresa listei tale de canale.")
            .setView(box)
            .setPositiveButton("Încarcă lista") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    toast("Descarc lista…")
                    io.execute { loadPlaylistFromUrl(url, pairingGeneration) }
                } else {
                    toast("Adresa trebuie să înceapă cu http:// sau https://")
                }
            }
            .setNegativeButton("Renunță", null)
            .show()
    }

    /** Descarcă, validează și salvează playlistul. Rulează din fir de fundal. */
    private fun loadPlaylistFromUrl(url: String, generation: Int) {
        try {
            val content = Net.downloadText(url)
            val parsed = M3uParser.parse(content)
            if (parsed.isEmpty()) {
                main.post { toast("Lista descărcată nu conține canale. Verifică linkul.") }
                return
            }
            store.savePlaylist(content, url)
            main.post {
                if (generation != pairingGeneration && screen == Screen.PAIRING) return@post
                channels = parsed
                favorites = store.favorites()
                toast("Listă încărcată: ${parsed.size} canale")
                showHome()
            }
        } catch (_: Exception) {
            main.post {
                toast("Nu am putut descărca lista. Verifică linkul și internetul.")
            }
        }
    }

    // ---------- meniu lateral ----------
    private fun sidebar(active: Nav, focusActive: Boolean = true): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panel)
            setPadding(dp(12), dp(18), dp(12), dp(14))
            // Meniu îngust: lasă loc listelor compacte.
            layoutParams = LinearLayout.LayoutParams(dp(196), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        bar.addView(logoView(21f).apply {
            setPadding(dp(6), 0, 0, dp(20))
        })
        val items = listOf(
            Triple(Nav.HOME, "Acasă", R.drawable.ic_home),
            Triple(Nav.CATALOG, "Catalog", R.drawable.ic_catalog),
            Triple(Nav.FAVORITES, "Favorite", R.drawable.ic_favorite),
            Triple(Nav.SEARCH, "Căutare", R.drawable.ic_search),
            Triple(Nav.SETTINGS, "Setări", R.drawable.ic_settings)
        )
        for ((nav, title, icon) in items) {
            val isActive = nav == active
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            // Bară de accent argintiu-albastru pentru secțiunea curentă.
            row.addView(View(this).apply {
                setBackgroundColor(if (isActive) accent else Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(dp(4), dp(34))
                    .apply { marginEnd = dp(8) }
            })
            val btn = bigButton(title, icon) {
                when (nav) {
                    Nav.HOME -> showHome()
                    Nav.CATALOG -> showCatalog()
                    Nav.FAVORITES -> showFavorites()
                    Nav.SEARCH -> showSearch()
                    Nav.SETTINGS -> showSettings()
                }
            }
            if (isActive) btn.setTextColor(Color.WHITE)
            row.addView(btn, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            bar.addView(row)
            if (isActive && focusActive) btn.post { btn.requestFocus() }
        }
        // Separare vizuală față de conținut: linie argintiu-albastru.
        return bar
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Color.parseColor("#1E3A5F"))
        layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun emptyState(
        symbol: String,
        title: String,
        message: String,
        buttonText: String? = null,
        onButton: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(40), dp(30), dp(40), dp(30))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        addView(label(symbol, 54f, accent).apply { gravity = Gravity.CENTER })
        addView(label(title, 23f, textMain, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(6))
        })
        addView(label(message, 16f, textDim).apply { gravity = Gravity.CENTER })
        if (buttonText != null && onButton != null) {
            addView(bigButton(buttonText, onClick = onButton), LinearLayout.LayoutParams(
                dp(360), ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(22); gravity = Gravity.CENTER_HORIZONTAL })
        }
    }

    // ---------- Acasă ----------
    private fun showHome() {
        screen = Screen.HOME
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.HOME))
        root.addView(divider())

        val content = contentColumn()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(logoView(28f))
        header.addView(label(
            "  ·  ${channels.size} canale · ${groups().size} grupuri",
            15f, textDim
        ))
        content.addView(header)

        if (channels.isEmpty()) {
            content.addView(emptyState(
                "▦",
                "Nicio listă încărcată încă",
                "După aprobare, lista pusă de administrator apare automat aici.\n" +
                    "Poți reîmprospăta lista din Setări.",
                "Mergi la Setări"
            ) { showSettings() })
            root.addView(content)
            setContentView(root)
            return
        }

        // „Cele mai vizionate” din istoric; fără istoric, recomandări din listă.
        val watched = mostWatched()
        val cards: List<Pair<Channel, String>> = if (watched.isNotEmpty()) {
            watched.map { (ch, stat) ->
                ch to if (stat.count == 1) "▶ Vizualizat o dată"
                      else "▶ Vizualizat de ${stat.count} ori"
            }
        } else {
            recommendations().map { it to it.group }
        }
        content.addView(label(
            if (watched.isNotEmpty()) "Cele mai vizionate" else "Recomandate pentru tine",
            21f, textMain, bold = true
        ).apply { setPadding(0, dp(16), 0, dp(10)) })

        val cardList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(
                this@MainActivity, RecyclerView.HORIZONTAL, false
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(168)
            )
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
            adapter = CardAdapter(cards) { list, index ->
                play(list, index, Screen.HOME)
            }
        }
        content.addView(cardList)

        content.addView(label("Grupuri de canale", 21f, textMain, bold = true).apply {
            setPadding(0, dp(14), 0, dp(10))
        })
        val groupList = verticalList().apply {
            adapter = GroupAdapter(groups()) { group ->
                showGroup(group, Nav.HOME)
            }
        }
        content.addView(groupList)

        root.addView(content)
        setContentView(root)
    }

    // ---------- Catalog ----------
    private fun showCatalog() {
        screen = Screen.CATALOG
        focusedChannel = null
        val root = rootLayout()
        root.addView(sidebar(Nav.CATALOG))
        root.addView(divider())

        val content = contentColumn()
        val allGroups = groups()
        content.addView(screenTitle(
            "Catalog",
            "${allGroups.size} grupuri · ${channels.size} canale"
        ))

        val input = searchInput("Caută un grup…")
        content.addView(input)

        val groupList = verticalList().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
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
        setContentView(root)
    }

    // ---------- lista de canale dintr-un grup ----------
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
        content.addView(screenTitle(group, "${items.size} canale"))
        if (items.isEmpty()) {
            content.addView(emptyState(
                "▦", "Grup gol",
                "Acest grup nu conține canale în lista ta."
            ))
        } else {
            val list = verticalList().apply {
                adapter = ChannelAdapter(items, subtitleOf = { "Program indisponibil" }) { l, i ->
                    play(l, i, Screen.GROUP)
                }
            }
            content.addView(list)
            root.addView(content)
            setContentView(root)
            val focusIndex = if (focusKey != null) {
                items.indexOfFirst { it.favoriteKey == focusKey }
            } else 0
            focusListItem(list, if (focusIndex >= 0) focusIndex else 0)
            return
        }
        root.addView(content)
        setContentView(root)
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
        content.addView(screenTitle(
            "Favorite",
            if (favs.isEmpty()) "Canalele tale preferate, într-un singur loc"
            else "${favs.size} canale favorite"
        ))
        if (favs.isEmpty()) {
            content.addView(emptyState(
                "☆",
                "Nu ai favorite încă",
                "În player apasă tasta galbenă sau F ca să adaugi canalul curent,\n" +
                    "sau ține apăsat OK pe un canal din listă.",
                "Mergi la Catalog"
            ) { showCatalog() })
            root.addView(content)
            setContentView(root)
            return
        }
        val list = verticalList().apply {
            adapter = ChannelAdapter(favs, subtitleOf = { it.group }) { l, i ->
                play(l, i, Screen.FAVORITES)
            }
        }
        content.addView(list)
        root.addView(content)
        setContentView(root)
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
        content.addView(screenTitle("Căutare", "Caută canale și grupuri după nume"))

        val input = searchInput("Scrie numele canalului sau grupului…")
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
        setContentView(root)
        input.requestFocus()
    }

    // ---------- Setări ----------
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
        content.addView(label("Setări", 27f, textMain, bold = true))
        content.addView(label(
            "${channels.size} canale încărcate · AMPIPTV 1.1.0\n" +
                "Cont: ${store.ownerEmail() ?: "—"}\nDevice ID: ${store.deviceId()}",
            16f, textDim
        ).apply { setPadding(0, dp(4), 0, dp(22)) })

        fun settingButton(text: String, action: () -> Unit) {
            val btn = bigButton(text, onClick = action)
            content.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) })
        }

        settingButton("Reîmprospătează lista de pe server") {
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
                                showSettings()
                            }
                        } else {
                            main.post { toast("Lista de pe server nu conține canale.") }
                        }
                    }
                    ActivationResult.WaitingPlaylist ->
                        main.post { toast("Administratorul nu a pus încă lista.") }
                    is ActivationResult.Error ->
                        main.post { toast(result.message) }
                    else ->
                        main.post { toast("Nu am putut actualiza lista. Verifică activarea.") }
                }
            }
        }
        settingButton("Șterge istoricul „Cele mai vizionate”") {
            store.clearHistory()
            toast("Istoricul de redare a fost șters.")
        }

        content.addView(label("Opțiuni secundare", 18f, silver, bold = true).apply {
            setPadding(0, dp(20), 0, dp(4))
        })
        content.addView(label(
            "Lista principală vine din panoul administratorului, după aprobare. " +
                "Opțiunile de mai jos sunt doar pentru lista ta proprie.",
            14f, textDim
        ).apply { setPadding(0, 0, 0, dp(12)) })
        settingButton("Schimbă lista (link M3U manual)") { showManualDialog() }
        settingButton("Cod TV (adaugă lista de pe telefon)") { showPairing() }
        settingButton("Șterge lista locală") {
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
        content.addView(label(
            "În player: Sus/Jos schimbă canalul, OK arată temporar numele canalului și comenzile, " +
                "Back te întoarce la listă, tasta galbenă sau F pune la favorite. " +
                "În liste, ține apăsat OK pe un canal pentru favorite.",
            15f, textDim
        ).apply { setPadding(0, dp(18), 0, 0) })

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
    }

    // ---------- player (ExoPlayer, neschimbat ca funcționalitate) ----------
    private fun play(list: List<Channel>, index: Int, returnTo: Screen) {
        if (list.isEmpty()) return
        screen = Screen.PLAYER
        playerReturn = returnTo
        playerList = list
        playerIndex = index
        focusedChannel = null
        releasePlayer()

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            useController = true
            controllerShowTimeoutMs = 3_000
        }
        frame.addView(playerView)

        // Titlu canal + program (fără EPG inventat).
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(165, 7, 20, 38))
            setPadding(dp(24), dp(14), dp(24), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        }
        val title = label("", 24f, textMain, bold = true)
        playerTitle = title
        playerOverlay = overlay
        overlay.addView(title)
        overlay.addView(label("Program indisponibil", 15f, silver))
        frame.addView(overlay)
        setContentView(frame)

        player = ExoPlayer.Builder(this).build().also { exo ->
            playerView.player = exo
        }
        startChannel(playerIndex)
        playerView.requestFocus()
    }

    private fun startChannel(index: Int) {
        val exo = player ?: return
        if (playerList.isEmpty()) return
        playerIndex = ((index % playerList.size) + playerList.size) % playerList.size
        val channel = playerList[playerIndex]
        // Istoric local pentru „Cele mai vizionate” de pe Acasă.
        store.recordPlay(channel.favoriteKey)
        val star = if (channel.favoriteKey in favorites) "  ★" else ""
        playerTitle?.text = "${playerIndex + 1}. ${channel.name}$star"
        showPlayerOverlay()

        val headers = mutableMapOf<String, String>()
        channel.referer?.let { headers["Referer"] = it }
        val dataSource = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        channel.userAgent?.let { dataSource.setUserAgent(it) }
        exo.setMediaSource(
            DefaultMediaSourceFactory(dataSource)
                .createMediaSource(MediaItem.fromUri(channel.url))
        )
        exo.prepare()
        exo.playWhenReady = true
    }

    /**
     * Arată numele canalului/programului, apoi îl ascunde automat după
     * ~4 secunde, ca imaginea să rămână curată. Reapare la OK/Info și la
     * schimbarea canalului.
     */
    private fun showPlayerOverlay() {
        val overlay = playerOverlay ?: return
        main.removeCallbacks(hideOverlayRunnable)
        overlay.animate().cancel()
        overlay.visibility = View.VISIBLE
        overlay.alpha = 1f
        main.postDelayed(hideOverlayRunnable, 4_000)
    }

    private fun releasePlayer() {
        main.removeCallbacks(hideOverlayRunnable)
        playerOverlay?.animate()?.cancel()
        player?.release()
        player = null
        playerTitle = null
        playerOverlay = null
    }

    private fun exitPlayer() {
        val lastKey = playerList.getOrNull(playerIndex)?.favoriteKey
        releasePlayer()
        when (playerReturn) {
            Screen.GROUP -> {
                val group = currentGroup
                if (group != null) showGroup(group, groupReturnNav, focusKey = lastKey)
                else showHome()
            }
            Screen.FAVORITES -> showFavorites(focusKey = lastKey)
            Screen.SEARCH -> showSearch()
            else -> showHome()
        }
    }

    private fun toggleFavoriteCurrent() {
        val channel = playerList.getOrNull(playerIndex) ?: return
        val nowFavorite = toggleFavorite(channel)
        val star = if (nowFavorite) "  ★" else ""
        playerTitle?.text = "${playerIndex + 1}. ${channel.name}$star"
        showPlayerOverlay()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isFavoriteKey = event.keyCode == KeyEvent.KEYCODE_PROG_YELLOW ||
                event.keyCode == KeyEvent.KEYCODE_F ||
                event.keyCode == KeyEvent.KEYCODE_BOOKMARK
            if (screen == Screen.PLAYER) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> { exitPlayer(); return true }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                        startChannel(playerIndex - 1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        startChannel(playerIndex + 1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_INFO,
                    KeyEvent.KEYCODE_MENU -> {
                        // Arată temporar numele canalului; comenzile playerului
                        // rămân gestionate de PlayerView (nu consumăm tasta).
                        showPlayerOverlay()
                    }
                    else -> if (isFavoriteKey) {
                        toggleFavoriteCurrent(); return true
                    }
                }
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
            Screen.GROUP -> when (groupReturnNav) {
                Nav.HOME -> showHome()
                Nav.CATALOG -> showCatalog()
                Nav.SEARCH -> showSearch()
                Nav.FAVORITES -> showFavorites()
                Nav.SETTINGS -> showSettings()
            }
            Screen.CATALOG, Screen.FAVORITES, Screen.SEARCH, Screen.SETTINGS -> showHome()
            Screen.ACTIVATION, Screen.WAITING, Screen.HOME -> super.onBackPressed()
            Screen.PAIRING -> if (channels.isNotEmpty()) {
                pairingGeneration++
                showSettings()
            } else super.onBackPressed()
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
        val logoBox: LogoBox = LogoBox(row.getChildAt(0) as FrameLayout)
        private val texts: LinearLayout = row.getChildAt(1) as LinearLayout
        val name: TextView = texts.getChildAt(0) as TextView
        val subtitle: TextView = texts.getChildAt(1) as TextView
        val star: TextView = row.getChildAt(2) as TextView
    }

    private fun createChannelHolder(): ChannelHolder {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(10), dp(5), dp(12), dp(5))
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) }
        }
        row.addView(createLogoBox(44, 19f).frame)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(13) }
        }
        texts.addView(label("", 17f, textMain, bold = true, maxLines = 1))
        texts.addView(label("", 13f, textDim, maxLines = 1))
        row.addView(texts)
        row.addView(label("", 20f, starDim).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT)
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
        holder.subtitle.text = subtitle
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
        holder.row.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                focusedChannel = channel
                focusedStar = holder.star
            }
        }
    }

    private inner class GroupHolder(val row: LinearLayout) :
        RecyclerView.ViewHolder(row) {
        private val texts: LinearLayout = row.getChildAt(1) as LinearLayout
        val name: TextView = texts.getChildAt(0) as TextView
        val count: TextView = row.getChildAt(2) as TextView
    }

    private fun createGroupHolder(): GroupHolder {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(10), dp(7), dp(12), dp(7))
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) }
        }
        val iconBox = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.logo_bg)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        }
        iconBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_group)
            setColorFilter(silver)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        row.addView(iconBox)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(13) }
        }
        texts.addView(label("", 17f, textMain, bold = true, maxLines = 1))
        row.addView(texts)
        row.addView(label("", 14f, textDim))
        return GroupHolder(row)
    }

    private fun bindGroup(
        holder: GroupHolder,
        group: String,
        count: Int,
        onClick: () -> Unit
    ) {
        holder.name.text = group
        holder.count.text = if (count == 1) "1 element  ›" else "$count elemente  ›"
        holder.row.setOnClickListener { onClick() }
        holder.row.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                focusedChannel = null
                focusedStar = null
            }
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
                setPadding(dp(12), dp(12), dp(12), dp(10))
                isFocusable = true
                isFocusableInTouchMode = false
                layoutParams = RecyclerView.LayoutParams(
                    dp(152), ViewGroup.LayoutParams.MATCH_PARENT
                ).apply { marginEnd = dp(12) }
            }
            cardLayout.addView(createLogoBox(70, 28f).frame.apply {
                (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            })
            cardLayout.addView(label("", 15f, textMain, bold = true, maxLines = 2).apply {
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
            holder.subtitle.text = subtitle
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
                val scale = if (hasFocus) 1.04f else 1f
                view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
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
                    holder as ChannelHolder, item.channel, item.channel.group
                ) {
                    onPlay(channelResults, item.index)
                }
            }
        }
    }

    companion object {
        private val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}
