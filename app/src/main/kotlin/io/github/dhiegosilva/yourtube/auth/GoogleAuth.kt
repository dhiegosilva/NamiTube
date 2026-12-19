package io.github.dhiegosilva.yourtube.auth

import io.github.dhiegosilva.yourtube.Prefs
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Sign-in state. Signing in happens on Google's own page inside the app ([io.github.dhiegosilva.yourtube.ui.LoginActivity]),
 * which leaves the youtube.com session in [session]; there is no other login method.
 */
class GoogleAuth(private val prefs: Prefs, private val http: OkHttpClient, val session: CookieSession) {
    val signedIn get() = session.active

    /** After the sign-in page stored a new session: forget what belonged to an earlier account. */
    fun signedIn() = forgetAccount()

    fun signOut() {
        if (session.active) {   // end the session at YouTube too (best effort), not just forget it here
            val cookie = session.header()
            Thread { runCatching { http.newCall(Request.Builder().url("https://www.youtube.com/logout").header("Cookie", cookie).build()).execute().close() } }.start()
        }
        session.clear(); forgetAccount()
    }

    private fun forgetAccount() { prefs.accountName = null; prefs.accountThumb = null; prefs.saveChannels(emptyList()) }
}
