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

/** Song PLUS 1.7.12: the dynamic offline voice cache — real answer audio, found again by the question that was asked. */
class VoiceCacheStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val en = LineLanguage.ENGLISH
    private fun pcm(bytes: Int, fill: Byte = 7) = ByteArray(bytes) { fill }
    private val day = 24 * 3_600_000L

    @Test
    fun anAnswerIsKeptAndFoundAgainByItsQuestionAndSurvivesARestart() {
        val dir = tmp.newFolder()
        val store = VoiceCacheStore(dir)
        assertTrue(
            store.put("What is the capital of France?", "The capital of France is Paris.", en, "Sulafat", pcm(4_800), now = 1_000),
        )
        val again = VoiceCacheStore(dir) // as after the app restarts
        val (entry, audio) = again.findByQuestion("the capital of france", en, "Sulafat", now = 2_000)!!
        assertEquals("The capital of France is Paris.", entry.answer)
        assertArrayEquals(pcm(4_800), audio)
        // Another voice or language is a separate store entry.
        assertNull(again.findByQuestion("the capital of france", en, "Puck", now = 2_000))
        assertNull(again.findByQuestion("the capital of france", LineLanguage.FRENCH, "Sulafat", now = 2_000))
        // A different content word is a different question.
        assertNull(again.findByQuestion("the capital of spain", en, "Sulafat", now = 2_000))
    }

    @Test
    fun personalOrNumericContentIsNeverKept() {
        val store = VoiceCacheStore(tmp.newFolder())
        assertFalse(store.put("What is my battery?", "It is at 80 percent.", en, "V", pcm(100), 0))
        assertFalse(store.put("Call my wife", "Calling now.", en, "V", pcm(100), 0))
        assertFalse(store.put("What's her email?", "It is her@example.com.", en, "V", pcm(100), 0))
        assertFalse(store.put("Who is Haroun?", "A good friend.", en, "V", pcm(100), 0, personal = listOf("Haroun")))
        assertEquals(0, store.stats().clips)
    }

    @Test
    fun theSameAnswerAskedTwoWaysIsKeptOnceAndFoundEitherWay() {
        val store = VoiceCacheStore(tmp.newFolder())
        assertTrue(store.put("What is the capital of France?", "Paris is the capital.", en, "V", pcm(2_000), now = 1))
        assertTrue(store.put("capital of France", "Paris is the capital.", en, "V", pcm(2_000), now = 2))
        assertEquals(1, store.stats().clips)
        // Either phrasing finds the one clip.
        assertNotNull(store.findByQuestion("what is the capital of france", en, "V", now = 3))
        assertNotNull(store.findByQuestion("the capital of france", en, "V", now = 3))
    }

    @Test
    fun theSizeCapLetsTheLeastRecentlyUsedGo() {
        val store = VoiceCacheStore(tmp.newFolder(), maxBytes = 10_000)
        assertTrue(store.put("what is a cat", "A cat is a small pet.", en, "V", pcm(4_000), now = 1))
        assertTrue(store.put("what is a dog", "A dog is a loyal pet.", en, "V", pcm(4_000), now = 2))
        assertNotNull(store.findByQuestion("what is a cat", en, "V", now = 3)) // used: now the most recent
        assertTrue(store.put("what is a bird", "A bird can fly.", en, "V", pcm(4_000), now = 4))
        assertNotNull(store.findByQuestion("what is a cat", en, "V", now = 5))
        assertNull(store.findByQuestion("what is a dog", en, "V", now = 5))
        assertNotNull(store.findByQuestion("what is a bird", en, "V", now = 5))
        assertTrue(store.stats().bytes <= 10_000)
    }

    @Test
    fun oldClipsExpire() {
        val store = VoiceCacheStore(tmp.newFolder(), maxAgeMs = 30 * day)
        assertTrue(store.put("what is a comet", "A comet is an icy body.", en, "V", pcm(100), now = 0))
        assertNotNull(store.findByQuestion("what is a comet", en, "V", now = 29 * day))
        assertNull(store.findByQuestion("what is a comet", en, "V", now = 31 * day))
        assertEquals(0, store.stats().clips)
    }

    @Test
    fun aTooLongClipIsRefusedAndClearForgetsEverything() {
        val store = VoiceCacheStore(tmp.newFolder())
        assertFalse(store.put("what is a star", "A star is a sun.", en, "V", pcm(VoiceCacheStore.MAX_CLIP_BYTES + 2), 0))
        assertTrue(store.put("what is a star", "A star is a sun.", en, "V", pcm(200), 0))
        store.clear()
        assertEquals(0, store.stats().clips)
        assertNull(store.findByQuestion("what is a star", en, "V", 0))
    }

    @Test
    fun aClipWhoseFileIsGoneIsForgotten() {
        val dir = tmp.newFolder()
        val store = VoiceCacheStore(dir)
        assertTrue(store.put("what is a river", "A river flows to the sea.", en, "V", pcm(100), 0))
        dir.listFiles()!!.filter { it.name.endsWith(".pcm") }.forEach { it.delete() }
        assertNull(store.findByQuestion("what is a river", en, "V", 1))
    }
}
