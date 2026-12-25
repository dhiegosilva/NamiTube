package io.github.dhiegosilva.namitube.remote

import io.github.dhiegosilva.namitube.tr

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.music.MediaCache
import io.github.dhiegosilva.namitube.music.MusicClient
import io.github.dhiegosilva.namitube.music.MusicService
import io.github.dhiegosilva.namitube.ui.PlayerActivity
import io.github.dhiegosilva.namitube.yt.VideoItem
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The video player on screen, as the remote sees it (registered by PlayerActivity while it is visible). */
interface VideoTarget {
    val item: VideoItem
    val queue: List<VideoItem>
    val player: Player
    fun next()
    fun previous()
    fun open(v: VideoItem, list: List<VideoItem>)
    fun close()
}

/** Players tell the host that something changed (main thread). */
object RemoteHub {
    var video: VideoTarget? = null; set(v) { field = v; changed() }
    @Volatile var onChange: (() -> Unit)? = null
    fun changed() { onChange?.invoke() }
}

/**
 * The car side: a small HTTP server on the local network (the phone's hotspot) that phones running NamiTube control.
 * Pairing: the phone sends the 4-digit code shown in the car's settings once and gets a random token.
 * State: phones long-poll GET /state; every player change wakes them, so both stay in sync without polling traffic.
 * Idle cost: one thread blocked in accept(), nothing else.
 */
@UnstableApi
class RemoteHost(private val app: App) {
    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    private var reg: NsdManager.RegistrationListener? = null
    private val lock = Object()
    private val boot = java.lang.Long.toHexString(SecureRandom().nextLong())
    @Volatile private var version = 0L
    @Volatile private var snap = JSONObject()
    @Volatile private var snapAt = 0L
    private val clients = AtomicInteger()
    private var music: MusicClient? = null
    @Volatile private var fails = 0
    @Volatile private var lockedUntil = 0L
    private val volume by lazy { CarVolume(app) { RemoteHub.changed() } }

    val running get() = server != null
    val port get() = server?.localPort ?: Wire.PORT
    val name: String get() = "NamiTube on ${Build.MODEL}"

    fun start() {
        if (server != null) return
        val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(Wire.PORT)) } }.getOrElse { ServerSocket(0) }
        server = s
        RemoteHub.onChange = { main.removeCallbacks(rebuild); main.postDelayed(rebuild, 120) }
        main.post { volume.watch(); rebuild.run() }
        thread(name = "remote-accept", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                if (clients.incrementAndGet() > 16) { clients.decrementAndGet(); runCatching { c.close() }; continue }
                thread(name = "remote-conn", isDaemon = true) { try { serve(c) } finally { clients.decrementAndGet(); runCatching { c.close() } } }
            }
        }
        announce(s.localPort)
    }

    fun stop() {
        RemoteHub.onChange = null
        main.post { volume.unwatch() }
        reg?.let { runCatching { (app.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(it) } }; reg = null
        runCatching { server?.close() }; server = null
        synchronized(lock) { lock.notifyAll() }
        music?.release(); music = null
    }

    /** mDNS / DNS-SD, so phones find the car without typing an address. */
    private fun announce(port: Int) {
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply { serviceName = name; serviceType = Wire.NSD_TYPE; this.port = port }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); reg = l }
    }

    // ---------------------------------------------------------------- HTTP

    private fun serve(c: Socket) {
        c.soTimeout = 10_000
        val req = runCatching { Wire.read(BufferedInputStream(c.getInputStream())) }.getOrNull() ?: return
        val out = c.getOutputStream()
        val (code, j) = when {
            req.path == "/hello" -> 200 to JSONObject().put("app", Wire.APP).put("name", name).put("v", 1)
            req.path == "/pair" && req.method == "POST" -> pair(req.body)
            !authorized(req.headers[Wire.TOKEN]) -> 401 to JSONObject().put("error", "not paired")
            req.path == "/state" -> 200 to waitState(req.query["since"]?.toLongOrNull() ?: 0, req.query["boot"])
            req.path == "/cmd" && req.method == "POST" -> runCatching { JSONObject(req.body) }.getOrNull()
                ?.let { cmd -> main.post { runCatching { exec(cmd) } }; 200 to JSONObject().put("ok", true) } ?: (400 to JSONObject().put("error", "bad json"))
            else -> 404 to JSONObject().put("error", "unknown")
        }
        runCatching { Wire.write(out, code, j.toString()) }
    }

    private fun pair(body: String): Pair<Int, JSONObject> {
        val now = SystemClock.elapsedRealtime()
        if (now < lockedUntil) return 429 to JSONObject().put("error", tr("Too many wrong codes, wait a minute"))
        val code = runCatching { JSONObject(body).getString("code") }.getOrDefault("")
        if (!MessageDigest.isEqual(code.toByteArray(), app.prefs.remoteCode.toByteArray())) {
            if (++fails >= 5) { fails = 0; lockedUntil = now + 60_000 }
            return 403 to JSONObject().put("error", tr("Wrong code"))
        }
        fails = 0
        val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        app.prefs.addRemoteToken(token)
        return 200 to JSONObject().put("token", token).put("name", name)
    }
    private fun authorized(t: String?) = t != null && app.prefs.remoteTokens().any { MessageDigest.isEqual(it.toByteArray(), t.toByteArray()) }

    /** Answers at once if the phone is behind (or the car restarted), else waits up to 20 s for the next change. */
    private fun waitState(since: Long, theirBoot: String?): JSONObject {
        if (theirBoot == boot) synchronized(lock) {
            val end = SystemClock.elapsedRealtime() + 20_000
            while (version <= since && server != null) { val left = end - SystemClock.elapsedRealtime(); if (left <= 0) break; lock.wait(left) }
        }
        val j = JSONObject(snap.toString()).put("v", version).put("boot", boot)
        if (j.optBoolean("playing")) j.put("pos", (j.optLong("pos") + SystemClock.elapsedRealtime() - snapAt).coerceAtMost(j.optLong("dur").takeIf { it > 0 } ?: Long.MAX_VALUE))
        return j
    }

    // ---------------------------------------------------------------- state (main thread)

    private val rebuild = Runnable {
        val j = JSONObject()
        val v = RemoteHub.video
        val mp = MusicService.player?.takeIf { it.currentMediaItem != null }
        when {
            v != null -> {
                val p = v.player
                val i = v.queue.indexOfFirst { it.id == v.item.id }
                j.put("kind", "video").put("item", Wire.json(v.item)).put("index", i.coerceAtLeast(0))
                    .put("queue", Wire.array(if (i >= 0) v.queue.drop(i).take(30) else listOf(v.item)))
                state(j, p)
            }
            mp != null -> {
                val i = mp.currentMediaItemIndex
                val q = (i until minOf(mp.mediaItemCount, i + 30)).map { MediaCache.videoItem(mp.getMediaItemAt(it)) }
                j.put("kind", "music").put("item", Wire.json(MediaCache.videoItem(mp.currentMediaItem!!))).put("index", 0).put("queue", Wire.array(q))
                state(j, mp)
            }
            else -> j.put("kind", "idle")
        }
        runCatching { j.put("vol", volume.level).put("volMax", volume.max) }
        snap = j; snapAt = SystemClock.elapsedRealtime()
        synchronized(lock) { version++; lock.notifyAll() }
    }

    private fun state(j: JSONObject, p: Player) {
        j.put("playing", p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING))
            .put("buffering", p.playbackState == Player.STATE_BUFFERING)
            .put("pos", p.currentPosition.coerceAtLeast(0)).put("dur", p.duration.takeIf { it > 0 } ?: 0)
    }

    // ---------------------------------------------------------------- commands (main thread)

    private fun musicClient() = music ?: MusicClient(app).also { music = it }

    private fun exec(j: JSONObject) {
        val v = RemoteHub.video
        val target: Player? = v?.player ?: MusicService.player
        when (j.getString("op")) {
            "play" -> {
                val items = Wire.items(j.optJSONArray("items")).filter { !it.isLocal }.ifEmpty { return }
                val i = j.optInt("index").coerceIn(0, items.size - 1)
                if (j.optString("kind") == "video") {
                    MusicService.player?.pause()
                    if (v != null) v.open(items[i], items)
                    else app.startActivity(PlayerActivity.intent(app, items[i], items).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    v?.close()
                    musicClient().play(items, i)
                }
            }
            "toggle" -> target?.let { if (it.isPlaying || it.playWhenReady) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
            "pause" -> target?.pause()
            "resume" -> target?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() }
            "next" -> if (v != null) v.next() else MusicService.player?.seekToNext()
            "prev" -> if (v != null) v.previous() else MusicService.player?.seekToPrevious()
            "seek" -> target?.seekTo(j.optLong("ms").coerceAtLeast(0))
            "vol" -> if (j.has("set")) volume.set(j.optInt("set")) else volume.step(j.optInt("step").coerceIn(-5, 5))
            "jump" -> {   // an entry of the "up next" list the phone shows (offset from the current item)
                val k = j.optInt("offset"); if (k <= 0) return
                if (v != null) v.queue.getOrNull(v.queue.indexOfFirst { it.id == v.item.id } + k)?.let { v.open(it, v.queue) }
                else MusicService.player?.let { p -> val t = p.currentMediaItemIndex + k; if (t < p.mediaItemCount) { p.seekToDefaultPosition(t); p.prepare(); p.play() } }
            }
            "queueNext" -> j.optJSONObject("item")?.let { musicClient().playNext(Wire.item(it)) }
            "queueAdd" -> j.optJSONObject("item")?.let { musicClient().addToQueue(Wire.item(it)) }
        }
    }
}
