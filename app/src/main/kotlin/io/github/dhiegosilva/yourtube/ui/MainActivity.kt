package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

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
import coil.load
import io.github.dhiegosilva.yourtube.download.DownloadService
import io.github.dhiegosilva.yourtube.download.DownloadStore
import io.github.dhiegosilva.yourtube.download.SmartDownloads
import io.github.dhiegosilva.yourtube.music.MediaCache
import io.github.dhiegosilva.yourtube.music.MusicClient
import io.github.dhiegosilva.yourtube.music.MusicService
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.BufferPreset
import io.github.dhiegosilva.yourtube.HomeSection
import io.github.dhiegosilva.yourtube.BuildConfig
import io.github.dhiegosilva.yourtube.Prefs
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import io.github.dhiegosilva.yourtube.AppMode
import io.github.dhiegosilva.yourtube.R
import io.github.dhiegosilva.yourtube.player.PlayLog
import io.github.dhiegosilva.yourtube.yt.Channel
import io.github.dhiegosilva.yourtube.yt.Codec
import io.github.dhiegosilva.yourtube.yt.PlaylistEntry
import io.github.dhiegosilva.yourtube.yt.Resolver
import io.github.dhiegosilva.yourtube.yt.SbAction
import io.github.dhiegosilva.yourtube.yt.SbCategory
import io.github.dhiegosilva.yourtube.yt.TabPage
import io.github.dhiegosilva.yourtube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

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
    private lateinit var navBar: LinearLayout
    private val nav = ArrayList<Triple<ImageView, TextView, IntArray>>()
    private var tab = 0
    private val stacks = List(3) { ArrayList<Screen>() }
    private val top get() = stacks[tab].last()
    private val music by lazy { MusicClient(this) }
    private val appMode get() = app.prefs.appMode
    private val mode get() = appMode == AppMode.MUSIC    // music mode
    private val local get() = appMode == AppMode.LOCAL   // Local Media: files from folders the user added
    private lateinit var toggle: LinearLayout
    private val segs = ArrayList<Pair<TextView, AppMode>>()
    /** Phone width (or a narrow window): the mode switch shows icons only and the "YourTube" title is hidden. */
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
    private lateinit var mini: LinearLayout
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
        var selected: String? = null            // Subscriptions: the chosen channel
        var query = ""                          // search: the submitted text
        var results: List<Row>? = null          // search: results to return to after editing the text
        var suggesting = false
        var channel: Channel? = null            // a channel page: the search box then searches inside this channel
        var scope: Channel? = null              // search: only inside this channel
        var watchDownloads = false              // rebuilt while downloads progress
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
        }
    }

    // ================================================================ layout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(screenBg()) }
        root.addView(topBar(), LinearLayout.LayoutParams(-1, dp(56)))
        content = FrameLayout(this); root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(miniPlayer(), LinearLayout.LayoutParams(-1, dp(60)))
        navBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navBar.addView(View(this).apply { setBackgroundColor(col(R.color.divider)) }, LinearLayout.LayoutParams(-1, 1))
        navBar.addView(bottomNav(), LinearLayout.LayoutParams(-1, dp(56)))
        root.addView(navBar, LinearLayout.LayoutParams(-1, -2))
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

    override fun onStart() { super.onStart(); if (mode || MusicService.running) hookMini(); app.remote.open(); updateMini() }
    override fun onStop() { music.controller?.removeListener(miniListener); miniHooked = false; music.release(); app.remote.close(); super.onStop() }

    private fun hookMini() = music.connect { c -> if (!miniHooked) { c.addListener(miniListener); miniHooked = true }; updateMini() }

    private fun miniPlayer(): View {
        mini = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(col(R.color.card)); setPadding(dp(10), 0, dp(4), 0); visibility = View.GONE
            isClickable = true; background = selectable(); setBackgroundColor(col(R.color.card))
            setOnClickListener { if (miniCar) RemoteActivity.open(this@MainActivity) else startActivity(Intent(this@MainActivity, NowPlayingActivity::class.java)) }
        }
        miniArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.bg), dp(6)); clipToOutline = true }
        mini.addView(miniArt, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        miniTitle = text(15f); miniSub = text(12.5f, col(R.color.muted)); col.addView(miniTitle); col.addView(miniSub)
        mini.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        miniPlay = icon(R.drawable.ic_play, tr("Play or pause")) { if (miniCar) carCommand("toggle") else music.controller?.let { if (it.isPlaying) it.pause() else it.play() } }
        mini.addView(miniPlay, LinearLayout.LayoutParams(dp(52), dp(52)))
        mini.addView(icon(R.drawable.ic_next, tr("Next")) { if (miniCar) carCommand("next") else music.controller?.seekToNext() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        return mini
    }

    private var logoMoving = false

    /** While music plays a theme may show its moving logo (logo_playing) in the top bar in place of the still one. */
    private fun movingLogo(on: Boolean) {
        if (!::barLogo.isInitialized || on == logoMoving) return
        val still = Themes.logo(this) ?: return
        if (on) {
            val d = Themes.logoPlaying(this) ?: return
            logoMoving = true; barLogo.setImageDrawable(d); (d as? android.graphics.drawable.AnimatedImageDrawable)?.start()
        } else { logoMoving = false; barLogo.setImageBitmap(still) }
    }

    private fun updateMini() {
        movingLogo(music.controller?.isPlaying == true)
        miniCar = app.remote.sending && (app.remote.reachable.value || music.controller?.currentMediaItem == null)
        if (miniCar) return carMini()
        barRemote.setImageDrawable(tinted(R.drawable.ic_remote, barIconInk))
        val c = music.controller; val m = c?.currentMediaItem
        if (c == null || m == null) { mini.visibility = View.GONE; return }
        mini.visibility = View.VISIBLE
        miniTitle.text = m.mediaMetadata.title; miniSub.text = m.mediaMetadata.artist
        if (miniArt.tag != m.mediaId) { miniArt.tag = m.mediaId; miniArt.load(m.mediaMetadata.artworkUri) }
        miniPlaying(c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING))
    }

    private fun miniPlaying(playing: Boolean) {
        miniPlay.setImageDrawable(tinted(if (playing) R.drawable.ic_pause else R.drawable.ic_play))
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
        val bar = FrameLayout(this).apply { background = Themes.bar() }
        barNormal = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        barBack = barIcon(R.drawable.ic_back, tr("Back")) { back() }
        // a theme's logo (its own lettering of the name) takes the place of the icon and the title
        val logo = Themes.logo(this)
        themeLogo = logo != null
        barLogo = ImageView(this).apply { if (logo != null) { setImageBitmap(logo); scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true } else setImageResource(R.drawable.ic_logo) }
        barTitle = text(20f, barInk, bold = true)
        barGear = barIcon(R.drawable.ic_settings, tr("Settings")) { push(settingsScreen()) }
        barNormal.addView(barBack, LinearLayout.LayoutParams(dp(52), dp(52)))
        barNormal.addView(barLogo, if (logo != null) LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10); rightMargin = dp(8) }
            else LinearLayout.LayoutParams(dp(28), dp(28)).apply { leftMargin = dp(12); rightMargin = dp(8) })
        barNormal.addView(barTitle, LinearLayout.LayoutParams(0, -2, 1f))
        toggle = LinearLayout(this).apply { background = rounded(col(R.color.card), dp(19)); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        for ((m, res) in listOf(AppMode.VIDEO to R.drawable.ic_video, AppMode.MUSIC to R.drawable.ic_music, AppMode.LOCAL to R.drawable.ic_folder)) {
            val v = text(14f, bold = true).apply {
                gravity = Gravity.CENTER; compoundDrawablePadding = dp(6); isClickable = true; contentDescription = m.label
                setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(res), null, null, null); setOnClickListener { setMode(m) }
            }
            segs += v to m; toggle.addView(v, LinearLayout.LayoutParams(-2, -1))
        }
        barNormal.addView(toggle, LinearLayout.LayoutParams(-2, dp(38)).apply { rightMargin = dp(6) })
        barRemote = barIcon(R.drawable.ic_remote, tr("Car remote")) { remoteMenu() }
        barNormal.addView(barRemote, LinearLayout.LayoutParams(dp(48), dp(52)))
        barNormal.addView(barIcon(R.drawable.ic_search, tr("Search")) { openSearch() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        barNormal.addView(barGear, LinearLayout.LayoutParams(dp(52), dp(52)))
        bar.addView(barNormal, FrameLayout.LayoutParams(-1, -1))

        barSearch = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(8), 0); visibility = View.GONE }
        field = EditText(this).apply {
            typeface = Themes.regular
            hint = hint(); setTextColor(col(R.color.text)); setHintTextColor(col(R.color.muted)); textSize = 17f; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = Themes.field(this@MainActivity, dp(20)); setPadding(dp(16), 0, dp(44), 0)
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
        val row = LinearLayout(this).apply { if (Themes.cur.bevel) { background = BevelDrawable(col(R.color.card)); setPadding(dp(4), dp(5), dp(4), dp(4)) } else setBackgroundColor(col(R.color.bg)) }
        tabDefs().forEachIndexed { i, (name, on, off) ->
                val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = selectable(); isClickable = true; isFocusable = true; contentDescription = name; setOnClickListener { selectTab(i) } }
                val img = ImageView(this); val label = text(11.5f).apply { text = name; gravity = Gravity.CENTER }
                item.addView(img, LinearLayout.LayoutParams(dp(26), dp(26))); item.addView(label, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
                row.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
                nav += Triple(img, label, intArrayOf(on, off))
            }
        return row
    }

    private fun tabDefs() = listOf(
        if (local) Triple(tr("Folders"), R.drawable.ic_folder, R.drawable.ic_folder) else Triple(tr("Home"), R.drawable.ic_home, R.drawable.ic_home_outline),
        when (appMode) { AppMode.MUSIC -> Triple(tr("Downloads"), R.drawable.ic_download, R.drawable.ic_download); AppMode.LOCAL -> Triple(tr("Recent"), R.drawable.ic_history, R.drawable.ic_history); else -> Triple(tr("Subscriptions"), R.drawable.ic_subs, R.drawable.ic_subs) },
        Triple(tr("You"), R.drawable.ic_you, R.drawable.ic_you))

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
            else -> youScreen()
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
        content.removeAllViews(); (s.view.parent as? ViewGroup)?.removeView(s.view); content.addView(s.view, FrameLayout.LayoutParams(-1, -1))
        if (!s.loaded) s.reload() else s.onResume?.invoke() ?: s.adapter.notifyDataSetChanged()
        val defs = tabDefs()
        nav.forEachIndexed { k, (img, label, _) ->
            val on = k == tab; val col = col(if (on) R.color.text else R.color.muted)
            img.setImageDrawable(tinted(if (on) defs[k].second else defs[k].third, if (themeHasIconColour()) iconCol().let { if (on) it else androidx.core.graphics.ColorUtils.setAlphaComponent(it, 150) } else col)); label.setTextColor(col); label.text = defs[k].first
            if (Themes.cur.bevel) (label.parent as View).background = android.graphics.drawable.InsetDrawable(BevelDrawable(col(R.color.card), sunken = on), dp(2))
            (label.parent as View).contentDescription = defs[k].first
        }
        for ((v, m) in segs) {
            val sel = m == appMode
            v.text = if (narrow) "" else m.label
            v.compoundDrawablePadding = if (narrow) 0 else dp(6)
            v.setPadding(dp(if (narrow) 11 else 12), 0, dp(if (narrow) 11 else 14), 0)
            v.background = if (sel) Themes.selected(this, dp(16)) else null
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
            barTitle.text = if (root) (if (narrow) "" else "YourTube") else s.title
            barTitle.visibility = if (root && themeLogo) View.GONE else View.VISIBLE
            barGear.visibility = if (tab == 2 && root) View.VISIBLE else View.GONE
            toggle.visibility = if (root) View.VISIBLE else View.GONE
        }
    }

    /** Rebuild every tab, e.g. after signing in or out. */
    private fun resetAll(home: Boolean = false) { app.repo.clear(); stacks.forEach { st -> st.forEach { it.job?.cancel() }; st.clear() }; val t = if (home) 0 else tab; tab = -1; selectTab(t) }

    override fun onResume() {
        super.onResume()
        // the player's channel link: the channel page on the open tab
        pendingChannel?.let { c -> pendingChannel = null; push(channelScreen(c)); return }
        stacks.getOrNull(tab)?.lastOrNull()?.let { s -> if (s.loaded) s.onResume?.invoke() ?: s.adapter.notifyDataSetChanged() }
    }

    // ================================================================ search in the top bar

    private fun openSearch() {
        val s = Screen(tr("Search"), search = true) { _ -> if (query.isEmpty()) suggestions(this, "") else results(this) }
        s.scope = top.channel       // opened on a channel page: search that channel only
        s.suggesting = true
        push(s)
        setField(""); field.requestFocus(); keyboard(true)
    }

    private fun setField(t: String) { typing = true; field.setText(t); field.setSelection(t.length); typing = false; fieldClear.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE }

    private fun suggest(text: String) {
        val s = top; if (!s.search || s.scope != null) return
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

    /** The playback log as text for any app (mail, notes, a chat): the newest part, about 80 KB at most. */
    private fun sharePlayLog() {
        val text = PlayLog.text()
        if (text.isEmpty()) { Toast.makeText(this, tr("The playback log is empty"), Toast.LENGTH_SHORT).show(); return }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "YourTube playback log").putExtra(Intent.EXTRA_TEXT, text), tr("Share")))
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
            runCatching { load() }.onFailure { Log.w("YourTube", "shelf $title", it) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { l -> slots[slot] = listOf(Row.Header(title), Row.Shelf(l.take(20))); publish() }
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
            rows += Row.Message(tr("Add folders with videos or music: internal storage, an SD card or a USB stick. YourTube only reads them."), tr("Add folder")) { addFolder() }
            show(rows); return@Screen
        }
        p.continueLocal().takeIf { it.isNotEmpty() }?.let { rows += Row.Header(tr("Continue watching")); rows += Row.Shelf(it.take(20)) }
        rows += Row.Header(tr("Folders"))
        show(rows + folders.map { f -> Row.Link(f.name, tr("Checking…"), R.drawable.ic_folder) { push(folderScreen(f.tree, f.rootId, f.name)) } })
        // availability needs a query per folder (a USB stick may be unplugged)
        val ok = withContext(Dispatchers.IO) { folders.associateWith { app.local.available(it) } }
        show(rows + folders.map { f ->
            Row.Link(f.name, if (ok[f] == true) tr("Tap to open · long-press to remove") else tr("Not available: unplugged, or access was revoked. Long-press to remove."), R.drawable.ic_folder,
                onLong = { ThemedDialog(this@MainActivity).setMessage(tr("Remove “{0}” from YourTube? The files stay where they are.", f.name)).setPositiveButton(tr("Remove")) { _, _ -> app.local.remove(f); reload() }.setNegativeButton(tr("Cancel"), null).show() }) {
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
            runCatching { load() }.onFailure { Log.w("YourTube", "shelf $title", it) }.getOrNull()?.filter { !it.live }?.takeIf { it.isNotEmpty() }?.let { l ->
                slots[slot] = listOf(Row.Header(title, tr("Play all")) { playList(l.take(50), src = src?.copy(thumb = l.first().thumb)) }, Row.Shelf(l.take(25), square = true)); publish()
            }
        }
        fun local() { slots[1] = recent(); slots[2] = lastSongs(); slots[4] = downloaded() }
        onResume = { local(); publish() }
        local()
        if (!online()) { slots[0] = listOf(Row.Message(tr("You are offline. Downloaded and recently played songs still play."))); publish(); return@Screen }
        publish()
        // seeds for "Quick picks": songs played in music mode, else the current number 1 of the charts (video history is no music taste)
        val seeds = p.musicHistory().ifEmpty { runCatching { app.resolver.playlist(Resolver.MUSIC_CHART).take(2) }.onFailure { Log.w("YourTube", "music chart", it) }.getOrDefault(emptyList()) }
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
        music.play(l, index, shuffle); hookMini()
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
        val all = d.all()
        val songs = all.filter { it.state == DownloadStore.State.DONE && !it.video }.sortedByDescending { it.added }.map { it.item() }
        val videos = all.filter { it.state == DownloadStore.State.DONE && it.video }.sortedByDescending { it.added }.map { it.item() }
        val active = all.filter { it.state == DownloadStore.State.QUEUED || it.state == DownloadStore.State.RUNNING }.sortedBy { it.state != DownloadStore.State.RUNNING }
        val failed = all.filter { it.state == DownloadStore.State.FAILED }
        val synced = p.syncedPlaylists()
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        source = Prefs.RecentList("dl", "dl", tr("Downloaded songs"), songs.firstOrNull()?.thumb)
        if (songs.isNotEmpty()) { btns += tr("Shuffle all") to { playList(songs, shuffle = true, src = source) }; btns += tr("Play all") to { playList(songs, src = source) } }
        btns += tr("Smart downloads: {0}", if (p.smartCount == 0) tr("off") else tr("{0} songs", p.smartCount)) to { pickSmart() }
        if (failed.isNotEmpty()) btns += tr("Retry {0} failed", failed.size) to { d.retryFailed(); DownloadService.kick(this@MainActivity) }
        if (active.isNotEmpty()) btns += tr("Cancel {0}", active.size) to {
            ThemedDialog(this@MainActivity).setMessage(tr("Cancel {0} downloads that are not finished?", active.size)).setPositiveButton(tr("Cancel downloads")) { _, _ -> active.forEach { d.remove(it.key) } }.setNegativeButton(tr("Keep"), null).show()
        }
        val rows = mutableListOf<Row>(Row.Actions(btns))
        rows += Row.Header(tr("{0} · {1} · {2} used · {3} free", count(songs.size, "song"), count(videos.size, "video"), size(d.totalBytes()), size(d.dir.usableSpace)))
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
        if (videos.isNotEmpty()) { rows += Row.Header(tr("Videos")); rows += videos.map { Row.Video(it) } }
        if (all.isEmpty() && synced.isEmpty()) rows += Row.Message(tr("Nothing downloaded yet. Long-press a song or video and choose Download, open a playlist and choose Download all, or turn on smart downloads."))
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
        ThemedDialog(this).setTitle(tr("Download {0} from “{1}”? ({2} free)", items.size, title, free)).setItems(opts.toTypedArray()) { _, i ->
            if (i == 0) songs() else { app.downloads.enqueue(items, true, "manual"); DownloadService.kick(this); Toast.makeText(this, tr("Downloading {0} videos", items.size), Toast.LENGTH_SHORT).show() }
        }.setNegativeButton(tr("Cancel"), null).show()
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

    private fun subsScreen() = Screen(tr("Subscriptions")) { force ->
        single = true; refreshable = true
        if (!app.auth.signedIn) { show(Row.Message(tr("Sign in with your Google account to see your subscriptions."), tr("Sign in")) { signIn() }); return@Screen }
        if (adapter.itemCount == 0) show(Row.Loading)
        val ch = app.repo.channels(force)
        if (ch.isEmpty()) { show(Row.Message(tr("You have not subscribed to any channel yet."))); return@Screen }
        val chips = Row.Chips(ch, selected) { c -> selected = c?.id; reload() }
        show(chips, Row.Loading)
        val sel = ch.firstOrNull { it.id == selected }
        val all = if (sel != null) app.resolver.channelVideos(sel.id) else app.repo.subsFeed(force)
        val shorts = all.filter { it.short }.takeIf { it.isNotEmpty() && app.prefs.shows(HomeSection.SHORTS) }?.let { listOf(Row.Header(tr("Shorts")), Row.Shelf(it.take(20), portrait = true)) }.orEmpty()
        val videos = all.filter { !it.short }.map { Row.Video(it) }.ifEmpty { listOf(Row.Message(tr("No new videos"))) }
        show(listOf(chips) + shorts + Row.Header(sel?.title ?: tr("Latest")) + videos)
    }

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
        val playable = { items.filter { !it.live } }
        val acts = mutableListOf<Pair<String, () -> Unit>>(
            tr("Play all") to { playChannel(playable(), shuffle = false) },
            tr("Shuffle") to { playChannel(playable(), shuffle = true) })
        if (!m) acts += tr("Listen (audio only)") to { playList(playable()) }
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
            val acts = listOf(tr("Play all") to { playChannel(items, shuffle = false) }, tr("Shuffle") to { playChannel(items, shuffle = true) },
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
        if (!mode) rows += Row.Link(tr("Downloads"), tr("{0} downloaded, {1}", app.downloads.all().count { it.state == DownloadStore.State.DONE }, size(app.downloads.totalBytes())), R.drawable.ic_download) { push(downloadsScreen()) }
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
        show(app.repo.channels(force).map { c -> Row.Link(c.title, null, image = c.thumb ?: "") { push(channelScreen(c)) } }.ifEmpty { listOf(Row.Message(tr("No subscriptions"))) })
    }

    // ================================================================ Settings

    /** Settings: a short list of groups, each on a page of its own (Back returns to the list). */
    private fun settingsScreen() = Screen(tr("Settings")) { _ ->
        val p = app.prefs
        val langs = listOf("system" to tr("System language")) + io.github.dhiegosilva.yourtube.I18n.languages
        fun group(id: String, icon: Int, title: String, sub: String) = Row.Link(title, sub, icon) { push(settingsPage(id)) }
        show(listOf(
            group("look", R.drawable.ic_star, tr("Look"), tr("Theme {0} · colours · font · background · {1}", Themes.base.name, langs.firstOrNull { it.first == p.lang }?.second ?: langs[0].second)),
            group("video", R.drawable.ic_video, tr("Video player"), tr("Autoplay, codec, resolution, picture-in-picture, buffer")),
            group("sponsorblock", R.drawable.ic_skip, tr("SponsorBlock"), if (p.sponsorBlock) tr("Skip sponsors, intros and more") else tr("Off")),
            group("music", R.drawable.ic_music, tr("Music"), tr("Radio, song cache, lyrics size")),
            group("home", R.drawable.ic_home_outline, tr("Home page"), tr("Which sections Home shows")),
            group("downloads", R.drawable.ic_download, tr("Downloads"), tr("Quality, smart downloads, Wi-Fi only")),
            group("remote", R.drawable.ic_remote, tr("Remote control"), if (p.remoteHost) tr("This is the car · code {0}", p.remoteCode) else if (app.remote.paired) tr("Paired with {0}", app.remote.carName) else tr("Control the car from your phone")),
            group("about", R.drawable.ic_like, tr("Support and about"), tr("YourTube {0} · donate", BuildConfig.VERSION_NAME)),
        ))
    }

    private fun settingsPage(id: String): Screen = when (id) {
        "look" -> Screen(tr("Look")) { _ ->
            val p = app.prefs
            show(listOf(
                Row.Link(tr("Theme"), tr("{0} · colours, font, logo and background picture", Themes.base.name)) { push(themesScreen()) },
                Row.Link(tr("Text colour"), Themes.textOverride(this@MainActivity)?.let { "#%06X".format(it and 0xFFFFFF) } ?: tr("From the theme")) {
                    pickColor(tr("Text colour"), Themes.textOverride(this@MainActivity)) { c -> Themes.setTextColor(this@MainActivity, c); reopenSettings = "look"; recreate() }
                },
                Row.Link(tr("Background"), Themes.bgOverride(this@MainActivity)?.let { tr("Colour {0}", "#%06X".format(it and 0xFFFFFF)) } ?: if (Themes.hasCustomPicture) tr("Your picture") else if (Themes.base.hasPicture) tr("From the theme") else tr("None")) {
                    val own = Themes.hasCustomPicture || Themes.bgOverride(this@MainActivity) != null
                    val opts = listOf(tr("Choose a picture from the gallery…"), tr("Choose a colour…")) + if (own) listOf(tr("Back to the theme's own")) else emptyList()
                    ThemedDialog(this@MainActivity).setTitle(tr("Background")).setItems(opts.toTypedArray()) { _, i ->
                        when (i) {
                            0 -> pickPicture.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                            1 -> pickColor(tr("Background colour"), Themes.bgOverride(this@MainActivity) ?: Themes.base.colors[R.color.bg]) { c -> Themes.setBgColor(this@MainActivity, c); reopenSettings = "look"; recreate() }
                            else -> { Themes.clearPicture(this@MainActivity); Themes.setBgColor(this@MainActivity, null); reopenSettings = "look"; recreate() }
                        }
                    }.show()
                },
                Row.Link(tr("Font"), Themes.fonts(this@MainActivity).firstOrNull { it.first == p.font }?.second ?: tr("From the theme ({0})", Themes.cur.name)) {
                    val all = Themes.fonts(this@MainActivity)
                    pick(tr("Font"), all, all.firstOrNull { it.first == p.font } ?: all[0], { it.second }) { f -> p.font = f.first; Themes.useFont(this@MainActivity, f.first); reopenSettings = "look"; recreate() }
                },
                run {
                    // the language names stay in their own language, so anyone finds theirs
                    val langs = listOf("system" to tr("System language")) + io.github.dhiegosilva.yourtube.I18n.languages
                    Row.Link(tr("Language"), langs.firstOrNull { it.first == p.lang }?.second ?: langs[0].second) {
                        pick(tr("Language"), langs, langs.firstOrNull { it.first == p.lang } ?: langs[0], { it.second }) { l ->
                            p.lang = l.first; io.github.dhiegosilva.yourtube.I18n.init(this@MainActivity, l.first); app.resolver.relocalize(); app.repo.clear(); reopenSettings = "look"; recreate()
                        }
                    }
                },
            ))
        }
        "video" -> Screen(tr("Video player")) { _ ->
            val p = app.prefs
            val codecs = Codec.entries.map { app.caps.info(it) }
            val codecLine = (p.codec?.label ?: tr("Auto (hardware first)")) + "\n" + codecs.joinToString("  ·  ") { "${it.codec.label} ${it.short}" }
            val auto = listOf("channel" to tr("Same channel: the channel's next video"), "related" to tr("Suggested videos: what YouTube suggests next"), "off" to tr("Off"))
            show(listOf(
                Row.Header(tr("Playing")),
                Row.Link(tr("Autoplay"), auto.firstOrNull { it.first == p.videoAutoplay }?.second ?: auto[0].second) {
                    pick(tr("Autoplay"), auto, auto.firstOrNull { it.first == p.videoAutoplay } ?: auto[0], { it.second }) { p.videoAutoplay = it.first; reload() }
                },
                Row.Toggle(tr("Picture-in-picture"), tr("Back, Home or another app: a playing video shrinks to a small window with sound only, play/pause and next"), p.pip) { p.pip = it },
                Row.Toggle(tr("Background play"), tr("Leaving a playing video (screen off, Home without picture-in-picture) keeps its sound; back in the player the video continues there"), p.backgroundPlay) { p.backgroundPlay = it },
                Row.Toggle(tr("Dislike count"), tr("Shows how many people disliked a video, from the Return YouTube Dislike service (returnyoutubedislikeapi.com), as YouTube hides the number. The id of each video you open is sent to it."), p.dislikeCount) { p.dislikeCount = it },
                Row.Link(tr("Playback log"), if (PlayLog.isEmpty()) tr("Empty. Videos that fail or fall back to another codec are noted here, on this device only") else tr("Share the notes about videos that failed or fell back; nothing is sent unless you share it"), R.drawable.ic_share) { sharePlayLog() },
                Row.Link(tr("Clear playback log"), null, R.drawable.ic_close, chevron = false) { PlayLog.clear(); top.reload() },
                Row.Toggle(tr("Stats overlay"), tr("Codec, decoder, buffer and dropped frames on top of the video"), p.showStats) { p.showStats = it },
                Row.Header(tr("Quality")),
                Row.Link(tr("Video codec"), codecLine) { pickCodec() },
                Row.Link(tr("Maximum resolution on Wi-Fi"), "${p.maxHeight}p") {
                    pick(tr("Maximum resolution on Wi-Fi"), listOf(2160, 1440, 1080, 720, 480, 360, 240, 144), p.maxHeight, { "${it}p" }) { p.maxHeight = it; reload() }
                },
                Row.Link(tr("Maximum resolution on mobile data"), tr("{0}p · also on metered Wi-Fi such as a phone hotspot. Switches while playing, keeping what is buffered", p.maxHeightMobile)) {
                    pick(tr("Maximum resolution on mobile data"), listOf(1080, 720, 480, 360, 240, 144), p.maxHeightMobile, { "${it}p" }) { p.maxHeightMobile = it; reload() }
                },
                Row.Toggle("60 fps", if (p.allow60) tr("On: 60 fps when the video has it and the device can decode it") else tr("Off: at most 30 fps. YouTube offers 720p and above of 60 fps videos only at 60 fps, so those play at 480p"), p.allow60) { p.allow60 = it; reload() },
                Row.Toggle(tr("Step down automatically"), tr("Lower the resolution when frames drop or the network stalls"), p.autoDownshift) { p.autoDownshift = it },
                Row.Header(tr("Buffer")),
                Row.Link(tr("Buffer size"), tr("{0}: {1}–{2} s, up to {3} MB, requests of {4} MB", p.buffer.label, p.buffer.minSec, p.buffer.maxSec, p.buffer.maxMb, p.buffer.chunkMb)) {
                    pick(tr("Buffer size"), BufferPreset.entries, p.buffer, { tr("{0}\n{1}–{2} s, up to {3} MB", it.label, it.minSec, it.maxSec, it.maxMb) }) { p.buffer = it; reload() }
                },
            ))
        }
        "sponsorblock" -> Screen(tr("SponsorBlock")) { _ ->
            val p = app.prefs
            val acts = listOf(SbAction.SKIP to tr("Skip automatically"), SbAction.ASK to tr("Show a skip button"), SbAction.OFF to tr("Off"))
            val rows = ArrayList<Row>()
            rows += Row.Toggle(tr("SponsorBlock"), tr("Skips parts of YouTube videos that people marked with the SponsorBlock database (sponsor.ajay.app). Only the first 4 characters of a hash of the video's id are sent, never the id itself, and videos from your own folders are not looked up."), p.sponsorBlock) { p.sponsorBlock = it; reload() }
            if (p.sponsorBlock) {
                rows += Row.Header(tr("What to do with"))
                for (c in SbCategory.entries) {
                    val cur = acts.first { it.first == p.sbAction(c) }
                    rows += Row.Link(c.label, cur.second) { pick(c.label, acts, cur, { it.second }) { a -> p.setSbAction(c, a.first); reload() } }
                }
                rows += Row.Message(tr("The segments show as coloured parts of the progress bar. In music mode, non-music parts of music videos are skipped unless that is set to Off. The data is from SponsorBlock (CC BY-NC-SA 4.0)."))
            }
            show(rows)
        }
        "music" -> Screen(tr("Music")) { _ ->
            val p = app.prefs
            show(listOf(
                Row.Toggle(tr("Radio"), tr("When the queue ends, keep playing related songs"), p.autoplay) { p.autoplay = it },
                Row.Link(tr("Lyrics size"), LyricsPanel.label(p.lyricsSize)) { LyricsPanel.pickSize(this@MainActivity) { reload() } },
                Row.Link(tr("Song cache"), tr("Songs you play are kept for offline replay: {0} of {1}", size(MediaCache.usedBytes(app)), size(p.cacheMb * 1048576L))) {
                    pick(tr("Song cache size (after restart)"), listOf(256, 512, 1024, 2048, 4096), p.cacheMb, { size(it * 1048576L) }) { p.cacheMb = it; reload() }
                },
                Row.Link(tr("Clear song cache"), null, chevron = false) { MediaCache.clear(app); reload() },
                Row.Message(tr("The visualizer and its options are in Now Playing: the gear next to the controls.")),
            ))
        }
        "home" -> Screen(tr("Home page")) { _ ->
            val p = app.prefs
            show(HomeSection.entries.map { sec -> Row.Toggle(sec.label, sec.detail, p.shows(sec)) { p.setShows(sec, it); stacks[0].firstOrNull()?.loaded = false } })
        }
        "downloads" -> Screen(tr("Downloads")) { _ ->
            val p = app.prefs
            show(listOf(
                Row.Link(tr("Video download quality"), tr("Up to {0}p, codec as chosen for the video player", p.dlVideoHeight)) {
                    pick(tr("Video download quality"), listOf(1080, 720, 480, 360, 240), p.dlVideoHeight, { "${it}p" }) { p.dlVideoHeight = it; reload() }
                },
                Row.Link(tr("Smart downloads"), if (p.smartCount == 0) tr("Off") else tr("Keeps {0} songs you are likely to want, refreshed twice a day", p.smartCount)) { pickSmart() },
                Row.Toggle(tr("Download over Wi-Fi only"), tr("Waits while the network is metered (a phone hotspot usually is)"), p.dlWifiOnly) { p.dlWifiOnly = it },
                Row.Link(tr("Delete all downloads"), tr("{0} items, {1}", app.downloads.all().size, size(app.downloads.totalBytes())), chevron = false) {
                    ThemedDialog(this@MainActivity).setMessage(tr("Delete all downloads and stop smart downloads and playlist sync?")).setPositiveButton(tr("Delete")) { _, _ ->
                        p.smartCount = 0; p.syncedPlaylists().keys.forEach { p.setSynced(it, null) }; app.downloads.removeAll(); reload()
                    }.setNegativeButton(tr("Cancel"), null).show()
                },
            ))
        }
        "remote" -> Screen(tr("Remote control")) { _ ->
            val p = app.prefs
            show(listOf<Row>(
                Row.Toggle(tr("This is the car: phone remote"), if (p.remoteHost) tr("On · pairing code {0} · {1}. A phone with YourTube on the same Wi-Fi or hotspot controls what plays here", p.remoteCode, hostAddresses())
                    else tr("Let phones with YourTube on the same Wi-Fi or hotspot control what plays here"), p.remoteHost) { on ->
                    p.remoteHost = on; if (on) app.remoteHost.start() else app.remoteHost.stop()
                    reload()
                },
            ) + if (p.remoteHost) listOf(Row.Link(tr("New pairing code"), tr("Unpairs all phones"), chevron = false) { p.newRemoteCode(); reload() }) else listOf(
                Row.Link(tr("Control a car from this phone"), if (app.remote.paired) tr("{0} · send to car {1}", app.remote.carName, if (app.remote.sending) tr("on") else tr("off")) else tr("Find YourTube in the car and pair with its code")) { remoteMenu() },
            ))
        }
        else -> Screen(tr("Support and about")) { _ ->
            val codecs = Codec.entries.map { app.caps.info(it) }
            show(listOf(
                Row.Header(tr("Support YourTube")),
                Row.Link(tr("Buy me a coffee (PayPal)"), tr("One-time donation, any amount")) { openUrl(PAYPAL) },
                Row.Link(tr("GitHub Sponsors"), tr("Monthly or one-time, through GitHub")) { openUrl(SPONSORS) },
                Row.Header(tr("About")),
                Row.Link(tr("YourTube {0}", BuildConfig.VERSION_NAME), tr("Decoders: ") + codecs.joinToString("; ") { "${it.codec.label} ${it.text.replaceFirstChar { c -> c.lowercase() }}" }, chevron = false),
            ))
        }
    }

    // ================================================================ themes: installed, store, repositories, own colours

    /** Installed themes by category (like wallpaper categories), with the plain look, the store and the .zip import. */
    private fun themesScreen() = Screen(tr("Theme")) { _ ->
        onResume = { reload() }
        val p = app.prefs
        val groups = Themes.byCategory(this@MainActivity)
        val rows = mutableListOf<Row>()
        rows += Row.Link(tr("YourTube (default)"), if (p.theme == Theme.DEFAULT.id) tr("In use") else tr("The plain look"), R.drawable.ic_star) { useTheme(Theme.DEFAULT.id) }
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
            Row.Link(name, if (id == p.theme) tr("In use") else null, if (prev == null) R.drawable.ic_star else 0, image = prev, square = true, onLong = { removeTheme(id, name) }) { useTheme(id) }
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
        val id = Themes.idOf(e.id)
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
        show(list.sortedBy { it.name.lowercase() }.map { e ->
            val have = installedVersion(e)
            val state = when { have == null -> null; have < e.version -> tr("Update available"); else -> tr("Installed") }
            Row.Link(e.name, listOfNotNull(e.author.ifEmpty { null }, formatSize(e.size), state).joinToString(" · "), if (e.preview == null) R.drawable.ic_star else 0, image = e.preview, square = true) { skinDialog(e, have) }
        })
    }

    private fun themeCount(n: Int) = if (n == 1) tr("1 theme") else tr("{0} themes", n)

    private fun formatSize(b: Long) = if (b >= 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1, b / 1000)} KB"

    private fun skinDialog(e: SkinEntry, have: Int?) {
        val update = have != null && have < e.version
        val msg = listOfNotNull(e.description.ifEmpty { null }, tr("By {0} · licence {1}", e.author.ifEmpty { "?" }, e.license.ifEmpty { "?" }),
            tr("{0} · from {1}", formatSize(e.size), SkinStore.label(e.repo)),
            e.created.takeIf { it.isNotEmpty() }?.let { tr("Created {0}", it) }).joinToString("\n\n")
        val d = ThemedDialog(this).setTitle(e.name).setMessage(msg).setNegativeButton(tr("Cancel"), null)
        if (have != null && !update) d.setPositiveButton(tr("Use")) { _, _ -> useTheme(Themes.idOf(e.id)) }
        else d.setPositiveButton(if (update) tr("Update and use") else tr("Install and use")) { _, _ -> installSkin(e, true) }.setNeutralButton(if (update) tr("Update") else tr("Install")) { _, _ -> installSkin(e, false) }
        d.show()
    }

    private fun installSkin(e: SkinEntry, use: Boolean) {
        Toast.makeText(this, tr("Downloading “{0}”…", e.name), Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            runCatching {
                val zip = app.skins.download(e); val prev = app.skins.preview(e)
                withContext(Dispatchers.IO) { Themes.importStream(this@MainActivity, zip.inputStream()).also { Themes.writeSource(this@MainActivity, it, e.repo, e.version, prev) } }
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
        rows += Row.Message(tr("A theme holds only colours, fonts and pictures and can't run code. Still, add only repositories you trust: their names and pictures show in the app."))
        show(rows)
    }

    private fun readQr(uri: Uri) {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { QrCode.decode(this@MainActivity, uri) }.getOrNull() }
            if (text == null) Toast.makeText(this@MainActivity, tr("No QR code found in that picture"), Toast.LENGTH_LONG).show() else addRepo(text.trim())
        }
    }

    private fun scanQr() {
        ThemedDialog(this).setTitle(tr("Scan a QR code")).setItems(arrayOf(tr("Take a photo"), tr("Choose an image"))) { _, which ->
            if (which == 1) { qrFromFile.launch("image/*"); return@setItems }
            val dir = java.io.File(cacheDir, "qr").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", java.io.File(dir, "scan.jpg"))
            qrPhoto = uri
            try { qrFromCamera.launch(uri) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, tr("No camera app available"), Toast.LENGTH_LONG).show() }
        }.setNegativeButton(tr("Cancel"), null).show()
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

    private fun pickCodec() {
        val opts = listOf<Codec?>(null) + Codec.entries
        val labels = opts.map { c ->
            val chain = when (c) { Codec.AV1 -> tr("then VP9, then H.264"); Codec.VP9 -> tr("then H.264"); else -> "" }
            val (name, detail) = if (c == null) tr("Auto") to tr("Picks a hardware-decoded codec first") else c.label to (app.caps.info(c).text + if (chain.isEmpty()) "" else " · $chain")
            SpannableString("$name\n$detail").apply {
                setSpan(RelativeSizeSpan(0.78f), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(col(R.color.muted)), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        ThemedDialog(this).setTitle(tr("Video codec")).setSingleChoiceItems(labels.toTypedArray(), opts.indexOf(app.prefs.codec)) { d, i ->
            app.prefs.codec = opts[i]; d.dismiss(); top.reload()
        }.setNegativeButton(tr("Cancel"), null).show()
    }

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
            miniSub.text = if (s == null) tr("Connecting… (same Wi-Fi or hotspot, phone remote on in the car)") else tr("Nothing playing · what you pick here plays in the car")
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
        val acts = listOf<Pair<String, () -> Unit>>(
            tr("Send to car: {0}", if (r.sending) tr("on") else tr("off")) to { r.sending = !r.sending; updateMini(); stacks.getOrNull(tab)?.lastOrNull()?.takeIf { it.title == tr("Settings") }?.reload() },
            tr("Open the car remote") to { if (!r.sending) r.sending = true; updateMini(); RemoteActivity.open(this) },
            tr("Connect to another car") to { connectCar() },
            tr("Forget {0}", r.carName) to { r.forget(); updateMini(); if (!mode && !MusicService.running) mini.visibility = View.GONE },
        )
        ThemedDialog(this).setTitle(r.carName).setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
    }

    /** On the car: the code and address a phone needs. */
    private fun hostInfo() {
        val p = app.prefs
        ThemedDialog(this).setTitle(tr("Phone remote is on"))
            .setMessage(tr("Pairing code: {0}\n\nAddress: {1}\n\nOn the phone: YourTube → car button → choose this car → enter the code. Both on the same Wi-Fi or the phone's hotspot.", p.remoteCode, hostAddresses()))
            .setPositiveButton(tr("Close"), null)
            .setNeutralButton(tr("New code")) { _, _ -> p.newRemoteCode(); hostInfo() }
            .setNegativeButton(tr("Control a car")) { _, _ -> connectCar() }.show()
    }

    private fun connectCar() {
        val wait = ThemedDialog(this).setTitle(tr("Looking for YourTube…")).setMessage(tr("Searching this Wi-Fi or hotspot for a car with “Phone remote” on (Settings in the car).")).setNegativeButton(tr("Cancel"), null).show()
        lifecycleScope.launch {
            val cars = app.remote.discover()
            if (!wait.isShowing) return@launch
            wait.dismiss()
            val names = cars.map { "${it.name}\n${it.host}" } + tr("Enter the address…")
            ThemedDialog(this@MainActivity).setTitle(if (cars.isEmpty()) tr("No car found") else tr("Choose the car")).setItems(names.toTypedArray()) { _, i ->
                if (i < cars.size) askCode(cars[i]) else askAddress()
            }.setNegativeButton(tr("Cancel"), null).show()
        }
    }

    private fun askAddress() {
        val f = EditText(this).apply { hint = "192.168.43.120"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        ThemedDialog(this).setTitle(tr("Address of the car")).setMessage(tr("Shown in the car under Settings → Remote control")).setView(f).setPositiveButton(tr("Next")) { _, _ ->
            val a = f.text.toString().trim(); if (a.isEmpty()) return@setPositiveButton
            val host = a.substringBefore(':'); val port = a.substringAfter(':', "").toIntOrNull() ?: io.github.dhiegosilva.yourtube.remote.Wire.PORT
            lifecycleScope.launch {
                val car = withContext(Dispatchers.IO) { app.remote.hello(host, port) }
                if (car == null) Toast.makeText(this@MainActivity, tr("No YourTube answers at {0}:{1}", host, port), Toast.LENGTH_LONG).show() else askCode(car)
            }
        }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun askCode(car: io.github.dhiegosilva.yourtube.remote.RemoteClient.Car) {
        val f = EditText(this).apply { hint = "1234"; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
        ThemedDialog(this).setTitle(tr("Pairing code")).setMessage(tr("The 4 digits shown in {0}: Settings → Remote control", car.name)).setView(f).setPositiveButton(tr("Pair")) { _, _ ->
            lifecycleScope.launch {
                val err = app.remote.pair(car, f.text.toString())
                if (err != null) { Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show(); return@launch }
                Toast.makeText(this@MainActivity, tr("Paired with {0}. What you pick now plays in the car", car.name), Toast.LENGTH_LONG).show()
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

    private fun <T> pick(title: String, opts: List<T>, current: T, name: (T) -> String, done: (T) -> Unit) {
        ThemedDialog(this).setTitle(title).setSingleChoiceItems(opts.map(name).toTypedArray(), opts.indexOf(current)) { d, i -> d.dismiss(); done(opts[i]) }
            .setNegativeButton(tr("Cancel"), null).show()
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

    private fun download(v: VideoItem, video: Boolean) {
        app.downloads.enqueue(listOf(v), video, "manual"); DownloadService.kick(this)
        Toast.makeText(this, if (video) tr("Downloading the video ({0}p)", app.prefs.dlVideoHeight) else tr("Downloading the song"), Toast.LENGTH_SHORT).show()
    }

    override fun actions(v: VideoItem) {
        val p = app.prefs
        if (v.isLocal) {
            val acts = mutableListOf<Pair<String, () -> Unit>>()
            if (v.audio) { acts += tr("Play next") to { music.playNext(v); hookMini() }; acts += tr("Add to queue") to { music.addToQueue(v); hookMini() } }
            else if (p.resumeMs(v.id) > 0) acts += tr("Play from the beginning") to { p.setResume(v.id, 0, 0); PlayerActivity.start(this, v) }
            if (p.localHistory().any { it.id == v.id }) acts += tr("Remove from recent") to { p.removeLocalHistory(v.id); top.reload() }
            ThemedDialog(this).setTitle(v.title).setMessage(listOf(v.channel, v.info, io.github.dhiegosilva.yourtube.yt.Resolver.age(v.published)).filter { it.isNotEmpty() }.joinToString(" · "))
                .setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
            return
        }
        val d = app.downloads
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        if (mode) {
            acts += tr("Play next") to { music.playNext(v); hookMini() }
            acts += tr("Add to queue") to { music.addToQueue(v); hookMini() }
            acts += tr("Start radio") to { startRadio(v) }
        } else {
            if (p.resumeMs(v.id) > 0) acts += tr("Play from the beginning") to { p.setResume(v.id, 0, 0); PlayerActivity.start(this, v) }
            acts += tr("Play as music (audio only)") to { startRadio(v) }
        }
        val song = d.get(DownloadStore.key(v.id, false)); val vid = d.get(DownloadStore.key(v.id, true))
        acts += if (song != null) tr("Remove song download") to { d.remove(song.key); top.reload() } else (if (mode) tr("Download") else tr("Download audio only")) to { download(v, false) }
        if (!mode) acts += if (vid != null) tr("Remove video download") to { d.remove(vid.key); top.reload() } else tr("Download video ({0}p)", p.dlVideoHeight) to { download(v, true) }
        if (mode) acts += tr("Watch the video") to { music.controller?.pause(); PlayerActivity.start(this, v) }
        acts += tr("Save to playlist") to { Dialogs.saveToPlaylist(this, v) { resetAll() } }
        top.playlist?.takeIf { app.auth.signedIn }?.let { (id, title) ->
            val label = when (id) { "LL", "LM" -> tr("Remove from {0} (unlike)", title); else -> tr("Remove from {0}", title) }
            acts += label to { val s = top; Dialogs.remove(this, id, title, v) { s.adapter.remove(v.id) } }
        }
        v.channelId?.let { id -> acts += tr("Go to {0}", v.channel.ifEmpty { "channel" }) to { push(channelScreen(Channel(id, v.channel))) } }
        if (!mode && p.history().any { it.id == v.id }) acts += tr("Remove from history") to { p.removeHistory(v.id); top.onResume?.invoke() ?: top.adapter.notifyDataSetChanged() }
        ThemedDialog(this).setTitle(v.title).setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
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
        /** Set by the player: a channel to show when this screen comes back. */
        var pendingChannel: Channel? = null
        /** After a recreate (theme, font, language): the settings page to open again. */
        var reopenSettings: String? = null
        const val PAYPAL = "https://www.paypal.com/donate/?business=dhiego.silva%40hotmail.com&no_recurring=0&item_name=Coffee+for+YourTube&currency_code=EUR"
        const val SPONSORS = "https://github.com/sponsors/dhiegosilva"
    }
}

private const val MB_PER_SONG = 4.8
