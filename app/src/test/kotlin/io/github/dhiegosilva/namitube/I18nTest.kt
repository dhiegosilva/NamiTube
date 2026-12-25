package io.github.dhiegosilva.namitube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every translation parses and keeps the {0}, {1}… placeholders of its English text; every language in I18n has a file. */
class I18nTest {
    private val dir = File("src/main/assets/i18n")

    @Test fun placeholdersMatch() {
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("no translation files in ${dir.absolutePath}", files.isNotEmpty())
        val ph = Regex("\\{\\d+\\}")
        for (f in files) {
            val o = JSONObject(f.readText())
            for (k in o.keys()) assertEquals("${f.name}: $k", ph.findAll(k).map { it.value }.sorted().toList(), ph.findAll(o.getString(k)).map { it.value }.sorted().toList())
        }
    }

    @Test fun everyLanguageHasAFile() {
        for ((code, _) in I18n.languages) if (code != "en") assertTrue("missing $code.json", File(dir, "$code.json").exists())
    }

    @Test fun englishFallbackFillsArguments() {
        assertEquals("Added “x” 3", tr("Added “{0}” {1}", "x", 3))
    }
}
