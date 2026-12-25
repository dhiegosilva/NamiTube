package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Dialogs used by both the main screen and the player. */
object Dialogs {

    /** Sign-in on Google's own page inside the app ([LoginActivity]). */
    fun signIn(a: AppCompatActivity, done: () -> Unit) = LoginActivity.open(a, done)

    /**
     * "Save to playlist", like youtube.com's: every playlist of the account with a tick where the video already is; ticking adds it,
     * unticking takes it out again, at once. Plus "New playlist". [signedIn] runs after a sign-in this needed.
     */
    fun saveToPlaylist(a: AppCompatActivity, v: VideoItem, signedIn: () -> Unit) {
        val app = a.application as App
        if (!app.auth.signedIn) {
            ThemedDialog(a).setMessage(tr("Sign in with your Google account to save videos to your YouTube playlists."))
                .setPositiveButton(tr("Sign in")) { _, _ -> signIn(a) { signedIn(); saveToPlaylist(a, v, signedIn) } }.setNegativeButton(tr("Cancel"), null).show(); return
        }
        a.lifecycleScope.launch {
            val pls = try { app.api.playlists(v.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not load your playlists: {0}", e.message)); return@launch }
            val names = pls.map { if (it.count >= 0) "${it.title}   (${it.count})" else it.title }
            ThemedDialog(a).setTitle(tr("Save to playlist"))
                .setMultiChoiceItems(names.toTypedArray(), BooleanArray(pls.size) { pls[it].has }) { _, i, on ->
                    if (on) add(a, pls[i].id, pls[i].title, v) else remove(a, pls[i].id, pls[i].title, v)
                }
                .setNeutralButton(tr("＋  New playlist")) { _, _ -> newPlaylist(a) { id, name -> add(a, id, name, v) } }
                .setPositiveButton(tr("Done"), null).show()
        }
    }

    /** "Add to playlist" for several videos (a table's ticked lines): one of the account's playlists, or a new one. */
    fun addAll(a: AppCompatActivity, videos: List<VideoItem>, signedIn: () -> Unit, done: () -> Unit) {
        val app = a.application as App
        if (!app.auth.signedIn) {
            ThemedDialog(a).setMessage(tr("Sign in with your Google account to save videos to your YouTube playlists."))
                .setPositiveButton(tr("Sign in")) { _, _ -> signIn(a) { signedIn(); addAll(a, videos, signedIn, done) } }.setNegativeButton(tr("Cancel"), null).show(); return
        }
        fun into(id: String, title: String) = a.lifecycleScope.launch {
            var added = 0
            try {
                app.api.addToPlaylist(id, videos.map { it.id }) { added = it }
                toast(a, tr("Saved to {0}", title)); done()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast(a, tr("Saved {0} of {1}: {2}", added, videos.size, e.message)) }
        }
        a.lifecycleScope.launch {
            // the two liked lists are filled by the like button, not by adding
            val pls = try { app.api.playlists().filter { it.id != "LL" && it.id != "LM" } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not load your playlists: {0}", e.message)); return@launch }
            Menus.show(a, tr("Add to playlist ({0})", videos.size),
                listOf(MenuItem(R.drawable.ic_add, tr("＋  New playlist").removePrefix("＋").trim()) { newPlaylist(a) { id, name -> into(id, name) } }) +
                    pls.map { pl -> MenuItem(R.drawable.ic_playlist, pl.title, value = if (pl.count >= 0) pl.count.toString() else null) { into(pl.id, pl.title) } })
        }
    }

    /** Asks for a name, creates the private playlist and hands it to [then]. */
    private fun newPlaylist(a: AppCompatActivity, then: (id: String, title: String) -> Unit) {
        val app = a.application as App
        val et = EditText(a).apply { hint = tr("Playlist name"); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; setTextColor(a.col(R.color.text)) }
        val box = FrameLayout(a).apply { setPadding(a.dp(20), a.dp(8), a.dp(20), 0); addView(et) }
        ThemedDialog(a).setTitle(tr("New private playlist")).setView(box).setPositiveButton(tr("Create")) { _, _ ->
            val name = et.text.toString().trim().ifEmpty { "NamiTube" }
            a.lifecycleScope.launch {
                try { then(app.api.createPlaylist(name), name) }
                catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not create the playlist: {0}", e.message)) }
            }
        }.setNegativeButton(tr("Cancel"), null).show()
    }

    private fun add(a: AppCompatActivity, id: String, title: String, v: VideoItem) {
        val app = a.application as App
        a.lifecycleScope.launch {
            try { app.api.addToPlaylist(id, listOf(v.id)); toast(a, tr("Saved to {0}", title)) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not save: {0}", e.message)) }
        }
    }

    /** Takes [v] out of a playlist ("LL" / "LM": removes the like); [done] runs after it worked. */
    fun remove(a: AppCompatActivity, id: String, title: String, v: VideoItem, done: () -> Unit = {}) {
        val app = a.application as App
        a.lifecycleScope.launch {
            try { app.api.removeFromPlaylist(id, v.id); toast(a, tr("Removed from {0}", title)); done() }
            catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not remove: {0}", e.message)) }
        }
    }

    /** The Subscribe button of a channel: the state comes from the account's subscriptions kept on the device; [changed] runs after a change. */
    fun subscription(a: AppCompatActivity, ch: io.github.dhiegosilva.namitube.yt.Channel, changed: () -> Unit): Row.Subscribe {
        val app = a.application as App
        val on = app.auth.signedIn && app.prefs.channels().any { it.id == ch.id }
        fun apply(want: Boolean) {
            a.lifecycleScope.launch {
                try {
                    if (want) app.api.subscribe(ch.id) else app.api.unsubscribe(ch.id)
                    val rest = app.prefs.channels().filter { it.id != ch.id }
                    app.prefs.saveChannels(if (want) (rest + ch).sortedBy { it.title.lowercase() } else rest)
                    app.repo.clear()
                    toast(a, if (want) tr("Subscribed to {0}", ch.title) else tr("Unsubscribed from {0}", ch.title))
                    changed()
                } catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not change the subscription: {0}", e.message)) }
            }
        }
        return Row.Subscribe(on) {
            when {
                !app.auth.signedIn -> ThemedDialog(a).setMessage(tr("Sign in with your Google account to subscribe to channels."))
                    .setPositiveButton(tr("Sign in")) { _, _ -> signIn(a) { changed() } }.setNegativeButton(tr("Cancel"), null).show()
                on -> ThemedDialog(a).setMessage(tr("Unsubscribe from {0}?", ch.title)).setPositiveButton(tr("Unsubscribe")) { _, _ -> apply(false) }.setNegativeButton(tr("Cancel"), null).show()
                else -> apply(true)
            }
        }
    }

    /** Adds a public playlist to the library or removes it again ([on] = what to do); [done] runs after it worked. */
    fun savePlaylist(a: AppCompatActivity, id: String, title: String, on: Boolean, done: () -> Unit) {
        val app = a.application as App
        if (!app.auth.signedIn) {
            ThemedDialog(a).setMessage(tr("Sign in with your Google account to save playlists to your library."))
                .setPositiveButton(tr("Sign in")) { _, _ -> signIn(a) { done() } }.setNegativeButton(tr("Cancel"), null).show(); return
        }
        a.lifecycleScope.launch {
            try { app.api.savePlaylist(id, on); toast(a, if (on) tr("Saved to {0}", tr("your library")) else tr("Removed from {0}", tr("your library"))); app.repo.clear(); done() }
            catch (e: CancellationException) { throw e } catch (e: Exception) { toast(a, tr("Could not save: {0}", e.message)) }
        }
    }

    private fun toast(a: AppCompatActivity, t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()
}

/** The choice between keeping the wanted resolution and using less data (Settings and the player's menu). */
fun qualityName(dataSaver: Boolean) = if (dataSaver) tr("Data saving") else tr("Quality")
fun qualityDetail(dataSaver: Boolean) = if (dataSaver) tr("Prefers AV1, then VP9: less data, sometimes at a lower resolution")
    else tr("Keeps the resolution you choose, with whichever codec offers it")
