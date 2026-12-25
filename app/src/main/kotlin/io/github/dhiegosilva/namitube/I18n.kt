package io.github.dhiegosilva.namitube

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * Translations, gettext style: the English text in the code is the key, assets/i18n/<lang>.json maps it to another language.
 * {0}, {1}… stand for the arguments. A missing entry shows the English text, so a half-done language still works.
 * tools/i18n-wrap.py collects the keys (tr("…") and tk("…")) for translators.
 */
object I18n {
    /** Code and name (in that language) of every language with a file in assets/i18n, plus English. */
    val languages = listOf("en" to "English", "de" to "Deutsch", "pt" to "Português (Brasil)", "es" to "Español", "fr" to "Français", "it" to "Italiano")
    @Volatile private var map: Map<String, String> = emptyMap()
    var lang = "en"; private set

    /** [pref] is "system" or a language code. */
    fun init(c: Context, pref: String) {
        val want = if (pref == "system") Locale.getDefault().language else pref
        lang = if (languages.any { it.first == want }) want else "en"
        map = if (lang == "en") emptyMap() else load(c, lang)
    }

    private fun load(c: Context, l: String): Map<String, String> = runCatching {
        val o = JSONObject(c.assets.open("i18n/$l.json").bufferedReader().use { it.readText() })
        o.keys().asSequence().associateWith { o.getString(it) }.filterValues { it.isNotEmpty() }
    }.getOrDefault(emptyMap())

    fun get(s: String) = map[s] ?: s
}

/** The text in the user's language, with {0}, {1}… replaced by [args]. */
fun tr(s: String, vararg args: Any?): String {
    var r = I18n.get(s)
    args.forEachIndexed { i, v -> r = r.replace("{$i}", v.toString()) }
    return r
}

/** Marks a text as translatable where it is stored (enum labels); it is translated where it is shown, with [tr]. */
fun tk(s: String) = s
