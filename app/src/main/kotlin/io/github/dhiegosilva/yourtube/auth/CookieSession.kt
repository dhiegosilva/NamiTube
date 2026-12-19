package io.github.dhiegosilva.yourtube.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The YouTube session of the in-app Google sign-in: the cookies of youtube.com. They are as powerful as a password for this
 * account, so they are kept only in app-private storage, encrypted with an AES key that lives in the Android Keystore
 * (never readable, not even with a backup; allowBackup is off anyway), and sent only to youtube.com / google.com.
 */
class CookieSession(ctx: Context) {
    private val sp = ctx.getSharedPreferences("session", Context.MODE_PRIVATE)
    @Volatile private var cookies: MutableMap<String, String>? = null

    val active get() = load().containsKey("SAPISID") || load().containsKey("__Secure-3PAPISID")

    @Synchronized private fun load(): MutableMap<String, String> {
        cookies?.let { return it }
        val m = LinkedHashMap<String, String>()
        sp.getString("c", null)?.let { enc -> runCatching { decrypt(enc) }.getOrNull()?.let { parse(it, m) } }
        cookies = m
        return m
    }

    /** Header value for youtube.com requests. */
    fun header(): String = load().entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** Replaces everything with the cookies of a fresh sign-in ("a=1; b=2" as CookieManager returns them). */
    @Synchronized fun save(cookieHeader: String) { val m = LinkedHashMap<String, String>(); parse(cookieHeader, m); cookies = m; persist() }

    /** Google rotates some cookies (__Secure-*PSIDTS); keep what youtube.com sets so the session stays fresh. */
    @Synchronized fun update(setCookies: List<String>) {
        if (setCookies.isEmpty() || !active) return
        val m = load(); var changed = false
        for (sc in setCookies) {
            val kv = sc.substringBefore(';'); val k = kv.substringBefore('=').trim(); val v = kv.substringAfter('=', "")
            if (k.isEmpty()) continue
            val expired = sc.contains("Max-Age=0", true) || sc.contains("expires=Thu, 01 Jan 1970", true) || v.isEmpty()
            if (expired) { if (m.remove(k) != null) changed = true } else if (m[k] != v) { m[k] = v; changed = true }
        }
        if (changed) persist()
    }

    @Synchronized fun clear() { cookies = LinkedHashMap(); sp.edit().remove("c").apply() }

    /** "SAPISIDHASH <ts>_<sha1(ts SAPISID origin)>", what youtube.com's own pages send with signed-in API calls. */
    fun authorization(origin: String): String {
        val sapisid = load()["SAPISID"] ?: load()["__Secure-3PAPISID"] ?: return ""
        val ts = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1").digest("$ts $sapisid $origin".toByteArray()).joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${ts}_$hash"
    }

    private fun parse(s: String, into: MutableMap<String, String>) {
        s.split(';').forEach { p -> val k = p.substringBefore('=').trim(); if (k.isNotEmpty() && '=' in p) into[k] = p.substringAfter('=').trim() }
    }

    private fun persist() { sp.edit().putString("c", encrypt(header())).apply() }

    // ------------------------------------------------------------------ Android Keystore AES-GCM

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String {
        val b = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private companion object { const val ALIAS = "yourtube-session" }
}
