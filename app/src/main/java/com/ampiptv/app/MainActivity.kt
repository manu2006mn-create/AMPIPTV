package com.ampiptv.app

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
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
 * AMPIPTV — aplicație nouă, o singură activitate, interfață de televizor:
 * activare cu e-mail și aprobare din panoul administratorului (ca înainte),
 * apoi ecran de asociere cu cod TV + QR, meniu mare (TV în direct / Filme /
 * Seriale / Favorite / Căutare / Setări), categorii, canale, player fullscreen.
 * Navigare completă din telecomandă (D-pad), focus vizibil.
 */
class MainActivity : AppCompatActivity() {

    private enum class Screen { ACTIVATION, WAITING, PAIRING, HOME, SEARCH, SETTINGS, PLAYER }

    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var screen: Screen = Screen.PAIRING
    private var channels: List<Channel> = emptyList()
    private var favorites: MutableSet<String> = mutableSetOf()
    private var section: Section = Section.LIVE
    private var category: String? = null

    private var pairingGeneration = 0
    private var player: ExoPlayer? = null
    private var playerList: List<Channel> = emptyList()
    private var playerIndex: Int = 0
    private var playerTitle: TextView? = null

    // ---------- culori / dimensiuni ----------
    private val bg = Color.parseColor("#0B1220")
    private val panel = Color.parseColor("#111B30")
    private val accent = Color.parseColor("#2E7CF6")
    private val textMain = Color.WHITE
    private val textDim = Color.parseColor("#B9C6DE")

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
                showHome(Section.LIVE)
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
    private fun label(text: String, sizeSp: Float, color: Int = textMain, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sp(sizeSp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun bigButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = sp(17f)
            setTextColor(textMain)
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(16), dp(9), dp(16), dp(9))
            minHeight = 0
            minimumHeight = 0
            setBackgroundResource(R.drawable.focusable_bg)
            isFocusable = true
            isFocusableInTouchMode = false
            setOnClickListener { onClick() }
        }

    private fun rootLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(bg)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- activare cu e-mail + aprobare din panou ----------
    private fun showActivation() {
        screen = Screen.ACTIVATION
        pairingGeneration++

        val root = rootLayout()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(64), dp(48), dp(64), dp(48))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        content.addView(label("AMPIPTV", 44f, textMain, bold = true))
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
            setBackgroundResource(R.drawable.focusable_bg)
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
        content.addView(label("AMPIPTV", 44f, textMain, bold = true))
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
        val spinner = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                topMargin = dp(28)
                gravity = Gravity.CENTER_HORIZONTAL
            }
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
                showHome(Section.LIVE)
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
                        showHome(Section.LIVE)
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
                            if (screen == Screen.HOME) showHome(section)
                        }
                    }
                }
            }
        }
    }

    // ---------- ecran asociere (opțiune secundară, din Setări) ----------
    private fun showPairing() {
        screen = Screen.PAIRING
        val generation = ++pairingGeneration

        val root = rootLayout()

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(48), dp(36), dp(48), dp(36))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        left.addView(label("AMPIPTV", 40f, textMain, bold = true))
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
        val spinner = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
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
                showHome(section)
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
                showHome(Section.LIVE)
            }
        } catch (_: Exception) {
            main.post {
                toast("Nu am putut descărca lista. Verifică linkul și internetul.")
            }
        }
    }

    // ---------- ecran principal ----------
    private fun sidebar(active: String): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panel)
            setPadding(dp(14), dp(20), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(dp(230), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        bar.addView(label("AMPIPTV", 24f, textMain, bold = true).apply {
            setPadding(dp(6), 0, 0, dp(16))
        })
        val items = listOf(
            "live" to "TV în direct",
            "movies" to "Filme",
            "series" to "Seriale",
            "favorites" to "Favorite",
            "search" to "Căutare",
            "settings" to "Setări"
        )
        for ((key, title) in items) {
            val btn = bigButton(if (key == active) "▶  $title" else title) {
                when (key) {
                    "live" -> showHome(Section.LIVE)
                    "movies" -> showHome(Section.MOVIES)
                    "series" -> showHome(Section.SERIES)
                    "favorites" -> showFavorites()
                    "search" -> showSearch()
                    "settings" -> showSettings()
                }
            }
            bar.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
            if (key == active) btn.post { btn.requestFocus() }
        }
        return bar
    }

    private fun sectionTitle(s: Section): String = when (s) {
        Section.LIVE -> "TV în direct"
        Section.MOVIES -> "Filme"
        Section.SERIES -> "Seriale"
    }

    private fun showHome(target: Section) {
        screen = Screen.HOME
        section = target
        val inSection = channels.filter { it.section == target }
        val categories = inSection.map { it.group }.distinct()
        if (category == null || category !in categories) {
            category = categories.firstOrNull()
        }

        val root = rootLayout()
        root.addView(sidebar(when (target) {
            Section.LIVE -> "live"; Section.MOVIES -> "movies"; Section.SERIES -> "series"
        }))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label(sectionTitle(target), 26f, textMain, bold = true))
        content.addView(label(
            if (inSection.isEmpty()) "Nimic aici în lista ta, deocamdată."
            else "${inSection.size} titluri · ${categories.size} categorii",
            14f, textDim
        ).apply { setPadding(0, dp(2), 0, dp(10)) })

        val panes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val channelList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        fun showCategory(cat: String?) {
            category = cat
            val visible = if (cat == null) inSection else inSection.filter { it.group == cat }
            channelList.adapter = ChannelAdapter(visible) { list, index -> play(list, index) }
        }

        val categoryList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginEnd = dp(14) }
            adapter = CategoryAdapter(categories, category) { cat -> showCategory(cat) }
        }
        panes.addView(categoryList)
        panes.addView(channelList)
        content.addView(panes)
        root.addView(content)
        setContentView(root)
        showCategory(category)
    }

    private fun showFavorites() {
        screen = Screen.HOME
        val favs = channels.filter { it.favoriteKey in favorites }
        val root = rootLayout()
        root.addView(sidebar("favorites"))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label("Favorite", 26f, textMain, bold = true))
        content.addView(label(
            if (favs.isEmpty()) "Nu ai favorite încă. În player, apasă tasta galbenă sau F."
            else "${favs.size} favorite",
            14f, textDim
        ).apply { setPadding(0, dp(2), 0, dp(10)) })
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            adapter = ChannelAdapter(favs) { l, i -> play(l, i) }
        }
        content.addView(list)
        root.addView(content)
        setContentView(root)
    }

    private fun showSearch() {
        screen = Screen.SEARCH
        val root = rootLayout()
        root.addView(sidebar("search"))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label("Căutare", 26f, textMain, bold = true))
        val input = EditText(this).apply {
            hint = "Scrie numele canalului sau filmului…"
            textSize = sp(18f)
            setTextColor(textMain)
            setHintTextColor(textDim)
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10); bottomMargin = dp(10) }
        }
        content.addView(input)
        val results = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        content.addView(results)
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                val found = if (q.length < 2) emptyList()
                else channels.filter { it.name.lowercase().contains(q) }.take(300)
                results.adapter = ChannelAdapter(found) { l, i -> play(l, i) }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        root.addView(content)
        setContentView(root)
        input.requestFocus()
    }

    private fun showSettings() {
        screen = Screen.SETTINGS
        val root = rootLayout()
        root.addView(sidebar("settings"))
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(36), dp(20))
        }
        content.addView(label("Setări", 26f, textMain, bold = true))
        content.addView(label(
            "${channels.size} canale încărcate · AMPIPTV 1.0.0\n" +
                "Cont: ${store.ownerEmail() ?: "—"}\nDevice ID: ${store.deviceId()}",
            16f, textDim
        ).apply { setPadding(0, dp(4), 0, dp(22)) })

        fun settingButton(text: String, action: () -> Unit) {
            val btn = bigButton(text, action)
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
        settingButton("Schimbă lista (link M3U manual)") { showManualDialog() }
        settingButton("Cod TV (adaugă lista de pe telefon)") { showPairing() }
        settingButton("Șterge lista locală") {
            AlertDialog.Builder(this)
                .setTitle("Ștergi lista locală?")
                .setMessage("Canalele se șterg de pe acest dispozitiv și se descarcă din nou de pe server.")
                .setPositiveButton("Șterge") { _, _ ->
                    store.clearPlaylist()
                    channels = emptyList()
                    category = null
                    val email = store.ownerEmail()
                    if (email.isNullOrBlank()) showActivation()
                    else showWaiting(email, registerFirst = false)
                }
                .setNegativeButton("Renunță", null)
                .show()
        }
        content.addView(label(
            "În player: Sus/Jos schimbă canalul, OK arată comenzile, " +
                "Back te întoarce la listă, tasta galbenă sau F pune la favorite.",
            15f, textDim
        ).apply { setPadding(0, dp(18), 0, 0) })

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
    }

    // ---------- player ----------
    private fun play(list: List<Channel>, index: Int) {
        if (list.isEmpty()) return
        screen = Screen.PLAYER
        playerList = list
        playerIndex = index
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
        val title = label("", 24f, textMain, bold = true).apply {
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            setPadding(dp(24), dp(14), dp(24), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        }
        playerTitle = title
        frame.addView(title)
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
        val star = if (channel.favoriteKey in favorites) "  ★" else ""
        playerTitle?.text = "${playerIndex + 1}. ${channel.name}$star"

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

    private fun releasePlayer() {
        player?.release()
        player = null
        playerTitle = null
    }

    private fun exitPlayer() {
        releasePlayer()
        showHome(section)
    }

    private fun toggleFavoriteCurrent() {
        val channel = playerList.getOrNull(playerIndex) ?: return
        val nowFavorite = channel.favoriteKey !in favorites
        store.setFavorite(channel.favoriteKey, nowFavorite)
        favorites = store.favorites()
        toast(if (nowFavorite) "Adăugat la favorite: ${channel.name}"
              else "Scos de la favorite: ${channel.name}")
        val star = if (nowFavorite) "  ★" else ""
        playerTitle?.text = "${playerIndex + 1}. ${channel.name}$star"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (screen == Screen.PLAYER && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> { exitPlayer(); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    startChannel(playerIndex - 1); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    startChannel(playerIndex + 1); return true
                }
                KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_F,
                KeyEvent.KEYCODE_BOOKMARK -> { toggleFavoriteCurrent(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            Screen.PLAYER -> exitPlayer()
            Screen.SEARCH, Screen.SETTINGS -> showHome(section)
            Screen.ACTIVATION, Screen.WAITING -> super.onBackPressed()
            Screen.PAIRING -> if (channels.isNotEmpty()) {
                pairingGeneration++
                showSettings()
            } else super.onBackPressed()
            Screen.HOME -> if (section != Section.LIVE) showHome(Section.LIVE)
                           else super.onBackPressed()
        }
    }

    // ---------- adaptoare liste ----------
    private inner class CategoryAdapter(
        private val items: List<String>,
        private val selected: String?,
        private val onPick: (String) -> Unit
    ) : RecyclerView.Adapter<CategoryAdapter.Holder>() {

        inner class Holder(val button: Button) : RecyclerView.ViewHolder(button)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val btn = bigButton("") {}
            btn.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) }
            return Holder(btn)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.button.text = if (item == selected) "▶  $item" else item
            holder.button.setOnClickListener { onPick(item) }
            holder.button.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) onPick(item)
            }
        }
    }

    private inner class ChannelAdapter(
        private val items: List<Channel>,
        private val onPlay: (List<Channel>, Int) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

        inner class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
            val logo: ImageView = row.getChildAt(0) as ImageView
            val texts: LinearLayout = row.getChildAt(1) as LinearLayout
            val name: TextView = texts.getChildAt(0) as TextView
            val group: TextView = texts.getChildAt(1) as TextView
            val star: TextView = row.getChildAt(2) as TextView
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.row_bg)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                isFocusable = true
                isFocusableInTouchMode = false
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5) }
            }
            val logo = ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(60), dp(38))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(logo)
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(14) }
            }
            texts.addView(label("", 17f, textMain, bold = true))
            texts.addView(label("", 13f, textDim))
            row.addView(texts)
            row.addView(label("", 18f, accent))
            return Holder(row)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val channel = items[position]
            holder.name.text = channel.name
            holder.group.text = channel.group
            holder.star.text = if (channel.favoriteKey in favorites) "★" else ""
            holder.row.setOnClickListener { onPlay(items, position) }
            holder.logo.setImageBitmap(null)
            holder.logo.tag = channel.logo
            val logoUrl = channel.logo
            if (!logoUrl.isNullOrBlank()) {
                LogoCache.load(logoUrl) { bmp ->
                    main.post {
                        if (holder.logo.tag == logoUrl) holder.logo.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    companion object {
        private val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}
