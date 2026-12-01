package com.bydassistantng.gemini

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: what happens when a Live session ends or has to be replaced (the cut-off review). */
class LiveSessionRulesTest {
    @Test
    fun aSessionClosedByAccidentIsPickedUpAndOneThatWillFailAgainIsNot() {
        // Time up after a "go away", going away, dropped without a close frame, the server's own trouble.
        listOf(1000, 1001, 1006, 1011, 1013, 1014).forEach { assertTrue("code $it", LiveSessionRules.closeIsRecoverable(it, "")) }
        // Invalid request, policy (a refused key, a quota), unsupported data: the same again on a new session.
        listOf(1003, 1007, 1008).forEach { assertFalse("code $it", LiveSessionRules.closeIsRecoverable(it, "")) }
        assertFalse(LiveSessionRules.closeIsRecoverable(1011, "Quota exceeded for this API key"))
        assertFalse(LiveSessionRules.closeIsRecoverable(1000, "API key not valid"))
        assertEquals(FailureKind.BUSY, LiveSessionRules.closeKind(1011, "resource exhausted"))
    }

    @Test
    fun aResumptionHandleTheServerTurnedDownIsNotTriedAgain() {
        // Refused by the server (a handle that expired is refused every time): a fresh session next.
        assertFalse(LiveSessionRules.resumeNextAttempt(resumeTried = true, lastFailure = FailureKind.SERVER_REJECTED, timedOut = false))
        assertFalse(LiveSessionRules.resumeNextAttempt(resumeTried = true, lastFailure = FailureKind.OTHER, timedOut = false))
        // The network was down: the handle was never looked at, so it is kept for when the link is back.
        assertTrue(LiveSessionRules.resumeNextAttempt(resumeTried = true, lastFailure = FailureKind.NO_NETWORK, timedOut = false))
        assertTrue(LiveSessionRules.resumeNextAttempt(resumeTried = true, lastFailure = null, timedOut = true))
        // Nothing to resume with: nothing changes.
        assertFalse(LiveSessionRules.resumeNextAttempt(resumeTried = false, lastFailure = FailureKind.NO_NETWORK, timedOut = false))
    }

    @Test
    fun theTimeAGoingAwaySessionHasLeftIsRead() {
        assertEquals(10_000L, LiveSessionRules.goAwayMs("10s"))
        assertEquals(1_500L, LiveSessionRules.goAwayMs("1.5s"))
        assertEquals(250L, LiveSessionRules.goAwayMs("250ms"))
        assertNull(LiveSessionRules.goAwayMs(null))
        assertNull(LiveSessionRules.goAwayMs("soon"))
    }

    @Test
    fun aGoingAwaySessionIsLeftAtOnceOnlyWhenNothingIsBeingSaid() {
        assertTrue(LiveSessionRules.moveNowOnGoAway(listening = true, speechHeard = false, replyPlaying = false))
        // The driver is talking, or the answer is playing: moved at the next break, never in the middle.
        assertFalse(LiveSessionRules.moveNowOnGoAway(listening = true, speechHeard = true, replyPlaying = false))
        assertFalse(LiveSessionRules.moveNowOnGoAway(listening = false, speechHeard = false, replyPlaying = true))
        assertFalse(LiveSessionRules.moveNowOnGoAway(listening = true, speechHeard = false, replyPlaying = true))
    }

    @Test
    fun theSetupAsksForASlidingContextWindowSoALongConversationIsNotEndedMidSentence() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val setup = LiveClientSetupMessage(
            LiveSetup(
                model = "models/m",
                generationConfig = LiveGenerationConfig(listOf("AUDIO")),
                sessionResumption = LiveSessionResumption(),
                contextWindowCompression = LiveContextWindowCompression(LiveSlidingWindow()),
            ),
        )
        val text = json.encodeToString(LiveClientSetupMessage.serializer(), setup)
        assertTrue(text, text.contains("\"contextWindowCompression\":{\"slidingWindow\":{}}"))
        assertTrue(text, text.contains("\"sessionResumption\":{}"))
    }
}
