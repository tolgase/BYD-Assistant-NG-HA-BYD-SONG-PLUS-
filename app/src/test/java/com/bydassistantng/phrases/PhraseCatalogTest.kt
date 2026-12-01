package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: the phrases that may be kept for offline use. */
class PhraseCatalogTest {
    @Test
    fun everyPhraseIsInEveryLanguageSafeToKeepAndHasItsOwnId() {
        val all = PhraseCatalog.ALL
        assertEquals(all.size, all.map { it.id }.toSet().size)
        all.forEach { phrase ->
            LineLanguage.entries.forEach { lang ->
                val text = phrase.text(lang)
                assertTrue("${phrase.id} $lang", text.isNotBlank())
                // Nothing personal can be in a phrase that is kept: no digit, no address, nothing long.
                assertTrue("${phrase.id} $lang: $text", PhrasePrivacy.isSafe(text))
            }
            assertTrue(phrase.id, phrase.ar.any { it in '؀'..'ۿ' } && phrase.tn.any { it in '؀'..'ۿ' })
            assertFalse(phrase.id, phrase.en.any { it in '؀'..'ۿ' } || phrase.fr.any { it in '؀'..'ۿ' })
        }
    }

    @Test
    fun theGreetingTheConfirmationsAndTheErrorLinesAreAllThere() {
        PhraseKind.entries.forEach { kind -> assertTrue(kind.name, PhraseCatalog.ofKind(kind).isNotEmpty()) }
        assertNotNull(PhraseCatalog.byId("offline.1"))
        assertEquals("I can't reach the internet right now.", PhraseCatalog.byId("offline.1")!!.en)
    }
}
