package io.github.dhiegosilva.yourtube.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.view.Choreographer
import android.view.Gravity
import android.view.SurfaceHolder
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.player.AudioTap
import io.github.dhiegosilva.yourtube.tr
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Base of the OpenGL visualizers (MilkDrop through projectM, Geiss), no WebView: the picture is drawn at a lower resolution than
 * the screen and scaled up by the display hardware ([target] pixels on the long side), the sound comes from [AudioTap].
 * Frames are asked for by the vsync (Choreographer): every one, every other in low-performance mode (at most 30 a second), 5 a
 * second after 3 s of silence (the picture has faded by then). The options (VisSettings) are read again once a second.
 * Tap: next preset or look.
 */
@UnstableApi
@SuppressLint("ViewConstructor")
abstract class GlVisView(c: Context, private val kind: String, gles: Int) : FrameLayout(c) {
    protected val app = c.applicationContext as App
    private val label = TextView(c).apply {
        setTextColor(Color.WHITE); textSize = 13f; setShadowLayer(4f, 0f, 1f, Color.BLACK); setPadding(c.dp(10), c.dp(6), c.dp(10), c.dp(6)); alpha = 0f
    }
    protected val l = FloatArray(1024); protected val r = FloatArray(1024)
    @Volatile protected var cfg: JSONObject = app.prefs.visConfig(kind)
    @Volatile protected var low = Vis.low(c)
    private var cfgAt = 0L
    private var drawnAt = 0L; private var lastFrame = 0L; private var quietSince = 0L
    private var frames = 0; private var fpsAt = 0L
    @Volatile private var pending = false

    private val gl = object : GLSurfaceView(c) {
        // the GL objects go with the surface: free them on the GL thread while the context still exists
        override fun surfaceDestroyed(holder: SurfaceHolder) { queueEvent { glReleased() }; super.surfaceDestroyed(holder) }
    }.apply {
        setEGLContextClientVersion(gles)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setRenderer(object : GLSurfaceView.Renderer {
            override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) { glCreated() }
            override fun onSurfaceChanged(unused: GL10?, w: Int, h: Int) { glViewport(0, 0, w, h); glSized(w, h) }
            override fun onDrawFrame(unused: GL10?) { pending = false; frame() }
        })
        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    }

    private val vsync = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            Choreographer.getInstance().postFrameCallback(this)
            val now = t / 1_000_000
            val gap = if (quietSince != 0L && now - quietSince > 3000) 200 else if (low) 28 else 0
            if (now - drawnAt >= gap && !pending) { drawnAt = now; pending = true; gl.requestRender() }
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(gl, LayoutParams(-1, -1))
        addView(label, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        setOnClickListener { next() }
    }

    /** Pixels on the long side the picture is drawn at (normal, low-performance). */
    protected abstract fun target(low: Boolean): Int
    protected abstract fun glCreated()
    protected abstract fun glSized(w: Int, h: Int)
    /** One frame: [l]/[r] hold the newest 1024 samples, of which [fresh] are new since the last frame; [dt] in ms. */
    protected abstract fun glFrame(dt: Float, fresh: Int, loud: Boolean)
    protected abstract fun glReleased()
    /** Next preset or look (GL thread). */
    protected abstract fun glNext()
    /** The options changed (GL thread). */
    protected open fun glConfig() {}

    fun next() = gl.queueEvent { glNext() }

    private fun frame() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - cfgAt > 1000) {
            cfgAt = now; cfg = app.prefs.visConfig(kind)
            val lo = Vis.low(context)
            if (lo != low) { low = lo; post { resize() } }
            glConfig()
        }
        if (now - fpsAt >= 1000) { Vis.fps = if (fpsAt == 0L) 0 else frames; frames = 0; fpsAt = now }
        frames++
        val dt = if (lastFrame == 0L) 16.7f else (now - lastFrame).toFloat().coerceIn(1f, 250f); lastFrame = now
        val sound = AudioTap.read(l, r)
        if (!sound) { l.fill(0f); r.fill(0f) }   // paused or stopped: silence, the picture fades out instead of freezing
        quietSince = if (sound) 0L else if (quietSince == 0L) now else quietSince
        val fresh = (dt * AudioTap.sampleRate / 1000).roundToInt().coerceIn(1, l.size)
        glFrame(dt, fresh, sound)
    }

    /** Draw at [target] pixels on the long side: the display hardware scales the picture up for free. */
    private fun resize() {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val k = min(1f, target(low).toFloat() / maxOf(w, h))
        gl.holder.setFixedSize(maxOf(64, (w * k).roundToInt()), maxOf(64, (h * k).roundToInt()))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); resize() }

    protected fun showName(text: String, stay: Boolean = false) { post {
        label.text = text; label.animate().cancel(); label.alpha = 1f
        if (!stay) label.animate().alpha(0f).setStartDelay(2500).setDuration(600)
    } }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        AudioTap.listeners++; gl.onResume(); Choreographer.getInstance().postFrameCallback(vsync)
        Vis.current = java.lang.ref.WeakReference(this)
    }

    override fun onDetachedFromWindow() {
        if (Vis.current?.get() === this) Vis.current = null
        Choreographer.getInstance().removeFrameCallback(vsync)
        AudioTap.listeners--; Vis.fps = 0; gl.onPause()
        super.onDetachedFromWindow()
    }
}

/** The JNI functions of the MilkDrop renderer (cpp/milkdrop_jni.cc, projectM). Handles are native pointers; 0 = none. */
internal object MilkdropNative {
    val available: Boolean by lazy { runCatching { System.loadLibrary("yourtube_milkdrop"); true }.getOrDefault(false) }
    external fun create(textures: String, width: Int, height: Int, meshW: Int, meshH: Int, fps: Int, blend: Double): Long
    external fun destroy(handle: Long)
    external fun resize(handle: Long, width: Int, height: Int)
    external fun settings(handle: Long, meshW: Int, meshH: Int, fps: Int, blend: Double)
    external fun load(handle: Long, data: String, smooth: Boolean): Boolean
    external fun pcm(handle: Long, samples: FloatArray, frames: Int)
    external fun render(handle: Long)
}

/**
 * MilkDrop 2 through projectM (native C++ and OpenGL ES 3), with the presets YourTube showed through butterchurn before
 * (assets/milkdrop, tools/fetch-milkdrop.py): options as before, i.e. change by itself every n seconds, random (each preset once
 * before any comes again) or alphabetical, blend time, presets switched off. Low-performance mode: 400 px instead of 720, a
 * coarser warp mesh (fewer per-vertex equations), at most 30 frames a second.
 */
@UnstableApi
@SuppressLint("ViewConstructor")
/**
 * What this device found out about each MilkDrop preset, kept apart for low-performance mode and for normal mode: "ok" = measured
 * fast enough, "slow" = too slow (not played, shown unchecked in the preset list). A preset with a verdict is never measured again.
 * Low-performance mode starts from the list shipped in assets/milkdrop/slow-low.txt (presets that were too slow on the car unit).
 */
object MilkVerdicts {
    class Verdicts(val low: Boolean, val ok: MutableSet<String> = mutableSetOf(), val slow: MutableSet<String> = mutableSetOf())

    fun load(c: Context, low: Boolean): Verdicts {
        val prefs = (c.applicationContext as App).prefs
        val s = Verdicts(low)
        val json = prefs.milkVerdictJson(low)
        if (json != null) runCatching {
            val j = JSONObject(json)
            j.optJSONArray("ok")?.let { a -> for (i in 0 until a.length()) s.ok += a.getString(i) }
            j.optJSONArray("slow")?.let { a -> for (i in 0 until a.length()) s.slow += a.getString(i) }
        } else if (low) {
            runCatching { c.assets.open("milkdrop/slow-low.txt").bufferedReader().readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") } }
                .getOrDefault(emptyList()).let { s.slow += it }
            save(c, s)
        }
        return s
    }

    fun save(c: Context, s: Verdicts) {
        val j = JSONObject().put("ok", JSONArray(s.ok.sorted())).put("slow", JSONArray(s.slow.sorted()))
        (c.applicationContext as App).prefs.setMilkVerdictJson(s.low, j.toString())
    }

    /** The user checked presets in the list that were found slow: they count as fine from now on (and stay unmeasured). */
    fun recheck(c: Context, low: Boolean, nowOff: Set<String>) {
        val s = load(c, low)
        val back = s.slow.filter { it !in nowOff }
        if (back.isEmpty()) return
        s.slow -= back.toSet(); s.ok += back; save(c, s)
    }
}

class MilkdropView(c: Context) : GlVisView(c, "milkdrop", 3) {
    private var handle = 0L
    private val names: List<String> = presetNames(c).also { if (it.isNotEmpty() && it != app.prefs.milkNames) app.prefs.milkNames = it }
    private val broken = mutableSetOf<String>()
    private var cur: String? = null
    private var bag = ArrayList<String>()
    private var since = 0f
    private var w = 0; private var h = 0
    private val pcm = FloatArray(2048)
    private var applied = ""
    // Frame rate check of the preset on screen (see judge): presets this device draws too slowly are switched off by themselves.
    private var loadedAt = 0L; private var judgeStart = 0L; private var judgeFrames = 0; private var judged = false
    private var verdicts: MilkVerdicts.Verdicts? = null
    private fun verd(): MilkVerdicts.Verdicts { val v = verdicts; if (v != null && v.low == low) return v; return MilkVerdicts.load(context, low).also { verdicts = it } }

    override fun target(low: Boolean) = if (low) 400 else 720
    private fun mesh() = if (low) intArrayOf(24, 18) else intArrayOf(48, 36)
    private fun blend() = cfg.optDouble("blend", 2.7)

    override fun glCreated() {
        if (handle != 0L) { MilkdropNative.destroy(handle); handle = 0L }
        if (!MilkdropNative.available) { showName(tr("This device cannot draw this visualizer ({0})", "projectM"), stay = true); return }
        val m = mesh()
        handle = MilkdropNative.create(textures(context), maxOf(w, 64), maxOf(h, 64), m[0], m[1], if (low) 30 else 60, blend())
        if (handle == 0L) { showName(tr("This device cannot draw this visualizer ({0})", "OpenGL ES 3"), stay = true); return }
        applied = settingsKey()
        load(cur ?: pick(), smooth = false)
    }

    override fun glSized(w: Int, h: Int) { this.w = w; this.h = h; if (handle != 0L) MilkdropNative.resize(handle, w, h) }

    override fun glConfig() {
        val k = settingsKey()
        if (handle != 0L && k != applied) { applied = k; val m = mesh(); MilkdropNative.settings(handle, m[0], m[1], if (low) 30 else 60, blend()) }
    }
    private fun settingsKey() = "$low/${blend()}"

    override fun glFrame(dt: Float, fresh: Int, loud: Boolean) {
        if (handle == 0L) { glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT); return }
        since += dt
        if (!judged && cfg.optBoolean("autoOff", true)) judge(dt, loud)
        if (cfg.optBoolean("auto", true) && since > cfg.optInt("secs", 25) * 1000) glNext()
        val from = l.size - fresh   // only the samples that are new since the last frame, interleaved L R
        for (i in 0 until fresh) { pcm[2 * i] = l[from + i]; pcm[2 * i + 1] = r[from + i] }
        MilkdropNative.pcm(handle, pcm, fresh)
        MilkdropNative.render(handle)
    }

    override fun glReleased() { if (handle != 0L) { MilkdropNative.destroy(handle); handle = 0L } }

    override fun glNext() { if (handle != 0L) load(pick(), smooth = true) }

    /**
     * Measures the preset on screen once it has settled (after the blend from the one before, 3.2 s) for 4 s, and keeps the verdict
     * (MilkVerdicts: never measured again): below about two thirds of the target frame rate (30 fps in low-performance mode, 60
     * otherwise) it is "slow": not played any more, unchecked in the preset list, and the next one starts. A slow preset in normal
     * mode also switches low-performance mode on, when that is left on "Automatic" (an explicit Off is respected). Pauses, silence
     * (the picture slows down on purpose) and stalls of the whole app (250 ms or more between frames) say nothing about the preset
     * and restart the measurement.
     */
    private fun judge(dt: Float, loud: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!loud || dt >= 250f || now - loadedAt < 3200) { judgeStart = 0L; judgeFrames = 0; return }
        if (judgeStart == 0L) { judgeStart = now; judgeFrames = 0; return }
        judgeFrames++
        val span = now - judgeStart
        if (span < 4000) return
        judged = true
        val name = cur ?: return
        val v = verd()
        if (judgeFrames * 1000f / span >= 0.65f * (if (low) 30 else 60)) { v.ok += name; MilkVerdicts.save(context, v); return }
        v.slow += name; MilkVerdicts.save(context, v)
        if (!low && app.prefs.visLow == null) {
            app.prefs.visLow = true; VisConfig.touch()
            showName(tr("{0} runs too slowly: low-performance mode switched on", name))
        } else showName(tr("{0} runs too slowly on this device and was switched off", name))
        glNext()
    }

    /** Loads [name]; a preset projectM cannot use is skipped (and left out for the rest of this session). */
    private fun load(name: String?, smooth: Boolean) {
        var n = name
        repeat(6) {
            if (n == null) return
            val text = runCatching { context.assets.open("milkdrop/presets/$n.milk").bufferedReader().use { it.readText() } }.getOrNull()
            if (text != null && MilkdropNative.load(handle, text, smooth)) { cur = n; since = 0f; loadedAt = android.os.SystemClock.uptimeMillis(); judgeStart = 0L; judgeFrames = 0; judged = verd().let { n!! in it.ok || n!! in it.slow }; showName(n!!); return }
            broken += n!!; n = pick()
        }
    }

    private fun enabled(): List<String> {
        val off = cfg.optJSONArray("off")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        val slow = verd().slow
        val ok = names.filter { it !in off && it !in slow && it !in broken }
        return ok.ifEmpty { names.filter { it !in broken } }   // all switched off: better all than a black box
    }

    private fun pick(): String? {
        val list = enabled().ifEmpty { return null }
        if (!cfg.optBoolean("random", true)) { val s = list.sorted(); return s[(s.indexOf(cur) + 1) % s.size] }
        repeat(4 * list.size + 4) {   // a shuffled bag: every preset once before any comes again
            if (bag.isEmpty()) bag = ArrayList(list.shuffled())
            val n = bag.removeAt(bag.size - 1)
            if (n in list && (n != cur || list.size == 1)) return n
        }
        return list.first()
    }

    companion object {
        fun presetNames(c: Context): List<String> =
            (c.assets.list("milkdrop/presets") ?: emptyArray()).filter { it.endsWith(".milk") }.map { it.removeSuffix(".milk") }.sorted()

        /** projectM looks textures up on disk: copied out of the APK once (again after an update). */
        fun textures(c: Context): String {
            val dir = java.io.File(c.filesDir, "milkdrop-textures/${c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime}")
            if (!dir.isDirectory) {
                dir.parentFile?.deleteRecursively(); dir.mkdirs()
                for (f in c.assets.list("milkdrop/textures") ?: emptyArray())
                    c.assets.open("milkdrop/textures/$f").use { i -> java.io.File(dir, f).outputStream().use { i.copyTo(it) } }
            }
            return dir.path
        }
    }
}

/**
 * Geiss, after Ryan Geiss's own description of how the 1998 plug-in worked (geisswerks.com/geiss/secrets.html): every frame the
 * sound's waveform is drawn into an 8-bit image, the whole image is warped through a displacement map (the weights sum to a
 * little under 1, so trails fade) and shown through one colour palette; on a strong beat a new map, and the palette drifts to
 * new colours. Looks: smooth zoom, vortex, fast swirl, horizontal tunnel, ripple; waves: one line, two lines, X-Y scope, dots.
 * OpenGL ES 2. Low-performance mode: 320 px instead of 480 (Geiss ran at 320x200..640x480: low resolution is part of the look).
 */
@UnstableApi
@SuppressLint("ViewConstructor")
class GeissView(c: Context) : GlVisView(c, "geiss", 2) {
    private var warp = 0; private var show = 0; private var wave = 0
    private val tex = IntArray(2); private val fbo = IntArray(2); private val pal = IntArray(1)
    private var cur = 0; private var w = 0; private var h = 0
    private val quad = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val pts = ByteBuffer.allocateDirect(2048 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val palBytes = ByteBuffer.allocateDirect(256 * 4)
    private var palFrom = randomPalette(); private var palTo = palFrom; private var palMix = 1f
    private var mode = -1; private var waveKind = -1
    private var z = 0.02f; private var rot = 0f; private var amp = 1f; private var decay = 0.97f
    private var since = 0f; private var avg = 0.02f; private var t0 = System.nanoTime()
    private val uni = HashMap<String, Int>()

    override fun target(low: Boolean) = if (low) 320 else 480

    override fun glCreated() {
        uni.clear()
        val quadVs = "attribute vec2 a;varying vec2 uv;void main(){uv=a*0.5+0.5;gl_Position=vec4(a,0.,1.);}"
        warp = program(quadVs,
            "precision highp float;varying vec2 uv;uniform sampler2D s;uniform float mode,t,z,rot,amp,decay,aspect;" +
            "void main(){vec2 p=uv-0.5;p.x*=aspect;float r=length(p),a=atan(p.y,p.x),k;" +
            "if(mode<0.5){k=1.0-z;a+=rot;r*=k;}" +                                     // smooth zoom
            "else if(mode<1.5){r*=1.0-z*0.6;a+=rot*4.0*(0.7-r);}" +                    // vortex
            "else if(mode<2.5){r*=1.0-z*0.3;a+=rot*6.0*r;}" +                          // fast swirl
            "else if(mode<3.5){p.y*=1.0-z*1.4;p.x+=amp*0.01*sin(p.y*12.0+t);r=length(p);a=atan(p.y,p.x);}" +  // horizontal tunnel
            "else{r*=1.0-z+amp*0.004*sin(r*40.0-t*3.0);a+=rot;}" +                     // ripple
            "vec2 q=vec2(cos(a),sin(a))*r;q.x/=aspect;q+=0.5;" +
            "gl_FragColor=vec4(texture2D(s,q).rgb*decay,1.);}")
        show = program(quadVs, "precision mediump float;varying vec2 uv;uniform sampler2D s,pal;void main(){float v=texture2D(s,uv).r;gl_FragColor=texture2D(pal,vec2(v,0.5));}")
        wave = program("attribute vec2 a;void main(){gl_PointSize=2.0;gl_Position=vec4(a,0.,1.);}", "precision mediump float;uniform float v;void main(){gl_FragColor=vec4(v,v,v,1.);}")
        glGenTextures(1, pal, 0); glBindTexture(GL_TEXTURE_2D, pal[0]); params()
        uploadPalette()
        tex.fill(0); fbo.fill(0)
        if (mode < 0) glNext()
    }

    override fun glSized(w: Int, h: Int) {
        this.w = w; this.h = h
        if (tex[0] != 0) { glDeleteTextures(2, tex, 0); glDeleteFramebuffers(2, fbo, 0) }
        glGenTextures(2, tex, 0); glGenFramebuffers(2, fbo, 0)
        for (i in 0..1) {
            glBindTexture(GL_TEXTURE_2D, tex[i]); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null); params()
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[i], 0)
            glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    override fun glReleased() {
        if (tex[0] != 0) { glDeleteTextures(2, tex, 0); glDeleteFramebuffers(2, fbo, 0); tex.fill(0) }
        if (pal[0] != 0) { glDeleteTextures(1, pal, 0); pal[0] = 0 }
        for (p in intArrayOf(warp, show, wave)) if (p != 0) glDeleteProgram(p)
        warp = 0; show = 0; wave = 0
    }

    override fun glNext() {
        mode = choose(ints("looks", 5), mode); waveKind = choose(ints("waves", 4), waveKind)
        z = 0.01f + rnd() * 0.03f; rot = (rnd() - 0.5f) * 0.04f; amp = 0.5f + rnd() * 2; decay = 0.955f + rnd() * 0.03f
        if (cfg.optBoolean("colors", true)) { palFrom = mixed(); palTo = randomPalette(); palMix = 0f }
        since = 0f
        showName("Geiss · ${LOOKS[mode]} · ${WAVES[waveKind]}")
    }

    override fun glFrame(dt: Float, fresh: Int, loud: Boolean) {
        if (tex[0] == 0) return
        since += dt
        val f = min(3f, dt / 16.7f)      // warp and decay per 60th of a second, so fewer frames do not mean slower motion
        var e = 0f
        for (i in 0 until 1024) e += l[i] * l[i]
        e /= 1024; avg = avg * 0.98f + e * 0.02f
        if (due(e)) glNext()
        if (palMix < 1) { palMix = min(1f, palMix + dt / 3000); uploadPalette() }
        val t = (System.nanoTime() - t0) / 1e9f
        // 1. warp the previous frame into the other buffer
        val src = cur; val dst = 1 - cur
        glBindFramebuffer(GL_FRAMEBUFFER, fbo[dst]); glViewport(0, 0, w, h)
        glUseProgram(warp); glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex[src])
        glUniform1i(u(warp, "s"), 0); glUniform1f(u(warp, "mode"), mode.toFloat()); glUniform1f(u(warp, "t"), t)
        glUniform1f(u(warp, "z"), z * (1 + e * 8) * f); glUniform1f(u(warp, "rot"), rot * f)
        glUniform1f(u(warp, "amp"), amp); glUniform1f(u(warp, "decay"), decay.pow(f)); glUniform1f(u(warp, "aspect"), w.toFloat() / h)
        draw(warp, quad, GL_TRIANGLE_STRIP, 0, 4)
        // 2. draw the waveform into it at full brightness
        pts.clear(); val g = 0.45f; val half = 512
        when (waveKind) {
            2 -> for (j in 0 until 1024) { pts.put(l[j] * 0.9f); pts.put(r[j] * 0.9f) }
            1 -> { for (k in 0 until half) { pts.put(k.toFloat() / half * 2 - 1); pts.put(0.35f + l[k * 2] * g) }
                   for (m in 0 until half) { pts.put(m.toFloat() / half * 2 - 1); pts.put(-0.35f + r[m * 2] * g) } }
            else -> for (q in 0 until 1024) { pts.put(q / 1024f * 2 - 1); pts.put(l[q] * g * 1.4f) }
        }
        val n = pts.position() / 2; pts.position(0)
        glUseProgram(wave); glUniform1f(u(wave, "v"), 1f)
        val prim = if (waveKind == 3) GL_POINTS else GL_LINE_STRIP
        if (waveKind == 1) { draw(wave, pts, prim, 0, half); draw(wave, pts, prim, half, half) } else draw(wave, pts, prim, 0, n)
        // 3. show it through the palette
        glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, w, h)
        glUseProgram(show)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex[dst]); glUniform1i(u(show, "s"), 0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, pal[0]); glUniform1i(u(show, "pal"), 1)
        glActiveTexture(GL_TEXTURE0)
        draw(show, quad, GL_TRIANGLE_STRIP, 0, 4)
        cur = dst
    }

    /** The original switched "on a good beat"; or a fixed interval; or never. */
    private fun due(e: Float): Boolean = when (val c = cfg.optString("change", "beat")) {
        "never" -> false
        "beat" -> (e > avg * 2.2f && e > 0.004f && since > 6000) || since > 20000
        else -> since > (c.toIntOrNull() ?: 30) * 1000
    }

    private fun ints(key: String, all: Int): List<Int> =
        (cfg.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optInt(it, -1) } } ?: emptyList()).filter { it in 0 until all }
            .ifEmpty { (0 until all).toList() }
    private fun choose(list: List<Int>, curr: Int): Int {
        if (!cfg.optBoolean("random", true)) return list[(list.indexOf(curr) + 1) % list.size]
        if (list.size == 1) return list[0]
        var v: Int; do { v = list[(rnd() * list.size).toInt().coerceAtMost(list.size - 1)] } while (v == curr); return v
    }
    private fun rnd() = Math.random().toFloat()

    // the palette: 256 colours from black through two random hues to white, like Geiss's colour maps
    private fun randomPalette(): Array<FloatArray> {
        val h1 = rnd(); val h2 = (h1 + 0.2f + rnd() * 0.6f) % 1f
        val c1 = hsv(h1, 1f, 1f); val c2 = hsv(h2, 0.8f, 1f)
        return Array(256) { i ->
            val x = i / 255f
            when {
                x < 0.45f -> { val k = x / 0.45f; floatArrayOf(c1[0] * k, c1[1] * k, c1[2] * k) }
                x < 0.8f -> { val k = (x - 0.45f) / 0.35f; FloatArray(3) { c1[it] + (c2[it] - c1[it]) * k } }
                else -> { val k = (x - 0.8f) / 0.2f; FloatArray(3) { c2[it] + (1 - c2[it]) * k } }
            }
        }
    }
    private fun hsv(h: Float, s: Float, v: Float): FloatArray {
        val i = floor(h * 6).toInt(); val f = h * 6 - i; val p = v * (1 - s); val q = v * (1 - f * s); val u = v * (1 - (1 - f) * s)
        return when (i % 6) { 0 -> floatArrayOf(v, u, p); 1 -> floatArrayOf(q, v, p); 2 -> floatArrayOf(p, v, u); 3 -> floatArrayOf(p, q, v); 4 -> floatArrayOf(u, p, v); else -> floatArrayOf(v, p, q) }
    }
    private fun mixed() = Array(256) { i -> FloatArray(3) { c -> palFrom[i][c] + (palTo[i][c] - palFrom[i][c]) * palMix } }
    private fun uploadPalette() {
        palBytes.clear()
        for (i in 0 until 256) {
            for (c in 0..2) palBytes.put((255 * (palFrom[i][c] + (palTo[i][c] - palFrom[i][c]) * palMix)).toInt().coerceIn(0, 255).toByte())
            palBytes.put(255.toByte())
        }
        palBytes.position(0)
        glBindTexture(GL_TEXTURE_2D, pal[0]); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 256, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, palBytes)
    }

    private fun u(p: Int, name: String) = uni.getOrPut("$p/$name") { glGetUniformLocation(p, name) }
    private fun draw(p: Int, buf: FloatBuffer, prim: Int, first: Int, count: Int) {
        val a = uni.getOrPut("$p/a@") { glGetAttribLocation(p, "a") }
        buf.position(0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        glEnableVertexAttribArray(a); glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, buf); glDrawArrays(prim, first, count)
    }
    private fun params() {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }
    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = glCreateShader(type).also { glShaderSource(it, src); glCompileShader(it) }
        return glCreateProgram().also { p -> glAttachShader(p, shader(GL_VERTEX_SHADER, vs)); glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs)); glLinkProgram(p) }
    }

    private companion object {
        val LOOKS = listOf("Smooth zoom", "Vortex", "Fast swirl", "Horizontal tunnel", "Ripple")
        val WAVES = listOf("one line", "two lines", "X-Y scope", "dots")
        fun floats(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
    }
}
