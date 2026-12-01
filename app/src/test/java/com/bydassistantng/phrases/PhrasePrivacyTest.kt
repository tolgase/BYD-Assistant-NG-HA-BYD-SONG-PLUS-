package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: nothing personal is ever kept in the offline phrase cache. */
class PhrasePrivacyTest {
    @Test
    fun personalDetailsAreNeverSafe() {
        listOf(
            "Call me on 55 123 456.",
            "Your appointment is at ١٠ o'clock.",
            "Write to someone@example.com.",
            "See www.example.com for details.",
            "Heading to 12 Rue de la République.",
            "We are going to Avenue Habib Bourguiba.",
            "نمشيو لنهج الحرية",
            "x".repeat(PhrasePrivacy.MAX_CHARS + 1),
            "",
        ).forEach { assertFalse(it, PhrasePrivacy.isSafe(it)) }
        assertTrue(PhrasePrivacy.isSafe("The windows are closed."))
    }

    @Test
    fun aReplyIsMatchedToACatalogPhraseOnlyWordForWord() {
        assertEquals("windows.closed", PhrasePrivacy.matchCatalog("the windows are closed", LineLanguage.ENGLISH)?.id)
        assertEquals("done.1", PhrasePrivacy.matchCatalog("  Done! ", LineLanguage.ENGLISH)?.id)
        assertEquals("windows.closed", PhrasePrivacy.matchCatalog("Les vitres sont fermees", LineLanguage.FRENCH)?.id)
        // More than the phrase, or something else: not kept.
        assertNull(PhrasePrivacy.matchCatalog("The windows are closed, and your wife called from 55 123 456.", LineLanguage.ENGLISH))
        assertNull(PhrasePrivacy.matchCatalog("The windows are closed now that we're at home.", LineLanguage.ENGLISH))
        assertNull(PhrasePrivacy.matchCatalog("Done.", LineLanguage.FRENCH))
        val any = PhrasePrivacy.matchAnyLanguage("تعملت.")
        assertEquals("done.1", any?.first?.id)
        assertEquals(LineLanguage.TUNISIAN, any?.second)
    }

    @Test
    fun aRecordingThatSaysSomethingElseIsNotClose() {
        assertEquals(1.0, PhrasePrivacy.closeness("The windows are closed.", "The windows are closed."), 1e-9)
        assertTrue(PhrasePrivacy.closeness("The windows are closed.", "the windows are closed") > 0.99)
        assertTrue(PhrasePrivacy.closeness("The windows are closed.", "Sure! The windows are closed, have a great day.") < 0.75)
        assertTrue(PhrasePrivacy.closeness("The windows are closed.", "Hello there") < 0.3)
        assertEquals(0.0, PhrasePrivacy.closeness("", "anything"), 1e-9)
    }
}
