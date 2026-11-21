package com.bydassistantng.drive

import com.bydassistantng.vehicle.StatusFacts
import kotlin.math.abs
import kotlin.math.roundToInt

/** A trip, worked out only from what the car reported while it was on the move (nothing is stored or sent). */
data class TripSummary(
    val minutes: Int,
    val distanceKm: Double?,
    val avgKmh: Double?,
    val maxKmh: Double?,
    /** Average change of speed per minute: low = smooth, high = hard acceleration and braking or stop-and-go. */
    val speedChangePerMin: Double?,
    /** Range used per km driven; 1.0 is what the car predicted, below it the trip was easier on the energy. */
    val rangeUsedPerKm: Double?,
    val stops: Int,
) {
    val isLong: Boolean get() = minutes >= RideStyle.LONG_RIDE_MIN
}

sealed interface TripEvent {
    /** A minute or two into a drive: time for a short, friendly send-off. */
    data class Underway(val rideMinutes: Int) : TripEvent

    /** The car has stood still for a moment after a real trip: time to thank the driver. */
    data class Ended(val summary: TripSummary) : TripEvent
}

/**
 * Follows one trip at a time from the drive samples. A stop longer than [breakMs] ends the trip silently (a new one
 * starts); standing still for [stillMs] after a trip of at least [MIN_TRIP_MIN] minutes reports it as ended. Each event is
 * repeated until acknowledged, so one that could not be spoken (no connection) is tried again. Pure, unit-tested.
 */
class TripTracker(private val stillMs: Long = STILL_MS, private val breakMs: Long = RideTracker.BREAK_MS) {
    private var startMs: Long? = null
    private var lastMovingMs = 0L
    private var prevAt = 0L
    private var prevSpeed: Double? = null
    private var firstOdo: Double? = null
    private var lastOdo: Double? = null
    private var integratedKm = 0.0
    private var maxKmh = 0.0
    private var movingMs = 0L
    private var movingKmhMs = 0.0
    private var absChange = 0.0
    private var changeMs = 0L
    private var stops = 0
    private var startRange: Double? = null
    private var lastRange: Double? = null
    private var underwayAcked = false
    private var endedAcked = false

    private fun reset(atMs: Long, facts: StatusFacts) {
        startMs = atMs; lastMovingMs = atMs; prevAt = atMs; prevSpeed = null
        firstOdo = facts.odometerKm; lastOdo = facts.odometerKm
        integratedKm = 0.0; maxKmh = 0.0; movingMs = 0; movingKmhMs = 0.0; absChange = 0.0; changeMs = 0; stops = 0
        startRange = range(facts); lastRange = startRange
        underwayAcked = false; endedAcked = false
    }

    private fun range(f: StatusFacts): Double? =
        if (f.electricRangeKm == null && f.fuelRangeKm == null) null else (f.electricRangeKm ?: 0.0) + (f.fuelRangeKm ?: 0.0)

    @Synchronized
    fun update(atMs: Long, facts: StatusFacts): TripEvent? {
        val speed = facts.speedKmh ?: return null
        val moving = speed >= DriveAnalysis.MOVING_KMH
        val s = startMs
        if (s == null || endedAcked && moving || atMs < lastMovingMs || (moving && atMs - lastMovingMs > breakMs)) {
            if (!moving) return null
            reset(atMs, facts)
        }
        val dt = atMs - prevAt
        val before = prevSpeed
        if (before != null && dt in 1..MAX_GAP_MS) {
            integratedKm += (before + speed) / 2.0 * dt / 3_600_000.0
            absChange += abs(speed - before); changeMs += dt
            if (before >= DriveAnalysis.MOVING_KMH || moving) { movingMs += dt; movingKmhMs += (before + speed) / 2.0 * dt }
            if (before >= DriveAnalysis.MOVING_KMH && !moving) stops++
        }
        prevAt = atMs; prevSpeed = speed
        facts.odometerKm?.let { lastOdo = it; if (firstOdo == null) firstOdo = it }
        range(facts)?.let { lastRange = it; if (startRange == null) startRange = it }
        if (moving) {
            lastMovingMs = atMs
            if (speed > maxKmh) maxKmh = speed
        }
        val start = startMs ?: return null
        val minutes = ((lastMovingMs - start) / 60_000L).toInt()
        if (moving && !underwayAcked && atMs - start >= UNDERWAY_AFTER_MS) return TripEvent.Underway(minutes)
        if (!moving && !endedAcked && minutes >= MIN_TRIP_MIN && atMs - lastMovingMs >= stillMs && atMs - lastMovingMs <= GIVE_UP_MS) {
            return TripEvent.Ended(summary(minutes))
        }
        return null
    }

    private fun summary(minutes: Int): TripSummary {
        val odo = if (firstOdo != null && lastOdo != null && lastOdo!! >= firstOdo!!) lastOdo!! - firstOdo!! else null
        val km = odo?.takeIf { it > 0.0 } ?: integratedKm.takeIf { it > 0.0 }
        val r0 = startRange; val r1 = lastRange
        val ratio = if (km != null && km >= 3.0 && r0 != null && r1 != null && r0 >= r1) (r0 - r1) / km else null
        return TripSummary(
            minutes = minutes,
            distanceKm = km,
            avgKmh = if (movingMs > 0) movingKmhMs / movingMs else null,
            maxKmh = maxKmh.takeIf { it > 0.0 },
            speedChangePerMin = if (changeMs > 60_000L) absChange / (changeMs / 60_000.0) else null,
            rangeUsedPerKm = ratio,
            stops = stops,
        )
    }

    /** True while a trip has just stopped and its thank-you is still to be said (keeps the readings frequent). */
    @Synchronized fun watching(nowMs: Long = System.currentTimeMillis()): Boolean =
        startMs != null && !endedAcked && prevSpeed != null && nowMs - lastMovingMs <= GIVE_UP_MS && prevSpeed!! < DriveAnalysis.MOVING_KMH

    @Synchronized fun ackUnderway() { underwayAcked = true }
    @Synchronized fun ackEnded() { endedAcked = true }

    companion object {
        const val UNDERWAY_AFTER_MS = 90_000L
        const val STILL_MS = 60_000L
        const val GIVE_UP_MS = 15 * 60_000L
        const val MIN_TRIP_MIN = 3
        private const val MAX_GAP_MS = 5 * 60_000L
    }
}

/**
 * What to say about a trip, built only from measured figures: the good things that are really true, and at most one
 * gentle suggestion. Nothing is praised that the numbers do not support. Pure, unit-tested.
 */
object TripCoach {
    const val SMOOTH_PER_MIN = 8.0
    const val JERKY_PER_MIN = 20.0
    const val CALM_TOP_KMH = 115.0
    const val FAST_TOP_KMH = 125.0
    const val EFFICIENT_RATIO = 0.9
    const val THIRSTY_RATIO = 1.3
    const val LOW_RANGE_KM = 60.0

    data class Notes(val wentWell: List<String>, val suggestion: String?)

    fun notes(t: TripSummary): Notes {
        val good = ArrayList<String>()
        val jerk = t.speedChangePerMin
        val enoughToJudge = t.minutes >= 8 && (t.distanceKm ?: 0.0) >= 3.0
        if (enoughToJudge && jerk != null && jerk < SMOOTH_PER_MIN) good += "smooth, gentle acceleration and braking"
        val top = t.maxKmh
        if (enoughToJudge && top != null && top <= CALM_TOP_KMH && (jerk == null || jerk < JERKY_PER_MIN)) good += "a calm pace, never above ${top.roundToInt()} km/h"
        val ratio = t.rangeUsedPerKm
        if (ratio != null && ratio <= EFFICIENT_RATIO) good += "easy on the energy: less range used than the car predicted"
        val tip = when {
            enoughToJudge && jerk != null && jerk >= JERKY_PER_MIN -> "easing off a little earlier before stops and lights, because the car gives energy back while slowing"
            top != null && top >= FAST_TOP_KMH && (t.distanceKm ?: 0.0) >= 10.0 -> "a steady 100 to 110 km/h on the open road saves a lot of energy"
            ratio != null && ratio >= THIRSTY_RATIO && (t.distanceKm ?: 0.0) >= 5.0 -> "a steadier pace would use less energy"
            else -> null
        }
        return Notes(good, tip)
    }

    private fun span(minutes: Int): String = if (minutes >= 60) "${minutes / 60} h${if (minutes % 60 > 0) " ${minutes % 60} min" else ""}" else "$minutes min"

    /** The measured facts for the model to phrase (never to invent from). */
    fun endFacts(t: TripSummary): String = buildString {
        val n = notes(t)
        append(if (t.isLong) "a long trip" else "a short trip").append(" of ").append(span(t.minutes))
        t.distanceKm?.let { append(", about ${it.roundToInt()} km") }
        append(". Things that went well: ")
        append(if (n.wentWell.isEmpty()) "none worth singling out, so just thank them for the drive" else n.wentWell.joinToString("; "))
        append(". ")
        append(if (n.suggestion != null) "One gentle suggestion: ${n.suggestion}" else "No suggestion: do not give any advice")
    }

    fun rangeLowFacts(totalKm: Double, evKm: Double?, fuelKm: Double?): String =
        "about ${totalKm.roundToInt()} km of range left in total" +
            (if (evKm != null && fuelKm != null) " (${evKm.roundToInt()} km electric and ${fuelKm.roundToInt()} km on fuel)" else "")
}
