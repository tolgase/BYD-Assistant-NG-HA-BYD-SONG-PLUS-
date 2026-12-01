package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Song PLUS 1.7.11: the offline phrase cache on the car's storage. */
class PhraseCacheStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val en = LineLanguage.ENGLISH
    private fun pcm(bytes: Int, fill: Byte = 7) = ByteArray(bytes) { fill }
    private val day = 24 * 3_600_000L

    @Test
    fun aClipIsKeptWithItsTextLanguageAndVoiceAndSurvivesARestart() {
        val dir = tmp.newFolder()
        val store = PhraseCacheStore(dir)
        assertTrue(store.put("done.1", en, "Sulafat", "Done.", pcm(4_800), now = 1_000))
        val again = PhraseCacheStore(dir) // as after the app is restarted
        val (entry, audio) = again.get("done.1", en, "Sulafat", now = 2_000)!!
        assertEquals("Done.", entry.text)
        assertEquals("ENGLISH", entry.language)
        assertEquals("Sulafat", entry.voice)
        assertArrayEquals(pcm(4_800), audio)
        // Another voice or language is another clip.
        assertNull(again.get("done.1", en, "Puck", now = 2_000))
        assertNull(again.get("done.1", LineLanguage.FRENCH, "Sulafat", now = 2_000))
    }

    @Test
    fun onlyCatalogPhrasesInTheirOwnWordsAreAccepted() {
        val store = PhraseCacheStore(tmp.newFolder())
        assertFalse(store.put("not.a.phrase", en, "Sulafat", "Done.", pcm(100), 0))
        assertFalse(store.put("done.1", en, "Sulafat", "Done, your PIN is 1234.", pcm(100), 0))
        assertFalse(store.put("done.1", LineLanguage.FRENCH, "Sulafat", "Done.", pcm(100), 0))
        assertFalse(store.put("done.1", en, "Sulafat", "Done.", ByteArray(0), 0))
        assertFalse(store.put("done.1", en, "Sulafat", "Done.", pcm(PhraseCacheStore.MAX_CLIP_BYTES + 2), 0))
        assertFalse(store.put("done.1", en, "../evil", "Done.", pcm(100), 0))
        assertEquals(0, store.stats().clips)
    }

    @Test
    fun theSizeCapLetsTheLeastRecentlyUsedGo() {
        val store = PhraseCacheStore(tmp.newFolder(), maxBytes = 10_000)
        assertTrue(store.put("done.1", en, "V", "Done.", pcm(4_000), now = 1))
        assertTrue(store.put("done.2", en, "V", "All done.", pcm(4_000), now = 2))
        assertNotNull(store.get("done.1", en, "V", now = 3)) // used: now the most recent
        assertTrue(store.put("sent.1", en, "V", "I've sent it to the car.", pcm(4_000), now = 4))
        assertTrue(store.has("done.1", en, "V", 5))
        assertFalse(store.has("done.2", en, "V", 5))
        assertTrue(store.has("sent.1", en, "V", 5))
        assertTrue(store.stats().bytes <= 10_000)
    }

    @Test
    fun oldClipsExpireAndAreFetchedAgain() {
        val store = PhraseCacheStore(tmp.newFolder(), maxAgeMs = 30 * day)
        assertTrue(store.put("done.1", en, "V", "Done.", pcm(100), now = 0))
        assertTrue(store.has("done.1", en, "V", now = 29 * day))
        assertFalse(store.has("done.1", en, "V", now = 31 * day))
        assertTrue(store.missing(en, "V", now = 31 * day).any { it.id == "done.1" })
    }

    @Test
    fun whatWasMissingOfflineIsWantedFirstAndClearForgetsEverything() {
        val store = PhraseCacheStore(tmp.newFolder())
        store.want("offline.1", en)
        store.want("offline.1", en)
        store.want("nonsense", en)
        assertEquals(listOf("offline.1"), store.wanted(en).map { it.id })
        assertTrue(store.wanted(LineLanguage.ARABIC).isEmpty())
        assertTrue(store.put("offline.1", en, "V", "I can't reach the internet right now.", pcm(100), 0))
        assertTrue(store.wanted(en).isEmpty())
        store.clear()
        assertEquals(0, store.stats().clips)
        assertFalse(store.has("offline.1", en, "V", 0))
        assertEquals(PhraseCatalog.ALL.size, store.missing(en, "V", 0).size)
    }

    @Test
    fun aClipWhoseFileIsGoneIsForgotten() {
        val dir = tmp.newFolder()
        val store = PhraseCacheStore(dir)
        assertTrue(store.put("done.1", en, "V", "Done.", pcm(100), 0))
        dir.listFiles()!!.filter { it.name.endsWith(".pcm") }.forEach { it.delete() }
        assertNull(store.get("done.1", en, "V", 1))
        assertFalse(store.has("done.1", en, "V", 1))
    }
}
