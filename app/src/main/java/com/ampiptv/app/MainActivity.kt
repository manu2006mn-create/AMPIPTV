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
 * ecran de asociere cu cod TV + QR, meniu mare (TV în direct / Filme /
 * Seriale / Favorite / Căutare / Setări), categorii, canale, player fullscreen.
 * Navigare completă din telecomandă (D-pad), focus vizibil.
 */
class MainActivity : AppCompatActivity() {

    private enum class Screen { PAIRING, HOME, SEARCH, SETTINGS, PLAYER }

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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        favorites = store.favorites()
        val saved = store.readPlaylist()
        if (saved != null) {
            channels = M3uParser.parse(saved)
        }
        if (channels.isNotEmpty()) showHome(Section.LIVE) else showPairing()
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
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun bigButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 18f
            setTextColor(textMain)
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(20), dp(14), dp(20), dp(14))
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

    // ---------- ecran asociere ----------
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
            textSize = 17f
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
            setPadding(dp(18), dp(28), dp(18), dp(18))
            layoutParams = LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        bar.addView(label("AMPIPTV", 28f, textMain, bold = true).apply {
            setPadding(dp(8), 0, 0, dp(24))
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
            ).apply { bottomMargin = dp(10) })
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
            setPadding(dp(28), dp(28), dp(28), dp(20))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label(sectionTitle(target), 30f, textMain, bold = true))
        content.addView(label(
            if (inSection.isEmpty()) "Nimic aici în lista ta, deocamdată."
            else "${inSection.size} titluri · ${categories.size} categorii",
            16f, textDim
        ).apply { setPadding(0, dp(4), 0, dp(16)) })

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
            layoutParams = LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginEnd = dp(20) }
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
            setPadding(dp(28), dp(28), dp(28), dp(20))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label("Favorite", 30f, textMain, bold = true))
        content.addView(label(
            if (favs.isEmpty()) "Nu ai favorite încă. În player, apasă tasta galbenă sau F."
            else "${favs.size} favorite",
            16f, textDim
        ).apply { setPadding(0, dp(4), 0, dp(16)) })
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
            setPadding(dp(28), dp(28), dp(28), dp(20))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        content.addView(label("Căutare", 30f, textMain, bold = true))
        val input = EditText(this).apply {
            hint = "Scrie numele canalului sau filmului…"
            textSize = 19f
            setTextColor(textMain)
            setHintTextColor(textDim)
            setBackgroundResource(R.drawable.row_bg)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16); bottomMargin = dp(16) }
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
            setPadding(dp(28), dp(28), dp(48), dp(28))
        }
        content.addView(label("Setări", 30f, textMain, bold = true))
        content.addView(label(
            "${channels.size} canale încărcate · AMPIPTV 1.0.0",
            16f, textDim
        ).apply { setPadding(0, dp(4), 0, dp(22)) })

        fun settingButton(text: String, action: () -> Unit) {
            val btn = bigButton(text, action)
            content.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
        }

        settingButton("Reîmprospătează lista") {
            val url = store.playlistUrl()
            if (url == null) {
                toast("Nu am adresa listei salvată. Adaug-o din nou, manual sau prin cod.")
            } else {
                toast("Reîmprospătez lista…")
                io.execute { loadPlaylistFromUrl(url, pairingGeneration) }
            }
        }
        settingButton("Schimbă lista (link M3U manual)") { showManualDialog() }
        settingButton("Cod TV nou (adaugă lista de pe telefon)") { showPairing() }
        settingButton("Șterge lista") {
            AlertDialog.Builder(this)
                .setTitle("Ștergi lista?")
                .setMessage("Canalele și adresa listei se șterg de pe acest dispozitiv.")
                .setPositiveButton("Șterge") { _, _ ->
                    store.clearPlaylist()
                    channels = emptyList()
                    category = null
                    showPairing()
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
            Screen.PAIRING -> if (channels.isNotEmpty()) {
                pairingGeneration++
                showHome(section)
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
            ).apply { bottomMargin = dp(8) }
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
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isFocusable = true
                isFocusableInTouchMode = false
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val logo = ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(48))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(logo)
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(18) }
            }
            texts.addView(label("", 20f, textMain, bold = true))
            texts.addView(label("", 15f, textDim))
            row.addView(texts)
            row.addView(label("", 22f, accent))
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
}
