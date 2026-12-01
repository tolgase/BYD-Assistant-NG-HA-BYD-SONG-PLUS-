package com.bydassistantng.phrases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Song PLUS 1.7.11: what is said without internet, from cached phrases only. */
class OfflineLinesTest {
    private val random = Random(7)

    @Test
    fun theOfflineGreetingIsAnOpenerForTheMomentAndACloserAtMost() {
        val all: (Phrase) -> Boolean = { true }
        val morning = OfflineLines.greeting(hour = 8, back = false, cached = all, random = random)
        assertEquals(2, morning.size)
        assertEquals(PhraseKind.OPENER_MORNING, morning[0].kind)
        assertEquals(PhraseKind.CLOSER, morning[1].kind)
        assertEquals(PhraseKind.OPENER_EVENING, OfflineLines.greeting(19, false, all, random)[0].kind)
        assertEquals(PhraseKind.OPENER_NIGHT, OfflineLines.greeting(2, false, all, random)[0].kind)
        assertEquals(PhraseKind.OPENER_BACK, OfflineLines.greeting(19, true, all, random)[0].kind)
    }

    @Test
    fun withNoOpenerCachedThereIsNoOfflineGreetingAndWithNoCloserOnlyTheOpener() {
        assertTrue(OfflineLines.greeting(8, false, { false }, random).isEmpty())
        assertTrue(OfflineLines.greeting(8, false, { it.kind == PhraseKind.CLOSER }, random).isEmpty())
        val onlyOpener = OfflineLines.greeting(8, false, { it.kind == PhraseKind.OPENER_MORNING }, random)
        assertEquals(1, onlyOpener.size)
        // Another part of the day's hello is not used for the morning, but a neutral one is.
        val neutral = OfflineLines.greeting(8, false, { it.kind == PhraseKind.OPENER_BACK }, random)
        assertEquals(PhraseKind.OPENER_BACK, neutral.single().kind)
    }

    @Test
    fun doneIsOnlySaidWhenTheCarReadTheNewStateBack() {
        assertTrue(OfflineLines.isReadBack("confirmed: the car now reports 0"))
        assertTrue(OfflineLines.isReadBack("confirmed: A/C now reports 1"))
        listOf(null, "HAL returned 0", "sent, but the car wouldn't report a value to confirm it", "under way: now at 40, heading for 0",
            "the service accepted it (answer 0)", "autoservice accepted").forEach { assertTrue("$it", !OfflineLines.isReadBack(it)) }

        val close = listOf("window.driver" to "close", "window.passenger" to "close")
        assertEquals(listOf(PhraseKind.WINDOWS_CLOSED, PhraseKind.DONE), OfflineLines.confirmationKinds(close, OfflineLines.Result.CONFIRMED))
        assertEquals(listOf(PhraseKind.SENT), OfflineLines.confirmationKinds(close, OfflineLines.Result.SENT))
        assertEquals(listOf(PhraseKind.FAILED), OfflineLines.confirmationKinds(close, OfflineLines.Result.FAILED))
        assertEquals(listOf(PhraseKind.AC_ON, PhraseKind.DONE), OfflineLines.confirmationKinds(listOf("ac.power" to "on"), OfflineLines.Result.CONFIRMED))
        // Nothing specific to say: the plain "done".
        assertEquals(listOf(PhraseKind.DONE), OfflineLines.confirmationKinds(listOf("ac.temperature" to "22"), OfflineLines.Result.CONFIRMED))
        assertEquals(listOf(PhraseKind.DONE), OfflineLines.confirmationKinds(listOf("window.driver" to "close", "sunroof" to "close"), OfflineLines.Result.CONFIRMED))
    }

    @Test
    fun theMostSpecificCachedPhraseIsPicked() {
        val kinds = listOf(PhraseKind.WINDOWS_CLOSED, PhraseKind.DONE)
        assertEquals("windows.closed", OfflineLines.pick(kinds, { true }, random)?.id)
        assertEquals(PhraseKind.DONE, OfflineLines.pick(kinds, { it.kind == PhraseKind.DONE }, random)?.kind)
        assertNull(OfflineLines.pick(kinds, { false }, random))
    }
}
