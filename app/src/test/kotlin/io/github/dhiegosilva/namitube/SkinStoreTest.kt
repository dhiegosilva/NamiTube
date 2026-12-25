package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.ui.SkinEntry
import io.github.dhiegosilva.namitube.ui.SkinStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinStoreTest {
    private val repo = "https://example.github.io/skins/index.json"

    @Test fun indexUrlAcceptsTheUsualForms() {
        assertEquals("https://example.org/skins/index.json", SkinStore.indexUrl("https://example.org/skins/index.json"))
        assertEquals("https://example.org/skins/index.json", SkinStore.indexUrl("example.org/skins/"))
        assertEquals("https://dhiegosilva.github.io/NamiTube-Skins/index.json", SkinStore.indexUrl("https://github.com/DhiegoSilva/NamiTube-Skins.git"))
        assertNull(SkinStore.indexUrl("http://example.org/index.json"))   // plain http is refused (except localhost)
        assertEquals("http://localhost:8000/index.json", SkinStore.indexUrl("http://localhost:8000/"))
        assertNull(SkinStore.indexUrl("https://github.com/onlyauser"))
        assertNull(SkinStore.indexUrl("  "))
    }

    @Test fun parseResolvesRelativeAddressesAndDropsBadEntries() {
        val json = """{"format":1,"skins":[
            {"id":"retro","name":"Retro","category":"Retro","author":"A","license":"CC0","version":2,"zip":"zips/retro.zip","size":1000,"sha256":"${"a".repeat(64)}","preview":"previews/retro.webp"},
            {"id":"Bad Id","name":"x","zip":"zips/x.zip"},
            {"id":"nozip","name":"x"},
            {"id":"huge","name":"x","zip":"zips/huge.zip","size":99999999},
            {"id":"plain","name":"Plain","zip":"http://evil.example/p.zip"}]}"""
        val l = SkinStore.parse(json, repo)
        assertEquals(listOf("retro"), l.map { it.id })
        assertEquals("https://example.github.io/skins/zips/retro.zip", l[0].zip)
        assertEquals("https://example.github.io/skins/previews/retro.webp", l[0].preview)
        assertEquals(2, l[0].version)
    }

    @Test fun parseRefusesOtherFormats() {
        assertTrue(runCatching { SkinStore.parse("""{"format":2,"skins":[]}""", repo) }.isFailure)
        assertTrue(runCatching { SkinStore.parse("""[]""", repo) }.isFailure)
    }

    @Test fun sha256IsHex() = assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SkinStore.sha256("abc".toByteArray()))

    private fun e(repo: String, id: String, version: Int = 1, created: String = "", sha: String? = null) =
        SkinEntry(repo, id, id, "Colours", "a", "l", "", version, "https://$repo/$id.zip", 1, sha, null, created)

    @Test fun theSameThemeInTwoRepositoriesIsListedOnce() {
        val l = SkinStore.dedupe(listOf(e("one", "forest", sha = "x"), e("two", "forest", sha = "x"), e("two", "ocean")))
        assertEquals(listOf("forest", "ocean"), l.map { it.id })
        assertEquals("one", l[0].repo)                                   // identical: the first repository
    }

    @Test fun twoCreatorsWithTheSameIdAreBothListed() {
        fun by(author: String) = SkinEntry("r", "ocean", "Ocean", "Colours", author, "l", "", 1, "https://r/o.zip", 1, null, null)
        assertEquals(listOf("Ann", "Bob"), SkinStore.dedupe(listOf(by("Ann"), by("Bob"), by("ann"))).map { it.author }.sorted())
    }

    @Test fun differentCopiesKeepTheNewest() {
        assertEquals("two", SkinStore.dedupe(listOf(e("one", "forest", 1, "2026-01-01"), e("two", "forest", 2, "2025-01-01"))).single().repo)   // higher version
        assertEquals("two", SkinStore.dedupe(listOf(e("one", "forest", 1, "2026-01-01"), e("two", "forest", 1, "2026-06-01"))).single().repo)   // later date
        assertEquals("one", SkinStore.dedupe(listOf(e("one", "forest", 1, "2026-01-01"), e("two", "forest", 1, "2026-01-01"))).single().repo)   // tie: first
    }
}
