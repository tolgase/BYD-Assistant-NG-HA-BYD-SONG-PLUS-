package com.bydassistantng.gemini

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.10: the message that has a new session finish an answer the dropped link cut off. */
class ReplyContinuationTest {
    @Test
    fun quotesWhereTheDriverStoppedHearingAndNeverRepeatsACommand() {
        val text = ReplyContinuation.prompt(heard = "The nearest charger is in Sousse,  about twenty", asked = "where can I charge")
        assertTrue(text, text.contains("not the driver speaking"))
        assertTrue(text, text.contains("«where can I charge»"))
        assertTrue(text, text.contains("«The nearest charger is in Sousse, about twenty»"))
        assertTrue(text, text.contains("Do not repeat what was already said"))
        assertTrue(text, text.contains("Do not call any function or run any command again"))
    }

    @Test
    fun aLongAnswerIsQuotedFromItsEndOnly() {
        val heard = "word ".repeat(200)
        val text = ReplyContinuation.prompt(heard = heard, asked = "")
        assertTrue(text, text.contains("«…"))
        assertTrue(text.length < ReplyContinuation.HEARD_TAIL_CHARS + 900)
        assertFalse(text, text.contains("The driver had said"))
    }

    @Test
    fun withNothingHeardTheAnswerIsGivenAgainBriefly() {
        val text = ReplyContinuation.prompt(heard = "  ", asked = "what time is it")
        assertTrue(text, text.contains("Give your answer again, briefly"))
        assertTrue(text, text.contains("Do not call any function or run any command again"))
    }
}
