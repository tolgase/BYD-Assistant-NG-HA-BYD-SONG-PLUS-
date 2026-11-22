package com.bydassistantng.drive

import com.bydassistantng.greeting.LinePicker
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The calming word: when it is due, and how rarely. Speeds are given one reading every thirty seconds, as on the car. */
class CalmCoachTest {
    private val step = 30_000L
    private val min = 60_000L

    /** Feeds [speeds] from [from] on, one every thirty seconds; a calming word that is due is said. Returns when and why. */
    private fun drive(coach: CalmCoach, speeds: List<Double?>, from: Long = 0L, gapMult: Double = 1.0, say: Boolean = true): List<Pair<Long, CalmReason>> {
        val said = ArrayList<Pair<Long, CalmReason>>()
        speeds.forEachIndexed { i, v ->
            val at = from + i * step
            coach.update(at, v, gapMult)?.let {
                said += at to it.reason
                if (say) coach.said(at)
            }
        }
        return said
    }

    private fun steady(kmh: Double, minutes: Int): List<Double?> = List(minutes * 2) { kmh }

    @Test
    fun anOrdinaryDriveGetsNoCalmingWord() {
        assertTrue(drive(CalmCoach(), steady(110.0, 90)).isEmpty())
        assertTrue(drive(CalmCoach(), steady(129.0, 60)).isEmpty())
        // Town: stop, go, stop, go. A lot of change, but nothing fast.
        assertTrue(drive(CalmCoach(), List(120) { if (it % 2 == 0) 0.0 else 55.0 }).isEmpty())
        // Joining the motorway: up and up, never down.
        assertTrue(drive(CalmCoach(), steady(50.0, 5) + listOf(90.0, 125.0) + steady(125.0, 20)).isEmpty())
    }

    @Test
    fun veryFastForAMinuteIsNoticedButNotAMomentOfIt() {
        val coach = CalmCoach()
        val said = drive(coach, steady(100.0, 5) + listOf(135.0, 136.0, 137.0, 100.0))
        // Five minutes at 100, then 135 at 5:00, still fast at 5:30 and 6:00: a minute of it at 6:00.
        assertEquals(listOf(6 * min to CalmReason.VERY_FAST), said)
        // One reading above the mark, then back: an overtake, not a habit.
        assertTrue(drive(CalmCoach(), steady(100.0, 5) + listOf(135.0, 138.0, 110.0) + steady(110.0, 10)).isEmpty())
    }

    @Test
    fun extremelyFastIsNoticedAtOnce() {
        val said = drive(CalmCoach(), steady(110.0, 5) + listOf(155.0))
        assertEquals(listOf(5 * min to CalmReason.VERY_FAST), said)
    }

    @Test
    fun nothingIsSaidInTheFirstMinutesOfATrip() {
        val said = drive(CalmCoach(), steady(160.0, 4), say = false)
        assertEquals(3 * min, said.first().first)
    }

    @Test
    fun itIsRareTheSilenceGrowsAndATripHasThreeAtMost() {
        // Two hours flat out, the worst case.
        val said = drive(CalmCoach(), steady(140.0, 120))
        assertEquals(3, said.size)
        assertEquals(3 * min, said[0].first)
        assertEquals(10 * min, said[1].first - said[0].first)
        assertEquals(20 * min, said[2].first - said[1].first)
    }

    @Test
    fun theCompanionsHowOftenSettingStretchesTheSilence() {
        val rare = drive(CalmCoach(), steady(140.0, 120), gapMult = DriveTipFrequency.RARE.gapMult)
        assertEquals(18 * min, rare[1].first - rare[0].first)
        // "Often" never makes it more than three in a trip.
        assertEquals(3, drive(CalmCoach(), steady(140.0, 120), gapMult = DriveTipFrequency.OFTEN.gapMult).size)
    }

    @Test
    fun aWordThatCouldNotBeSaidIsStillDueAndDoesNotCount() {
        val coach = CalmCoach()
        val due = drive(coach, steady(140.0, 10), say = false)
        // Due at every reading from the third minute on, as long as nothing was said.
        assertEquals(14, due.size)
        assertEquals(0, coach.saidCount)
    }

    @Test
    fun speedThatKeepsJumpingUpAndDownIsRestless() {
        val restless = steady(100.0, 4) + listOf(60.0, 100.0, 60.0, 100.0, 60.0, 100.0, 60.0)
        val said = drive(CalmCoach(), restless)
        assertEquals(1, said.size)
        assertEquals(CalmReason.RESTLESS, said.single().second)
        // The fifth big change is the one that tips it (4:00 down, 4:30 up, 5:00 down, 5:30 up, 6:00 down).
        assertEquals(6 * min, said.single().first)
    }

    @Test
    fun aFewBigChangesAreJustTheRoad() {
        // Two roundabouts on a fast road, four big changes in all.
        assertTrue(drive(CalmCoach(), steady(90.0, 4) + listOf(40.0, 90.0, 90.0, 40.0, 90.0) + steady(90.0, 10)).isEmpty())
        // Changes spread over a long time do not add up.
        val spread = (1..8).flatMap { steady(90.0, 4) + listOf(45.0) }
        assertTrue(drive(CalmCoach(), spread).isEmpty())
    }

    @Test
    fun aMissingOrImpossibleReadingIsNotASpeed() {
        // No readings at all.
        assertTrue(drive(CalmCoach(), List<Double?>(40) { null }).isEmpty())
        // 135, nothing, 135, 135: the minute starts again after the gap, so it takes until the reading after.
        val said = drive(CalmCoach(), steady(100.0, 5) + listOf(135.0, null, 135.0, 135.0, 135.0), say = false)
        assertEquals(7 * min, said.first().first)
        // A reading no car makes is dropped, and is not "extremely fast".
        assertTrue(drive(CalmCoach(), steady(100.0, 5) + listOf(900.0, -5.0, Double.NaN) + steady(100.0, 5)).isEmpty())
    }

    @Test
    fun readingsFarApartAreNotJoined() {
        val coach = CalmCoach()
        drive(coach, steady(100.0, 5))
        // A reading at 135, then nothing for three minutes (a conversation), then 135 again: not "a minute of it" yet.
        assertNull(coach.update(5 * min, 135.0))
        assertNull(coach.update(8 * min, 135.0))
        assertNull(coach.update(8 * min + step, 135.0))
        assertEquals(CalmReason.VERY_FAST, coach.update(9 * min, 135.0)?.reason)
    }

    @Test
    fun aNewTripStartsAfresh() {
        val coach = CalmCoach()
        assertEquals(3, drive(coach, steady(140.0, 60)).size)
        // A stop of a quarter of an hour, then off again.
        val from = 60 * min
        drive(coach, steady(0.0, 15), from)
        val again = drive(coach, steady(140.0, 6), from + 15 * min)
        assertEquals(1, again.size)
        assertEquals(from + 18 * min, again.single().first)
        assertEquals(1, coach.saidCount)
    }

    @Test
    fun aShortStopDoesNotStartANewTrip() {
        val coach = CalmCoach()
        assertEquals(3, drive(coach, steady(140.0, 60)).size)
        drive(coach, steady(0.0, 5), 60 * min)
        assertTrue(drive(coach, steady(140.0, 30), 65 * min).isEmpty())
    }

    @Test
    fun aClockThatWentBackDoesNotBreakIt() {
        val coach = CalmCoach()
        drive(coach, steady(140.0, 10))
        assertNull(coach.update(1_000L, 140.0))
        assertTrue(drive(coach, steady(100.0, 10), 2_000L).isEmpty())
    }

    @Test
    fun theThresholdsCanBeChanged() {
        val strict = CalmCoach(CalmCoach.Config(sustainedKmh = 115.0, cooldownMs = 5 * min, perTripCap = 1, quietStartMs = 0))
        val said = drive(strict, steady(118.0, 60))
        assertEquals(listOf(1 * min to CalmReason.VERY_FAST), said)
    }

    @Test
    fun theCalmingLinesDoNotRepeat() {
        for (reason in CalmReason.entries) {
            var recent = emptyList<String>()
            val random = Random(7)
            val said = (1..40).map {
                val line = LinePicker.pick(CalmLines.forReason(reason), recent, random)!!
                recent = LinePicker.remember(recent, line.id, 8)
                line.id
            }
            said.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
            // Eight lines: none comes back before the seven others have been said.
            said.windowed(8).forEach { assertEquals(8, it.toSet().size) }
        }
        assertEquals(8, CalmLines.VERY_FAST.size)
        assertEquals(8, CalmLines.RESTLESS.size)
    }
}
