package com.bydassistantng.drive

import com.bydassistantng.vehicle.StatusFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripCoachTest {
    private fun f(speed: Double, odo: Double? = null, ev: Double? = null, fuel: Double? = null) =
        StatusFacts(speedKmh = speed, odometerKm = odo, electricRangeKm = ev, fuelRangeKm = fuel)

    private val min = 60_000L

    /** Drives [minutes] at [speeds] cycling every 30 s, then stands still; returns the events seen. */
    private fun run(t: TripTracker, minutes: Int, speeds: List<Double>, startOdo: Double = 1000.0, kmPerMin: Double = 1.2): List<TripEvent> {
        val out = ArrayList<TripEvent>()
        var at = 0L
        var odo = startOdo
        var i = 0
        while (at <= minutes * min) {
            t.update(at, f(speeds[i % speeds.size], odo, 80.0 - odo.minus(startOdo) * 0.5, 300.0))?.let { out += it }
            at += 30_000L; odo += kmPerMin / 2; i++
        }
        // then stopped for three minutes
        repeat(6) { k -> t.update(at + k * 30_000L, f(0.0, odo))?.let { out += it } }
        return out
    }

    @Test
    fun smooth_trip_is_praised_for_what_is_true() {
        val t = TripTracker()
        val ev = run(t, 20, listOf(60.0, 62.0, 64.0, 62.0))
        val ended = ev.filterIsInstance<TripEvent.Ended>().first()
        val n = TripCoach.notes(ended.summary)
        assertTrue(n.wentWell.any { it.contains("smooth") })
        assertTrue(n.wentWell.any { it.contains("calm pace") })
        assertNull(n.suggestion)
        assertTrue(ended.summary.distanceKm!! > 20)
    }

    @Test
    fun jerky_trip_gets_one_gentle_suggestion_and_no_smooth_praise() {
        val t = TripTracker()
        val ev = run(t, 20, listOf(10.0, 70.0, 5.0, 80.0))
        val n = TripCoach.notes(ev.filterIsInstance<TripEvent.Ended>().first().summary)
        assertTrue(n.wentWell.none { it.contains("smooth") })
        assertNotNull(n.suggestion)
    }

    @Test
    fun underway_comes_once_after_a_minute_and_a_half_and_repeats_until_acknowledged() {
        val t = TripTracker()
        assertNull(t.update(0, f(50.0)))
        assertNull(t.update(60_000, f(50.0)))
        assertTrue(t.update(95_000, f(50.0)) is TripEvent.Underway)
        assertTrue(t.update(125_000, f(50.0)) is TripEvent.Underway)
        t.ackUnderway()
        assertNull(t.update(155_000, f(50.0)))
    }

    @Test
    fun a_very_short_hop_is_not_thanked() {
        val t = TripTracker()
        val ev = run(t, 2, listOf(30.0))
        assertTrue(ev.none { it is TripEvent.Ended })
    }

    @Test
    fun ended_repeats_until_acknowledged_then_stops() {
        val t = TripTracker()
        val ev = run(t, 10, listOf(50.0))
        assertTrue(ev.count { it is TripEvent.Ended } >= 2)
        t.ackEnded()
        assertNull(t.update(10 * min + 400_000L, f(0.0)))
    }

    @Test
    fun the_thank_you_prompt_lists_only_measured_good_things() {
        val s = TripSummary(minutes = 45, distanceKm = 52.0, avgKmh = 70.0, maxKmh = 100.0, speedChangePerMin = 5.0, rangeUsedPerKm = 0.8, stops = 2)
        val facts = TripCoach.endFacts(s)
        assertTrue(facts.contains("a long trip"))
        assertTrue(facts.contains("smooth"))
        assertTrue(facts.contains("do not give any advice"))
        val prompt = DriveTipPrompt.build(DriveTip(TipKind.TRIP_END, facts), "Arabic")
        assertTrue(prompt.contains("TWO short sentences"))
        assertTrue(prompt.contains("Speak in Arabic"))
    }

    @Test
    fun low_range_and_long_stop_tips() {
        val report = DriveReport(windowMinutes = 15)
        val low = DriveTips.pick(report, 40, emptyMap(), 10_000_000L, DriveTipFrequency.NORMAL, 45.0, 10.0, 35.0)
        assertEquals(TipKind.RANGE_LOW, low?.kind)
        val stop = DriveTips.pick(report, 80, emptyMap(), 10_000_000L)
        assertEquals(TipKind.LONG_STOP, stop?.kind)
    }
}
