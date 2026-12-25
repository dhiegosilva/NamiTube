package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.app.Activity
import android.content.Context
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.R
import org.json.JSONArray
import org.json.JSONObject
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * The options of the visualizers, kept per kind in the prefs as JSON:
 *  - "classic" (Winamp's analyser and oscilloscope): what Winamp 2's "Visualization" menu offered;
 *  - "milkdrop": automatic change, its interval, random or alphabetical order, blend time, presets switched off;
 *  - "geiss": when the look changes, order, which looks and waves are used, new colours with each look.
 * The web visualizers read their JSON through the page bridge about once a second, so changes apply while they run.
 */
object VisConfig {
    const val NORMAL = "normal"; const val FIRE = "fire"; const val LINE = "line"
    const val DOTS = "dots"; const val LINES = "lines"; const val SOLID = "solid"
    /** Analyser falloff, slowest to fastest, in bar heights per second (Winamp counted per frame at ~70 fps). */
    val FALLOFF = floatArrayOf(0.6f, 1.1f, 1.8f, 2.8f, 4.5f)
    val PEAK_FALLOFF = floatArrayOf(0.25f, 0.45f, 0.75f, 1.2f, 2f)
    val GEISS_LOOKS get() = listOf(tr("Smooth zoom"), tr("Vortex"), tr("Fast swirl"), tr("Horizontal tunnel"), tr("Ripple"))
    val GEISS_WAVES get() = listOf(tr("One line"), tr("Two lines"), tr("X-Y scope"), tr("Dots"))

    /** Changes on every save; the native views compare it each frame instead of reading the prefs. */
    @Volatile var version = 0; private set

    private fun prefs(c: Context) = (c.applicationContext as App).prefs
    fun get(c: Context, kind: String): JSONObject = prefs(c).visConfig(kind)
    fun save(c: Context, kind: String, j: JSONObject) { prefs(c).setVisConfig(kind, j); version++ }
    /** Something all visualizers read changed (low-performance mode). */
    fun touch() { version++ }

    /** Colours of the analyser: 16 rows from the top (loudest) down, the oscilloscope's 5 from quiet to loud, peak dots, background dots. */
    class Colors(val spec: List<Int>, val osc: List<Int>, val peak: Int, val dots: Int)

    class Classic(val style: String, val thick: Boolean, val peaks: Boolean, val falloff: Int, val peakFalloff: Int,
                  val scope: String, val refresh: Int, val scheme: String, val colors: Colors)

    fun classic(c: Context): Classic {
        val j = get(c, "classic")
        val scheme = j.optString("colors", "classic")
        return Classic(j.optString("style", NORMAL), j.optBoolean("thick", true), j.optBoolean("peaks", true),
            j.optInt("falloff", 2).coerceIn(0, 4), j.optInt("peakFalloff", 2).coerceIn(0, 4), j.optString("scope", LINES),
            j.optInt("refresh", 1).let { if (it in listOf(1, 2, 4, 8)) it else 1 }, scheme, colors(c, scheme))
    }

    fun schemes(): List<Pair<String, String>> = listOf("classic" to tr("Winamp classic"), "ice" to tr("Ice"), "phosphor" to tr("Green phosphor"),
        "neon" to tr("Neon purple"), "mono" to tr("Mono"), "theme" to tr("The theme's colours"))

    private fun ramp(n: Int, vararg stops: Int): List<Int> = List(n) { i ->
        val x = i / (n - 1f) * (stops.size - 1); val k = minOf(stops.size - 2, x.toInt()); val f = x - k
        val a = stops[k]; val b = stops[k + 1]
        Color.rgb((Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())
    }

    private fun colors(c: Context, scheme: String): Colors = when (scheme) {
        "ice" -> Colors(ramp(16, 0xffffffff.toInt(), 0xff7fe3ff.toInt(), 0xff1e6bff.toInt()), ramp(5, 0xff9fb8d8.toInt(), 0xffffffff.toInt()), 0xffd8f4ff.toInt(), Color.rgb(16, 24, 38))
        "phosphor" -> Colors(ramp(16, 0xffc8ffb0.toInt(), 0xff39ff14.toInt(), 0xff0b6e00.toInt()), ramp(5, 0xff2f9f1f.toInt(), 0xffc8ffb0.toInt()), 0xffe0ffd0.toInt(), Color.rgb(10, 26, 10))
        "neon" -> Colors(ramp(16, 0xffff8af5.toInt(), 0xffb04cff.toInt(), 0xff3a1a9e.toInt()), ramp(5, 0xff7a4cc8.toInt(), 0xffffc8fa.toInt()), 0xffffe0fb.toInt(), Color.rgb(22, 12, 36))
        "mono" -> Colors(ramp(16, 0xffffffff.toInt(), 0xff5a5a5a.toInt()), ramp(5, 0xff808080.toInt(), 0xffffffff.toInt()), 0xffc0c0c0.toInt(), Color.rgb(26, 26, 26))
        "theme" -> {
            val accent = c.col(R.color.accent) or 0xff000000.toInt()
            val dark = Color.rgb(Color.red(accent) / 3, Color.green(accent) / 3, Color.blue(accent) / 3)
            Colors(ramp(16, c.col(R.color.link) or 0xff000000.toInt(), accent, dark), ramp(5, c.col(R.color.muted) or 0xff000000.toInt(), c.col(R.color.text) or 0xff000000.toInt()),
                c.col(R.color.text) or 0xff000000.toInt(), dark)
        }
        // Winamp 2.x default skin, viscolor.txt
        else -> Colors(intArrayOf(0xef3110, 0xce2910, 0xd65a00, 0xd66600, 0xd67300, 0xc67b08, 0xdea518, 0xd6b521, 0xbdde29, 0x94de21,
            0x29ce10, 0x32be10, 0x39b510, 0x319c08, 0x299400, 0x188408).map { it or 0xff000000.toInt() },
            intArrayOf(0x949ca5, 0xa0aaaf, 0xb5bdbd, 0xd6d6de, 0xffffff).map { it or 0xff000000.toInt() }, Color.rgb(150, 150, 150), Color.rgb(24, 33, 41))
    }

    fun ints(a: JSONArray?, all: Int): Set<Int> = a?.let { (0 until it.length()).map { i -> it.optInt(i) }.filter { it in 0 until all }.toSet() } ?: (0 until all).toSet()
}

/**
 * The settings dialog of a visualizer, opened from the gear in Now Playing and in the full-screen visualizer. Every line shows its
 * current value; picking one changes it and the dialog comes back, so several things can be set in a row.
 */
@UnstableApi
object VisSettings {
    private class Item(val label: String, val action: () -> Unit)

    fun show(a: Activity, kind: String) {
        when (kind) {
            "spectrum", "scope" -> classic(a, kind)
            "milkdrop" -> milkdrop(a)
            "geiss" -> geiss(a)
        }
    }

    /** [reopen] brings this menu back after a change of the line every visualizer has: low-performance mode. The title
     *  carries the frame rate it draws at now, to tell whether that mode is needed. */
    private fun menu(a: Activity, title: String, items: List<Item>, reopen: () -> Unit) {
        if (a.isFinishing || a.isDestroyed) return
        val p = (a.application as App).prefs
        val detected = Vis.lowDevice(a)
        val lowLabel = p.visLow?.let { onOff(it) } ?: tr("Automatic ({0})", onOff(detected))
        val all = items + Item(tr("Low-performance device: {0}", lowLabel)) {
            choose(a, tr("Low-performance device"), listOf(null to tr("Automatic ({0})", onOff(detected)), true to tr("On"), false to tr("Off")), p.visLow) {
                p.visLow = it; VisConfig.touch(); reopen()
            }
        }
        val fps = Vis.fps
        Menus.show(a, if (fps > 0) tr("{0} · {1} frames/s", title, fps) else title, all.map { MenuItem(0, it.label, run = it.action) })
    }

    private fun <T> choose(a: Activity, title: String, opts: List<Pair<T, String>>, current: T, done: (T) -> Unit) {
        Menus.show(a, title, opts.map { o -> MenuItem(0, o.second, checked = o.first == current) { done(o.first) } }).setOnCancelListener { done(current) }
    }

    private fun onOff(b: Boolean) = if (b) tr("On") else tr("Off")
    private val speeds get() = listOf(tr("Slowest"), tr("Slow"), tr("Moderate"), tr("Fast"), tr("Fastest"))

    // ---------------------------------------------------------------- Winamp

    private fun classic(a: Activity, kind: String) {
        val c = VisConfig.classic(a)
        val j = VisConfig.get(a, "classic")
        fun set(k: String, v: Any) { VisConfig.save(a, "classic", j.put(k, v)); classic(a, kind) }
        val styles = listOf(VisConfig.NORMAL to tr("Normal"), VisConfig.FIRE to tr("Fire"), VisConfig.LINE to tr("Line"))
        val scopes = listOf(VisConfig.DOTS to tr("Dots"), VisConfig.LINES to tr("Lines"), VisConfig.SOLID to tr("Solid"))
        val rates = listOf(1 to tr("Full"), 2 to tr("Half"), 4 to tr("Quarter"), 8 to tr("Eighth"))
        val sp = speeds.mapIndexed { i, s -> i to s }
        val items = mutableListOf(
            Item(tr("Mode: {0}", Vis.label(kind))) {
                choose(a, tr("Mode"), listOf("spectrum" to Vis.label("spectrum"), "scope" to Vis.label("scope")), kind) { k ->
                    if (k != kind) { (a.application as App).prefs.visualizer = k; Vis.changed(a) }
                    classic(a, k)
                }
            },
        )
        if (kind == "spectrum") items += listOf(
            Item(tr("Analyser style: {0}", styles.first { it.first == c.style }.second)) { choose(a, tr("Analyser style"), styles, c.style) { set("style", it) } },
            Item(tr("Bands: {0}", if (c.thick) tr("Thick") else tr("Thin"))) { choose(a, tr("Bands"), listOf(true to tr("Thick"), false to tr("Thin")), c.thick) { set("thick", it) } },
            Item(tr("Peaks: {0}", onOff(c.peaks))) { set("peaks", !c.peaks) },
            Item(tr("Analyser falloff: {0}", speeds[c.falloff])) { choose(a, tr("Analyser falloff"), sp, c.falloff) { set("falloff", it) } },
            Item(tr("Peaks falloff: {0}", speeds[c.peakFalloff])) { choose(a, tr("Peaks falloff"), sp, c.peakFalloff) { set("peakFalloff", it) } },
        ) else items += Item(tr("Oscilloscope style: {0}", scopes.first { it.first == c.scope }.second)) { choose(a, tr("Oscilloscope style"), scopes, c.scope) { set("scope", it) } }
        items += listOf(
            Item(tr("Refresh rate: {0}", rates.first { it.first == c.refresh }.second)) { choose(a, tr("Refresh rate"), rates, c.refresh) { set("refresh", it) } },
            Item(tr("Colours: {0}", VisConfig.schemes().first { it.first == c.scheme }.second)) { choose(a, tr("Colours"), VisConfig.schemes(), c.scheme) { set("colors", it) } },
            Item(tr("Back to Winamp's defaults")) { VisConfig.save(a, "classic", JSONObject()); classic(a, kind) },
        )
        menu(a, Vis.label(kind), items) { classic(a, kind) }
    }

    // ---------------------------------------------------------------- MilkDrop

    private fun milkdrop(a: Activity) {
        val j = VisConfig.get(a, "milkdrop")
        fun set(k: String, v: Any) { VisConfig.save(a, "milkdrop", j.put(k, v)); milkdrop(a) }
        val auto = j.optBoolean("auto", true); val secs = j.optInt("secs", 25); val random = j.optBoolean("random", true)
        val blend = j.optDouble("blend", 2.7); val autoOff = j.optBoolean("autoOff", true)
        val names = (a.application as App).prefs.milkNames
        val low = Vis.low(a)
        val off = (VisConfig.get(a, "milkdrop").optJSONArray("off")?.let { o -> (0 until o.length()).map { o.getString(it) }.toSet() } ?: emptySet()) +
            MilkVerdicts.load(a, low).slow   // presets this device found too slow are unchecked too
        val intervals = listOf(10, 15, 25, 40, 60, 120).map { it to if (it < 60) tr("{0} s", it) else tr("{0} min", it / 60) }
        val blends = listOf(0.0 to tr("Cut"), 1.0 to tr("{0} s", 1), 2.7 to tr("{0} s", "2.7"), 5.0 to tr("{0} s", 5))
        menu(a, Vis.label("milkdrop"), listOf(
            Item(tr("Change presets by themselves: {0}", onOff(auto))) { set("auto", !auto) },
            Item(tr("Change every: {0}", intervals.firstOrNull { it.first == secs }?.second ?: tr("{0} s", secs))) { choose(a, tr("Change every"), intervals, secs) { set("secs", it) } },
            Item(tr("Order: {0}", if (random) tr("Random") else tr("Alphabetical"))) { set("random", !random) },
            Item(tr("Blend between presets: {0}", blends.minByOrNull { kotlin.math.abs(it.first - blend) }!!.second)) { choose(a, tr("Blend between presets"), blends, blends.minByOrNull { kotlin.math.abs(it.first - blend) }!!.first) { set("blend", it) } },
            Item(if (names.isEmpty()) tr("Presets: shown once MilkDrop has run") else tr("Presets: {0} of {1} on", names.count { it !in off }, names.size)) {
                if (names.isEmpty()) milkdrop(a) else pickSet(a, tr("Presets"), names.sorted(), off) { newOff -> MilkVerdicts.recheck(a, low, newOff); set("off", JSONArray(newOff.toList())) }
            },
            Item(tr("Switch off presets that run too slowly: {0}", onOff(autoOff))) { set("autoOff", !autoOff) },
            Item(tr("Next preset now")) { Vis.next(); milkdrop(a) },
            if (MilkPack.installed(a)) Item(tr("Remove downloaded presets")) { MilkPack.remove(a); packChanged(a); milkdrop(a) }
            else Item(tr("Get more presets")) { morePresets(a) },
        )) { milkdrop(a) }
    }

    /** The preset pack is someone else's work from someone else's server: said before anything is fetched. */
    private fun morePresets(a: Activity) {
        ThemedDialog(a).setTitle(tr("Get more presets"))
            .setMessage(tr("Downloads about 400 community MilkDrop presets (2.7 MB) from github.com/jberg/butterchurn-presets. They are by many authors and mostly carry no stated licence, so they are not part of NamiTube."))
            .setPositiveButton(tr("Download")) { _, _ ->
                val app = a.application as App
                Toast.makeText(app, tr("Downloading"), Toast.LENGTH_SHORT).show()
                thread {
                    val failed = runCatching { MilkPack.install(app, app.downloader.client) }.exceptionOrNull()
                    a.runOnUiThread {
                        if (failed != null) Toast.makeText(app, tr("Download failed: {0}", failed.message ?: failed.javaClass.simpleName), Toast.LENGTH_LONG).show()
                        else { packChanged(a); milkdrop(a) }
                    }
                }
            }
            .setNegativeButton(tr("Cancel")) { _, _ -> milkdrop(a) }.show()
    }

    private fun packChanged(a: Activity) {
        (a.application as App).prefs.milkNames = MilkdropView.presetNames(a)
        VisConfig.touch()
    }

    /** A long on/off list (MilkDrop's ~380 presets) with "All" and "None". [off] holds the names switched off. */
    private fun pickSet(a: Activity, title: String, all: List<String>, off: Set<String>, done: (Set<String>) -> Unit) {
        val checked = BooleanArray(all.size) { all[it] !in off }
        val d = ThemedDialog(a).setTitle(title).setMultiChoiceItems(all.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(tr("OK")) { _, _ -> done(all.filterIndexed { i, _ -> !checked[i] }.toSet()) }
            .setNeutralButton(tr("All / none"), null)
            .setNegativeButton(tr("Cancel")) { _, _ -> done(off) }.create()
        d.setOnShowListener {
            Themes.styleDialog(d)
            d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
                val to = !checked.all { it }
                for (i in checked.indices) { checked[i] = to; d.listView.setItemChecked(i, to) }
            }
        }
        d.show()
    }

    // ---------------------------------------------------------------- Geiss

    private fun geiss(a: Activity) {
        val j = VisConfig.get(a, "geiss")
        fun set(k: String, v: Any) { VisConfig.save(a, "geiss", j.put(k, v)); geiss(a) }
        val change = j.optString("change", "beat"); val random = j.optBoolean("random", true); val colors = j.optBoolean("colors", true)
        val looks = VisConfig.ints(j.optJSONArray("looks"), 5); val waves = VisConfig.ints(j.optJSONArray("waves"), 4)
        val changes = listOf("beat" to tr("On a strong beat (6–20 s)"), "10" to tr("Every {0} s", 10), "30" to tr("Every {0} s", 30), "never" to tr("Never"))
        fun pickInts(title: String, names: List<String>, on: Set<Int>, key: String) {
            val checked = BooleanArray(names.size) { it in on }
            ThemedDialog(a).setTitle(title).setMultiChoiceItems(names.toTypedArray(), checked) { _, i, b -> checked[i] = b }
                .setPositiveButton(tr("OK")) { _, _ ->
                    val l = checked.indices.filter { checked[it] }
                    set(key, JSONArray(l.ifEmpty { names.indices.toList() }))    // none at all would leave nothing to draw: back to all
                }.setNegativeButton(tr("Cancel")) { _, _ -> geiss(a) }.show()
        }
        menu(a, Vis.label("geiss"), listOf(
            Item(tr("Change the look: {0}", changes.first { it.first == change }.second)) { choose(a, tr("Change the look"), changes, change) { set("change", it) } },
            Item(tr("Order: {0}", if (random) tr("Random") else tr("In turn"))) { set("random", !random) },
            Item(tr("Looks: {0} of {1} on", looks.size, 5)) { pickInts(tr("Looks"), VisConfig.GEISS_LOOKS, looks, "looks") },
            Item(tr("Waves: {0} of {1} on", waves.size, 4)) { pickInts(tr("Waves"), VisConfig.GEISS_WAVES, waves, "waves") },
            Item(tr("New colours with each look: {0}", onOff(colors))) { set("colors", !colors) },
            Item(tr("Next look now")) { Vis.next(); geiss(a) },
        )) { geiss(a) }
    }
}
