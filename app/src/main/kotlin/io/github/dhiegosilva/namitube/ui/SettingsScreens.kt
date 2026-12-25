package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.player.Support
import io.github.dhiegosilva.namitube.tr
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import io.github.dhiegosilva.namitube.music.MediaCache
import io.github.dhiegosilva.namitube.BufferPreset
import io.github.dhiegosilva.namitube.HomeSection
import io.github.dhiegosilva.namitube.BuildConfig
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.player.PlayLog
import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.SbAction
import io.github.dhiegosilva.namitube.yt.SbCategory
import kotlinx.coroutines.launch

// The settings pages of MainActivity and the small pickers they use.

// ================================================================ Settings

/** Settings: a short list of groups, each on a page of its own (Back returns to the list). */
internal fun MainActivity.settingsScreen() = Screen(tr("Settings")) { _ ->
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

internal fun MainActivity.settingsPage(id: String): MainActivity.Screen = when (id) {
    "look" -> Screen(tr("Look")) { _ ->
        val p = app.prefs
        show(listOfNotNull(
            Row.Link(tr("Theme"), tr("{0} · colours, font, logo and background picture", Themes.base.name), R.drawable.ic_palette) { push(themesScreen()) },
            Row.Link(tr("Icons"), iconsLine(), R.drawable.ic_icons) { push(iconsScreen()) },
            if (!Themes.base.hasModes) null else Row.Toggle(tr("Dark mode"), tr("Switch this theme between its dark and light colours"), Themes.base.dark, R.drawable.ic_moon) { on ->
                Themes.setDark(this@settingsPage, Themes.base.id, on); Themes.select(this@settingsPage, Themes.base.id); MainActivity.reopenSettings = "look"; recreate()
            },
            Row.Link(tr("Text colour"), Themes.textOverride(this@settingsPage)?.let { "#%06X".format(it and 0xFFFFFF) } ?: tr("From the theme"), R.drawable.ic_paint) {
                pickColor(tr("Text colour"), Themes.textOverride(this@settingsPage)) { c -> Themes.setTextColor(this@settingsPage, c); MainActivity.reopenSettings = "look"; recreate() }
            },
            Row.Link(tr("Background"), Themes.bgOverride(this@settingsPage)?.let { tr("Colour {0}", "#%06X".format(it and 0xFFFFFF)) } ?: if (Themes.hasCustomPicture) tr("Your picture") else if (Themes.base.hasPicture) tr("From the theme") else tr("None"), R.drawable.ic_image) {
                val own = Themes.hasCustomPicture || Themes.bgOverride(this@settingsPage) != null
                val opts = listOf(tr("Choose a picture from the gallery…"), tr("Choose a colour…")) + if (own) listOf(tr("Back to the theme's own")) else emptyList()
                val icons = listOf(R.drawable.ic_image, R.drawable.ic_palette, R.drawable.ic_restart)
                Menus.show(this@settingsPage, tr("Background"), opts.mapIndexed { i, o -> MenuItem(icons[i], o) {
                    when (i) {
                        0 -> pickPicture.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                        1 -> pickColor(tr("Background colour"), Themes.bgOverride(this@settingsPage) ?: Themes.base.colors[R.color.bg]) { c -> Themes.setBgColor(this@settingsPage, c); MainActivity.reopenSettings = "look"; recreate() }
                        else -> { Themes.clearPicture(this@settingsPage); Themes.setBgColor(this@settingsPage, null); MainActivity.reopenSettings = "look"; recreate() }
                    }
                } })
            },
            Row.Link(tr("Font"), Themes.fonts(this@settingsPage).firstOrNull { it.first == p.font }?.second ?: tr("From the theme ({0})", Themes.cur.name), R.drawable.ic_font) {
                val all = Themes.fonts(this@settingsPage)
                pick(tr("Font"), all, all.firstOrNull { it.first == p.font } ?: all[0], { it.second }) { f -> p.font = f.first; Themes.useFont(this@settingsPage, f.first); MainActivity.reopenSettings = "look"; recreate() }
            },
            run {
                // the language names stay in their own language, so anyone finds theirs
                val langs = listOf("system" to tr("System language")) + io.github.dhiegosilva.namitube.I18n.languages
                Row.Link(tr("Language"), langs.firstOrNull { it.first == p.lang }?.second ?: langs[0].second, R.drawable.ic_language) {
                    pick(tr("Language"), langs, langs.firstOrNull { it.first == p.lang } ?: langs[0], { it.second }) { l ->
                        p.lang = l.first; io.github.dhiegosilva.namitube.I18n.init(this@settingsPage, l.first); app.resolver.relocalize(); app.repo.clear(); app.homeCache.clear(); MainActivity.reopenSettings = "look"; recreate()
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
            Row.Link(tr("Lyrics size"), LyricsPanel.label(p.lyricsSize), R.drawable.ic_lyrics) { LyricsPanel.pickSize(this@settingsPage) { reload() } },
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
                ThemedDialog(this@settingsPage).setMessage(tr("Delete all downloads and stop smart downloads and playlist sync?")).setPositiveButton(tr("Delete")) { _, _ ->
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
            Row.Link(tr("Buy me a coffee (PayPal)"), tr("One-time donation, any amount"), R.drawable.ic_coffee) { openUrl(MainActivity.PAYPAL) },
            Row.Link(tr("GitHub Sponsors"), tr("Monthly or one-time, through GitHub"), R.drawable.ic_heart) { openUrl(MainActivity.SPONSORS) },
            Row.Header(tr("About")),
            Row.Link(tr("NamiTube {0}", BuildConfig.VERSION_NAME), tr("Decoders: ") + codecs.joinToString("; ") { "${it.codec.label} ${it.text.replaceFirstChar { c -> c.lowercase() }}" }, R.drawable.ic_info, chevron = false),
            Row.Link(tr("Open-source licences"), tr("NamiTube is GPL-3.0; the libraries it includes"), R.drawable.ic_document) { push(licencesScreen()) },
        ))
    }
}

internal fun MainActivity.iconsLine() = Icons.packs().firstOrNull { it.id == Icons.current }?.name.orEmpty().let { if (app.prefs.icons == Icons.THEME) tr("From the theme ({0})", it) else it }

/** The icon packs, each shown with some of its icons; "From the theme" lets a theme bring its own. */
internal fun MainActivity.iconsScreen() = Screen(tr("Icons")) { _ ->
    val p = app.prefs
    fun use(id: String) { p.icons = id; Themes.useIcons(this@iconsScreen); MainActivity.reopenSettings = "icons"; recreate() }
    val themed = Themes.cur.icons ?: if (Themes.cur.bevel) Icons.CLASSIC else Icons.DEFAULT
    show(listOf<Row>(Row.IconPack(tr("From the theme"), tr("What {0} is drawn for", Themes.base.name), themed, p.icons == Icons.THEME) { use(Icons.THEME) }) +
        Icons.packs().map { pack -> Row.IconPack(pack.name, pack.credit, pack.id, p.icons == pack.id) { use(pack.id) } })
}

/** What the app is made of and under which terms; the texts are in assets/licenses (most licences ask for them to ship). */
internal fun MainActivity.licencesScreen() = Screen(tr("Open-source licences")) { _ ->
    fun part(name: String, licence: String, file: String) = Row.Link(name, licence, R.drawable.ic_document) {
        val text = assets.open("licenses/$file.txt").bufferedReader().use { it.readText() }
        ThemedDialog(this@licencesScreen).setTitle(name).setMessage(text).setPositiveButton(tr("Close"), null).show()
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

private val palette = intArrayOf(
    0x000000, 0x121212, 0x1E1E1E, 0x2B2B2B, 0x444444, 0x888888, 0xC0C0C0, 0xFFFFFF,
    0x0A1030, 0x0B3D91, 0x1565C0, 0x19B5A5, 0x2E7D32, 0x8BC34A, 0xFFEB3B, 0xFF9800,
    0xE53935, 0xC2185B, 0x7B1FA2, 0x4527A0, 0x5D4037, 0xF6F3EC, 0xFFD1DC, 0xE0F7FA,
)

/** A colour to choose: a few dozen swatches and a #RRGGBB field. [onPick] gets the colour, or null for "back to the theme's own". */
internal fun MainActivity.pickColor(title: String, current: Int?, onPick: (Int?) -> Unit) {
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

internal fun MainActivity.iconOf(s: HomeSection) = when (s) {
    HomeSection.SHORTS -> R.drawable.ic_phone; HomeSection.MUSIC -> R.drawable.ic_music; HomeSection.PODCASTS -> R.drawable.ic_lyrics
    HomeSection.LIVE -> R.drawable.ic_radio; HomeSection.GAMING -> R.drawable.ic_game
}

internal fun MainActivity.iconOf(c: SbCategory) = when (c) {
    SbCategory.SPONSOR -> R.drawable.ic_money; SbCategory.SELFPROMO -> R.drawable.ic_megaphone; SbCategory.INTERACTION -> R.drawable.ic_bell
    SbCategory.INTRO -> R.drawable.ic_clapper; SbCategory.OUTRO -> R.drawable.ic_flag; SbCategory.PREVIEW -> R.drawable.ic_eye
    SbCategory.FILLER -> R.drawable.ic_chat; SbCategory.MUSIC -> R.drawable.ic_music
}

internal fun MainActivity.pickQuality(done: () -> Unit) = Menus.choose(this, tr("Quality or data saving"), listOf(false, true), app.prefs.dataSaver, { saver ->
    val name = qualityName(saver)
    SpannableString("$name\n${qualityDetail(saver)}").apply {
        setSpan(RelativeSizeSpan(0.78f), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(col(R.color.muted)), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}) { app.prefs.dataSaver = it; done() }

/** Switch theme and rebuild the screens (colours are read while views are made). */
internal fun MainActivity.useTheme(id: String) {
    if (!Themes.select(this, id)) { Toast.makeText(this, tr("That theme could not be read"), Toast.LENGTH_LONG).show(); return }
    app.prefs.theme = id
    MainActivity.reopenSettings = "look"
    recreate()
}

internal fun <T> MainActivity.pick(title: String, opts: List<T>, current: T, name: (T) -> CharSequence, done: (T) -> Unit) { Menus.choose(this, title, opts, current, name, done = done) }
