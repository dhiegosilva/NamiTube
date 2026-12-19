package io.github.dhiegosilva.yourtube.download

import io.github.dhiegosilva.yourtube.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.music.AudioPick
import io.github.dhiegosilva.yourtube.music.LyricsRepo
import io.github.dhiegosilva.yourtube.net.YtDownloader
import io.github.dhiegosilva.yourtube.yt.ResolvedVideo
import io.github.dhiegosilva.yourtube.player.Plan
import io.github.dhiegosilva.yourtube.player.Planner
import io.github.dhiegosilva.yourtube.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Works through the download queue one entry at a time, in the foreground (notification with progress). Stream links are looked up
 * right before each download (they expire after ~6 h, so a long queue cannot be resolved up front). Files are fetched in bounded
 * 4 MB range requests (full speed instead of googlevideo's bitrate throttle) and resume from a .part file after an interruption.
 */
class DownloadService : Service() {
    private val app get() = application as App
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val nm get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("Downloads"), NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, NOTE, note(tr("Preparing downloads"), null), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        if (job?.isActive != true) job = scope.launch { work() }
        return START_NOT_STICKY
    }

    private fun note(text: String, progress: Int?, sub: String? = null) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(text).setContentText(sub).setOnlyAlertOnce(true).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .apply { if (progress != null) setProgress(100, progress, progress < 0) }.build()

    private suspend fun work() {
        val store = app.downloads
        var done = 0
        while (true) {
            val e = store.nextQueued() ?: break
            if (app.prefs.dlWifiOnly && getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                nm.notify(NOTE, note(tr("Waiting for Wi-Fi"), -1, tr("{0} downloads waiting", store.pending()))); delay(30_000); continue
            }
            download(e, done + 1, done + store.pending())
            done++
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun download(e: DownloadStore.Entry, n: Int, total: Int) = withContext(Dispatchers.IO) {
        val store = app.downloads
        e.state = DownloadStore.State.RUNNING; e.progress = 0f; store.changed(true)
        try {
            val look = suspend { if (e.video) app.resolver.resolve(e.id, fresh = true) else app.resolver.resolveSong(e.id, e.title, e.channel, fresh = true) }
            var v = look()
            if (v.live) throw IOException(tr("live streams cannot be downloaded"))
            if (e.title.isEmpty()) { e.title = v.title; e.channel = v.channel; e.channelId = v.channelId; e.durationSec = v.durationSec }
            val a = AudioPick.best(v.audio) ?: throw IOException(tr("no audio stream"))
            val vs = if (!e.video) null else (Planner(v, app.prefs.playPrefs(false).copy(maxHeight = app.prefs.dlVideoHeight, ceiling = 0), app.caps).first() as? Plan.Adaptive)?.video
                ?: throw IOException(tr("no video stream up to {0}p", app.prefs.dlVideoHeight))
            val ext = { mime: String -> if (mime.contains("webm")) "webm" else if (mime.startsWith("audio")) "m4a" else "mp4" }
            val kind = if (e.video) "v" else "a"
            val audioOut = File(store.dir, "${e.id}.$kind.audio.${ext(a.mime)}")
            val videoOut = vs?.let { File(store.dir, "${e.id}.$kind.video.${ext(it.mime)}") }
            val label = tr("{0}  ({1} of {2})", e.title, n, total)
            // the video file is most of the bytes: weight it 85 %
            // googlevideo now and then refuses a fresh link (403): look the stream up again and resume where the .part ends
            val again = { pick: (ResolvedVideo) -> String? -> suspend { v = look(); pick(v) ?: throw IOException(tr("stream gone")) } }
            if (videoOut != null) fetch(vs.url, videoOut, again { r -> r.video.firstOrNull { it.itag == vs.itag }?.url }) { p -> progress(e, p * 0.85f, label) }
            fetch(a.url, audioOut, again { r -> r.audio.firstOrNull { it.itag == a.itag }?.url ?: AudioPick.best(r.audio)?.url }) { p -> progress(e, (if (videoOut != null) 0.85f else 0f) + p * (if (videoOut != null) 0.15f else 1f), label) }
            val thumb = File(store.dir, "${e.id}.$kind.jpg")
            runCatching { fetch("https://i.ytimg.com/vi/${e.id}/mqdefault.jpg", thumb, null) {} }
            if (store.get(e.key) == null) { audioOut.delete(); videoOut?.delete(); thumb.delete(); return@withContext }   // removed meanwhile
            e.audioFile = audioOut.path; e.videoFile = videoOut?.path; e.thumbFile = thumb.takeIf { it.exists() }?.path
            e.bytes = audioOut.length() + (videoOut?.length() ?: 0) + thumb.length()
            e.label = if (vs != null) "${vs.codec.label} ${vs.height}p" + (if (vs.fps > 30) "60" else "") + " + ${a.bitrate} kbit/s" else "${a.codecName.substringBefore('.')} ${a.bitrate} kbit/s"
            if (!e.video) runCatching { LyricsRepo.get(app, e.id, e.title, e.channel, v.durationSec) }   // offline lyrics for downloaded songs
            e.state = DownloadStore.State.DONE; e.progress = 1f; e.error = null
        } catch (x: CancellationException) { throw x } catch (x: Exception) {
            e.state = DownloadStore.State.FAILED; e.error = x.message?.take(140)
        }
        store.changed(true)
    }

    private var lastNote = 0L
    private fun progress(e: DownloadStore.Entry, p: Float, label: String) {
        e.progress = p
        val now = System.currentTimeMillis()
        if (now - lastNote < 700) return
        lastNote = now
        app.downloads.changed(false)
        nm.notify(NOTE, note(tr("Downloading"), (p * 100).toInt(), label))
    }

    /** Bounded range requests into <out>.part, resumable; renamed to [out] when complete. */
    private suspend fun fetch(first: String, out: File, refresh: (suspend () -> String)?, onProgress: (Float) -> Unit) {
        var url = first
        var refreshes = 0
        var retry = false
        val part = File(out.path + ".part")
        var pos = if (part.exists()) part.length() else 0L
        var total = -1L
        FileOutputStream(part, true).use { os ->
            while (true) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val rq = Request.Builder().url(url).header("User-Agent", YtDownloader.USER_AGENT).header("Range", "bytes=$pos-${pos + CHUNK - 1}").build()
                app.downloader.client.newCall(rq).execute().use { r ->
                    if (r.code == 416) return@use
                    if ((r.code == 403 || r.code == 410) && refresh != null && refreshes < 2) { refreshes++; retry = true; return@use }
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { total = it }
                    val body = r.body ?: throw IOException(tr("empty response"))
                    val n = body.byteStream().use { it.copyTo(os, 64 * 1024) }
                    pos += n
                    if (r.code == 200) total = pos   // server sent everything at once
                }
                if (retry) { retry = false; url = refresh!!(); continue }
                if (total > 0) onProgress((pos.toFloat() / total).coerceIn(0f, 1f))
                if (total in 0..pos || total < 0) break
            }
        }
        if (out.exists()) out.delete()
        if (!part.renameTo(out)) throw IOException(tr("cannot save {0}", out.name))
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTE = 7
        private const val CHUNK = 4L * 1024 * 1024
        /** Starts the queue if anything waits. */
        fun kick(c: Context) {
            val app = c.applicationContext as App
            if (app.downloads.pending() > 0) ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java))
        }
    }
}
