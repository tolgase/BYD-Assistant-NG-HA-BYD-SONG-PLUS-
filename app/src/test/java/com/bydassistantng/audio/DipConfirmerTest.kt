package com.bydassistantng.audio

import com.bydassistantng.audio.DipConfirmer.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class DipConfirmerTest {
    private fun DipConfirmer.feed(vararg levels: Int): List<Verdict> = levels.map { onChunk(it) }

    @Test
    fun continuingSpeechIsConfirmedAsSoonAsThreeChunksAreLoud() {
        val c = DipConfirmer().apply { begin() }
        assertEquals(listOf(Verdict.PENDING, Verdict.PENDING, Verdict.CONFIRMED), c.feed(2500, 3100, 2800))
    }

    @Test
    fun speechThatDipsBetweenWordsIsStillConfirmed() {
        val c = DipConfirmer().apply { begin() }
        assertEquals(Verdict.CONFIRMED, c.feed(2200, 300, 2400, 250, 2600).last())
    }

    @Test
    fun aBurstThatDiesAwayIsRejectedWhenTheWindowEnds() {
        val c = DipConfirmer().apply { begin() }
        // Two loud chunks of a motor starting, then quiet: not enough, and nothing more comes.
        val verdicts = c.feed(1700, 1500, 90, 60, 40, 30, 25, 20)
        assertEquals(List(7) { Verdict.PENDING } + Verdict.REJECTED, verdicts)
    }

    @Test
    fun theEchoAfterTheDipIsFarBelowTheConfirmLevel() {
        val c = DipConfirmer().apply { begin() }
        // Reply at 5000 leaking at 10% with the volume dipped to ~12%: about 60.
        assertEquals(Verdict.REJECTED, c.feed(*IntArray(8) { 60 }).last())
    }

    @Test
    fun beginStartsAFreshCount() {
        val c = DipConfirmer()
        c.begin(); c.feed(2000, 2000)
        c.begin()
        assertEquals(listOf(Verdict.PENDING, Verdict.PENDING, Verdict.CONFIRMED), c.feed(2000, 2000, 2000))
    }

    // ── Song PLUS 1.7.8: the car where the assistant's own voice comes back as loud as a person ──────────────

    /** As the conversation sets it up: 350 ms not judged, and a loud chunk must be at least half the trigger level. */
    private fun forTheCar() = DipConfirmer(settleChunks = 7, holdFraction = 0.5)

    @Test
    fun theFirstVersionConfirmedTheEchoBeforeTheDipCouldBeHeard() {
        // What cut the replies off (17:30:28 on the car): the mic still hears the reply at full volume for the first
        // few hundred milliseconds, and three such chunks were enough.
        val c = DipConfirmer().apply { begin() }
        assertEquals(Verdict.CONFIRMED, c.feed(6400, 6500, 6300).last())
    }

    @Test
    fun theEchoIsNotJudgedUntilTheDipHasReachedTheSpeakers() {
        val c = forTheCar().apply { begin(6400) }
        // Full-volume echo while the turned-down sound is still on its way: nothing is decided.
        assertEquals(List(7) { Verdict.PENDING }, c.feed(*IntArray(7) { 6400 }))
        // Then it falls away with the reply: not the user.
        assertEquals(List(7) { Verdict.PENDING } + Verdict.REJECTED, c.feed(*IntArray(8) { 700 }))
    }

    @Test
    fun aDippedEchoThatIsStillLoudIsNotTakenForTheUser() {
        val c = forTheCar().apply { begin(6400) }
        c.feed(*IntArray(7) { 6400 })
        // 18 dB down but lifted again by the mic's automatic gain: above the old fixed level of 900, far below the
        // 6400 that tripped the detector.
        assertEquals(Verdict.REJECTED, c.feed(*IntArray(8) { 1800 }).last())
    }

    @Test
    fun aVoiceThatCarriesOnIsConfirmedOnceTheSettleTimeIsOver() {
        val c = forTheCar().apply { begin(6400) }
        assertEquals(List(7) { Verdict.PENDING }, c.feed(*IntArray(7) { 6400 }))
        assertEquals(listOf(Verdict.PENDING, Verdict.PENDING, Verdict.CONFIRMED), c.feed(6100, 5600, 6300))
    }

    @Test
    fun aVoiceThatDipsBetweenWordsIsStillConfirmedOnTheCar() {
        val c = forTheCar().apply { begin(5000) }
        c.feed(*IntArray(7) { 5000 })
        assertEquals(Verdict.CONFIRMED, c.feed(4800, 400, 5200, 300, 4700).last())
    }

    @Test
    fun aQuietTriggerStillHasToClearTheFixedLevel() {
        // Half of 1300 is 650: the fixed 900 is the higher of the two and is what counts.
        val c = forTheCar().apply { begin(1300) }
        c.feed(*IntArray(7) { 1300 })
        assertEquals(Verdict.REJECTED, c.feed(*IntArray(8) { 800 }).last())
        c.begin(1300)
        c.feed(*IntArray(7) { 1300 })
        assertEquals(Verdict.CONFIRMED, c.feed(950, 1000, 980).last())
    }

    @Test
    fun everyCheckStartsWithItsOwnSettleTimeAndLevel() {
        val c = forTheCar()
        c.begin(6400); c.feed(*IntArray(7) { 6400 }); c.feed(6000, 6000)
        c.begin(2000)
        // Settling again, and the two loud chunks of the check before are forgotten.
        assertEquals(List(7) { Verdict.PENDING }, c.feed(*IntArray(7) { 2000 }))
        assertEquals(listOf(Verdict.PENDING, Verdict.PENDING, Verdict.CONFIRMED), c.feed(1500, 1500, 1500))
    }
}
