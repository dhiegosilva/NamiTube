package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import io.github.dhiegosilva.namitube.R
import kotlinx.coroutines.launch

// Themes: the installed ones, the store, theme repositories and sharing them as QR codes.

// ================================================================ themes: installed, store, repositories, own colours

/** Installed themes by category (like wallpaper categories), with the plain look, the store and the .zip import. */
internal fun MainActivity.themesScreen() = Screen(tr("Theme")) { _ ->
    onResume = { reload() }
    withContext(Dispatchers.IO) { Themes.cleanup(this@themesScreen) }
    val p = app.prefs
    val groups = Themes.byCategory(this@themesScreen)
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

internal fun MainActivity.themeCategoryScreen(cat: String) = Screen(tr(cat)) { _ ->
    onResume = { reload() }
    val p = app.prefs
    val items = Themes.byCategory(this@themeCategoryScreen).firstOrNull { it.first == cat }?.second.orEmpty()
    show(items.map { (id, name) ->
        val prev = Themes.preview(this@themeCategoryScreen, id)
        val by = Themes.author(this@themeCategoryScreen, id)
        Row.Link(name, listOfNotNull(by.ifEmpty { null }, if (id == p.theme) tr("In use") else null).joinToString(" · ").ifEmpty { null }, if (prev == null) R.drawable.ic_star else 0, image = prev, square = true, onLong = { removeTheme(id, name) }) { useTheme(id) }
    } + Row.Message(tr("Tap a theme to use it, press and hold to remove it.")))
}

internal fun MainActivity.removeTheme(id: String, name: String) {
    ThemedDialog(this).setMessage(tr("Remove the theme “{0}”?", name)).setPositiveButton(tr("Remove")) { _, _ ->
        val was = app.prefs.theme == id
        Themes.remove(this, id)
        if (was) { app.prefs.theme = Themes.cur.id; MainActivity.reopenSettings = "look"; recreate() } else top.reload()
    }.setNegativeButton(tr("Cancel"), null).show()
}

/** The version of a store theme that is installed (0 when it came from a .zip), or null when it isn't. */
internal fun MainActivity.installedVersion(e: SkinEntry): Int? {
    val id = Themes.storeId(this, e.id, e.name, e.author)
    return Themes.source(this, id)?.second ?: if (Themes.installedDir(this, id).isDirectory) 0 else null
}

/** What the theme repositories offer, by category; a category opens the themes in it. */
internal fun MainActivity.themeStoreScreen() = Screen(tr("Get more themes")) { force ->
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

internal fun MainActivity.storeCategoryScreen(cat: String, list: List<SkinEntry>) = Screen(tr(cat)) { _ ->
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

internal fun MainActivity.themeCount(n: Int) = if (n == 1) tr("1 theme") else tr("{0} themes", n)

internal fun MainActivity.formatSize(b: Long) = if (b >= 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1, b / 1000)} KB"

internal fun MainActivity.skinDialog(e: SkinEntry, have: Int?) {
    val update = have != null && have < e.version
    val msg = listOfNotNull(e.description.ifEmpty { null }, tr("By {0} · licence {1}", e.author.ifEmpty { "?" }, e.license.ifEmpty { "?" }),
        tr("{0} · from {1}", formatSize(e.size), SkinStore.label(e.repo)),
        e.created.takeIf { it.isNotEmpty() }?.let { tr("Created {0}", it) }).joinToString("\n\n")
    val d = ThemedDialog(this).setTitle(if (e.author.isNotEmpty()) "${e.name} · ${e.author}" else e.name).setMessage(msg).setNegativeButton(tr("Cancel"), null)
    if (have != null && !update) d.setPositiveButton(tr("Use")) { _, _ -> useTheme(Themes.storeId(this, e.id, e.name, e.author)) }
    else d.setPositiveButton(if (update) tr("Update and use") else tr("Install and use")) { _, _ -> installSkin(e, true) }.setNeutralButton(if (update) tr("Update") else tr("Install")) { _, _ -> installSkin(e, false) }
    d.show()
}

internal fun MainActivity.installSkin(e: SkinEntry, use: Boolean) {
    Toast.makeText(this, tr("Downloading “{0}”…", e.name), Toast.LENGTH_SHORT).show()
    lifecycleScope.launch {
        runCatching {
            val zip = app.skins.download(e); val prev = app.skins.preview(e)
            withContext(Dispatchers.IO) { Themes.importStream(this@installSkin, zip.inputStream(), Themes.storeId(this@installSkin, e.id, e.name, e.author)).also { Themes.writeSource(this@installSkin, it, e.repo, e.version, prev, e.author) } }
        }.onSuccess { id ->
            if (use) useTheme(id) else { Toast.makeText(this@installSkin, tr("Installed “{0}”", e.name), Toast.LENGTH_SHORT).show(); top.reload() }
        }.onFailure { Toast.makeText(this@installSkin, tr("Could not install the theme: {0}", it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show() }
    }
}

internal fun MainActivity.reposScreen() = Screen(tr("Theme repositories")) { _ ->
    val repos = app.prefs.themeRepos
    val rows = mutableListOf<Row>()
    for (r in repos) rows += Row.Link(SkinStore.label(r), r, R.drawable.ic_folder) {
        ThemedDialog(this@reposScreen).setTitle(SkinStore.label(r)).setMessage(tr("Remove this repository? Themes you installed from it stay.")).setPositiveButton(tr("Remove")) { _, _ ->
            app.prefs.themeRepos = app.prefs.themeRepos - r; reload()
        }.setNegativeButton(tr("Cancel"), null).show()
    }
    rows += Row.Link(tr("Add a repository"), tr("An address, or a GitHub repository (github.com/name/repository)"), R.drawable.ic_add) { addRepo() }
    if (repos.isNotEmpty()) rows += Row.Link(tr("Share repositories"), tr("Choose some and show them as a QR code for someone else to scan"), R.drawable.ic_share) { shareRepos() }
    rows += Row.Message(tr("A theme holds only colours, fonts and pictures and can't run code. Still, add only repositories you trust: their names and pictures show in the app."))
    show(rows)
}

internal fun MainActivity.readQr(uri: Uri) {
    lifecycleScope.launch {
        val text = withContext(Dispatchers.IO) { runCatching { QrCode.decode(this@readQr, uri) }.getOrNull() }
        if (text == null) Toast.makeText(this@readQr, tr("No QR code found in that picture"), Toast.LENGTH_LONG).show() else importRepos(text.trim())
    }
}

/** What a scanned QR code holds: one address goes to the add dialog to check; a shared list asks once, and what is already added is skipped. */
internal fun MainActivity.importRepos(text: String) {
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

internal fun MainActivity.addAll(urls: List<String>) {
    lifecycleScope.launch {
        var added = 0; var failed = 0
        for (u in urls) {
            if (u in app.prefs.themeRepos) continue
            if (runCatching { app.skins.entries(u, true) }.isSuccess) { app.prefs.themeRepos = app.prefs.themeRepos + u; added++ } else failed++
        }
        Toast.makeText(this@addAll, tr("Added {0} repositories", added) + if (failed > 0) " · " + tr("{0} could not be read", failed) else "", Toast.LENGTH_LONG).show()
        top.reload()
    }
}

/** Pick some of the added repositories and show them as one QR code (also sendable as a picture). */
internal fun MainActivity.shareRepos() {
    val repos = app.prefs.themeRepos
    val on = BooleanArray(repos.size) { true }
    ThemedDialog(this).setTitle(tr("Share repositories"))
        .setMultiChoiceItems(repos.map { SkinStore.label(it) }.toTypedArray(), on) { _, i, v -> on[i] = v }
        .setPositiveButton(tr("Show QR code")) { _, _ ->
            val chosen = repos.filterIndexed { i, _ -> on[i] }
            if (chosen.isEmpty()) Toast.makeText(this, tr("Choose at least one repository"), Toast.LENGTH_SHORT).show() else showRepoQr(chosen)
        }.setNegativeButton(tr("Cancel"), null).show()
}

internal fun MainActivity.showRepoQr(chosen: List<String>) {
    val bmp = QrCode.encode(RepoShare.encode(chosen))
    if (bmp == null) { Toast.makeText(this, tr("Too many repositories for one QR code: choose fewer"), Toast.LENGTH_LONG).show(); return }
    val side = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) - dp(96)
    val image = ImageView(this).apply { setImageBitmap(bmp); layoutParams = LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER_HORIZONTAL }; scaleType = ImageView.ScaleType.FIT_CENTER }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0); addView(image) }
    ThemedDialog(this).setTitle(tr("Scan to add {0} repositories", chosen.size)).setView(box)
        .setPositiveButton(tr("Send as picture")) { _, _ -> sendQr(bmp) }.setNegativeButton(tr("Close"), null).show()
}

internal fun MainActivity.sendQr(bmp: android.graphics.Bitmap) {
    val dir = java.io.File(cacheDir, "qr").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
    val f = java.io.File(dir, "repositories.png")
    f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Send as picture")))
}

internal fun MainActivity.scanQr() {
    Menus.show(this, tr("Scan a QR code"), listOf(
        MenuItem(R.drawable.ic_image, tr("Choose an image")) { qrFromFile.launch("image/*") },
        MenuItem(R.drawable.ic_search, tr("Take a photo")) {
            val dir = java.io.File(cacheDir, "qr").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", java.io.File(dir, "scan.jpg"))
            qrPhoto = uri
            try { qrFromCamera.launch(uri) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, tr("No camera app available"), Toast.LENGTH_LONG).show() }
        }))
}

internal fun MainActivity.addRepo(prefill: String = "") {
    val field = EditText(this).apply { hint = "https://…/index.json"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(); setTextColor(col(R.color.text)); setHintTextColor(col(R.color.muted)); typeface = Themes.regular; setText(prefill) }
    val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
    ThemedDialog(this).setTitle(tr("Add a repository")).setView(box).setPositiveButton(tr("Add")) { _, _ ->
        val url = SkinStore.indexUrl(field.text.toString())
        if (url == null) { Toast.makeText(this, tr("That is not a usable address (https://… or github.com/name/repository)"), Toast.LENGTH_LONG).show(); return@setPositiveButton }
        if (url in app.prefs.themeRepos) { Toast.makeText(this, tr("Already added"), Toast.LENGTH_SHORT).show(); return@setPositiveButton }
        lifecycleScope.launch {
            runCatching { app.skins.entries(url, true) }.onSuccess { l ->
                app.prefs.themeRepos = app.prefs.themeRepos + url
                Toast.makeText(this@addRepo, tr("Added: {0} themes", l.size), Toast.LENGTH_SHORT).show(); top.reload()
            }.onFailure { Toast.makeText(this@addRepo, tr("Could not read the repository: {0}", it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show() }
        }
    }.setNeutralButton(tr("Scan QR code…")) { _, _ -> scanQr() }.setNegativeButton(tr("Cancel"), null).show()
}
