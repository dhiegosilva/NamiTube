package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.player.NowPlaying
import io.github.dhiegosilva.namitube.tr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.util.Log
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil3.load
import io.github.dhiegosilva.namitube.download.DownloadService
import io.github.dhiegosilva.namitube.download.DownloadStore
import io.github.dhiegosilva.namitube.download.SmartDownloads
import io.github.dhiegosilva.namitube.music.MusicClient
import io.github.dhiegosilva.namitube.music.MusicService
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.HomeSection
import io.github.dhiegosilva.namitube.Prefs
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import io.github.dhiegosilva.namitube.AppMode
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.Resolver
import io.github.dhiegosilva.namitube.yt.TabPage
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

/** Play all / Shuffle stop loading here (a very large channel would take minutes). */
internal const val WHOLE_LIST_MAX = 5000

/**
 * Home / Subscriptions / You at the bottom, like the YouTube app. Every tab keeps its own stack of screens (channel, playlist,
 * settings …); the search field opens in the top bar and its results are a screen on the current tab, so Back closes them.
 */
@UnstableApi
class MainActivity : AppCompatActivity(), FeedHost {
    internal val app get() = application as App
    internal lateinit var content: FrameLayout
    private lateinit var barNormal: LinearLayout
    private lateinit var barBack: ImageView
    private lateinit var barLogo: ImageView
    private var themeLogo = false   // the theme has a logo (a still or, while music plays, a moving one)
    private lateinit var barTitle: TextView
    private lateinit var barGear: ImageView
    private lateinit var barSearch: LinearLayout
    internal lateinit var field: EditText
    private lateinit var fieldClear: ImageView
    private lateinit var navBar: View
    private val nav = ArrayList<Triple<ImageView, TextView, IntArray>>()
    internal var tab = 0
    internal val stacks = List(4) { ArrayList<Screen>() }   // Home, Subscriptions, You, Downloads (Video mode only)
    internal val top get() = stacks[tab].last()
    internal val music by lazy { MusicClient(this) }
    private val appMode get() = app.prefs.appMode
    internal val mode get() = appMode == AppMode.MUSIC    // music mode
    internal val local get() = appMode == AppMode.LOCAL   // Local Media: files from folders the user added
    private lateinit var toggle: LinearLayout
    private val segs = ArrayList<Pair<TextView, AppMode>>()
    /** Phone width (or a narrow window): the mode switch shows icons only and the "NamiTube" title is hidden. */
    private val narrow get() = resources.configuration.screenWidthDp < 600
    internal val pickPicture = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Themes.setPicture(this@MainActivity, uri) } }
            r.onSuccess { reopenSettings = "look"; recreate() }.onFailure { Toast.makeText(this@MainActivity, tr("Could not use that picture: {0}", it.message), Toast.LENGTH_LONG).show() }
        }
    }
    internal val importTheme = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Themes.importZip(this@MainActivity, uri) } }
            r.onSuccess { id -> useTheme(id) }.onFailure { Toast.makeText(this@MainActivity, tr("Could not import the theme: {0}", it.message), Toast.LENGTH_LONG).show() }
        }
    }
    /** The QR code of a theme repository: a picture from the gallery or a fresh photo; the address then fills the "Add a repository" box. */
    internal val qrFromFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri -> if (uri != null) readQr(uri) }
    internal var qrPhoto: Uri? = null
    internal val qrFromCamera = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok -> val u = qrPhoto; if (ok && u != null) readQr(u) }
    internal val pickFolder = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching { app.local.add(uri) }.onSuccess { f -> Toast.makeText(this, tr("Added “{0}”", f.name), Toast.LENGTH_SHORT).show(); top.reload() }
            .onFailure { Toast.makeText(this, tr("Could not add that folder: {0}", it.message), Toast.LENGTH_LONG).show() }
    }
    /** The floating mini player (a pane of glass). */
    internal lateinit var mini: View
    private lateinit var miniProgress: ProgressLine
    /** Everything behind the glass; the pages live in [content] inside it. */
    private lateinit var glass: GlassSource
    /** What lies over the bottom of the pages: the mini player and the tabs. */
    private lateinit var dock: LinearLayout
    internal lateinit var miniArt: ImageView
    internal lateinit var miniTitle: TextView
    internal lateinit var miniSub: TextView
    private lateinit var miniPlay: ImageView
    internal lateinit var barRemote: ImageView
    /** The mini player shows (and controls) the car rather than this phone. */
    private var miniCar = false
    private var miniHooked = false
    private val miniListener = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = updateMini() }
    private var typing = false          // true while the code itself sets the search text
    private var suggestJob: Job? = null

    // ================================================================ screens

    /** One page: a list of rows, a loader that fills it, and optional paging. */
    inner class Screen(val title: String, val search: Boolean = false, private val loader: suspend Screen.(force: Boolean) -> Unit) {
        val adapter = FeedAdapter(this@MainActivity)
        val list: RecyclerView = grid(adapter)
        /** What the tab shows: the list, in a pull-to-refresh layout (the swipe only works on screens that set [refreshable]). */
        val view = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this@MainActivity).apply {
            addView(list, ViewGroup.LayoutParams(-1, -1)); isEnabled = false
            setColorSchemeColors(col(R.color.accent)); setProgressBackgroundColorSchemeColor(col(R.color.card))
            setOnRefreshListener { reload(true) }
        }
        var refreshable = false; set(v) { field = v; view.isEnabled = v }
        /** The rows each part of a page last showed: a refresh keeps them until the new ones arrive, so the page doesn't collapse. */
        internal var kept: Array<List<Row>?>? = null
        fun keptSlots(n: Int, force: Boolean): Array<List<Row>?> = (kept?.takeIf { force && it.size == n }?.copyOf() ?: arrayOfNulls(n)).also { kept = it }
        var job: Job? = null
        var loaded = false
        var more: (suspend () -> Unit)? = null   // loads the next page, set by loaders that page
        private var loadingMore = false
        var onResume: (() -> Unit)? = null      // cheap refresh of local data (history, resume bars) when coming back
        var query = ""                          // search: the submitted text
        var results: List<Row>? = null          // search: results to return to after editing the text
        var suggesting = false
        var channel: Channel? = null            // a channel page: the search box then searches inside this channel
        var scope: Channel? = null              // search: only inside this channel
        var watchDownloads = false              // rebuilt while downloads progress
        var table: VideoTable? = null           // a page that is a table instead of the list (channel search, video downloads)
        var radioTaps = false                   // music: a tapped song starts its radio instead of playing the shown list
        var single = false                      // video: a tapped video plays alone (autoplay picks what follows), not the shown list
        var source: Prefs.RecentList? = null    // music: what this list is, remembered under "Recently played" when played
        var playlist: Pair<String, String>? = null   // an account playlist shown (id, title): its rows can be taken out of it

        init {
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                    val m = more ?: return
                    if (dy <= 0 || loadingMore || suggesting) return
                    if ((r.layoutManager as GridLayoutManager).findLastVisibleItemPosition() < adapter.itemCount - 6) return
                    loadingMore = true
                    lifecycleScope.launch { try { m() } catch (e: CancellationException) { throw e } catch (_: Exception) { } finally { loadingMore = false } }
                }
            })
        }

        fun show(vararg r: Row) = adapter.set(r.toList())
        fun show(l: List<Row>) = adapter.set(l)

        fun reload(force: Boolean = false) {
            job?.cancel(); more = null; loaded = true
            if (force) app.resolver.dropLists()
            job = lifecycleScope.launch {
                try { loader(force) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { show(Row.Message(tr("Could not load: {0}", e.message?.take(160)), tr("Retry")) { reload(true) }) }
                finally { view.isRefreshing = false }
            }
        }
    }

    /** Video cards about 300 dp wide: 1 column on a phone, 2 on a phone in landscape, 4 on the car unit; follows window resizes. */
    private fun span() = (resources.configuration.screenWidthDp / 300).coerceIn(1, 6)

    private fun grid(ad: FeedAdapter): RecyclerView {
        return RecyclerView(this).apply {
            val lm = GridLayoutManager(this@MainActivity, span())
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(p: Int) = if (ad.fullWidth(p)) lm.spanCount else 1 }
            layoutManager = lm
            adapter = ad; itemAnimator = null; clipToPadding = false; setPadding(dp(8), 0, dp(8), dp(16)); setItemViewCacheSize(4)
            if (!Themes.cur.bevel) addItemDecoration(CardGroups(context, ad))
        }
    }

    // ================================================================ layout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        // the pages fill the window and scroll under the panes of glass: the top bar, the mini player and the tabs
        val root = FrameLayout(this).apply { setBackgroundColor(screenBg()) }
        glass = GlassSource(this)
        content = FrameLayout(this); glass.addView(content, FrameLayout.LayoutParams(-1, -1))
        root.addView(glass, FrameLayout.LayoutParams(-1, -1))
        root.addView(topBar(), FrameLayout.LayoutParams(-1, dp(TOP_BAR), Gravity.TOP))
        dock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dock.addView(miniPlayer(), LinearLayout.LayoutParams(-1, dp(64)).apply { setMargins(dp(8), 0, dp(8), dp(8)) })
        navBar = GlassPanel(this, glass, 0f, { col(R.color.bg) }, lineTop = true).apply { addView(bottomNav(), FrameLayout.LayoutParams(-1, dp(62))) }
        dock.addView(navBar, LinearLayout.LayoutParams(-1, -2))
        root.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        dock.addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) v.post(::insets) }
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (!back()) finish() } })
        if (b == null) intent?.data?.let { u -> Regex("(?:v=|youtu\\.be/)([\\w-]{6,20})").find(u.toString())?.groupValues?.get(1)?.let { PlayerActivity.start(this, VideoItem(it, "", "")) } }
        selectTab(0)
        reopenSettings?.let { page -> reopenSettings = null; selectTab(2); push(settingsScreen()); push(settingsPage(page)) }

        // keep the open downloads page live, and start smart downloads / playlist sync (at most every 12 h)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.remote.state.collect { if (app.remote.sending) updateMini() } } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.remote.reachable.collect { if (app.remote.sending) updateMini() } } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.downloads.changes.collect { stacks.getOrNull(tab)?.lastOrNull()?.let { s -> if (s.loaded && s.watchDownloads) s.reload() }; delay(1000) } } }
        app.scope.launch { SmartDownloads.refresh(app) }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onStart() { super.onStart(); if (mode || MusicService.running) hookMini(); app.remote.open(); NowPlaying.listen(logoListener); updateMini() }
    override fun onStop() { NowPlaying.unlisten(logoListener); music.controller?.removeListener(miniListener); miniHooked = false; music.release(); app.remote.close(); super.onStop() }

    internal fun hookMini() = music.connect { c -> if (!miniHooked) { c.addListener(miniListener); miniHooked = true }; updateMini() }

    private fun miniPlayer(): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(9), 0, dp(6), 0)
            isClickable = true; isFocusable = true; background = selectable()
            setOnClickListener { if (miniCar) RemoteActivity.open(this@MainActivity) else startActivity(Intent(this@MainActivity, NowPlayingActivity::class.java)) }
        }
        miniArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.bg), dp(12)); clipToOutline = true }
        row.addView(miniArt, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) })
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        miniTitle = text(14.5f, bold = true); miniSub = text(12.5f, col(R.color.muted)); words.addView(miniTitle); words.addView(miniSub)
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        miniPlay = icon(R.drawable.ic_play, tr("Play or pause")) { if (miniCar) carCommand("toggle") else music.controller?.let { androidx.media3.common.util.Util.handlePlayPauseButtonAction(it) } }
        // the one button that matters: a disc of the accent colour (Windows 95 keeps its flat one)
        if (!Themes.cur.bevel) miniPlay.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40808080),
            android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.accent)) }, null)
        row.addView(miniPlay, LinearLayout.LayoutParams(dp(44), dp(44)))
        row.addView(icon(R.drawable.ic_next, tr("Next")) { if (miniCar) carCommand("next") else music.controller?.seekToNext() }, LinearLayout.LayoutParams(dp(48), dp(52)))
        miniProgress = ProgressLine(this)
        val pane = GlassPanel(this, glass, if (Themes.cur.bevel) 0f else dp(20) * Themes.cur.corner, { col(R.color.card) })
        pane.addView(row, FrameLayout.LayoutParams(-1, -1))
        pane.addView(miniProgress, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(3)) })
        pane.visibility = View.GONE
        mini = pane
        return pane
    }

    /** Moves the line under the mini player along, once a second while it shows. */
    private val miniTick = object : Runnable {
        override fun run() {
            val c = music.controller
            miniProgress.fraction = if (miniCar || c == null || c.duration <= 0) 0f else (c.currentPosition.toFloat() / c.duration).coerceIn(0f, 1f)
            if (mini.visibility == View.VISIBLE) miniProgress.postDelayed(this, 1000)
        }
    }

    /** The play (NowPlaying.epoch) whose moving logo the top bar shows, or -1 for the still logo. */
    private var logoEpoch = -1
    private val logoListener: () -> Unit = { syncLogo() }

    /** While anything plays, music or video, a theme may show its moving logo (logo_playing) in the top bar in place of the still one. */
    private fun syncLogo() {
        if (!::barLogo.isInitialized) return
        val want = if (NowPlaying.active) NowPlaying.epoch else -1
        if (want == logoEpoch) return
        val still = Themes.logo(this) ?: return
        if (want >= 0) {
            val d = Themes.logoPlaying(this, want) ?: return
            logoEpoch = want; barLogo.setImageDrawable(d); if (android.os.Build.VERSION.SDK_INT >= 28 && d is android.graphics.drawable.AnimatedImageDrawable) d.start()
        } else { logoEpoch = -1; barLogo.setImageBitmap(still) }
    }

    internal fun updateMini() {
        syncLogo()
        miniCar = app.remote.sending && (app.remote.reachable.value || music.controller?.currentMediaItem == null)
        if (miniCar) return carMini()
        barRemote.setImageDrawable(tinted(R.drawable.ic_remote, barIconInk))
        val c = music.controller; val m = c?.currentMediaItem
        // outside Music mode, a song that a video put aside is not shown
        if (c == null || m == null || (!mode && c.playbackState == Player.STATE_IDLE && !c.playWhenReady)) { mini.visibility = View.GONE; return }
        mini.visibility = View.VISIBLE
        miniTitle.text = m.mediaMetadata.title; miniSub.text = m.mediaMetadata.artist
        if (miniArt.tag != m.mediaId) { miniArt.tag = m.mediaId; miniArt.load(m.mediaMetadata.artworkUri) }
        miniPlaying(c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING))
        miniProgress.removeCallbacks(miniTick); miniTick.run()
    }

    internal fun miniPlaying(playing: Boolean) {
        miniPlay.setImageDrawable(tinted(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (Themes.cur.bevel) iconCol() else Themes.selectedInk(this)))
    }

    private fun setMode(m: AppMode) {
        if (m == appMode) return
        app.prefs.appMode = m
        field.hint = hint()
        if (m != AppMode.VIDEO) hookMini()
        resetTabs(home = true)   // a new mode always starts on its first tab, so it is clear where you are
    }

    internal fun hint() = when (appMode) { AppMode.MUSIC -> tr("Search YouTube Music"); AppMode.LOCAL -> tr("Search your folders"); else -> tr("Search YouTube") }

    /** Window resized, rotated or folded: new column count everywhere, compact or full top bar. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val n = span()
        stacks.flatten().forEach { sc -> (sc.list.layoutManager as? GridLayoutManager)?.let { if (it.spanCount != n) it.spanCount = n } }
        if (stacks.getOrNull(tab)?.isNotEmpty() == true) attach()
    }

    internal fun online(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** Icons and text on the top bar: the theme's bar may be light or dark. */
    private val barInk get() = Themes.cur.barInk ?: col(R.color.text)
    /** Icons on the top bar; in Windows 95 they are small grey title-bar buttons with black symbols. */
    private val barIconInk get() = if (Themes.cur.bevel) android.graphics.Color.BLACK else barInk
    private fun barIcon(res: Int, desc: String, click: () -> Unit) = icon(res, desc, barIconInk, click).apply {
        Themes.button(this@MainActivity)?.let { background = android.graphics.drawable.InsetDrawable(it, dp(8)) }
    }

    internal fun icon(res: Int, desc: String, tint: Int = col(R.color.text), click: () -> Unit) = ImageView(this).apply {
        setImageDrawable(tinted(res, tint)); contentDescription = desc; scaleType = ImageView.ScaleType.CENTER
        background = selectable(); isClickable = true; isFocusable = true; setOnClickListener { click() }
    }

    private fun topBar(): View {
        // the theme's bar colours over the glass, a little see-through; without them the glass alone
        val bar = GlassPanel(this, glass, 0f, { col(R.color.bg) }, lineBottom = Themes.cur.bar.isEmpty())
        Themes.bar()?.let { b -> bar.addView(View(this).apply { background = b.apply { if (Glass.on) alpha = 0xd8 } }, FrameLayout.LayoutParams(-1, -1)) }
        barNormal = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        barBack = barIcon(R.drawable.ic_back, tr("Back")) { back() }
        // a theme's logo (its own lettering of the name) takes the place of the icon and the title
        val logo = Themes.logo(this)
        themeLogo = logo != null
        barLogo = ImageView(this).apply { if (logo != null) { setImageBitmap(logo); scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true } else setImageResource(R.drawable.ic_logo) }
        logoEpoch = -1   // a new bar starts with the still logo; syncLogo() swaps it when something plays
        barTitle = text(20f, barInk, bold = true)
        barGear = barIcon(R.drawable.ic_settings, tr("Settings")) { push(settingsScreen()) }
        barNormal.addView(barBack, LinearLayout.LayoutParams(dp(52), dp(52)))
        barNormal.addView(barLogo, if (logo != null) LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10); rightMargin = dp(8) }
            else LinearLayout.LayoutParams(dp(28), dp(28)).apply { leftMargin = dp(12); rightMargin = dp(8) })
        barNormal.addView(barTitle, LinearLayout.LayoutParams(0, -2, 1f))
        toggle = LinearLayout(this).apply { background = rounded(col(R.color.card), dp(14)); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        for ((m, res) in listOf(AppMode.VIDEO to R.drawable.ic_video, AppMode.MUSIC to R.drawable.ic_music, AppMode.LOCAL to R.drawable.ic_folder)) {
            val v = text(14f, bold = true).apply {
                gravity = Gravity.CENTER; compoundDrawablePadding = dp(6); isClickable = true; contentDescription = m.label
                setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(res), null, null, null); setOnClickListener { setMode(m) }
            }
            segs += v to m; toggle.addView(v, LinearLayout.LayoutParams(-2, -1))
        }
        barNormal.addView(toggle, LinearLayout.LayoutParams(-2, dp(38)).apply { rightMargin = dp(6) })
        barRemote = barIcon(R.drawable.ic_remote, tr("Remote")) { remoteMenu() }
        barNormal.addView(barRemote, LinearLayout.LayoutParams(dp(48), dp(52)))
        barNormal.addView(barIcon(R.drawable.ic_search, tr("Search")) { openSearch() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        barNormal.addView(barGear, LinearLayout.LayoutParams(dp(52), dp(52)))
        bar.addView(barNormal, FrameLayout.LayoutParams(-1, -1))

        barSearch = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(8), 0); visibility = View.GONE }
        field = EditText(this).apply {
            typeface = Themes.regular
            hint = hint(); setTextColor(col(R.color.text)); setHintTextColor(col(R.color.muted)); textSize = 17f; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = Themes.field(this@MainActivity, dp(14)); setPadding(dp(16), 0, dp(44), 0)
            setOnFocusChangeListener { _, f -> navBar.visibility = if (f) View.GONE else View.VISIBLE }   // more room for suggestions above the keyboard
            setOnEditorActionListener { _, a, ev -> if (a == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { submit(text.toString()); true } else false }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    fieldClear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                    if (!typing && stacks[tab].lastOrNull()?.search == true) suggest(s.toString())
                }
            })
        }
        fieldClear = icon(R.drawable.ic_close, tr("Clear")) { field.setText(""); field.requestFocus(); keyboard(true) }
        val fieldBox = FrameLayout(this)
        fieldBox.addView(field, FrameLayout.LayoutParams(-1, dp(40), Gravity.CENTER_VERTICAL))
        fieldBox.addView(fieldClear, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
        barSearch.addView(barIcon(R.drawable.ic_back, tr("Back")) { back() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        barSearch.addView(fieldBox, LinearLayout.LayoutParams(0, -1, 1f))
        bar.addView(barSearch, FrameLayout.LayoutParams(-1, -1))
        return bar
    }

    private fun bottomNav(): View {
        // Windows 95: the tabs are the taskbar, a raised grey strip with a pressed-in button for the open tab
        val row = LinearLayout(this).apply { if (Themes.cur.bevel) { background = BevelDrawable(col(R.color.card)); setPadding(dp(4), dp(5), dp(4), dp(4)) } }
        val items = tabDefs().mapIndexed { i, (name, on, off) ->
                val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = selectable(); isClickable = true; isFocusable = true; contentDescription = name; setOnClickListener { selectTab(i) } }
                val img = ImageView(this); val label = text(11.5f).apply { text = name; gravity = Gravity.CENTER }
                // the open tab's icon sits on a soft pad of the accent colour
                val pad = FrameLayout(this).apply { addView(img, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)) }
                item.addView(pad, LinearLayout.LayoutParams(dp(58), dp(30))); item.addView(label, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
                nav += Triple(img, label, intArrayOf(on, off))
                item
            }
        for (i in intArrayOf(0, 1, 3, 2)) row.addView(items[i], LinearLayout.LayoutParams(0, -1, 1f))
        return row
    }

    private fun tabDefs() = listOf(
        if (local) Triple(tr("Folders"), R.drawable.ic_folder, R.drawable.ic_folder) else Triple(tr("Home"), R.drawable.ic_home, R.drawable.ic_home_outline),
        when (appMode) { AppMode.MUSIC -> Triple(tr("Downloads"), R.drawable.ic_download, R.drawable.ic_download); AppMode.LOCAL -> Triple(tr("Recent"), R.drawable.ic_history, R.drawable.ic_history); else -> Triple(tr("Subscriptions"), R.drawable.ic_subs, R.drawable.ic_subs) },
        Triple(tr("You"), R.drawable.ic_you, R.drawable.ic_you),
        Triple(tr("Downloads"), R.drawable.ic_download, R.drawable.ic_download))

    // ================================================================ navigation

    internal fun selectTab(i: Int) {
        if (i == tab && stacks[i].isNotEmpty()) {           // tapping the open tab again: back to its first page, then to the top, then reload
            val s = stacks[i]
            when {
                s.size > 1 -> { while (s.size > 1) s.removeAt(s.lastIndex).job?.cancel(); attach() }
                s[0].list.canScrollVertically(-1) -> s[0].list.scrollToPosition(0)
                else -> s[0].reload(true)
            }
            return
        }
        tab = i
        if (stacks[i].isEmpty()) stacks[i] += when (i) {
            0 -> when (appMode) { AppMode.MUSIC -> musicHomeScreen(); AppMode.LOCAL -> localHomeScreen(); else -> homeScreen() }
            1 -> when (appMode) { AppMode.MUSIC -> downloadsScreen(); AppMode.LOCAL -> localRecentScreen(); else -> subsScreen() }
            2 -> youScreen()
            else -> videoDownloadsScreen()
        }
        attach()
    }

    internal fun push(s: Screen) { stacks[tab] += s; attach() }

    /** Back inside the app; false when there is nothing left to go back to. */
    internal fun back(): Boolean {
        val s = stacks[tab].last()
        if (s.search && s.suggesting && s.results != null) {   // editing the text of a finished search: return to its results
            s.suggesting = false; s.show(s.results!!); setField(s.query); keyboard(false); field.clearFocus(); return true
        }
        if (stacks[tab].size > 1) { stacks[tab].removeAt(stacks[tab].lastIndex).job?.cancel(); attach(); return true }
        if (tab != 0) { selectTab(0); return true }
        return false
    }

    private fun attach() {
        val s = top
        val page: View = s.table ?: s.view
        content.removeAllViews(); (page.parent as? ViewGroup)?.removeView(page); content.addView(page, FrameLayout.LayoutParams(-1, -1))
        if (!s.loaded) s.reload() else s.onResume?.invoke() ?: s.adapter.notifyDataSetChanged()
        val defs = tabDefs()
        nav.forEachIndexed { k, (img, label, _) ->
            val on = k == tab; val col = col(if (on) R.color.text else R.color.muted)
            img.setImageDrawable(tinted(if (on) defs[k].second else defs[k].third, if (themeHasIconColour()) iconCol().let { if (on) it else androidx.core.graphics.ColorUtils.setAlphaComponent(it, 150) } else col(if (on) R.color.accent else R.color.muted))); label.setTextColor(col); label.text = defs[k].first
            (img.parent as View).background = if (on && !Themes.cur.bevel) Menus.soft(this, dp(15)) else null
            label.typeface = if (on) Themes.bold else Themes.regular
            if (Themes.cur.bevel) (label.parent as View).background = android.graphics.drawable.InsetDrawable(BevelDrawable(col(R.color.card), sunken = on), dp(2))
            (label.parent as View).contentDescription = defs[k].first
            if (k == 3) (label.parent as View).visibility = if (appMode == AppMode.VIDEO) View.VISIBLE else View.GONE
        }
        for ((v, m) in segs) {
            val sel = m == appMode
            v.text = if (narrow) "" else m.label
            v.compoundDrawablePadding = if (narrow) 0 else dp(6)
            v.setPadding(dp(if (narrow) 11 else 12), 0, dp(if (narrow) 11 else 14), 0)
            v.background = if (sel) Themes.selected(this, dp(11)) else null
            val ink = if (sel) Themes.selectedInk(this) else col(R.color.muted)
            v.setTextColor(ink); v.compoundDrawablesRelative[0]?.setTint(ink)
        }
        if (s.search) {
            barNormal.visibility = View.GONE; barSearch.visibility = View.VISIBLE
            field.hint = s.scope?.let { tr("Search in {0}", it.title) } ?: hint()
            if (!s.suggesting) setField(s.query)
        } else {
            barSearch.visibility = View.GONE; barNormal.visibility = View.VISIBLE; keyboard(false)
            val root = stacks[tab].size == 1
            barBack.visibility = if (root) View.GONE else View.VISIBLE
            barLogo.visibility = if (root) View.VISIBLE else View.GONE
            barTitle.text = if (root) (if (narrow) "" else "NamiTube") else s.title
            barTitle.visibility = if (root && themeLogo) View.GONE else View.VISIBLE
            barGear.visibility = if (tab == 2 && root) View.VISIBLE else View.GONE
            toggle.visibility = if (root) View.VISIBLE else View.GONE
        }
        insets()
    }

    /** The page in front gets room for the glass over it: lists scroll under it, a table ends where it begins. */
    private fun insets() {
        val s = stacks.getOrNull(tab)?.lastOrNull() ?: return
        val above = dp(TOP_BAR)
        val below = dock.height
        val table = s.table
        if (table != null) {
            (table.layoutParams as? FrameLayout.LayoutParams)?.let { lp -> if (lp.topMargin != above || lp.bottomMargin != below) { lp.topMargin = above; lp.bottomMargin = below; table.layoutParams = lp } }
            return
        }
        val l = s.list
        if (l.paddingTop == above && l.paddingBottom == below + dp(12)) return
        val atTop = !l.canScrollVertically(-1)
        l.setPadding(dp(8), above, dp(8), below + dp(12))
        s.view.setProgressViewOffset(false, above - dp(40), above + dp(20))
        if (atTop) l.scrollToPosition(0)
    }

    /** Rebuild every tab, e.g. after signing in or out. */
    private fun resetAll() { app.repo.clear(); resetTabs() }

    private fun resetTabs(home: Boolean = false) { stacks.forEach { st -> st.forEach { it.job?.cancel() }; st.clear() }; val t = if (home) 0 else tab; tab = -1; selectTab(t) }

    override fun onResume() {
        super.onResume()
        // the player's channel link: the channel page on the open tab
        pendingChannel?.let { c -> pendingChannel = null; openChannel(c); return }
        stacks.getOrNull(tab)?.lastOrNull()?.let { s -> if (s.loaded) s.onResume?.invoke() ?: s.adapter.notifyDataSetChanged() }
    }

    // ================================================================ search in the top bar

    private fun openSearch() {
        top.channel?.takeIf { appMode == AppMode.VIDEO }?.let { c ->
            push(channelTableScreen(c)); setField("")   // the list first; the keyboard comes when the field is tapped
            return
        }
        val s = Screen(tr("Search"), search = true) { _ -> if (query.isEmpty()) suggestions(this, "") else results(this) }
        s.scope = top.channel       // opened on a channel page: search that channel only
        s.suggesting = true
        push(s)
        setField(""); field.requestFocus(); keyboard(true)
    }

    private fun setField(t: String) { typing = true; field.setText(t); field.setSelection(t.length); typing = false; fieldClear.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE }

    private fun suggest(text: String) {
        val s = top
        s.table?.let { s.query = text; it.search(text); return }
        if (!s.search || s.scope != null) return
        s.suggesting = true
        suggestJob?.cancel(); suggestJob = lifecycleScope.launch { if (text.isNotBlank()) delay(220); suggestions(s, text) }
    }

    private suspend fun suggestions(s: Screen, text: String) {
        s.scope?.let { s.show(Row.Message(tr("Search videos and playlists of {0}", it.title))); return }
        val q = text.trim()
        val recent = app.prefs.searches().filter { q.isEmpty() || it.contains(q, true) }.take(if (q.isEmpty()) 15 else 3)
        fun row(t: String, past: Boolean) = Row.Link(t, null, if (past) R.drawable.ic_history else R.drawable.ic_search, chevron = false,
            onLong = if (past) ({ app.prefs.removeSearch(t); lifecycleScope.launch { suggestions(s, field.text.toString()) } }) else null) { submit(t) }
        val rows: List<Row> = recent.map { row(it, true) }.ifEmpty { if (q.isEmpty()) listOf(Row.Message(tr("Search for videos. Recent searches appear here."))) else emptyList() }
        s.show(rows)
        if (q.isNotEmpty()) {
            val sug = runCatching { app.resolver.suggestions(q) }.getOrDefault(emptyList()).filter { x -> recent.none { it.equals(x, true) } }
            if (top === s && s.suggesting) s.show(rows + sug.map { row(it, false) })
        }
    }

    private fun submit(text: String) {
        val q = text.trim(); val s = top
        if (s.table != null) { keyboard(false); field.clearFocus(); return }
        if (q.isEmpty() || !s.search) return
        suggestJob?.cancel(); if (s.scope == null) app.prefs.addSearch(q)
        setField(q); keyboard(false); field.clearFocus()
        s.query = q; s.suggesting = false; s.reload()
    }

    private suspend fun results(s: Screen) {
        s.show(Row.Loading)
        if (local) {
            val found = app.local.search(s.query)
            s.results = found.map { if (it.audio) Row.Song(it) else Row.Video(it) }.ifEmpty { listOf(Row.Message(tr("No files named like “{0}” in your folders", s.query))) }
            s.show(s.results!!); s.list.scrollToPosition(0); return
        }
        val m = mode
        fun rows(l: List<VideoItem>): List<Row> = if (m) l.map { Row.Song(it) } else l.map { Row.Video(it) }
        s.scope?.let { ch ->
            fun rows(p: TabPage): List<Row> = playlistRows(p.playlists) + rows(p.videos)
            var page = app.resolver.channelSearch(ch.id, ch.title, s.query)
            s.results = rows(page).ifEmpty { listOf(Row.Message(tr("No results for “{0}” in {1}", s.query, ch.title))) }
            s.show(s.results!!); s.list.scrollToPosition(0)
            s.more = more@{
                val next = page.more ?: return@more
                page = next()
                val add = rows(page)
                s.results = s.results.orEmpty() + add
                if (!s.suggesting) s.adapter.add(add)
                if (page.more == null) s.more = null
            }
            return
        }
        var page = app.resolver.search(s.query, null, m)
        val rows = rows(page.items)
        s.results = rows.ifEmpty { listOf(Row.Message(tr("No results for “{0}”", s.query))) }
        s.show(s.results!!); s.list.scrollToPosition(0)
        s.more = more@{
            val next: Page = page.next ?: return@more
            page = app.resolver.search(s.query, next, m)
            val add = rows(page.items)
            s.results = s.results.orEmpty() + add
            if (!s.suggesting) s.adapter.add(add)
        }
    }

    internal fun keyboard(show: Boolean) {
        val im = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) field.post { im.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) } else im.hideSoftInputFromWindow(field.windowToken, 0)
    }

    // ================================================================ Home

    private fun homeScreen() = Screen(tr("Home")) { force ->
        single = true; refreshable = true
        val p = app.prefs
        val slots = keptSlots(9, force)
        fun publish() { val l = slots.filterNotNull().flatten(); show(l.ifEmpty { listOf(Row.Loading) }) }
        fun continueRows() = p.continueWatching().takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("Continue watching")), Row.Shelf(it.take(20))) }
        val cache = app.homeCache
        fun CoroutineScope.shelf(slot: Int, key: String, title: String, load: suspend () -> List<VideoItem>) =
            homeShelf(cache, "video.$key", title, force, Row.Placeholder.Kind.WIDE, slots, slot, { t, l -> listOf(Row.Header(t), Row.Shelf(l.take(20))) }, ::publish, load = load)
        onResume = { slots[0] = continueRows(); publish() }
        slots[0] = continueRows()
        coroutineScope {
            if (app.auth.signedIn) {
                fun subsRows(l: List<VideoItem>) = l.takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("New from your subscriptions"), tr("View all")) { selectTab(1) }, Row.Shelf(it.take(20))) }
                fun shortsRows(l: List<VideoItem>) = l.takeIf { it.isNotEmpty() && p.shows(HomeSection.SHORTS) }?.let { listOf(Row.Header(tr("Shorts")), Row.Shelf(it.take(20), portrait = true)) }
                val old = cache.shelf("video.subs")
                if (old != null) { slots[1] = subsRows(old.items); slots[2] = shortsRows(cache.shelf("video.shorts")?.items.orEmpty()) }
                else if (slots[1] == null) {
                    slots[1] = placeholder(tr("New from your subscriptions"), Row.Placeholder.Kind.WIDE, action = true)
                    if (p.shows(HomeSection.SHORTS)) slots[2] = placeholder(tr("Shorts"), Row.Placeholder.Kind.TALL)
                }
                if (force || old == null || !cache.fresh(old.at)) launch {
                    val f = runCatching { app.repo.subsFeed(force) }.onFailure { if (it is CancellationException) throw it; Log.w("NamiTube", "subscriptions", it) }.getOrNull().orEmpty()
                    if (f.isEmpty()) { slots.dropPlaceholder(1); slots.dropPlaceholder(2) } else {
                        val (shorts, videos) = f.partition { it.short }
                        cache.put("video.subs", "", videos); cache.put("video.shorts", "", shorts)
                        slots[1] = subsRows(videos); slots[2] = shortsRows(shorts)
                    }
                    publish()
                }
            } else slots[1] = listOf(Row.Message(tr("Sign in to see the newest videos of your subscriptions here."), tr("Sign in")) { signIn() })
            val seen = p.history().map { it.id }.toSet()
            p.history().take(2).forEachIndexed { k, h ->
                shelf(3 + k, "related$k", tr("Because you watched “{0}”", h.title.take(48))) { app.resolver.related(h.id).filter { !it.live && it.id !in seen } }
            }
            if (p.shows(HomeSection.MUSIC)) shelf(5, "music", tr("Top music videos")) { app.resolver.playlist(Resolver.MUSIC_CHART) }
            if (p.shows(HomeSection.LIVE)) shelf(6, "live", tr("Live now")) { app.resolver.kiosk("live") }
            if (p.shows(HomeSection.GAMING)) shelf(7, "gaming", tr("Trending in gaming")) { app.resolver.kiosk("trending_gaming") }
            if (p.shows(HomeSection.PODCASTS)) shelf(8, "podcasts", tr("Podcasts")) { app.resolver.kiosk("trending_podcasts_episodes") }
            publish()
        }
        if (slots.all { it == null }) show(Row.Message(tr("Nothing to show. Is the internet connection working?"), tr("Retry")) { reload(true) })
    }

    internal var subsFilter = SubsFilter.ALL
    // ================================================================ You

    private fun youScreen() = Screen(tr("You")) { _ ->
        onResume = { reload() }    // local data only, cheap
        val p = app.prefs
        val rows = mutableListOf<Row>()
        if (local) {
            val fs = app.local.folders()
            rows += Row.Header(tr("Local Media"))
            rows += Row.Link(tr("Folders"), if (fs.isEmpty()) tr("None added yet") else fs.joinToString(", ") { it.name }, R.drawable.ic_folder) { selectTab(0) }
            rows += Row.Link(tr("Add a folder"), tr("Internal storage, SD card or USB stick"), R.drawable.ic_add) { addFolder() }
            rows += Row.Link(tr("Picture-in-picture when leaving a video"), if (p.pip) tr("On") else tr("Off"), R.drawable.ic_video, chevron = false) { p.pip = !p.pip; reload() }
            show(rows); return@Screen
        }
        if (app.auth.signedIn) {
            val me = app.repo.account()
            rows += Row.Account(me?.first ?: tr("Signed in"), me?.second, tr("Google account"), tr("Sign out")) { signOut() }
        } else rows += Row.Account(null, null, tr("Sign in to see your subscriptions, liked videos and playlists."), tr("Sign in")) { signIn() }
        if (mode) {
            val mh = p.musicHistory()
            rows += Row.Header(tr("Listening history"), if (mh.isNotEmpty()) tr("Clear") else null) { p.clearMusicHistory(); app.homeCache.remove("music.quick", "music.more"); reload() }
            rows += if (mh.isEmpty()) Row.Message(tr("Songs you play appear here.")) else Row.Shelf(mh.take(20), square = true)
        } else {
            val h = p.history()
            rows += Row.Header(tr("History"), if (h.isNotEmpty()) tr("View all") else null) { push(historyScreen()) }
            rows += if (h.isEmpty()) Row.Message(tr("Videos you watch appear here.")) else Row.Shelf(h.take(20))
        }
        rows += Row.Header(tr("Library"))
        if (!mode) {
            val videos = app.downloads.all().filter { it.video }
            rows += Row.Link(tr("Downloads"), tr("{0} downloaded, {1}", videos.count { it.state == DownloadStore.State.DONE }, size(videos.sumOf { it.bytes })), R.drawable.ic_download) { selectTab(3) }
        }
        if (app.auth.signedIn) {
            val kept = { id: String -> if (id in p.syncedPlaylists()) tr(" · kept downloaded") else "" }
            if (mode) rows += Row.Link(tr("Liked music"), tr("Songs you liked in YouTube Music") + kept("LM"), R.drawable.ic_like) { push(playlistScreen("LM", tr("Liked music"), tr("No liked songs yet. Songs you like in YouTube Music appear here."))) }
            rows += Row.Link(tr("Liked videos"), tr("From your YouTube account") + kept("LL"), R.drawable.ic_like) { push(playlistScreen("LL", tr("Liked videos"), tr("No liked videos"))) }
            rows += Row.Link(tr("Playlists"), tr("Your YouTube playlists"), R.drawable.ic_playlist) { push(playlistsScreen()) }
            rows += Row.Link(tr("Channels"), tr("All your subscriptions"), R.drawable.ic_channels) { push(channelsScreen()) }
        }
        show(rows)
    }

    private fun historyScreen() = Screen(tr("History")) { _ ->
        single = true
        val h = app.prefs.history()
        onResume = { reload() }
        show(if (h.isEmpty()) listOf(Row.Message(tr("Nothing watched yet."))) else listOf(Row.Header(tr("{0} videos", h.size), tr("Clear all")) {
            ThemedDialog(this@MainActivity).setMessage(tr("Clear the watch history?")).setPositiveButton(tr("Clear")) { _, _ -> app.prefs.clearHistory(); reload() }.setNegativeButton(tr("Cancel"), null).show()
        }) + h.map { Row.Video(it) })
    }

    private fun playlistsScreen() = Screen(tr("Playlists")) { _ ->
        show(Row.Loading)
        val pls = app.api.playlists()
        val synced = app.prefs.syncedPlaylists()
        show(pls.map { pl -> Row.Link(pl.title, (if (pl.count >= 0) tr("{0} videos", pl.count) else tr("Playlist")) + if (pl.id in synced) tr(" · kept downloaded") else "", R.drawable.ic_playlist) { push(playlistScreen(pl.id, pl.title, tr("Empty playlist"))) } }
            .ifEmpty { listOf(Row.Message(tr("No playlists"))) })
    }

    private fun channelsScreen() = Screen(tr("Channels")) { force ->
        refreshable = true
        show(Row.Loading)
        show(app.repo.channels(force).map { c -> Row.Link(c.title, null, image = c.thumb ?: "") { openChannel(c) } }.ifEmpty { listOf(Row.Message(tr("No subscriptions"))) })
    }

    // ================================================================ FeedHost

    override fun open(v: VideoItem, list: List<VideoItem>, song: Boolean) {
        if (v.isLocal) {   // videos in the player (next/previous walk the folder), songs in the music service
            if (v.audio) { val songs = list.filter { it.audio }; music.play(songs, songs.indexOfFirst { it.id == v.id }.coerceAtLeast(0)); hookMini() }
            else PlayerActivity.start(this, v, list.filter { it.isLocal && !it.audio })
            return
        }
        if (!mode && !song && (top.search || top.single) && !toCar) return PlayerActivity.start(this, v)
        if (!mode && !song) return if (toCar) sendToCar(list.ifEmpty { listOf(v) }, list.indexOfFirst { it.id == v.id }.coerceAtLeast(0), music = false) else PlayerActivity.start(this, v, list)
        // search results and Home start the song's radio (offline: the shown list); playlists and downloads play as a list
        if (top.search || (top.radioTaps && online())) startRadio(v)
        else playList(list, list.indexOfFirst { it.id == v.id }.coerceAtLeast(0), src = top.source)
    }
    override fun progress(id: String) = if (mode) 0f else app.prefs.progress(id)
    override fun downloaded(id: String) = app.downloads.done(id, false) != null || app.downloads.done(id, true) != null

    internal fun download(v: VideoItem, video: Boolean) {
        app.downloads.enqueue(listOf(v), video, "manual"); DownloadService.kick(this)
        Toast.makeText(this, if (video) tr("Downloading the video ({0}p)", app.prefs.dlVideoHeight) else tr("Downloading the song"), Toast.LENGTH_SHORT).show()
    }

    override fun actions(v: VideoItem) {
        val p = app.prefs
        val acts = mutableListOf<MenuItem>()
        fun act(icon: Int, label: String, run: () -> Unit) { acts += MenuItem(icon, label, run = run) }
        val about = listOf(v.channel, v.info, io.github.dhiegosilva.namitube.yt.Resolver.age(v.published)).filter { it.isNotEmpty() }.joinToString(" · ")
        if (v.isLocal) {
            if (v.audio) { act(R.drawable.ic_play_next, tr("Play next")) { music.playNext(v); hookMini() }; act(R.drawable.ic_queue_add, tr("Add to queue")) { music.addToQueue(v); hookMini() } }
            else if (p.resumeMs(v.id) > 0) act(R.drawable.ic_restart, tr("Play from the beginning")) { p.setResume(v.id, 0, 0); PlayerActivity.start(this, v) }
            if (p.localHistory().any { it.id == v.id }) act(R.drawable.ic_trash, tr("Remove from recent")) { p.removeLocalHistory(v.id); top.reload() }
            Menus.show(this, v.title, acts, about)
            return
        }
        val d = app.downloads
        if (mode) {
            act(R.drawable.ic_play_next, tr("Play next")) { music.playNext(v); hookMini() }
            act(R.drawable.ic_queue_add, tr("Add to queue")) { music.addToQueue(v); hookMini() }
            act(R.drawable.ic_radio, tr("Start radio")) { startRadio(v) }
        } else {
            if (p.resumeMs(v.id) > 0) act(R.drawable.ic_restart, tr("Play from the beginning")) { p.setResume(v.id, 0, 0); PlayerActivity.start(this, v) }
            act(R.drawable.ic_headphones, tr("Play as music (audio only)")) { startRadio(v) }
        }
        val song = d.get(DownloadStore.key(v.id, false)); val vid = d.get(DownloadStore.key(v.id, true))
        if (song != null) act(R.drawable.ic_trash, tr("Remove song download")) { d.remove(song.key); top.reload() }
        else act(R.drawable.ic_download, if (mode) tr("Download") else tr("Download audio only")) { download(v, false) }
        if (!mode) {
            if (vid != null) act(R.drawable.ic_trash, tr("Remove video download")) { d.remove(vid.key); top.reload() }
            else act(R.drawable.ic_download, tr("Download video ({0}p)", p.dlVideoHeight)) { download(v, true) }
        }
        if (mode) act(R.drawable.ic_video, tr("Watch the video")) { music.controller?.pause(); PlayerActivity.start(this, v) }
        act(R.drawable.ic_playlist, tr("Save to playlist")) { Dialogs.saveToPlaylist(this, v) { resetAll() } }
        top.playlist?.takeIf { app.auth.signedIn }?.let { (id, title) ->
            val label = when (id) { "LL", "LM" -> tr("Remove from {0} (unlike)", title); else -> tr("Remove from {0}", title) }
            act(R.drawable.ic_trash, label) { val s = top; Dialogs.remove(this, id, title, v) { s.adapter.remove(v.id) } }
        }
        v.channelId?.let { id -> act(R.drawable.ic_account, tr("Go to {0}", v.channel.ifEmpty { "channel" })) { openChannel(Channel(id, v.channel)) } }
        if (!mode && p.history().any { it.id == v.id }) act(R.drawable.ic_history, tr("Remove from history")) { p.removeHistory(v.id); top.onResume?.invoke() ?: top.adapter.notifyDataSetChanged() }
        Menus.show(this, v.title, acts, about, v.thumb)
    }

    // ================================================================ Google sign-in (Google's page in the app, see LoginActivity)

    private fun signOut() {
        ThemedDialog(this).setMessage(tr("Sign out of your Google account? Favorites and history stay on this device."))
            .setPositiveButton(tr("Sign out")) { _, _ -> app.auth.signOut(); app.homeCache.clear(); resetAll() }.setNegativeButton(tr("Cancel"), null).show()
    }

    internal fun signIn() = Dialogs.signIn(this) { resetAll() }

    internal fun openUrl(u: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
        .onFailure { Toast.makeText(this, tr("No browser to open {0}", u), Toast.LENGTH_LONG).show() }

    companion object {
        private const val TOP_BAR = 56
        /** Set by the player: a channel to show when this screen comes back. */
        var pendingChannel: Channel? = null
        /** After a recreate (theme, font, language): the settings page to open again. */
        var reopenSettings: String? = null
        const val PAYPAL = "https://www.paypal.com/donate/?business=dhiego.silva%40hotmail.com&no_recurring=0&item_name=Coffee+for+NamiTube&currency_code=EUR"
        const val SPONSORS = "https://github.com/sponsors/dhiegosilva"
    }
}

internal const val MB_PER_SONG = 4.8
