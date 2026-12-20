package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import io.github.dhiegosilva.yourtube.R
import org.json.JSONObject

/** A colour of the active theme (falls back to res/values/colors.xml). */
fun Context.col(id: Int): Int = Themes.cur.colors[id] ?: getColor(id)

/** Behind a whole screen: see-through when the theme has a background picture (the window draws it), else the background colour. */
fun Context.screenBg(): Int = if (Themes.showsPicture) Color.TRANSPARENT else col(R.color.bg)

/**
 * A look for the whole app: colours, fonts, a logo for the top bar and a background picture.
 * Built-in themes live in assets/themes/<id>/ (theme.json plus the files it names); tools/make-themes.py makes them.
 */
class Theme(
    val id: String,
    val name: String,
    val colors: Map<Int, Int> = emptyMap(),
    /** Top bar: one colour, or a gradient from left to right; empty = the screen shows through. */
    val bar: List<Int> = emptyList(),
    /** Icons and text on the top bar. */
    val barInk: Int? = null,
    /** Scales every rounded corner (0 = square edges). */
    val corner: Float = 1f,
    /** A thin frame around cards. */
    val border: Int? = null,
    /** Raised 3D edges on cards, like old desktop buttons. */
    val bevel: Boolean = false,
    /** Laid over the background picture so text stays readable. */
    val scrim: Int = 0,
    val font: String? = null,
    val boldFont: String? = null,
    val logo: String? = null,
    val picture: String? = null,
    val picturePortrait: String? = null,
    /** The music visualizer this theme suggests ("spectrum" for Winamp), used while Settings says "From the theme". */
    val visualizer: String? = null,
    /** Text fields and pressed buttons look sunken (Windows 95). */
    val sunken: Boolean = bevel,
) {
    val hasPicture get() = picture != null || picturePortrait != null

    /** A card, chip or field: the theme's corners, frame or raised edges. */
    fun shape(c: Int, radius: Int, card: Boolean): Drawable {
        if (bevel && card) return BevelDrawable(c)
        return GradientDrawable().apply {
            setColor(c); cornerRadius = radius * corner
            if (card) border?.let { setStroke(maxOf(2, radius / 6), it) }
        }
    }

    companion object { val DEFAULT = Theme("default", "YourTube") }
}

/**
 * Windows 95 edges, two pixels deep: raised (light top-left, grey and black bottom-right) for buttons and windows,
 * sunken (the other way round) for text fields, check boxes and pressed buttons.
 */
class BevelDrawable(private val fill: Int, private val sunken: Boolean = false, private val px: Int = 3) : Drawable() {
    private val p = Paint()
    override fun draw(c: Canvas) {
        val r = bounds; val w = px.toFloat()
        val outerTL = if (sunken) 0xff808080.toInt() else 0xffdfdfdf.toInt()
        val innerTL = if (sunken) Color.BLACK else Color.WHITE
        val innerBR = if (sunken) 0xffdfdfdf.toInt() else 0xff808080.toInt()
        val outerBR = if (sunken) Color.WHITE else Color.BLACK
        p.color = fill; c.drawRect(r, p)
        fun frame(inset: Float, tl: Int, br: Int) {
            val l = r.left + inset; val t = r.top + inset; val rr = r.right - inset; val b = r.bottom - inset
            p.color = br; c.drawRect(l, b - w, rr, b, p); c.drawRect(rr - w, t, rr, b, p)
            p.color = tl; c.drawRect(l, t, rr - w, t + w, p); c.drawRect(l, t, l + w, b - w, p)
        }
        frame(0f, outerTL, outerBR); frame(w, innerTL, innerBR)
    }
    override fun getOutline(o: Outline) { o.setRect(bounds) }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

/** The Windows 95 check box: a white sunken square, with a black tick when on. */
private class CheckBoxDrawable(c: Context, private val on: Boolean) : Drawable() {
    private val size = c.dp(22)
    private val box = BevelDrawable(Color.WHITE, sunken = true, px = maxOf(2, c.dp(1)))
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = c.dp(3).toFloat(); strokeCap = Paint.Cap.SQUARE }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun draw(cv: Canvas) {
        box.bounds = bounds; box.draw(cv)
        if (!on) return
        val r = bounds; val w = r.width().toFloat(); val h = r.height().toFloat()
        val path = android.graphics.Path().apply { moveTo(r.left + w * 0.25f, r.top + h * 0.5f); lineTo(r.left + w * 0.43f, r.top + h * 0.7f); lineTo(r.left + w * 0.76f, r.top + h * 0.3f) }
        cv.drawPath(path, p)
    }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** AlertDialog.Builder whose dialogs follow the theme (see [Themes.styleDialog]). */
class ThemedDialog(c: Context) : androidx.appcompat.app.AlertDialog.Builder(c) {
    override fun create(): androidx.appcompat.app.AlertDialog = super.create().also { d -> d.setOnShowListener { Themes.styleDialog(d) } }
}

/** The background picture, filling the window (centre crop), with the theme's scrim on top. */
private class PictureDrawable(private val pick: (portrait: Boolean) -> Bitmap?, private val bg: Int, private val scrim: Int) : Drawable() {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG)
    private val m = Matrix()
    private var b: Bitmap? = null
    override fun onBoundsChange(r: Rect) {
        if (r.isEmpty) return
        b = pick(r.height() > r.width())
        val bm = b ?: return
        val k = maxOf(r.width() / bm.width.toFloat(), r.height() / bm.height.toFloat())
        m.setScale(k, k); m.postTranslate(r.left + (r.width() - bm.width * k) / 2f, r.top + (r.height() - bm.height * k) / 2f)
    }
    override fun draw(c: Canvas) {
        c.drawColor(bg)
        b?.let { c.drawBitmap(it, m, p) }
        if (Color.alpha(scrim) > 0) c.drawColor(scrim)
    }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

/**
 * Lists, loads and applies themes. Only the active theme's pictures are kept in memory (decoded at most at screen size).
 * Built-in themes come from assets/themes/<id>/, imported ones (a .zip, see THEMES.md) from files/userthemes/<id>/; the ids of
 * imported themes start with "u-", so they never replace a built-in one.
 */
object Themes {
    @Volatile var cur: Theme = Theme.DEFAULT; private set
    private const val DIR = "themes"
    private const val USER = "userthemes"
    private const val MAX_ZIP = 40L * 1024 * 1024
    private val ALLOWED = setOf("json", "ttf", "otf", "png", "jpg", "jpeg", "webp", "txt", "md")
    private val FILE_KEYS = listOf("font", "bold_font", "logo", "background", "background_portrait")

    private fun userDir(c: Context) = java.io.File(c.filesDir, USER)
    fun isImported(id: String) = id.startsWith("u-")

    /** A theme file: an absolute path (imported theme) or a path in the assets (built-in). */
    private fun open(c: Context, path: String): java.io.InputStream = if (path.startsWith("/")) java.io.File(path).inputStream() else c.assets.open(path)

    /** The app's text faces: the theme's fonts unless Settings picks another one. */
    var regular: Typeface = Typeface.DEFAULT; private set
    var bold: Typeface = Typeface.DEFAULT_BOLD; private set
    private var fontPref = "theme"
    private var logoBmp: Bitmap? = null
    private val pictures = HashMap<Boolean, Bitmap?>()

    /** A picture the user chose for this theme (files/themes/<id>.jpg), shown instead of the theme's own. */
    private var custom: java.io.File? = null
    val showsPicture get() = custom != null || cur.hasPicture

    private fun customFile(c: Context, id: String) = java.io.File(c.filesDir, "themes/$id.jpg")

    fun init(c: Context, id: String, font: String) { cur = load(c, id) ?: Theme.DEFAULT; custom = customFile(c, cur.id).takeIf { it.exists() }; useFont(c, font) }

    /** Uses a picture from the gallery as this theme's background (scaled to at most 1920 px, kept as JPEG). */
    fun setPicture(c: Context, uri: android.net.Uri) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 1920) s *= 2
        val b = c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
            ?: throw IllegalArgumentException(tr("Not a picture"))
        val f = customFile(c, cur.id); f.parentFile?.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        b.recycle()
        custom = f; pictures.clear()
    }

    fun clearPicture(c: Context) { customFile(c, cur.id).delete(); custom = null; pictures.clear() }
    val hasCustomPicture get() = custom != null

    fun select(c: Context, id: String): Boolean {
        val t = load(c, id) ?: return false
        cur = t; logoBmp = null; pictures.clear(); custom = customFile(c, id).takeIf { it.exists() }; useFont(c, fontPref); return true
    }

    /** id to name: the plain look first, then the built-in and imported themes by name. */
    fun list(c: Context): List<Pair<String, String>> = listOf(Theme.DEFAULT.id to tr("YourTube (default)")) +
        (c.assets.list(DIR).orEmpty().toList() + userDir(c).list().orEmpty().filter(::isImported))
            .mapNotNull { id -> load(c, id)?.let { id to (if (isImported(id)) tr("{0} (imported)", it.name) else it.name) } }.sortedBy { it.second.lowercase() }

    fun load(c: Context, id: String): Theme? {
        if (id == Theme.DEFAULT.id) return Theme.DEFAULT
        return runCatching {
            val dir = if (isImported(id)) java.io.File(userDir(c), id).canonicalFile else null
            val j = JSONObject(if (dir != null) java.io.File(dir, "theme.json").readText() else c.assets.open("$DIR/$id/theme.json").bufferedReader().use { it.readText() })
            val cs = j.optJSONObject("colors") ?: JSONObject()
            val ids = mapOf("bg" to R.color.bg, "card" to R.color.card, "card_focus" to R.color.card_focus, "text" to R.color.text,
                "muted" to R.color.muted, "accent" to R.color.accent, "link" to R.color.link, "divider" to R.color.divider)
            val colors = ids.mapNotNull { (k, r) -> cs.optString(k).takeIf { it.isNotEmpty() }?.let { r to Color.parseColor(it) } }.toMap()
            val bar = j.optJSONArray("bar")?.let { a -> (0 until a.length()).map { Color.parseColor(a.getString(it)) } } ?: emptyList()
            fun str(k: String) = j.optString(k).takeIf { it.isNotEmpty() }
            fun file(k: String) = str(k)?.let { name ->
                when {
                    name.startsWith("system:") -> name
                    dir == null -> "$DIR/$id/$name"
                    // an imported theme may only name files inside its own folder
                    else -> java.io.File(dir, name).canonicalFile.takeIf { it.path.startsWith(dir.path + java.io.File.separator) && it.isFile }?.path
                }
            }
            Theme(id, j.optString("name", id), colors, bar, str("bar_text")?.let { Color.parseColor(it) }, j.optDouble("corner", 1.0).toFloat(),
                str("border")?.let { Color.parseColor(it) }, j.optBoolean("bevel"), str("scrim")?.let { Color.parseColor(it) } ?: 0,
                file("font"), file("bold_font"), file("logo"), file("background"), file("background_portrait"), str("visualizer"))
        }.getOrNull()
    }

    // ---------------------------------------------------------------- importing and exporting (.zip, see THEMES.md)

    /**
     * Installs a theme from a .zip: theme.json at the top (or in one folder) plus the files it names. Only fonts, pictures, JSON
     * and text files are taken, at most 64 files and 40 MB; a theme with the same id replaces the imported one. Returns its id.
     */
    fun importZip(c: Context, uri: android.net.Uri): String {
        val tmp = java.io.File(c.cacheDir, "theme-import").apply { deleteRecursively(); mkdirs() }
        try {
            val base = tmp.canonicalPath + java.io.File.separator
            var total = 0L; var count = 0
            val raw = c.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException(tr("The file could not be opened"))
            java.util.zip.ZipInputStream(raw.buffered()).use { z ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = e.name.replace('\\', '/')
                    if (e.isDirectory || name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith(".")) continue
                    if (name.substringAfterLast('.', "").lowercase() !in ALLOWED) continue
                    if (++count > 64) throw IllegalArgumentException(tr("Too many files in the theme (at most 64)"))
                    val out = java.io.File(tmp, name).canonicalFile
                    if (!out.path.startsWith(base)) throw IllegalArgumentException(tr("Not a theme file"))
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        while (true) {
                            val n = z.read(buf); if (n < 0) break
                            total += n; if (total > MAX_ZIP) throw IllegalArgumentException(tr("The theme is too big (at most 40 MB)"))
                            o.write(buf, 0, n)
                        }
                    }
                }
            }
            val json = tmp.walkTopDown().filter { it.isFile && it.name == "theme.json" }.minByOrNull { it.path.length }
                ?: throw IllegalArgumentException(tr("No theme.json in the file"))
            val root = json.parentFile!!
            val j = runCatching { JSONObject(json.readText()) }.getOrElse { throw IllegalArgumentException(tr("theme.json is not valid JSON: {0}", it.message)) }
            for (k in FILE_KEYS) {
                val n = j.optString(k).takeIf { it.isNotEmpty() && !it.startsWith("system:") } ?: continue
                if (!java.io.File(root, n).isFile) throw IllegalArgumentException(tr("theme.json names “{0}”, which is not in the file", n))
            }
            val slug = j.optString("id").ifEmpty { j.optString("name") }.lowercase(java.util.Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).ifEmpty { "theme" }
            val id = "u-$slug"
            val dest = java.io.File(userDir(c), id)
            dest.deleteRecursively(); dest.parentFile?.mkdirs()
            if (!root.renameTo(dest)) root.copyRecursively(dest, overwrite = true)
            val t = load(c, id)
            if (t == null) { dest.deleteRecursively(); throw IllegalArgumentException(tr("theme.json could not be read (check the colours: #RRGGBB or #AARRGGBB)")) }
            if (cur.id == id) select(c, id)
            return id
        } finally { tmp.deleteRecursively() }
    }

    /** Writes a theme as a .zip that [importZip] takes back: a starting point for your own. The plain look gives a theme.json with its colours. */
    fun exportZip(c: Context, id: String, uri: android.net.Uri) {
        val out = c.contentResolver.openOutputStream(uri) ?: throw IllegalArgumentException(tr("The file could not be written"))
        java.util.zip.ZipOutputStream(out.buffered()).use { z ->
            fun put(name: String, input: java.io.InputStream) { z.putNextEntry(java.util.zip.ZipEntry(name)); input.use { it.copyTo(z) }; z.closeEntry() }
            when {
                id == Theme.DEFAULT.id -> {
                    val names = mapOf("bg" to R.color.bg, "card" to R.color.card, "card_focus" to R.color.card_focus, "text" to R.color.text,
                        "muted" to R.color.muted, "accent" to R.color.accent, "link" to R.color.link, "divider" to R.color.divider)
                    val colors = JSONObject(); names.forEach { (k, r) -> colors.put(k, String.format("#%08X", c.getColor(r))) }
                    val j = JSONObject().put("id", "my-theme").put("name", "My theme").put("corner", 1.0).put("colors", colors)
                    put("theme.json", j.toString(2).byteInputStream())
                }
                isImported(id) -> java.io.File(userDir(c), id).walkTopDown().filter { it.isFile }.forEach { f ->
                    put(f.relativeTo(java.io.File(userDir(c), id)).path, f.inputStream()) }
                else -> c.assets.list("$DIR/$id").orEmpty().forEach { n ->
                    if (n == "theme.json") {   // the copy gets an id of its own, so importing it does not look like the built-in one
                        val j = JSONObject(c.assets.open("$DIR/$id/$n").bufferedReader().use { it.readText() })
                        if (!j.has("id")) j.put("id", "$id-copy")
                        put(n, j.toString(2).byteInputStream())
                    } else put(n, c.assets.open("$DIR/$id/$n"))
                }
            }
        }
    }

    /** Deletes an imported theme (and the background picture chosen for it). */
    fun remove(c: Context, id: String) {
        if (!isImported(id)) return
        java.io.File(userDir(c), id).deleteRecursively(); customFile(c, id).delete()
        if (cur.id == id) select(c, Theme.DEFAULT.id)
    }

    // ---------------------------------------------------------------- fonts

    private fun face(c: Context, src: String?): Typeface? = when {
        src == null -> null
        src.startsWith("system:") -> when (val n = src.removePrefix("system:")) {
            "serif" -> Typeface.SERIF; "monospace" -> Typeface.MONOSPACE; "sans" -> Typeface.DEFAULT
            else -> Typeface.create(n, Typeface.NORMAL)
        }
        src.startsWith("/") -> runCatching { Typeface.createFromFile(src) }.getOrNull()
        else -> runCatching { Typeface.createFromAsset(c.assets, src) }.getOrNull()
    }

    /** "theme", "system", "serif", "monospace", "condensed", "casual", or "t:<id>" for the fonts of another theme. */
    fun useFont(c: Context, pref: String) {
        fontPref = if (pref == "skin") "theme" else pref
        val (r, b) = when (fontPref) {
            "theme" -> face(c, cur.font) to face(c, cur.boldFont)
            "system" -> null to null
            "serif" -> Typeface.SERIF to null
            "monospace" -> Typeface.MONOSPACE to null
            "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL) to null
            "casual" -> Typeface.create("casual", Typeface.NORMAL) to null
            else -> load(c, fontPref.removePrefix("t:"))?.let { t -> face(c, t.font) to face(c, t.boldFont) } ?: (null to null)
        }
        regular = r ?: Typeface.DEFAULT
        bold = b ?: Typeface.create(regular, Typeface.BOLD)
    }

    /** Font choices for Settings: id to label. */
    fun fonts(c: Context): List<Pair<String, String>> = listOf("theme" to tr("From the theme ({0})", cur.name), "system" to tr("System"), "serif" to tr("Serif"),
        "monospace" to tr("Monospace"), "condensed" to tr("Condensed"), "casual" to tr("Casual")) +
        list(c).drop(1).filter { (id, _) -> load(c, id)?.let { it.font != null || it.boldFont != null } == true }.map { (id, n) -> "t:$id" to n }

    // ---------------------------------------------------------------- pictures

    /** The theme's logo for the top bar (null: the app icon and the name). */
    fun logo(c: Context): Bitmap? {
        logoBmp?.let { return it }
        val f = cur.logo ?: return null
        // shown 40 dp high: anything taller than ~200 px only costs memory (an imported logo can be any size)
        return runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open(c, f).use { BitmapFactory.decodeStream(it, null, o) }
            var s = 1; while (o.outHeight / (s * 2) >= 200) s *= 2
            open(c, f).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
        }.getOrNull()?.also { logoBmp = it }
    }

    private fun picture(c: Context, portrait: Boolean): Bitmap? = synchronized(pictures) {
        if (pictures.containsKey(portrait)) return pictures[portrait]
        val own = custom
        val f = (if (portrait) cur.picturePortrait ?: cur.picture else cur.picture ?: cur.picturePortrait)
        if (own == null && f == null) return null
        val dm = c.resources.displayMetrics
        val want = maxOf(dm.widthPixels, dm.heightPixels)
        val b = runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            fun open() = if (own != null) own.inputStream() else open(c, f!!)
            open().use { BitmapFactory.decodeStream(it, null, o) }
            var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= want) s *= 2
            // RGB_565: half the memory, and a picture under a scrim shows no banding worth the other half
            open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 }) }
        }.getOrNull()
        pictures[portrait] = b; b
    }

    // ---------------------------------------------------------------- applying

    /** The top bar's background: the theme's colour or gradient (null: the screen shows through). */
    fun bar(): Drawable? = when (cur.bar.size) {
        0 -> null
        1 -> ColorDrawable(cur.bar[0])
        else -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, cur.bar.toIntArray())
    }

    /** Window background (the picture, or the background colour) and system bars matching the theme. */
    fun window(a: Activity) {
        val bg = a.col(R.color.bg)
        val app = a.applicationContext
        // a picture of the user's on a theme without one gets a scrim of the background colour, so the text stays readable
        val scrim = if (cur.scrim != 0) cur.scrim else (bg and 0x00ffffff) or 0xa0000000.toInt()
        a.window.setBackgroundDrawable(if (showsPicture) PictureDrawable({ picture(app, it) }, bg, scrim) else ColorDrawable(bg))
        val top = cur.bar.firstOrNull() ?: bg
        @Suppress("DEPRECATION") run { a.window.statusBarColor = top; a.window.navigationBarColor = bg }
        WindowInsetsControllerCompat(a.window, a.window.decorView).apply { isAppearanceLightStatusBars = luminance(top) > 0.55; isAppearanceLightNavigationBars = luminance(bg) > 0.55 }
    }

    /** Media3's controls in the theme's colours; on the music screen also the icons and times. */
    @UnstableApi
    fun controls(root: View, onVideo: Boolean) {
        val c = root.context
        fun <T : View> v(id: Int): T? = root.findViewById(id)
        if (!onVideo) {
            val ink = c.col(R.color.text)
            for (id in listOf(androidx.media3.ui.R.id.exo_shuffle, androidx.media3.ui.R.id.exo_repeat_toggle, androidx.media3.ui.R.id.exo_settings,
                androidx.media3.ui.R.id.exo_fullscreen, androidx.media3.ui.R.id.exo_overflow_show, androidx.media3.ui.R.id.exo_overflow_hide,
                androidx.media3.ui.R.id.exo_prev, androidx.media3.ui.R.id.exo_next, androidx.media3.ui.R.id.exo_play_pause))
                v<ImageView>(id)?.imageTintList = ColorStateList.valueOf(ink)
            v<View>(androidx.media3.ui.R.id.exo_time)?.let { t -> if (t is android.view.ViewGroup) for (i in 0 until t.childCount) (t.getChildAt(i) as? TextView)?.setTextColor(c.col(R.color.muted)) }
            v<TextView>(androidx.media3.ui.R.id.exo_position)?.setTextColor(ink)
            // Media3 puts the times and the shuffle, repeat and settings buttons on a dark strip made for video; over the
            // theme's picture it looked like a box cut out of the screen
            v<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.background = null
        }
        for (id in listOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration)) v<TextView>(id)?.typeface = regular
        v<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.let { bar ->
            val accent = c.col(R.color.accent)
            bar.setPlayedColor(accent); bar.setBufferedColor(accent and 0x00ffffff or 0x55000000); bar.setScrubberColor(accent)
            if (!onVideo) bar.setUnplayedColor(c.col(R.color.divider))
        }
    }

    // ---------------------------------------------------------------- widgets in the theme's style

    /** A pressed or selected button: sunken in Windows 95, else the theme's text colour as a filled pill. */
    fun selected(c: Context, radius: Int): Drawable = if (cur.bevel) BevelDrawable(c.col(R.color.card), sunken = true) else rounded(c.col(R.color.text), radius)
    /** Text on [selected]. */
    fun selectedInk(c: Context) = if (cur.bevel) c.col(R.color.text) else c.col(R.color.bg)
    /** A button in the theme's style (raised in Windows 95), or null for the plain look. */
    fun button(c: Context): Drawable? = if (cur.bevel) BevelDrawable(c.col(R.color.card)) else null
    /** A text field: white and sunken in Windows 95, else a card-coloured pill. */
    fun field(c: Context, radius: Int): Drawable = if (cur.sunken) BevelDrawable(Color.WHITE, sunken = true) else rounded(c.col(R.color.card), radius)

    /** An on/off switch in the theme's colours; Windows 95 has a check box instead. Not clickable itself: the row toggles it. */
    fun toggle(c: Context): android.widget.CompoundButton {
        if (cur.bevel) return androidx.appcompat.widget.AppCompatCheckBox(c).apply {
            buttonDrawable = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), CheckBoxDrawable(c, true)); addState(intArrayOf(), CheckBoxDrawable(c, false))
            }
            isClickable = false; isFocusable = false
        }
        val accent = c.col(R.color.accent); val muted = c.col(R.color.muted)
        return androidx.appcompat.widget.SwitchCompat(c).apply {
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(accent, muted))
            trackTintList = ColorStateList(states, intArrayOf((accent and 0x00ffffff) or 0x80000000.toInt(), (muted and 0x00ffffff) or 0x50000000))
            isClickable = false; isFocusable = false
        }
    }

    /** Dialogs in the theme: its card colour and frame, text colours and fonts; Windows 95 adds the navy title bar and grey buttons. */
    fun styleDialog(d: androidx.appcompat.app.AlertDialog) {
        val c = d.context; val t = cur
        val card = (c.col(R.color.card) and 0x00ffffff) or 0xfa000000.toInt()
        d.window?.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(t.shape(card, c.dp(14), true), c.dp(20)))
        val text = c.col(R.color.text)
        d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.apply { setTextColor(if (t.bevel) t.barInk ?: Color.WHITE else text); typeface = bold }
        if (t.bevel) d.findViewById<View>(androidx.appcompat.R.id.topPanel)?.apply { background = bar(); setPadding(paddingLeft, c.dp(6), paddingRight, c.dp(6)) }
        d.findViewById<TextView>(android.R.id.message)?.apply { setTextColor(text); typeface = regular }
        d.listView?.let { lv ->
            fun paint(v: View) { (v as? TextView)?.let { tv -> tv.setTextColor(text); tv.typeface = regular
                (tv as? android.widget.CheckedTextView)?.checkMarkTintList = ColorStateList.valueOf(c.col(R.color.accent)) } }
            for (i in 0 until lv.childCount) paint(lv.getChildAt(i))
            lv.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) { child?.let(::paint) }
                override fun onChildViewRemoved(parent: View?, child: View?) {}
            })
        }
        for (b in listOf(android.content.DialogInterface.BUTTON_POSITIVE, android.content.DialogInterface.BUTTON_NEGATIVE, android.content.DialogInterface.BUTTON_NEUTRAL))
            d.getButton(b)?.apply { setTextColor(if (t.bevel) text else c.col(R.color.link)); typeface = bold; button(c)?.let { background = it; setPadding(c.dp(16), 0, c.dp(16), 0) } }
    }

    fun luminance(c: Int) = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0
}
