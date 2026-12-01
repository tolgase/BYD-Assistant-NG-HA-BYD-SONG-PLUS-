package com.bydassistantng.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: a stall in the middle of a reply is a gap, not the end of the reply. */
class ReplyGapTest {
    @Test
    fun aGapInsideAReplyThatIsStillComingDoesNotStartANewOne() {
        // The network stalled for two seconds mid-answer: the same reply, the same track, nothing set up again.
        assertFalse(ReplyGap.startsNewReply(hasTrack = true, msSinceLastSound = 2_000, turnOpen = true, gapMs = 600))
        // After the turn is over, a sound after a pause is a new reply, as before.
        assertTrue(ReplyGap.startsNewReply(hasTrack = true, msSinceLastSound = 2_000, turnOpen = false, gapMs = 600))
        assertFalse(ReplyGap.startsNewReply(hasTrack = true, msSinceLastSound = 300, turnOpen = false, gapMs = 600))
        // No track at all: always a start.
        assertTrue(ReplyGap.startsNewReply(hasTrack = false, msSinceLastSound = 0, turnOpen = true, gapMs = 600))
    }

    @Test
    fun theVoiceTrackIsOnlyLetGoOnceItHasPlayedOutAndNoMoreIsComing() {
        assertFalse(ReplyGap.mayRetireTrack(remainingMs = 0, turnOpen = true))
        assertFalse(ReplyGap.mayRetireTrack(remainingMs = 120, turnOpen = false))
        assertTrue(ReplyGap.mayRetireTrack(remainingMs = 0, turnOpen = false))
    }
}
