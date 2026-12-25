package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.player.Support
import io.github.dhiegosilva.namitube.yt.ChannelPage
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
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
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
import androidx.appcompat.app.AlertDialog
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
import io.github.dhiegosilva.namitube.music.MediaCache
import io.github.dhiegosilva.namitube.music.MusicClient
import io.github.dhiegosilva.namitube.music.MusicService
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.BufferPreset
import io.github.dhiegosilva.namitube.HomeSection
import io.github.dhiegosilva.namitube.BuildConfig
import io.github.dhiegosilva.namitube.Prefs
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import io.github.dhiegosilva.namitube.AppMode
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.player.PlayLog
import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.PlaylistEntry
import io.github.dhiegosilva.namitube.yt.Resolver
import io.github.dhiegosilva.namitube.yt.SbAction
import io.github.dhiegosilva.namitube.yt.SbCategory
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
private const val WHOLE_LIST_MAX = 5000

/**
 * Home / Subscriptions / You at the bottom, like the YouTube app. Every tab keeps its own stack of screens (channel, playlist,
 * settings …); the search field opens in the top bar and its results are a screen on the current tab, so Back closes them.
 */
@UnstableApi
class MainActivity : AppCompatActivity(), FeedHost {
    private val app get() = application as App
    private lateinit var content: FrameLayout
    private lateinit var barNormal: LinearLayout
    private lateinit var barBack: ImageView
    private lateinit var barLogo: ImageView
    private var themeLogo = false   // the theme has a logo (a still or, while music plays, a moving one)
    private lateinit var barTitle: TextView
    private lateinit var barGear: ImageView
    private lateinit var barSearch: LinearLayout
    private lateinit var field: EditText
    private lateinit var fieldClear: ImageView
    private lateinit var navBar: View
    private val nav = ArrayList<Triple<ImageView, TextView, IntArray>>()
    private var tab = 0
    private val stacks = List(4) { ArrayList<Screen>() }   // Home, Subscriptions, You, Downloads (Video mode only)
    private val top get() = stacks[tab].last()
    private val music by lazy { MusicClient(this) }
    private val appMode get() = app.prefs.appMode
    private val mode get() = appMode == AppMode.MUSIC    // music mode
    private val local get() = appMode == AppMode.LOCAL   // Local Media: files from folders the user added
    private lateinit var toggle: LinearLayout
    private val segs = ArrayList<Pair<TextView, AppMode>>()
    /** Phone width (or a narrow window): the mode switch shows icons only and the "NamiTube" title is hidden. */
    private val narrow get() = resources.configuration.screenWidthDp < 600
    private val pickPicture = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Themes.setPicture(this@MainActivity, uri) } }
            r.onSuccess { reopenSettings = "look"; recreate() }.onFailure { Toast.makeText(this@MainActivity, tr("Could not use that picture: {0}", it.message), Toast.LENGTH_LONG).show() }
        }
    }
    private val importTheme = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Themes.importZip(this@MainActivity, uri) } }
            r.onSuccess { id -> useTheme(id) }.onFailure { Toast.makeText(this@MainActivity, tr("Could not import the theme: {0}", it.message), Toast.LENGTH_LONG).show() }
        }
    }
    /** The QR code of a theme repository: a picture from the gallery or a fresh photo; the address then fills the "Add a repository" box. */
    private val qrFromFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri -> if (uri != null) readQr(uri) }
    private var qrPhoto: Uri? = null
    private val qrFromCamera = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok -> val u = qrPhoto; if (ok && u != null) readQr(u) }
    private val pickFolder = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching { app.local.add(uri) }.onSuccess { f -> Toast.makeText(this, tr("Added “{0}”", f.name), Toast.LENGTH_SHORT).show(); top.reload() }
            .onFailure { Toast.makeText(this, tr("Could not add that folder: {0}", it.message), Toast.LENGTH_LONG).show() }
    }
    /** The floating mini player (a pane of glass). */
    private lateinit var mini: View
    private lateinit var miniProgress: ProgressLine
    /** Everything behind the glass; the pages live in [content] inside it. */
    private lateinit var glass: GlassSource
    /** What lies over the bottom of the pages: the mini player and the tabs. */
    private lateinit var dock: LinearLayout
    private lateinit var miniArt: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniSub: TextView
    private lateinit var miniPlay: ImageView
    private lateinit var barRemote: ImageView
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
        private var kept: Array<List<Row>?>? = null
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

    private fun hookMini() = music.connect { c -> if (!miniHooked) { c.addListener(miniListener); miniHooked = true }; updateMini() }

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
            logoEpoch = want; barLogo.setImageDrawable(d); (d as? android.graphics.drawable.AnimatedImageDrawable)?.start()
        } else { logoEpoch = -1; barLogo.setImageBitmap(still) }
    }

    private fun updateMini() {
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

    private fun miniPlaying(playing: Boolean) {
        miniPlay.setImageDrawable(tinted(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (Themes.cur.bevel) iconCol() else Themes.selectedInk(this)))
    }

    private fun setMode(m: AppMode) {
        if (m == appMode) return
        app.prefs.appMode = m
        field.hint = hint()
        if (m != AppMode.VIDEO) hookMini()
        resetAll(home = true)   // a new mode always starts on its first tab, so it is clear where you are
    }

    private fun hint() = when (appMode) { AppMode.MUSIC -> tr("Search YouTube Music"); AppMode.LOCAL -> tr("Search your folders"); else -> tr("Search YouTube") }

    /** Window resized, rotated or folded: new column count everywhere, compact or full top bar. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val n = span()
        stacks.flatten().forEach { sc -> (sc.list.layoutManager as? GridLayoutManager)?.let { if (it.spanCount != n) it.spanCount = n } }
        if (stacks.getOrNull(tab)?.isNotEmpty() == true) attach()
    }

    private fun online(): Boolean {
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

    private fun icon(res: Int, desc: String, tint: Int = col(R.color.text), click: () -> Unit) = ImageView(this).apply {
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

    private fun selectTab(i: Int) {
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

    private fun push(s: Screen) { stacks[tab] += s; attach() }

    /** Back inside the app; false when there is nothing left to go back to. */
    private fun back(): Boolean {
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
    private fun resetAll(home: Boolean = false) { app.repo.clear(); stacks.forEach { st -> st.forEach { it.job?.cancel() }; st.clear() }; val t = if (home) 0 else tab; tab = -1; selectTab(t) }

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

    private fun keyboard(show: Boolean) {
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
        fun CoroutineScope.shelf(slot: Int, title: String, load: suspend () -> List<VideoItem>) = launch {
            runCatching { load() }.onFailure { Log.w("NamiTube", "shelf $title", it) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { l -> slots[slot] = listOf(Row.Header(title), Row.Shelf(l.take(20))); publish() }
        }
        onResume = { slots[0] = continueRows(); publish() }
        slots[0] = continueRows(); publish()
        coroutineScope {
            if (app.auth.signedIn) launch {
                val f = runCatching { app.repo.subsFeed(force) }.getOrNull().orEmpty()
                f.filter { !it.short }.takeIf { it.isNotEmpty() }?.let { slots[1] = listOf(Row.Header(tr("New from your subscriptions"), tr("View all")) { selectTab(1) }, Row.Shelf(it.take(20))) }
                if (p.shows(HomeSection.SHORTS)) f.filter { it.short }.takeIf { it.isNotEmpty() }?.let { slots[2] = listOf(Row.Header(tr("Shorts")), Row.Shelf(it.take(20), portrait = true)) }
                publish()
            } else slots[1] = listOf(Row.Message(tr("Sign in to see the newest videos of your subscriptions here."), tr("Sign in")) { signIn() })
            val seen = p.history().map { it.id }.toSet()
            p.history().take(2).forEachIndexed { k, h ->
                shelf(3 + k, tr("Because you watched “{0}”", h.title.take(48))) { app.resolver.related(h.id).filter { !it.live && it.id !in seen } }
            }
            if (p.shows(HomeSection.MUSIC)) shelf(5, tr("Top music videos")) { app.resolver.playlist(Resolver.MUSIC_CHART) }
            if (p.shows(HomeSection.LIVE)) shelf(6, tr("Live now")) { app.resolver.kiosk("live") }
            if (p.shows(HomeSection.GAMING)) shelf(7, tr("Trending in gaming")) { app.resolver.kiosk("trending_gaming") }
            if (p.shows(HomeSection.PODCASTS)) shelf(8, tr("Podcasts")) { app.resolver.kiosk("trending_podcasts_episodes") }
        }
        if (slots.all { it == null }) show(Row.Message(tr("Nothing to show. Is the internet connection working?"), tr("Retry")) { reload(true) })
    }

    // ================================================================ Music mode: Home and Downloads

    // ================================================================ Local Media

    private fun addFolder() {
        try { pickFolder.launch(null) }
        catch (e: android.content.ActivityNotFoundException) {
            ThemedDialog(this).setMessage(tr("This device has no folder picker (the system app \"Files\" / DocumentsUI is missing or disabled), so no folder can be added.")).setPositiveButton("OK", null).show()
        }
    }

    private fun localHomeScreen() = Screen(tr("Folders")) { _ ->
        onResume = { reload() }
        val p = app.prefs
        val folders = app.local.folders()
        val rows = mutableListOf<Row>(Row.Actions(listOf(tr("Add folder") to { addFolder() })))
        if (folders.isEmpty()) {
            rows += Row.Message(tr("Add folders with videos or music: internal storage, an SD card or a USB stick. NamiTube only reads them."), tr("Add folder")) { addFolder() }
            show(rows); return@Screen
        }
        p.continueLocal().takeIf { it.isNotEmpty() }?.let { rows += Row.Header(tr("Continue watching")); rows += Row.Shelf(it.take(20)) }
        rows += Row.Header(tr("Folders"))
        show(rows + folders.map { f -> Row.Link(f.name, tr("Checking…"), R.drawable.ic_folder) { push(folderScreen(f.tree, f.rootId, f.name)) } })
        // availability needs a query per folder (a USB stick may be unplugged)
        val ok = withContext(Dispatchers.IO) { folders.associateWith { app.local.available(it) } }
        show(rows + folders.map { f ->
            Row.Link(f.name, if (ok[f] == true) tr("Tap to open · long-press to remove") else tr("Not available: unplugged, or access was revoked. Long-press to remove."), R.drawable.ic_folder,
                onLong = { ThemedDialog(this@MainActivity).setMessage(tr("Remove “{0}” from NamiTube? The files stay where they are.", f.name)).setPositiveButton(tr("Remove")) { _, _ -> app.local.remove(f); reload() }.setNegativeButton(tr("Cancel"), null).show() }) {
                if (ok[f] == true) push(folderScreen(f.tree, f.rootId, f.name)) else Toast.makeText(this@MainActivity, tr("“{0}” is not available", f.name), Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun folderScreen(tree: Uri, docId: String, name: String): Screen = Screen(name) { _ ->
        if (adapter.itemCount == 0) show(Row.Loading)
        val kids = try { app.local.children(tree, docId) } catch (e: Exception) { show(Row.Message(tr("Cannot read this folder: {0}", e.message?.take(120)))); return@Screen }
        fun build() {
            val dirs = kids.filter { it.isDir }
            val videos = kids.filter { it.isVideo }.map { app.local.item(it, name) }
            val songs = kids.filter { it.isAudio }.map { app.local.item(it, name) }
            val rows = mutableListOf<Row>()
            val btns = mutableListOf<Pair<String, () -> Unit>>()
            if (videos.isNotEmpty()) btns += tr("Play videos") to { PlayerActivity.start(this@MainActivity, videos.first(), videos) }
            if (songs.isNotEmpty()) { btns += tr("Play music") to { music.play(songs); hookMini() }; btns += tr("Shuffle") to { music.play(songs, shuffle = true); hookMini() } }
            if (btns.isNotEmpty()) rows += Row.Actions(btns)
            rows += dirs.map { d -> Row.Link(d.name, null, R.drawable.ic_folder) { push(folderScreen(tree, d.docId, d.name)) } }
            if (videos.isNotEmpty()) { rows += Row.Header(count(videos.size, "video")); rows += videos.map { Row.Video(it) } }
            if (songs.isNotEmpty()) { rows += Row.Header(count(songs.size, "song")); rows += songs.map { Row.Song(it) } }
            show(rows.ifEmpty { listOf(Row.Message(tr("No videos, music or folders in here"))) })
        }
        build()
        app.local.fillMeta(kids) { if (top === this) build() }     // durations and song tags, cached after the first visit
    }

    private fun localRecentScreen() = Screen(tr("Recent")) { _ ->
        onResume = { reload() }
        val h = app.prefs.localHistory()
        if (h.isEmpty()) { show(Row.Message(tr("Videos and songs you play from your folders appear here."))); return@Screen }
        show(listOf(Row.Header(tr("Recently played"), tr("Clear")) { app.prefs.clearLocalHistory(); reload() }) + h.map { if (it.audio) Row.Song(it) else Row.Video(it) })
    }

    private fun musicHomeScreen() = Screen(tr("Home")) { force ->
        val p = app.prefs
        radioTaps = true      // like YouTube Music: a song tapped on Home plays, then its radio continues
        refreshable = true
        val slots = keptSlots(8, force)
        fun publish() { val l = slots.filterNotNull().flatten(); show(l.ifEmpty { listOf(Row.Loading) }) }
        fun recent(): List<Row>? {
            val cards = ArrayList<Card>()
            p.replayMix().takeIf { it.size >= 5 }?.let { mix -> cards += Card(tr("Replay mix"), tr("Your most played · {0} songs", mix.size), mix.first().thumb, R.drawable.ic_mix) { playList(mix) } }
            p.recentLists().forEach { r -> cards += recentCard(r) }
            return cards.takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("Recently played")), Row.Cards(it)) }
        }
        fun lastSongs() = p.musicHistory().takeIf { it.isNotEmpty() }?.let { h ->
            listOf(Row.Header(tr("Recently played songs"), tr("Play all")) { playList(h.take(50)) }, Row.Shelf(h.take(20), square = true))
        }
        fun downloaded() = app.downloads.all().filter { it.state == DownloadStore.State.DONE && !it.video }.sortedByDescending { it.added }.map { it.item() }
            .takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("Downloaded"), tr("View all")) { selectTab(1) }, Row.Shelf(it.take(20), square = true)) }
        fun CoroutineScope.shelf(slot: Int, title: String, src: Prefs.RecentList?, load: suspend () -> List<VideoItem>) = launch {
            runCatching { load() }.onFailure { Log.w("NamiTube", "shelf $title", it) }.getOrNull()?.filter { !it.live }?.takeIf { it.isNotEmpty() }?.let { l ->
                slots[slot] = listOf(Row.Header(title, tr("Play all")) { playList(l.take(50), src = src?.copy(thumb = l.first().thumb)) }, Row.Shelf(l.take(25), square = true)); publish()
            }
        }
        fun local() { slots[1] = recent(); slots[2] = lastSongs(); slots[4] = downloaded() }
        onResume = { local(); publish() }
        local()
        if (!online()) { slots[0] = listOf(Row.Message(tr("You are offline. Downloaded and recently played songs still play."))); publish(); return@Screen }
        publish()
        // seeds for "Quick picks": songs played in music mode, else the current number 1 of the charts (video history is no music taste)
        val seeds = p.musicHistory().ifEmpty { runCatching { app.resolver.playlist(Resolver.MUSIC_CHART).take(2) }.onFailure { Log.w("NamiTube", "music chart", it) }.getOrDefault(emptyList()) }
        coroutineScope {
            seeds.firstOrNull()?.let { s ->
                launch {
                    runCatching { app.resolver.radio(s.id) }.getOrNull()?.filter { !it.live && it.durationSec in 1..900 }?.takeIf { it.isNotEmpty() }?.let { r ->
                        slots[3] = listOf(Row.Header(tr("Quick picks"), tr("Play all")) { playList(r.take(25)) }) + r.take(8).map { Row.Song(it) }; publish()
                    }
                }
            }
            if (app.auth.signedIn) shelf(5, tr("Liked music"), Prefs.RecentList("pl", "LM", tr("Liked music"), null)) { app.api.playlistItems("LM", all = true) }
            shelf(6, tr("Top music videos"), Prefs.RecentList("pub", Resolver.MUSIC_CHART, tr("Top 100 music videos"), null)) { app.resolver.playlist(Resolver.MUSIC_CHART) }
            seeds.getOrNull(1)?.let { s -> shelf(7, tr("More like “{0}”", s.title.take(40)), null) { app.resolver.radio(s.id).filter { it.durationSec in 1..900 } } }
        }
        if (slots.all { it == null }) show(Row.Message(tr("Nothing to show. Is the internet connection working?"), tr("Retry")) { reload(true) })
    }

    /** A "Recently played" card: plays the playlist, the downloads or the song radio again. */
    private fun recentCard(r: Prefs.RecentList): Card = when (r.kind) {
        // the card keeps only id, title and picture: the artist comes from the music history (Now Playing, lyrics and history need it)
        "radio" -> Card(r.title, tr("Song radio"), r.thumb, R.drawable.ic_mix) {
            startRadio(app.prefs.musicHistory().firstOrNull { it.id == r.id } ?: VideoItem(r.id, r.title, "", null, r.thumb, 0))
        }
        "dl" -> Card(r.title, tr("Downloads"), r.thumb, R.drawable.ic_download_done) {
            playList(app.downloads.all().filter { it.state == DownloadStore.State.DONE && !it.video }.sortedByDescending { it.added }.map { it.item() }, src = r)
        }
        else -> Card(r.title, if (r.id == "LM") tr("Your likes") else tr("Playlist"), r.thumb, if (r.id == "LM" || r.id == "LL") R.drawable.ic_like else R.drawable.ic_playlist) {
            lifecycleScope.launch {
                val items = runCatching { if (r.kind == "pub") app.resolver.playlist(r.id) else app.api.playlistItems(r.id, all = r.id != "LL") }.getOrDefault(emptyList())
                if (items.isEmpty()) Toast.makeText(this@MainActivity, tr("Could not load “{0}”", r.title), Toast.LENGTH_SHORT).show() else playList(items, src = r)
            }
        }
    }

    /** Plays a list in music mode and remembers it under "Recently played" when it is a playlist or the downloads. */
    private fun playList(l: List<VideoItem>, index: Int = 0, shuffle: Boolean = false, src: Prefs.RecentList? = null) {
        if (l.isEmpty()) return
        if (toCar && l.none { it.isLocal }) {
            val list = if (shuffle) l.shuffled() else l
            sendToCar(list, if (shuffle) 0 else index, music = true); src?.let { app.prefs.addRecentList(it.copy(thumb = it.thumb ?: l.first().thumb)) }; return
        }
        music.play(l, if (shuffle) l.indices.random() else index, shuffle); hookMini()   // shuffled: not always the newest first
        src?.let { app.prefs.addRecentList(it.copy(thumb = it.thumb ?: l.first().thumb)) }
    }

    /** The song, then YouTube Music's radio of it (MusicService appends the mix as the queue runs out). */
    private fun startRadio(v: VideoItem) {
        if (toCar) { sendToCar(listOf(v), 0, music = true); return }
        music.play(listOf(v)); hookMini()
        app.prefs.addRecentList(Prefs.RecentList("radio", v.id, v.title, v.thumb ?: "https://i.ytimg.com/vi/${v.id}/mqdefault.jpg"))
    }


    private fun downloadsScreen() = Screen(tr("Downloads")) { _ ->
        watchDownloads = true
        val d = app.downloads; val p = app.prefs
        val all = d.all().filter { !it.video }    // videos have their own list, in Video mode
        val songs = all.filter { it.state == DownloadStore.State.DONE }.sortedByDescending { it.added }.map { it.item() }
        val active = all.filter { it.state == DownloadStore.State.QUEUED || it.state == DownloadStore.State.RUNNING }.sortedBy { it.state != DownloadStore.State.RUNNING }
        val failed = all.filter { it.state == DownloadStore.State.FAILED }
        val synced = p.syncedPlaylists()
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        source = Prefs.RecentList("dl", "dl", tr("Downloaded songs"), songs.firstOrNull()?.thumb)
        if (songs.isNotEmpty()) { btns += tr("Shuffle all") to { playList(songs, shuffle = true, src = source) }; btns += tr("Play all") to { playList(songs, src = source) } }
        btns += tr("Smart downloads: {0}", if (p.smartCount == 0) tr("off") else tr("{0} songs", p.smartCount)) to { pickSmart() }
        if (failed.isNotEmpty()) btns += tr("Retry {0} failed", failed.size) to { d.retryFailed(video = false); DownloadService.kick(this@MainActivity) }
        if (active.isNotEmpty()) btns += tr("Cancel {0}", active.size) to {
            ThemedDialog(this@MainActivity).setMessage(tr("Cancel {0} downloads that are not finished?", active.size)).setPositiveButton(tr("Cancel downloads")) { _, _ -> active.forEach { d.remove(it.key) } }.setNegativeButton(tr("Keep"), null).show()
        }
        val rows = mutableListOf<Row>(Row.Actions(btns))
        rows += Row.Header(tr("{0} · {1} used · {2} free", count(songs.size, "song"), size(all.sumOf { it.bytes }), size(d.dir.usableSpace)))
        if (active.isNotEmpty()) {
            rows += Row.Header(tr("Downloading ({0})", active.size))
            active.take(15).forEach { e -> rows += Row.Song(e.item(), if (e.state == DownloadStore.State.RUNNING) tr("Downloading {0} %", (e.progress * 100).toInt()) else tr("Waiting") + if (p.dlWifiOnly) tr(" (Wi-Fi only)") else "") }
            if (active.size > 15) rows += Row.Message(tr("and {0} more", active.size - 15))
        }
        if (failed.isNotEmpty()) { rows += Row.Header(tr("Failed")); failed.take(10).forEach { rows += Row.Song(it.item(), tr("Failed: {0}", it.error ?: tr("unknown error"))) } }
        if (synced.isNotEmpty()) {
            rows += Row.Header(tr("Kept downloaded"))
            synced.forEach { (id, title) -> rows += Row.Link(title, tr("New songs in this playlist download automatically. Tap to stop."), R.drawable.ic_playlist) { stopSync(id, title) } }
        }
        if (songs.isNotEmpty()) { rows += Row.Header(tr("Songs")); rows += songs.map { Row.Song(it) } }
        if (all.isEmpty() && synced.isEmpty()) rows += Row.Message(tr("Nothing downloaded yet. Long-press a song and choose Download, open a playlist and choose Download all, or turn on smart downloads."))
        show(rows)
    }

    private fun count(n: Int, word: String) = if (word == "song") (if (n == 1) tr("1 song") else tr("{0} songs", n)) else (if (n == 1) tr("1 video") else tr("{0} videos", n))

    private fun size(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else "%d MB".format(b / 1048576)

    private fun pickSmart() {
        val p = app.prefs
        val perSong = MB_PER_SONG
        pick(tr("Smart downloads"), listOf(0, 25, 50, 100, 200, 500), p.smartCount, { if (it == 0) tr("Off") else tr("{0} songs   (about {1} MB)", it, (it * perSong).toInt()) }) {
            p.smartCount = it; app.scope.launch { SmartDownloads.refresh(app, force = true) }; top.reload()
            if (it > 0) Toast.makeText(this, tr("Picking songs from what you play and like, their radio and the charts"), Toast.LENGTH_LONG).show()
        }
    }

    /** "Download all" of a playlist: songs are kept in sync with the playlist; videos are a one-time download. */
    private fun downloadPlaylist(id: String, title: String, items: List<VideoItem>) {
        if (items.isEmpty()) return
        val p = app.prefs
        val perSong = MB_PER_SONG
        val free = size(app.downloads.dir.usableSpace)
        fun songs() {
            p.setSynced(id, title); app.downloads.sync("pl:$id", items); DownloadService.kick(this)
            Toast.makeText(this, tr("Downloading {0} songs; new ones in “{1}” follow automatically", items.size, title), Toast.LENGTH_LONG).show(); top.reload()
        }
        val opts = listOf(tr("Songs (audio) – about {0}, kept in sync", size((items.size * perSong * 1048576).toLong())), tr("Videos ({0}p) – much larger, one-time", p.dlVideoHeight))
        Menus.show(this, tr("Download {0} from “{1}”? ({2} free)", items.size, title, free), listOf(
            MenuItem(R.drawable.ic_music, opts[0]) { songs() },
            MenuItem(R.drawable.ic_video, opts[1]) { app.downloads.enqueue(items, true, "manual"); DownloadService.kick(this); Toast.makeText(this, tr("Downloading {0} videos", items.size), Toast.LENGTH_SHORT).show() }))
    }

    private fun stopSync(id: String, title: String) {
        ThemedDialog(this).setMessage(tr("Stop keeping “{0}” downloaded? Songs that are only there because of this playlist are deleted.", title))
            .setPositiveButton(tr("Stop")) { _, _ -> app.prefs.setSynced(id, null); app.downloads.sync("pl:$id", emptyList()); top.reload() }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun playlistScreen(id: String, title: String, empty: String) = Screen(title) { _ ->
        playlist = id to title; refreshable = true
        if (adapter.itemCount == 0) show(Row.Loading)
        // long lists (liked videos can be thousands): show the first page at once, the buttons once everything is there
        val render = { items: List<VideoItem>, total: Int, complete: Boolean ->
            val synced = id in app.prefs.syncedPlaylists()
            val btns = mutableListOf<Pair<String, () -> Unit>>()
            if (complete) {
                source = Prefs.RecentList("pl", id, title, items.firstOrNull()?.thumb)
                if (mode) { btns += tr("Play all") to { playList(items, src = source) }; btns += tr("Shuffle") to { playList(items, shuffle = true, src = source) } }
                btns += (if (synced) tr("Kept downloaded  ✓") else tr("Download all")) to { if (synced) stopSync(id, title) else downloadPlaylist(id, title, items) }
            }
            val head = Row.Header(if (complete) count(items.size, if (mode) "song" else "video") else tr("Loading {0} of {1}…", items.size, total))
            show((if (btns.isEmpty()) listOf<Row>(head) else listOf(Row.Actions(btns), head)) + if (mode) items.map { Row.Song(it) } else items.map { Row.Video(it) })
        }
        var shown = 0
        val items = app.api.playlistItems(id, all = true) { sofar, total -> if (shown == 0 && sofar.size < total) { shown = sofar.size; render(sofar, total, false) } }
        if (items.isEmpty()) { show(Row.Message(empty)); return@Screen }
        render(items, items.size, true)
    }

    // ================================================================ Subscriptions

    private var subsFilter = SubsFilter.ALL

    private fun subsScreen() = Screen(tr("Subscriptions")) { force ->
        single = true; refreshable = true
        if (!app.auth.signedIn) { show(Row.Message(tr("Sign in with your Google account to see your subscriptions."), tr("Sign in")) { signIn() }); return@Screen }
        if (adapter.itemCount == 0) show(Row.Loading)
        val ch = app.repo.channels(force)
        if (ch.isEmpty()) { show(Row.Message(tr("You have not subscribed to any channel yet."))); return@Screen }
        val chips = Row.Chips(ch) { openChannel(it) }   // a tap opens the channel page, the same as "Go to channel"
        show(chips, Row.Loading)
        val tabs = SubsFilter.values().map { it.id to it.label() }
        val bar = Row.TabBar(tabs, subsFilter.id) { subsFilter = SubsFilter.of(it); reload() }
        val all = subsFilter.apply(app.repo.subsFeed(force))
        val shorts = all.filter { it.short }
        val body = when {
            subsFilter == SubsFilter.SHORTS -> if (shorts.isEmpty()) listOf(Row.Message(tr("No Shorts"))) else listOf(Row.Header(tr("Shorts")), Row.Shelf(shorts, portrait = true))
            else -> {
                val shelf = shorts.takeIf { it.isNotEmpty() && app.prefs.shows(HomeSection.SHORTS) }?.let { listOf(Row.Header(tr("Shorts")), Row.Shelf(it.take(20), portrait = true)) }.orEmpty()
                val videos = all.filter { !it.short }.map { Row.Video(it) }.ifEmpty { listOf(Row.Message(if (subsFilter == SubsFilter.TODAY) tr("Nothing new today") else tr("No new videos"))) }
                shelf + Row.Header(tr("Latest")) + videos
            }
        }
        show(listOf<Row>(chips, bar) + body)
    }

    /** Every way of opening a channel (a subscription, "Go to…", the video player, a list) goes through here. */
    private fun openChannel(c: Channel) = push(channelScreen(c))

    /**
     * A channel: banner, picture and subscribers, then tabs for what it offers (Videos, Shorts, Live, Playlists) and About. The Videos tab has
     * Play all / Shuffle / Listen; every tab pages while scrolling. The search box searches inside this channel only.
     */
    private fun channelScreen(c: Channel) = Screen(c.title) { _ ->
        single = true; refreshable = true; channel = c
        show(Row.Loading)
        val page = app.resolver.channel(c.id, c.title)
        val m = mode
        val name = page.title.ifEmpty { c.title }
        var items = page.items.filter { !it.short }
        fun rows(l: List<VideoItem>): List<Row> = l.map { if (m) Row.Song(it) else Row.Video(it) }
        // Play all, Shuffle and Listen take every upload, not only what has been scrolled into view
        val everyUpload: suspend (((List<VideoItem>) -> Unit)) -> Unit = { add -> everyUpload(c.id, page, add) }
        fun whole(then: (List<VideoItem>) -> Unit) = withWholeList(items, everyUpload) { l -> then(l.filter { !it.live }) }
        val acts = mutableListOf<Pair<String, () -> Unit>>(
            tr("Play all") to { whole { playChannel(it, shuffle = false) } },
            tr("Shuffle") to { whole { playChannel(it, shuffle = true) } })
        if (!m) acts += tr("Listen (audio only)") to { whole { playList(it) } }
        lateinit var render: () -> Unit
        fun head() = Row.ChannelHead(name, page.thumb ?: c.thumb, page.banner, app.resolver.subscribersText(page.subscribers), page.description,
            Dialogs.subscription(this@MainActivity, Channel(c.id, name, page.thumb ?: c.thumb)) { render() })
        val offered = page.tabs
        val tabs = buildList {
            add("videos" to tr("Videos"))
            if (!m && "shorts" in offered) add("shorts" to tr("Shorts"))
            if (!m && "livestreams" in offered) add("livestreams" to tr("Live"))
            if ("playlists" in offered) add("playlists" to tr("Playlists"))
            add("about" to tr("About"))
        }
        // what each tab shows so far, and how it loads its next page
        val shown = HashMap<String, MutableList<Row>>()
        val pager = HashMap<String, (suspend () -> Unit)?>()
        var current = "videos"
        var pick: (String) -> Unit = {}
        render = {
            val lead = if (current == "videos" && items.isNotEmpty()) listOf<Row>(Row.Actions(acts)) else emptyList()
            show(listOf<Row>(head(), Row.TabBar(tabs, current) { pick(it) }) + lead + shown[current].orEmpty())
            more = pager[current]
        }
        fun pageRows(id: String, p: TabPage): List<Row> = playlistRows(p.playlists) + rows(p.videos.filter { id != "videos" || !it.short })
        fun pageOf(id: String, first: TabPage) {
            shown[id] = pageRows(id, first).toMutableList()
            if (shown[id].isNullOrEmpty()) shown[id] = mutableListOf(Row.Message(when (id) { "playlists" -> tr("No playlists found"); else -> tr("No videos found") }))
            var next = first.more
            val loadMore: suspend () -> Unit = more@{
                val load = next ?: return@more
                val p = load(); next = p.more
                val add = pageRows(id, p)
                shown.getValue(id) += add
                if (current == id) adapter.add(add)
                if (next == null) { pager[id] = null; if (current == id) more = null }
            }
            pager[id] = if (next == null) null else loadMore
        }
        // The Videos tab is the channel page itself and pages through ChannelPage.more
        shown["videos"] = rows(items).toMutableList()
        var nextVideos = page.more
        val loadVideos: suspend () -> Unit = more@{
            val load = nextVideos ?: return@more
            val p = load(); nextVideos = p.more
            val add = p.items.filter { !it.short }
            items = items + add
            val r = rows(add)
            shown.getValue("videos") += r
            if (current == "videos") adapter.add(r)
            if (nextVideos == null) { pager["videos"] = null; if (current == "videos") more = null }
        }
        pager["videos"] = if (nextVideos == null) null else loadVideos
        if (items.isEmpty()) shown["videos"] = mutableListOf(Row.Message(tr("No videos found")))
        pick = { id ->
            if (id != current) {
                current = id
                if (id == "about") {
                    shown[id] = mutableListOf<Row>().apply {
                        add(Row.Header(tr("About")))
                        add(Row.Message(page.description.ifBlank { tr("This channel has no description.") }))
                        if (page.subscribers >= 0) add(Row.Link(app.resolver.subscribersText(page.subscribers), null, R.drawable.ic_subs, chevron = false))
                    }
                    render()
                } else if (shown[id] != null) render()
                else {
                    shown[id] = mutableListOf(Row.Loading); pager[id] = null; render()
                    lifecycleScope.launch {
                        try {
                            val first = app.resolver.channelTab(c.id, id, name)
                            pageOf(id, first)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { shown.remove(id); shown[id] = mutableListOf(Row.Message(tr("Could not load: {0}", e.message?.take(160)), tr("Retry")) { shown.remove(id); current = "videos"; pick(id) }) }
                        if (current == id) render()
                    }
                }
            }
        }
        render()
    }

    /**
     * All of a channel's videos, a page at a time. YouTube keeps a hidden list of them (UULF…, 100 per page, without Shorts and
     * live streams); without it the channel page itself ([first], loaded when not given) is paged to the end.
     */
    private suspend fun everyUpload(channelId: String, first: ChannelPage?, add: (List<VideoItem>) -> Unit) {
        val uploads = if (channelId.startsWith("UC")) runCatching { app.resolver.publicPlaylist("UULF" + channelId.drop(2)) }.getOrNull()?.takeIf { it.videos.isNotEmpty() } else null
        if (uploads != null) return everyPage(uploads, add)
        var p: ChannelPage? = first ?: app.resolver.channel(channelId); var n = 0
        while (p != null && n < WHOLE_LIST_MAX) { add(p.items.filter { !it.short }); n += p.items.size; p = p.more?.invoke() }
    }

    /** The search of a channel page in Video mode: all its videos in a table, filtered as you type, sorted and ticked. */
    private fun channelTableScreen(c: Channel): Screen {
        lateinit var table: VideoTable
        val videos = LinkedHashMap<String, VideoItem>()
        var complete = false
        fun draw() = table.set(videos.values.map { TableRow(it, saved = downloaded(it.id)) })
        val screen = Screen(c.title, search = true) { _ ->
            if (complete) return@Screen draw()   // a reload after a menu action: nothing to fetch again
            table.status(tr("Loading all videos… {0}", videos.size), busy = true)
            try {
                everyUpload(c.id, null) { page ->
                    // the list names no channel on some entries: a download or the menu needs both
                    page.filter { !it.live }.forEach { videos[it.id] = it.copy(channel = it.channel.ifEmpty { c.title }, channelId = c.id) }
                    draw(); table.status(tr("Loading all videos… {0}", videos.size), busy = true)
                }
                complete = true
                table.status(count(videos.size, "video"))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                android.util.Log.w("NamiTube", "channel table", e)
                table.status(tr("Could not load: {0}", e.message?.take(160)), tr("Retry")) { top.reload() }
            }
        }
        table = VideoTable(this, listOf(
            VideoTable.Column(tr("Date"), 116, TableSort.NEWEST, TableSort.OLDEST) { io.github.dhiegosilva.namitube.yt.Resolver.age(it.item.published) },
            VideoTable.Column(tr("Duration"), 92, TableSort.LONGEST, TableSort.SHORTEST) { fmtDuration(it.item.durationSec) },
            VideoTable.Column(tr("Views"), 116, TableSort.MOST_VIEWS, TableSort.FEWEST_VIEWS) { it.item.info }),
            sorts = listOf(TableSort.NEWEST, TableSort.OLDEST, TableSort.MOST_VIEWS, TableSort.FEWEST_VIEWS, TableSort.LONGEST, TableSort.SHORTEST, TableSort.TITLE),
            dates = true, byChannel = false,
            actions = listOf<Pair<String, (List<TableRow>) -> Unit>>(
                tr("Add to playlist") to { rows -> Dialogs.addAll(this, rows.map { it.item }, { app.repo.clear() }) { table.clearSelection() } },
                tr("Download") to { rows -> downloadSelected(rows.map { it.item }) { table.clearSelection(); draw() } }),
            empty = tr("No videos found"),
            open = { r, list -> open(r.item, list.map { it.item }) }, menu = { actions(it) })
        table.onTouched = { if (field.hasFocus()) { keyboard(false); field.clearFocus() } }
        screen.table = table
        screen.scope = c; screen.single = true
        screen.onResume = { draw() }
        return screen
    }

    private fun downloadSelected(videos: List<VideoItem>, done: () -> Unit) {
        val h = app.prefs.dlVideoHeight
        fun start(video: Boolean) {
            app.downloads.enqueue(videos, video, "manual"); DownloadService.kick(this); done()
            Toast.makeText(this, tr("Downloading {0}", count(videos.size, "video")), Toast.LENGTH_SHORT).show()
        }
        Menus.show(this, tr("Download {0}? ({1} free)", count(videos.size, "video"), size(app.downloads.dir.usableSpace)), listOf(
            MenuItem(R.drawable.ic_video, tr("Video ({0}p)", h)) { start(true) }, MenuItem(R.drawable.ic_headphones, tr("Audio only")) { start(false) }))
    }

    /** The Downloads tab of Video mode: what is on the device, to watch, filter, add to a playlist or delete. */
    private fun videoDownloadsScreen(): Screen {
        lateinit var table: VideoTable
        val screen = Screen(tr("Downloads")) { _ ->
            val d = app.downloads
            val all = d.all().filter { it.video }    // songs have their own list, in Music mode
            table.set(all.map { e ->
                val status = when (e.state) {
                    DownloadStore.State.DONE -> null
                    DownloadStore.State.RUNNING -> tr("Downloading {0} %", (e.progress * 100).toInt())
                    DownloadStore.State.QUEUED -> tr("Waiting") + if (app.prefs.dlWifiOnly) tr(" (Wi-Fi only)") else ""
                    DownloadStore.State.FAILED -> tr("Failed: {0}", e.error ?: tr("unknown error"))
                }
                TableRow(e.item(), key = e.key, added = e.added, bytes = e.bytes, video = e.video, status = status)
            })
            val failed = all.count { it.state == DownloadStore.State.FAILED }
            table.status(tr("{0} · {1} used · {2} free", count(all.size, "video"), size(all.sumOf { it.bytes }), size(d.dir.usableSpace)),
                if (failed > 0) tr("Retry {0} failed", failed) else null) { d.retryFailed(video = true); DownloadService.kick(this@MainActivity) }
        }
        table = VideoTable(this, listOf(
            VideoTable.Column(tr("Size"), 100, TableSort.LARGEST, TableSort.SMALLEST) { if (it.bytes > 0) size(it.bytes) else "" },
            VideoTable.Column(tr("Duration"), 92, TableSort.LONGEST, TableSort.SHORTEST) { if (it.item.durationSec > 0) fmtDuration(it.item.durationSec) else "" },
            VideoTable.Column(tr("Downloaded"), 132, TableSort.NEWEST, TableSort.OLDEST) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.forLanguageTag(io.github.dhiegosilva.namitube.I18n.lang)).format(java.util.Date(it.added)) }),
            sorts = listOf(TableSort.NEWEST, TableSort.OLDEST, TableSort.LARGEST, TableSort.SMALLEST, TableSort.LONGEST, TableSort.SHORTEST, TableSort.TITLE),
            dates = false, byChannel = true,
            actions = listOf<Pair<String, (List<TableRow>) -> Unit>>(
                tr("Delete") to { rows -> deleteDownloads(rows) },
                tr("Add to playlist") to { rows -> Dialogs.addAll(this, rows.map { it.item }, { app.repo.clear() }) { table.clearSelection() } }),
            empty = tr("No downloads yet. Search a channel, tick videos and choose Download, or long-press a video."),
            open = { r, list -> open(r.item, list.map { it.item }) }, menu = { actions(it) })
        screen.table = table
        screen.watchDownloads = true
        screen.onResume = { screen.reload() }
        return screen
    }

    private fun deleteDownloads(rows: List<TableRow>) {
        ThemedDialog(this).setMessage(if (rows.size == 1) tr("Delete “{0}”?", rows[0].item.title) else tr("Delete {0} downloads?", rows.size))
            .setPositiveButton(tr("Delete")) { _, _ -> rows.forEach { app.downloads.remove(it.key) }; top.reload() }
            .setNegativeButton(tr("Cancel"), null).show()
    }

    /** A channel's playlists as list rows; a tap opens the playlist. */
    private fun playlistRows(l: List<PlaylistEntry>): List<Row> = l.map { p ->
        Row.Link(p.title, if (p.count.isEmpty()) tr("Playlist") else if (p.count == "1") tr("1 video") else tr("{0} videos", p.count), R.drawable.ic_playlist, image = p.thumb, square = true) { push(publicPlaylistScreen(p.id, p.title)) }
    }

    /** A public playlist (of a channel): Play all / Shuffle, the videos, more pages while scrolling. */
    private fun publicPlaylistScreen(id: String, title: String) = Screen(title) { _ ->
        single = true
        show(Row.Loading)
        val first = app.resolver.publicPlaylist(id)
        val m = mode
        var items = first.videos
        fun rows(l: List<VideoItem>): List<Row> = l.map { if (m) Row.Song(it) else Row.Video(it) }
        if (items.isEmpty()) { show(Row.Message(tr("This playlist is empty"))); return@Screen }
        var saved = false
        lateinit var draw: () -> Unit
        draw = {
            fun whole(shuffle: Boolean) = withWholeList(items, { add -> everyPage(first, add) }) { playChannel(it, shuffle) }
            val acts = listOf(tr("Play all") to { whole(false) }, tr("Shuffle") to { whole(true) },
                (if (saved) tr("Saved ✓") else tr("Save playlist")) to { Dialogs.savePlaylist(this@MainActivity, id, title, !saved) { saved = !saved; draw() } })
            show(listOf<Row>(Row.Actions(acts)) + rows(items))
        }
        draw()
        var next = first.more
        more = more@{
            val load = next ?: return@more
            val p = load(); next = p.more
            items = items + p.videos; adapter.add(rows(p.videos))
            if (next == null) more = null
        }
    }

    private suspend fun everyPage(first: TabPage, add: (List<VideoItem>) -> Unit) {
        var p: TabPage? = first; var n = 0
        while (p != null && n < WHOLE_LIST_MAX) { add(p.videos); n += p.videos.size; p = p.more?.invoke() }
    }

    /**
     * Runs [play] with a whole list: [load] hands over its pages one by one while a dialog counts them. "Play now" goes on with
     * what is there; [shown] is used when nothing could be loaded.
     */
    private fun withWholeList(shown: List<VideoItem>, load: suspend (((List<VideoItem>) -> Unit)) -> Unit, play: (List<VideoItem>) -> Unit) {
        val all = LinkedHashMap<String, VideoItem>()
        var job: Job? = null
        var over = false
        var dialog: AlertDialog? = null
        fun stop() { over = true; job?.cancel() }
        fun go() { if (over) return; stop(); dialog?.dismiss(); play(all.values.toList().ifEmpty { shown }) }
        dialog = ThemedDialog(this).setMessage(tr("Loading all videos… {0}", shown.size))
            .setPositiveButton(tr("Play now")) { _, _ -> go() }.setNegativeButton(tr("Cancel")) { _, _ -> stop() }
            .setOnCancelListener { stop() }.show()
        job = lifecycleScope.launch {
            try {
                load { page -> page.forEach { all[it.id] = it }; dialog?.findViewById<TextView>(android.R.id.message)?.text = tr("Loading all videos… {0}", all.size) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("NamiTube", "whole list", e) }
            go()
        }
    }

    /** Play all / Shuffle on a channel: videos in the player (the list in order or shuffled), songs in the music service. */
    private fun playChannel(l: List<VideoItem>, shuffle: Boolean) {
        if (l.isEmpty()) return
        if (mode) return playList(l, 0, shuffle)
        val list = if (shuffle) l.shuffled() else l
        if (toCar) sendToCar(list, 0, music = false) else PlayerActivity.start(this, list[0], list)
    }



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
            rows += Row.Header(tr("Listening history"), if (mh.isNotEmpty()) tr("Clear") else null) { p.clearMusicHistory(); reload() }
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

    // ================================================================ Settings

    /** Settings: a short list of groups, each on a page of its own (Back returns to the list). */
    private fun settingsScreen() = Screen(tr("Settings")) { _ ->
        val p = app.prefs
        val langs = listOf("system" to tr("System language")) + io.github.dhiegosilva.namitube.I18n.languages
        fun group(id: String, icon: Int, title: String, sub: String) = Row.Link(title, sub, icon) { push(settingsPage(id)) }
        show(listOf(
            group("look", R.drawable.ic_star, tr("Look"), tr("Theme {0} · colours · font · background · {1}", Themes.base.name, langs.firstOrNull { it.first == p.lang }?.second ?: langs[0].second)),
            group("video", R.drawable.ic_video, tr("Video player"), tr("Autoplay, quality or data saving, picture-in-picture, buffer")),
            group("sponsorblock", R.drawable.ic_skip, tr("SponsorBlock"), if (p.sponsorBlock) tr("Skip sponsors, intros and more") else tr("Off")),
            group("music", R.drawable.ic_music, tr("Music"), tr("Radio, song cache, lyrics size")),
            group("home", R.drawable.ic_home_outline, tr("Home page"), tr("Which sections Home shows")),
            group("downloads", R.drawable.ic_download, tr("Downloads"), tr("Quality, smart downloads, Wi-Fi only")),
            group("remote", R.drawable.ic_remote, tr("Remote control"), if (p.remoteHost) tr("Can be controlled · code {0}", p.remoteCode) else if (app.remote.paired) tr("Paired with {0}", app.remote.carName) else tr("Control another device from your phone")),
            group("about", R.drawable.ic_like, tr("Support and about"), tr("NamiTube {0} · donate", BuildConfig.VERSION_NAME)),
        ))
    }

    private fun settingsPage(id: String): Screen = when (id) {
        "look" -> Screen(tr("Look")) { _ ->
            val p = app.prefs
            show(listOfNotNull(
                Row.Link(tr("Theme"), tr("{0} · colours, font, logo and background picture", Themes.base.name), R.drawable.ic_palette) { push(themesScreen()) },
                Row.Link(tr("Icons"), iconsLine(), R.drawable.ic_icons) { push(iconsScreen()) },
                if (!Themes.base.hasModes) null else Row.Toggle(tr("Dark mode"), tr("Switch this theme between its dark and light colours"), Themes.base.dark, R.drawable.ic_moon) { on ->
                    Themes.setDark(this@MainActivity, Themes.base.id, on); Themes.select(this@MainActivity, Themes.base.id); reopenSettings = "look"; recreate()
                },
                Row.Link(tr("Text colour"), Themes.textOverride(this@MainActivity)?.let { "#%06X".format(it and 0xFFFFFF) } ?: tr("From the theme"), R.drawable.ic_paint) {
                    pickColor(tr("Text colour"), Themes.textOverride(this@MainActivity)) { c -> Themes.setTextColor(this@MainActivity, c); reopenSettings = "look"; recreate() }
                },
                Row.Link(tr("Background"), Themes.bgOverride(this@MainActivity)?.let { tr("Colour {0}", "#%06X".format(it and 0xFFFFFF)) } ?: if (Themes.hasCustomPicture) tr("Your picture") else if (Themes.base.hasPicture) tr("From the theme") else tr("None"), R.drawable.ic_image) {
                    val own = Themes.hasCustomPicture || Themes.bgOverride(this@MainActivity) != null
                    val opts = listOf(tr("Choose a picture from the gallery…"), tr("Choose a colour…")) + if (own) listOf(tr("Back to the theme's own")) else emptyList()
                    val icons = listOf(R.drawable.ic_image, R.drawable.ic_palette, R.drawable.ic_restart)
                    Menus.show(this@MainActivity, tr("Background"), opts.mapIndexed { i, o -> MenuItem(icons[i], o) {
                        when (i) {
                            0 -> pickPicture.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                            1 -> pickColor(tr("Background colour"), Themes.bgOverride(this@MainActivity) ?: Themes.base.colors[R.color.bg]) { c -> Themes.setBgColor(this@MainActivity, c); reopenSettings = "look"; recreate() }
                            else -> { Themes.clearPicture(this@MainActivity); Themes.setBgColor(this@MainActivity, null); reopenSettings = "look"; recreate() }
                        }
                    } })
                },
                Row.Link(tr("Font"), Themes.fonts(this@MainActivity).firstOrNull { it.first == p.font }?.second ?: tr("From the theme ({0})", Themes.cur.name), R.drawable.ic_font) {
                    val all = Themes.fonts(this@MainActivity)
                    pick(tr("Font"), all, all.firstOrNull { it.first == p.font } ?: all[0], { it.second }) { f -> p.font = f.first; Themes.useFont(this@MainActivity, f.first); reopenSettings = "look"; recreate() }
                },
                run {
                    // the language names stay in their own language, so anyone finds theirs
                    val langs = listOf("system" to tr("System language")) + io.github.dhiegosilva.namitube.I18n.languages
                    Row.Link(tr("Language"), langs.firstOrNull { it.first == p.lang }?.second ?: langs[0].second, R.drawable.ic_language) {
                        pick(tr("Language"), langs, langs.firstOrNull { it.first == p.lang } ?: langs[0], { it.second }) { l ->
                            p.lang = l.first; io.github.dhiegosilva.namitube.I18n.init(this@MainActivity, l.first); app.resolver.relocalize(); app.repo.clear(); reopenSettings = "look"; recreate()
                        }
                    }
                },
            ))
        }
        "video" -> Screen(tr("Video player")) { _ ->
            val p = app.prefs
            val auto = listOf("channel" to tr("Same channel: the channel's next video"), "related" to tr("Suggested videos: what YouTube suggests next"), "off" to tr("Off"))
            show(listOf(
                Row.Header(tr("Playing")),
                Row.Link(tr("Autoplay"), auto.firstOrNull { it.first == p.videoAutoplay }?.second ?: auto[0].second, R.drawable.ic_autoplay) {
                    pick(tr("Autoplay"), auto, auto.firstOrNull { it.first == p.videoAutoplay } ?: auto[0], { it.second }) { p.videoAutoplay = it.first; reload() }
                },
                Row.Toggle(tr("Picture-in-picture"), tr("Back, Home or another app: a playing video shrinks to a small window with sound only, play/pause and next"), p.pip, R.drawable.ic_pip) { p.pip = it },
                Row.Toggle(tr("Background play"), tr("Leaving a playing video (screen off, Home without picture-in-picture) keeps its sound; back in the player the video continues there"), p.backgroundPlay, R.drawable.ic_headphones) { p.backgroundPlay = it },
                Row.Toggle(tr("Dislike count"), tr("Shows how many people disliked a video, from the Return YouTube Dislike service (returnyoutubedislikeapi.com), as YouTube hides the number. The id of each video you open is sent to it."), p.dislikeCount, R.drawable.ic_dislike) { p.dislikeCount = it },
                Row.Link(tr("Clear playback log"), tr("Notes about videos that failed or fell back stay on this device"), R.drawable.ic_trash, chevron = false) { PlayLog.clear(); top.reload() },
                Row.Header(tr("Quality")),
                Row.Link(tr("Quality or data saving"), qualityName(p.dataSaver) + "\n" + qualityDetail(p.dataSaver), R.drawable.ic_tune) { pickQuality { reload() } },
                Row.Link(tr("Maximum resolution on Wi-Fi"), "${p.maxHeight}p", R.drawable.ic_wifi) {
                    pick(tr("Maximum resolution on Wi-Fi"), listOf(2160, 1440, 1080, 720, 480, 360, 240, 144), p.maxHeight, { "${it}p" }) { p.maxHeight = it; reload() }
                },
                Row.Link(tr("Maximum resolution on mobile data"), tr("{0}p · also on metered Wi-Fi such as a phone hotspot. Switches while playing, keeping what is buffered", p.maxHeightMobile), R.drawable.ic_cellular) {
                    pick(tr("Maximum resolution on mobile data"), listOf(1080, 720, 480, 360, 240, 144), p.maxHeightMobile, { "${it}p" }) { p.maxHeightMobile = it; reload() }
                },
                Row.Header(tr("Buffer")),
                Row.Link(tr("Buffer size"), tr("{0}: {1}–{2} s, up to {3} MB, requests of {4} MB", p.buffer.label, p.buffer.minSec, p.buffer.maxSec, p.buffer.maxMb, p.buffer.chunkMb), R.drawable.ic_storage) {
                    pick(tr("Buffer size"), BufferPreset.entries, p.buffer, { tr("{0}\n{1}–{2} s, up to {3} MB", it.label, it.minSec, it.maxSec, it.maxMb) }) { p.buffer = it; reload() }
                },
            ))
        }
        "sponsorblock" -> Screen(tr("SponsorBlock")) { _ ->
            val p = app.prefs
            val acts = listOf(SbAction.SKIP to tr("Skip automatically"), SbAction.ASK to tr("Show a skip button"), SbAction.OFF to tr("Off"))
            val rows = ArrayList<Row>()
            rows += Row.Toggle(tr("SponsorBlock"), tr("Skips parts of YouTube videos that people marked with the SponsorBlock database (sponsor.ajay.app). Only the first 4 characters of a hash of the video's id are sent, never the id itself, and videos from your own folders are not looked up."), p.sponsorBlock, R.drawable.ic_skip) { p.sponsorBlock = it; reload() }
            if (p.sponsorBlock) {
                rows += Row.Header(tr("What to do with"))
                for (c in SbCategory.entries) {
                    val cur = acts.first { it.first == p.sbAction(c) }
                    rows += Row.Link(c.label, cur.second, iconOf(c)) { pick(c.label, acts, cur, { it.second }) { a -> p.setSbAction(c, a.first); reload() } }
                }
                rows += Row.Message(tr("The segments show as coloured parts of the progress bar. In music mode, non-music parts of music videos are skipped unless that is set to Off. The data is from SponsorBlock (CC BY-NC-SA 4.0)."))
            }
            show(rows)
        }
        "music" -> Screen(tr("Music")) { _ ->
            val p = app.prefs
            show(listOf(
                Row.Toggle(tr("Radio"), tr("When the queue ends, keep playing related songs"), p.autoplay, R.drawable.ic_radio) { p.autoplay = it },
                Row.Link(tr("Lyrics size"), LyricsPanel.label(p.lyricsSize), R.drawable.ic_lyrics) { LyricsPanel.pickSize(this@MainActivity) { reload() } },
                Row.Link(tr("Song cache"), tr("Songs you play are kept for offline replay: {0} of {1}", size(MediaCache.usedBytes(app)), size(p.cacheMb * 1048576L)), R.drawable.ic_storage) {
                    pick(tr("Song cache size (after restart)"), listOf(256, 512, 1024, 2048, 4096), p.cacheMb, { size(it * 1048576L) }) { p.cacheMb = it; reload() }
                },
                Row.Link(tr("Clear song cache"), null, R.drawable.ic_trash, chevron = false) { MediaCache.clear(app); reload() },
                Row.Message(tr("The visualizer and its options are in Now Playing: the gear next to the controls.")),
            ))
        }
        "home" -> Screen(tr("Home page")) { _ ->
            val p = app.prefs
            show(HomeSection.entries.map { sec -> Row.Toggle(sec.label, sec.detail, p.shows(sec), iconOf(sec)) { p.setShows(sec, it); stacks[0].firstOrNull()?.loaded = false } })
        }
        "downloads" -> Screen(tr("Downloads")) { _ ->
            val p = app.prefs
            show(listOf(
                Row.Link(tr("Video download quality"), tr("Up to {0}p, quality or data saving as chosen for the video player", p.dlVideoHeight), R.drawable.ic_video) {
                    pick(tr("Video download quality"), listOf(1080, 720, 480, 360, 240), p.dlVideoHeight, { "${it}p" }) { p.dlVideoHeight = it; reload() }
                },
                Row.Link(tr("Smart downloads"), if (p.smartCount == 0) tr("Off") else tr("Keeps {0} songs you are likely to want, refreshed twice a day", p.smartCount), R.drawable.ic_mix) { pickSmart() },
                Row.Toggle(tr("Download over Wi-Fi only"), tr("Waits while the network is metered (a phone hotspot usually is)"), p.dlWifiOnly, R.drawable.ic_wifi) { p.dlWifiOnly = it },
                Row.Link(tr("Delete all downloads"), tr("{0} items, {1}", app.downloads.all().size, size(app.downloads.totalBytes())), R.drawable.ic_trash, chevron = false) {
                    ThemedDialog(this@MainActivity).setMessage(tr("Delete all downloads and stop smart downloads and playlist sync?")).setPositiveButton(tr("Delete")) { _, _ ->
                        p.smartCount = 0; p.syncedPlaylists().keys.forEach { p.setSynced(it, null) }; app.downloads.removeAll(); reload()
                    }.setNegativeButton(tr("Cancel"), null).show()
                },
            ))
        }
        "remote" -> Screen(tr("Remote control")) { _ ->
            val p = app.prefs
            show(listOf<Row>(
                Row.Toggle(tr("Phone remote"), if (p.remoteHost) tr("On · pairing code {0} · {1}. A phone with NamiTube on the same Wi-Fi or hotspot controls what plays here", p.remoteCode, hostAddresses())
                    else tr("Let phones with NamiTube on the same Wi-Fi or hotspot control what plays here"), p.remoteHost, R.drawable.ic_remote) { on ->
                    p.remoteHost = on; if (on) app.remoteHost.start() else app.remoteHost.stop()
                    reload()
                },
            ) + if (p.remoteHost) listOf(Row.Link(tr("New pairing code"), tr("Unpairs all phones"), R.drawable.ic_key, chevron = false) { p.newRemoteCode(); reload() }) else listOf(
                Row.Link(tr("Control another device from this phone"), if (app.remote.paired) tr("{0} · send to device {1}", app.remote.carName, if (app.remote.sending) tr("on") else tr("off")) else tr("Find NamiTube on the other device and pair with its code"), R.drawable.ic_phone) { remoteMenu() },
            ))
        }
        "icons" -> iconsScreen()
        else -> Screen(tr("Support and about")) { _ ->
            val codecs = Codec.entries.map { app.caps.info(it) }
            show(listOf(
                Row.Header(tr("Support NamiTube")),
                Row.Link(tr("Buy me a coffee (PayPal)"), tr("One-time donation, any amount"), R.drawable.ic_coffee) { openUrl(PAYPAL) },
                Row.Link(tr("GitHub Sponsors"), tr("Monthly or one-time, through GitHub"), R.drawable.ic_heart) { openUrl(SPONSORS) },
                Row.Header(tr("About")),
                Row.Link(tr("NamiTube {0}", BuildConfig.VERSION_NAME), tr("Decoders: ") + codecs.joinToString("; ") { "${it.codec.label} ${it.text.replaceFirstChar { c -> c.lowercase() }}" }, R.drawable.ic_info, chevron = false),
                Row.Link(tr("Open-source licences"), tr("NamiTube is GPL-3.0; the libraries it includes"), R.drawable.ic_document) { push(licencesScreen()) },
            ))
        }
    }

    private fun iconsLine() = Icons.packs().firstOrNull { it.id == Icons.current }?.name.orEmpty().let { if (app.prefs.icons == Icons.THEME) tr("From the theme ({0})", it) else it }

    /** The icon packs, each shown with some of its icons; "From the theme" lets a theme bring its own. */
    private fun iconsScreen() = Screen(tr("Icons")) { _ ->
        val p = app.prefs
        fun use(id: String) { p.icons = id; Themes.useIcons(this@MainActivity); reopenSettings = "icons"; recreate() }
        val themed = Themes.cur.icons ?: if (Themes.cur.bevel) Icons.CLASSIC else Icons.DEFAULT
        show(listOf<Row>(Row.IconPack(tr("From the theme"), tr("What {0} is drawn for", Themes.base.name), themed, p.icons == Icons.THEME) { use(Icons.THEME) }) +
            Icons.packs().map { pack -> Row.IconPack(pack.name, pack.credit, pack.id, p.icons == pack.id) { use(pack.id) } })
    }

    /** What the app is made of and under which terms; the texts are in assets/licenses (most licences ask for them to ship). */
    private fun licencesScreen() = Screen(tr("Open-source licences")) { _ ->
        fun part(name: String, licence: String, file: String) = Row.Link(name, licence, R.drawable.ic_document) {
            val text = assets.open("licenses/$file.txt").bufferedReader().use { it.readText() }
            ThemedDialog(this@MainActivity).setTitle(name).setMessage(text).setPositiveButton(tr("Close"), null).show()
        }
        show(listOf(
            part("NamiTube, NewPipeExtractor", "GPL-3.0", "gpl-3.0"),
            part("Solar icons by 480 Design, converted", "CC BY 4.0", "cc-by-4.0"),
            part("Phosphor icons", "MIT", "phosphor"),
            part("Lucide icons", "ISC, MIT", "lucide"),
            part("Lexend Deca font", "SIL Open Font License 1.1", "ofl-lexend"),
            part("FFmpeg (audio decoders), projectM", "LGPL 2.1", "lgpl-2.1"),
            part("projectm-eval, hlslparser, GLM, SOIL2", "MIT, public domain", "projectm-parts"),
            part("dav1d", "BSD 2-Clause", "dav1d"),
            part("libvpx", "BSD 3-Clause", "libvpx"),
            part("Protocol Buffers", "BSD 3-Clause", "protobuf"),
            part("jsoup", "MIT", "jsoup"),
            part("Rhino", "MPL 2.0", "mpl-2.0"),
            part("AndroidX, Media3, Kotlin, libc++, OkHttp, Okio, Coil, ZXing, Guava, nanojson, Material Symbols", "Apache 2.0", "apache-2.0"),
        ))
    }

    // ================================================================ themes: installed, store, repositories, own colours

    /** Installed themes by category (like wallpaper categories), with the plain look, the store and the .zip import. */
    private fun themesScreen() = Screen(tr("Theme")) { _ ->
        onResume = { reload() }
        withContext(Dispatchers.IO) { Themes.cleanup(this@MainActivity) }
        val p = app.prefs
        val groups = Themes.byCategory(this@MainActivity)
        val rows = mutableListOf<Row>()
        rows += Row.Link(tr("Icons"), iconsLine(), R.drawable.ic_icons) { push(iconsScreen()) }
        rows += Row.Header(tr("Themes"))
        rows += Row.Link(tr("NamiTube (default)"), if (p.theme == Theme.DEFAULT.id) tr("In use") else tr("The plain look"), R.drawable.ic_star) { useTheme(Theme.DEFAULT.id) }
        for ((cat, items) in groups) {
            rows += Row.Link(tr(cat), themeCount(items.size) + if (items.any { it.first == p.theme }) " · " + tr("In use") else "", R.drawable.ic_folder) { push(themeCategoryScreen(cat)) }
        }
        if (groups.isEmpty()) rows += Row.Message(tr("No other themes yet. Get some from a theme repository."))
        rows += Row.Header(tr("Add themes"))
        rows += Row.Link(tr("Get more themes"), tr("Download from a theme repository"), R.drawable.ic_download) { push(themeStoreScreen()) }
        // your own themes: a .zip with theme.json, fonts and pictures (THEMES.md in the source explains the format)
        rows += Row.Link(tr("Import a theme (.zip)…"), tr("A theme file from your device"), R.drawable.ic_add) { importTheme.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        show(rows)
    }

    private fun themeCategoryScreen(cat: String) = Screen(tr(cat)) { _ ->
        onResume = { reload() }
        val p = app.prefs
        val items = Themes.byCategory(this@MainActivity).firstOrNull { it.first == cat }?.second.orEmpty()
        show(items.map { (id, name) ->
            val prev = Themes.preview(this@MainActivity, id)
            val by = Themes.author(this@MainActivity, id)
            Row.Link(name, listOfNotNull(by.ifEmpty { null }, if (id == p.theme) tr("In use") else null).joinToString(" · ").ifEmpty { null }, if (prev == null) R.drawable.ic_star else 0, image = prev, square = true, onLong = { removeTheme(id, name) }) { useTheme(id) }
        } + Row.Message(tr("Tap a theme to use it, press and hold to remove it.")))
    }

    private fun removeTheme(id: String, name: String) {
        ThemedDialog(this).setMessage(tr("Remove the theme “{0}”?", name)).setPositiveButton(tr("Remove")) { _, _ ->
            val was = app.prefs.theme == id
            Themes.remove(this, id)
            if (was) { app.prefs.theme = Themes.cur.id; reopenSettings = "look"; recreate() } else top.reload()
        }.setNegativeButton(tr("Cancel"), null).show()
    }

    /** The version of a store theme that is installed (0 when it came from a .zip), or null when it isn't. */
    private fun installedVersion(e: SkinEntry): Int? {
        val id = Themes.storeId(this, e.id, e.name, e.author)
        return Themes.source(this, id)?.second ?: if (Themes.installedDir(this, id).isDirectory) 0 else null
    }

    /** What the theme repositories offer, by category; a category opens the themes in it. */
    private fun themeStoreScreen() = Screen(tr("Get more themes")) { force ->
        refreshable = true
        onResume = { reload() }
        show(Row.Loading)
        val repos = app.prefs.themeRepos
        val all = mutableListOf<SkinEntry>(); val errors = mutableListOf<Pair<String, String>>()
        for (r in repos) runCatching { app.skins.entries(r, force) }.onSuccess { all += it }.onFailure { errors += SkinStore.label(r) to (it.message ?: it.javaClass.simpleName) }
        val rows = mutableListOf<Row>()
        if (repos.isEmpty()) rows += Row.Message(tr("No theme repository added. Add one below."))
        for ((name, why) in errors) rows += Row.Message(tr("Could not read {0}: {1}", name, why), tr("Try again")) { reload(true) }
        for ((cat, list) in SkinStore.dedupe(all).groupBy { it.category }.toSortedMap(compareBy({ it == Themes.OTHER }, { it.lowercase() }))) {
            val have = list.count { installedVersion(it) != null }
            rows += Row.Link(tr(cat), themeCount(list.size) + if (have > 0) " · " + tr("{0} installed", have) else "", R.drawable.ic_folder) { push(storeCategoryScreen(cat, list)) }
        }
        rows += Row.Header(tr("Repositories"))
        rows += Row.Link(tr("Theme repositories"), tr("{0} added", repos.size), R.drawable.ic_add) { push(reposScreen()) }
        show(rows)
    }

    private fun storeCategoryScreen(cat: String, list: List<SkinEntry>) = Screen(tr(cat)) { _ ->
        onResume = { reload() }
        val sameName = list.groupingBy { it.name.lowercase() }.eachCount()
        show(list.sortedWith(compareBy({ it.name.lowercase() }, { it.author.lowercase() })).map { e ->
            val have = installedVersion(e)
            val state = when { have == null -> null; have < e.version -> tr("Update available"); else -> tr("Installed") }
            // two themes with one name are told apart by their creator, right in the title
            val title = if (sameName[e.name.lowercase()]!! > 1 && e.author.isNotEmpty()) "${e.name} (${e.author})" else e.name
            Row.Link(title, listOfNotNull(e.author.ifEmpty { null }, formatSize(e.size), state).joinToString(" · "), if (e.preview == null) R.drawable.ic_star else 0, image = e.preview, square = true) { skinDialog(e, have) }
        })
    }

    private fun themeCount(n: Int) = if (n == 1) tr("1 theme") else tr("{0} themes", n)

    private fun formatSize(b: Long) = if (b >= 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1, b / 1000)} KB"

    private fun skinDialog(e: SkinEntry, have: Int?) {
        val update = have != null && have < e.version
        val msg = listOfNotNull(e.description.ifEmpty { null }, tr("By {0} · licence {1}", e.author.ifEmpty { "?" }, e.license.ifEmpty { "?" }),
            tr("{0} · from {1}", formatSize(e.size), SkinStore.label(e.repo)),
            e.created.takeIf { it.isNotEmpty() }?.let { tr("Created {0}", it) }).joinToString("\n\n")
        val d = ThemedDialog(this).setTitle(if (e.author.isNotEmpty()) "${e.name} · ${e.author}" else e.name).setMessage(msg).setNegativeButton(tr("Cancel"), null)
        if (have != null && !update) d.setPositiveButton(tr("Use")) { _, _ -> useTheme(Themes.storeId(this, e.id, e.name, e.author)) }
        else d.setPositiveButton(if (update) tr("Update and use") else tr("Install and use")) { _, _ -> installSkin(e, true) }.setNeutralButton(if (update) tr("Update") else tr("Install")) { _, _ -> installSkin(e, false) }
        d.show()
    }

    private fun installSkin(e: SkinEntry, use: Boolean) {
        Toast.makeText(this, tr("Downloading “{0}”…", e.name), Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            runCatching {
                val zip = app.skins.download(e); val prev = app.skins.preview(e)
                withContext(Dispatchers.IO) { Themes.importStream(this@MainActivity, zip.inputStream(), Themes.storeId(this@MainActivity, e.id, e.name, e.author)).also { Themes.writeSource(this@MainActivity, it, e.repo, e.version, prev, e.author) } }
            }.onSuccess { id ->
                if (use) useTheme(id) else { Toast.makeText(this@MainActivity, tr("Installed “{0}”", e.name), Toast.LENGTH_SHORT).show(); top.reload() }
            }.onFailure { Toast.makeText(this@MainActivity, tr("Could not install the theme: {0}", it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show() }
        }
    }

    private fun reposScreen() = Screen(tr("Theme repositories")) { _ ->
        val repos = app.prefs.themeRepos
        val rows = mutableListOf<Row>()
        for (r in repos) rows += Row.Link(SkinStore.label(r), r, R.drawable.ic_folder) {
            ThemedDialog(this@MainActivity).setTitle(SkinStore.label(r)).setMessage(tr("Remove this repository? Themes you installed from it stay.")).setPositiveButton(tr("Remove")) { _, _ ->
                app.prefs.themeRepos = app.prefs.themeRepos - r; reload()
            }.setNegativeButton(tr("Cancel"), null).show()
        }
        rows += Row.Link(tr("Add a repository"), tr("An address, or a GitHub repository (github.com/name/repository)"), R.drawable.ic_add) { addRepo() }
        if (repos.isNotEmpty()) rows += Row.Link(tr("Share repositories"), tr("Choose some and show them as a QR code for someone else to scan"), R.drawable.ic_share) { shareRepos() }
        rows += Row.Message(tr("A theme holds only colours, fonts and pictures and can't run code. Still, add only repositories you trust: their names and pictures show in the app."))
        show(rows)
    }

    private fun readQr(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { QrCode.decode(this@MainActivity, uri) }.getOrNull() }
            if (text == null) Toast.makeText(this@MainActivity, tr("No QR code found in that picture"), Toast.LENGTH_LONG).show() else importRepos(text.trim())
        }
    }

    /** What a scanned QR code holds: one address goes to the add dialog to check; a shared list asks once, and what is already added is skipped. */
    private fun importRepos(text: String) {
        val found = RepoShare.parse(text)
        if (found.isEmpty()) { addRepo(text); return }
        val fresh = RepoShare.fresh(found, app.prefs.themeRepos)
        when {
            fresh.isEmpty() -> Toast.makeText(this, tr("Already added"), Toast.LENGTH_SHORT).show()
            fresh.size == 1 && found.size == 1 -> addRepo(fresh[0])
            else -> ThemedDialog(this).setTitle(tr("Add {0} repositories?", fresh.size))
                .setMessage(fresh.joinToString("\n") { SkinStore.label(it) } + if (found.size > fresh.size) "\n\n" + tr("{0} already added", found.size - fresh.size) else "")
                .setPositiveButton(tr("Add")) { _, _ -> addAll(fresh) }.setNegativeButton(tr("Cancel"), null).show()
        }
    }

    private fun addAll(urls: List<String>) {
        lifecycleScope.launch {
            var added = 0; var failed = 0
            for (u in urls) {
                if (u in app.prefs.themeRepos) continue
                if (runCatching { app.skins.entries(u, true) }.isSuccess) { app.prefs.themeRepos = app.prefs.themeRepos + u; added++ } else failed++
            }
            Toast.makeText(this@MainActivity, tr("Added {0} repositories", added) + if (failed > 0) " · " + tr("{0} could not be read", failed) else "", Toast.LENGTH_LONG).show()
            top.reload()
        }
    }

    /** Pick some of the added repositories and show them as one QR code (also sendable as a picture). */
    private fun shareRepos() {
        val repos = app.prefs.themeRepos
        val on = BooleanArray(repos.size) { true }
        ThemedDialog(this).setTitle(tr("Share repositories"))
            .setMultiChoiceItems(repos.map { SkinStore.label(it) }.toTypedArray(), on) { _, i, v -> on[i] = v }
            .setPositiveButton(tr("Show QR code")) { _, _ ->
                val chosen = repos.filterIndexed { i, _ -> on[i] }
                if (chosen.isEmpty()) Toast.makeText(this, tr("Choose at least one repository"), Toast.LENGTH_SHORT).show() else showRepoQr(chosen)
            }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun showRepoQr(chosen: List<String>) {
        val bmp = QrCode.encode(RepoShare.encode(chosen))
        if (bmp == null) { Toast.makeText(this, tr("Too many repositories for one QR code: choose fewer"), Toast.LENGTH_LONG).show(); return }
        val side = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) - dp(96)
        val image = ImageView(this).apply { setImageBitmap(bmp); layoutParams = LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER_HORIZONTAL }; scaleType = ImageView.ScaleType.FIT_CENTER }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0); addView(image) }
        ThemedDialog(this).setTitle(tr("Scan to add {0} repositories", chosen.size)).setView(box)
            .setPositiveButton(tr("Send as picture")) { _, _ -> sendQr(bmp) }.setNegativeButton(tr("Close"), null).show()
    }

    private fun sendQr(bmp: android.graphics.Bitmap) {
        val dir = java.io.File(cacheDir, "qr").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = java.io.File(dir, "repositories.png")
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Send as picture")))
    }

    private fun scanQr() {
        Menus.show(this, tr("Scan a QR code"), listOf(
            MenuItem(R.drawable.ic_image, tr("Choose an image")) { qrFromFile.launch("image/*") },
            MenuItem(R.drawable.ic_search, tr("Take a photo")) {
                val dir = java.io.File(cacheDir, "qr").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", java.io.File(dir, "scan.jpg"))
                qrPhoto = uri
                try { qrFromCamera.launch(uri) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, tr("No camera app available"), Toast.LENGTH_LONG).show() }
            }))
    }

    private fun addRepo(prefill: String = "") {
        val field = EditText(this).apply { hint = "https://…/index.json"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(); setTextColor(col(R.color.text)); setHintTextColor(col(R.color.muted)); typeface = Themes.regular; setText(prefill) }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        ThemedDialog(this).setTitle(tr("Add a repository")).setView(box).setPositiveButton(tr("Add")) { _, _ ->
            val url = SkinStore.indexUrl(field.text.toString())
            if (url == null) { Toast.makeText(this, tr("That is not a usable address (https://… or github.com/name/repository)"), Toast.LENGTH_LONG).show(); return@setPositiveButton }
            if (url in app.prefs.themeRepos) { Toast.makeText(this, tr("Already added"), Toast.LENGTH_SHORT).show(); return@setPositiveButton }
            lifecycleScope.launch {
                runCatching { app.skins.entries(url, true) }.onSuccess { l ->
                    app.prefs.themeRepos = app.prefs.themeRepos + url
                    Toast.makeText(this@MainActivity, tr("Added: {0} themes", l.size), Toast.LENGTH_SHORT).show(); top.reload()
                }.onFailure { Toast.makeText(this@MainActivity, tr("Could not read the repository: {0}", it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show() }
            }
        }.setNeutralButton(tr("Scan QR code…")) { _, _ -> scanQr() }.setNegativeButton(tr("Cancel"), null).show()
    }

    private val palette = intArrayOf(
        0x000000, 0x121212, 0x1E1E1E, 0x2B2B2B, 0x444444, 0x888888, 0xC0C0C0, 0xFFFFFF,
        0x0A1030, 0x0B3D91, 0x1565C0, 0x19B5A5, 0x2E7D32, 0x8BC34A, 0xFFEB3B, 0xFF9800,
        0xE53935, 0xC2185B, 0x7B1FA2, 0x4527A0, 0x5D4037, 0xF6F3EC, 0xFFD1DC, 0xE0F7FA,
    )

    /** A colour to choose: a few dozen swatches and a #RRGGBB field. [onPick] gets the colour, or null for "back to the theme's own". */
    private fun pickColor(title: String, current: Int?, onPick: (Int?) -> Unit) {
        var chosen = current?.let { it and 0xFFFFFF }
        val field = EditText(this).apply {
            hint = "#RRGGBB"; setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(7)); typeface = Themes.regular
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; setTextColor(col(R.color.text)); setHintTextColor(col(R.color.muted))
            setText(chosen?.let { "#%06X".format(it) } ?: "")
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val swatches = ArrayList<Pair<View, Int>>()
        fun mark() = swatches.forEach { (v, c) -> v.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFF000000.toInt() or c); cornerRadius = dp(8).toFloat(); setStroke(if (c == chosen) dp(3) else dp(1), if (c == chosen) col(R.color.accent) else col(R.color.muted))
        } }
        for (rowColors in palette.toList().chunked(8)) {
            val row = LinearLayout(this)
            for (c in rowColors) {
                val v = View(this).apply { isFocusable = true; isClickable = true; contentDescription = "#%06X".format(c); setOnClickListener { chosen = c; field.setText("#%06X".format(c)); mark() } }
                row.addView(v, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }); swatches += v to c
            }
            box.addView(row)
        }
        mark()
        box.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        ThemedDialog(this).setTitle(title).setView(box).setPositiveButton(tr("OK")) { _, _ ->
            val v = runCatching { android.graphics.Color.parseColor(field.text.toString().trim().let { if (it.startsWith("#")) it else "#$it" }) }.getOrNull()
            if (v == null) Toast.makeText(this, tr("That is not a colour (use #RRGGBB)"), Toast.LENGTH_SHORT).show() else onPick(v)
        }.setNeutralButton(tr("Back to the theme's own")) { _, _ -> onPick(null) }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun iconOf(s: HomeSection) = when (s) {
        HomeSection.SHORTS -> R.drawable.ic_phone; HomeSection.MUSIC -> R.drawable.ic_music; HomeSection.PODCASTS -> R.drawable.ic_lyrics
        HomeSection.LIVE -> R.drawable.ic_radio; HomeSection.GAMING -> R.drawable.ic_game
    }

    private fun iconOf(c: SbCategory) = when (c) {
        SbCategory.SPONSOR -> R.drawable.ic_money; SbCategory.SELFPROMO -> R.drawable.ic_megaphone; SbCategory.INTERACTION -> R.drawable.ic_bell
        SbCategory.INTRO -> R.drawable.ic_clapper; SbCategory.OUTRO -> R.drawable.ic_flag; SbCategory.PREVIEW -> R.drawable.ic_eye
        SbCategory.FILLER -> R.drawable.ic_chat; SbCategory.MUSIC -> R.drawable.ic_music
    }

    private fun pickQuality(done: () -> Unit) = Menus.choose(this, tr("Quality or data saving"), listOf(false, true), app.prefs.dataSaver, { saver ->
        val name = qualityName(saver)
        SpannableString("$name\n${qualityDetail(saver)}").apply {
            setSpan(RelativeSizeSpan(0.78f), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(col(R.color.muted)), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }) { app.prefs.dataSaver = it; done() }

    // ================================================================ remote control (phone side; the car side is RemoteHost)

    /** "Send to car" is on and the car answers; otherwise taps play on this phone as usual. */
    private val toCar get() = app.remote.sending && app.remote.reachable.value

    private fun carCommand(op: String) = app.remote.send(op) { err -> err?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() } }

    private fun sendToCar(list: List<VideoItem>, index: Int, music: Boolean) {
        val v = list.getOrNull(index) ?: return
        app.remote.play(list, index, music) { err ->
            if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
            else Toast.makeText(this, tr("Playing in {0}: {1}", app.remote.carName, v.title), Toast.LENGTH_SHORT).show()
        }
    }

    /** The mini player shows the car while "send to car" is on. */
    private fun carMini() {
        barRemote.setImageDrawable(tinted(R.drawable.ic_remote, col(R.color.accent)))
        val s = app.remote.state.value
        mini.visibility = View.VISIBLE
        if (s == null || s.idle) {
            miniTitle.text = app.remote.carName
            miniSub.text = if (s == null) tr("Connecting… (same Wi-Fi or hotspot, phone remote on there)") else tr("Nothing playing · what you pick here plays on the other device")
            miniArt.tag = null; miniArt.setImageDrawable(tinted(R.drawable.ic_remote, col(R.color.muted)))
            return
        }
        val it = s.item!!
        miniTitle.text = it.title; miniSub.text = "${app.remote.carName} · ${it.channel}"
        if (miniArt.tag != it.id) { miniArt.tag = it.id; miniArt.load(it.thumb ?: "https://i.ytimg.com/vi/${it.id}/mqdefault.jpg") }
        miniPlaying(s.playing)
    }

    private fun remoteMenu() {
        val r = app.remote
        if (app.prefs.remoteHost && !r.sending) return hostInfo()
        if (!r.paired) return connectCar()
        Menus.show(this, r.carName, listOf(
            MenuItem(R.drawable.ic_remote, tr("Open the remote")) { if (!r.sending) r.sending = true; updateMini(); RemoteActivity.open(this) },
            MenuItem(R.drawable.ic_share, tr("Send to device: {0}", if (r.sending) tr("on") else tr("off")), checked = r.sending) { r.sending = !r.sending; updateMini(); stacks.getOrNull(tab)?.lastOrNull()?.takeIf { it.title == tr("Settings") }?.reload() },
            MenuItem(R.drawable.ic_add, tr("Connect to another device")) { connectCar() },
            MenuItem(R.drawable.ic_link_off, tr("Forget {0}", r.carName)) { r.forget(); updateMini(); if (!mode && !MusicService.running) mini.visibility = View.GONE },
        ))
    }

    /** On the car: the code and address a phone needs. */
    private fun hostInfo() {
        val p = app.prefs
        ThemedDialog(this).setTitle(tr("Phone remote is on"))
            .setMessage(tr("Pairing code: {0}\n\nAddress: {1}\n\nOn the phone: NamiTube → remote button → choose this device → enter the code. Both on the same Wi-Fi or the phone's hotspot.", p.remoteCode, hostAddresses()))
            .setPositiveButton(tr("Close"), null)
            .setNeutralButton(tr("New code")) { _, _ -> p.newRemoteCode(); hostInfo() }
            .setNegativeButton(tr("Control a device")) { _, _ -> connectCar() }.show()
    }

    private fun connectCar() {
        val wait = ThemedDialog(this).setTitle(tr("Looking for NamiTube…")).setMessage(tr("Searching this Wi-Fi or hotspot for a device with “Phone remote” on (Settings on that device).")).setNegativeButton(tr("Cancel"), null).show()
        lifecycleScope.launch {
            val cars = app.remote.discover()
            if (!wait.isShowing) return@launch
            wait.dismiss()
            Menus.show(this@MainActivity, if (cars.isEmpty()) tr("No device found") else tr("Choose the device"),
                cars.map { c -> MenuItem(R.drawable.ic_remote, "${c.name}\n${c.host}") { askCode(c) } } + MenuItem(R.drawable.ic_add, tr("Enter the address…")) { askAddress() })
        }
    }

    private fun askAddress() {
        val f = EditText(this).apply { hint = "192.168.43.120"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        ThemedDialog(this).setTitle(tr("Address of the device")).setMessage(tr("Shown on that device under Settings → Remote control")).setView(f).setPositiveButton(tr("Next")) { _, _ ->
            val a = f.text.toString().trim(); if (a.isEmpty()) return@setPositiveButton
            val host = a.substringBefore(':'); val port = a.substringAfter(':', "").toIntOrNull() ?: io.github.dhiegosilva.namitube.remote.Wire.PORT
            lifecycleScope.launch {
                val car = withContext(Dispatchers.IO) { app.remote.hello(host, port) }
                if (car == null) Toast.makeText(this@MainActivity, tr("No NamiTube answers at {0}:{1}", host, port), Toast.LENGTH_LONG).show() else askCode(car)
            }
        }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun askCode(car: io.github.dhiegosilva.namitube.remote.RemoteClient.Car) {
        val f = EditText(this).apply { hint = "1234"; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
        ThemedDialog(this).setTitle(tr("Pairing code")).setMessage(tr("The 4 digits shown in {0}: Settings → Remote control", car.name)).setView(f).setPositiveButton(tr("Pair")) { _, _ ->
            lifecycleScope.launch {
                val err = app.remote.pair(car, f.text.toString())
                if (err != null) { Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show(); return@launch }
                Toast.makeText(this@MainActivity, tr("Paired with {0}. What you pick now plays there", car.name), Toast.LENGTH_LONG).show()
                updateMini(); stacks.getOrNull(tab)?.lastOrNull()?.takeIf { it.title == tr("Settings") }?.reload()
            }
        }.setNegativeButton(tr("Cancel"), null).show()
    }

    /** IPv4 addresses of this device (what a phone types if discovery finds nothing). */
    private fun hostAddresses(): String = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>().joinToString(", ") { "${it.hostAddress}:${app.remoteHost.port}" }
    }.getOrDefault("").ifEmpty { tr("no network") }

    /** Switch theme and rebuild the screens (colours are read while views are made). */
    private fun useTheme(id: String) {
        if (!Themes.select(this, id)) { Toast.makeText(this, tr("That theme could not be read"), Toast.LENGTH_LONG).show(); return }
        app.prefs.theme = id
        reopenSettings = "look"
        recreate()
    }

    private fun <T> pick(title: String, opts: List<T>, current: T, name: (T) -> CharSequence, done: (T) -> Unit) { Menus.choose(this, title, opts, current, name, done = done) }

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

    private fun download(v: VideoItem, video: Boolean) {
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
            .setPositiveButton(tr("Sign out")) { _, _ -> app.auth.signOut(); resetAll() }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun signIn() = Dialogs.signIn(this) { resetAll() }

    private fun openUrl(u: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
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

private const val MB_PER_SONG = 4.8
