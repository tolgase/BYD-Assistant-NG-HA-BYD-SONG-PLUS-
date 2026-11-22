package com.bydassistantng.drive

enum class TipKind {
    BREAK, SPEED, SMOOTH, CONSUMPTION, EV_IN_TOWN, AC_HEAVY, STEADY_GOOD,
    /** 1.7.4: a send-off a minute or two into a drive. */
    TRIP_START,
    /** 1.7.4: on a long drive, a stop for a stretch and a drink before the two-hour break is due. */
    LONG_STOP,
    /** 1.7.4: the range left is getting short: time to plan a fuel or charging stop. */
    RANGE_LOW,
    /** 1.7.4: the trip is over: thank the driver, based on how the drive really went. */
    TRIP_END,
    /** 1.7.9: a calming word when the driver is going very fast or driving restlessly (see [CalmCoach]). */
    CALM,
}

/**
 * Song PLUS 1.7.1: how often the driver companion speaks. [NORMAL] is the original pacing; [RARE] holds back further,
 * [OFTEN] lets it chime in more readily. The multipliers scale the quiet-period gaps, never the two-hour safety break.
 */
enum class DriveTipFrequency(val firstMult: Double, val gapMult: Double) {
    RARE(1.6, 1.8),
    NORMAL(1.0, 1.0),
    OFTEN(0.6, 0.55),
}

/** Song PLUS 1.7.1: how much the companion says. Only the word budget changes; it is always one friendly sentence. */
enum class DriveTipVerbosity(val maxWords: Int) {
    BRIEF(12),
    NORMAL(20),
    CHATTY(30),
}

/** One tip worth saying now, and the measured facts behind it (for the model to phrase, never to invent). */
data class DriveTip(
    val kind: TipKind,
    val facts: String,
    /** 1.7.9: a hand-written line to say (in these words or close to them), and the language it is written in. */
    val line: String? = null,
    val lineWrittenIn: String? = null,
)

/**
 * Song PLUS edition: whether the drive so far calls for a spoken word, and which. Spoken unprompted while driving, so it
 * is held back hard: nothing in the first [FIRST_AFTER_MIN] minutes of a ride, at most one tip every [MIN_GAP_MS], the same
 * kind not again within [SAME_KIND_GAP_MS], and only on measurements clearly past a threshold. A break after two hours
 * comes first, as a matter of safety. [freq] scales the quiet-period gaps. Pure, unit-tested.
 */
object DriveTips {
    const val FIRST_AFTER_MIN = 10
    const val MIN_GAP_MS = 25 * 60_000L
    const val SAME_KIND_GAP_MS = 60 * 60_000L
    const val BREAK_AFTER_MIN = 120
    const val BREAK_REPEAT_MS = 45 * 60_000L
    const val LONG_STOP_AFTER_MIN = 75
    const val LONG_STOP_REPEAT_MS = 60 * 60_000L
    const val RANGE_REPEAT_MS = 40 * 60_000L

    const val FAST_KMH = 118.0
    const val JERKY_KMH_PER_MIN = 20.0
    const val HIGH_RANGE_RATIO = 1.3
    const val TOWN_KMH = 50.0
    const val TOWN_BATTERY_PERCENT = 30.0

    // Companion additions (1.7.1): A/C a clear draw, and the occasional word of encouragement for a genuinely good stretch.
    const val AC_HEAVY_SHARE = 0.6
    const val AC_HEAVY_RATIO = 1.15
    const val STEADY_RATIO = 0.9
    const val STEADY_JERK = 8.0
    const val STEADY_MIN_KMH = 70.0
    const val STEADY_MAX_KMH = 115.0

    /** The tip to say now, or null. [lastSaid] is when each kind was last said (wall-clock ms). */
    fun pick(
        report: DriveReport,
        rideMinutes: Int,
        lastSaid: Map<TipKind, Long>,
        nowMs: Long,
        freq: DriveTipFrequency = DriveTipFrequency.NORMAL,
        rangeLeftKm: Double? = null,
        evRangeKm: Double? = null,
        fuelRangeKm: Double? = null,
    ): DriveTip? {
        val firstAfter = (FIRST_AFTER_MIN * freq.firstMult).toInt()
        val minGap = (MIN_GAP_MS * freq.gapMult).toLong()
        val sameGap = (SAME_KIND_GAP_MS * freq.gapMult).toLong()

        if (rideMinutes < firstAfter) return null
        val lastAny = lastSaid.values.maxOrNull()
        if (lastAny != null && nowMs - lastAny < minGap) return null
        fun fresh(kind: TipKind, gap: Long = sameGap) = lastSaid[kind]?.let { nowMs - it >= gap } ?: true

        if (rideMinutes >= BREAK_AFTER_MIN && fresh(TipKind.BREAK, BREAK_REPEAT_MS)) {
            val h = rideMinutes / 60
            val m = rideMinutes % 60
            return DriveTip(TipKind.BREAK, "they have been driving for $h h${if (m > 0) " $m min" else ""} without a long stop")
        }
        if (rangeLeftKm != null && rangeLeftKm < TripCoach.LOW_RANGE_KM && fresh(TipKind.RANGE_LOW, RANGE_REPEAT_MS)) {
            return DriveTip(TipKind.RANGE_LOW, TripCoach.rangeLowFacts(rangeLeftKm, evRangeKm, fuelRangeKm))
        }
        if (rideMinutes >= LONG_STOP_AFTER_MIN && rideMinutes < BREAK_AFTER_MIN && fresh(TipKind.LONG_STOP, LONG_STOP_REPEAT_MS)) {
            return DriveTip(TipKind.LONG_STOP, "they have been driving for ${rideMinutes / 60} h ${rideMinutes % 60} min")
        }
        if (!report.enoughData) return null
        val window = "over the last ${report.windowMinutes} minutes"
        val avg = report.avgMovingSpeedKmh
        val distance = report.distanceKm ?: 0.0

        if (avg != null && avg >= FAST_KMH && fresh(TipKind.SPEED)) {
            return DriveTip(TipKind.SPEED, "average moving speed ${avg.toInt()} km/h $window")
        }
        val jerk = report.speedChangePerMin
        if (jerk != null && jerk >= JERKY_KMH_PER_MIN && distance >= 2.0 && (report.stoppedShare ?: 0.0) < 0.7 && fresh(TipKind.SMOOTH)) {
            return DriveTip(TipKind.SMOOTH, "the speed changed by about ${jerk.toInt()} km/h every minute $window")
        }
        val ratio = report.rangeUsedPerKm
        if (ratio != null && ratio >= HIGH_RANGE_RATIO && distance >= 5.0 && fresh(TipKind.CONSUMPTION)) {
            return DriveTip(TipKind.CONSUMPTION, "about ${"%.1f".format(java.util.Locale.ROOT, ratio)} km of range used per km driven $window")
        }
        val fuel = report.fuelRangeUsedKm
        val battery = report.batteryPercent
        if (fuel != null && fuel >= 2.0 && avg != null && avg < TOWN_KMH && battery != null && battery >= TOWN_BATTERY_PERCENT &&
            fresh(TipKind.EV_IN_TOWN)
        ) {
            return DriveTip(TipKind.EV_IN_TOWN, "fuel was used at town speeds (about ${avg.toInt()} km/h) with the battery at ${battery.toInt()} percent")
        }
        val ac = report.acOnShare
        if (ac != null && ac >= AC_HEAVY_SHARE && ratio != null && ratio >= AC_HEAVY_RATIO && distance >= 5.0 && fresh(TipKind.AC_HEAVY)) {
            return DriveTip(TipKind.AC_HEAVY, "the air conditioning was on about ${(ac * 100).toInt()} percent of the time while this stretch used more range than expected")
        }
        // A word of encouragement, lowest priority: only a genuinely smooth, better-than-expected stretch, and rarely.
        if (ratio != null && ratio <= STEADY_RATIO && jerk != null && jerk < STEADY_JERK && avg != null &&
            avg in STEADY_MIN_KMH..STEADY_MAX_KMH && distance >= 15.0 && fresh(TipKind.STEADY_GOOD, sameGap * 2)
        ) {
            return DriveTip(TipKind.STEADY_GOOD, "a smooth, steady ${avg.toInt()} km/h using less range than the car predicted $window")
        }
        return null
    }
}

/** Song PLUS edition: the automatic message that has the assistant say one drive tip. Pure, unit-tested. */
object DriveTipPrompt {
    fun build(tip: DriveTip, language: String?, verbosity: DriveTipVerbosity = DriveTipVerbosity.NORMAL): String =
        if (tip.kind == TipKind.CALM) calm(tip, language) else remark(tip, language, verbosity)

    /** 1.7.9: the calming word. One sentence, a given line when there is one, and never a warning or a number. */
    private fun calm(tip: DriveTip, language: String?): String = buildString {
        append("This is an automatic message, not the driver speaking: the car is moving and the driver seems to be in a hurry. ")
        append("Say ONE short, warm sentence to help them ease off, then stop. ")
        if (tip.line != null) {
            append("Say this line, in these words or very close to them")
            if (tip.lineWrittenIn != null) append(" (it is written in ${tip.lineWrittenIn}; say it naturally in the language you are speaking)")
            append(": «${tip.line}». ")
        } else {
            append("Make it a little wisdom or light humour about there being no hurry. ")
        }
        append("Sound like a calm friend in the next seat: never a warning, an order, a reproach or a lecture, and nothing ")
        append("about rules, fines, danger or accidents. ")
        append("(What was measured, for you only: ${tip.facts}.) Do not greet, do not ask anything, and do not say any number. ")
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }

    private fun remark(tip: DriveTip, language: String?, verbosity: DriveTipVerbosity): String = buildString {
        val ended = tip.kind == TipKind.TRIP_END
        append("This is an automatic message, not the driver speaking: ")
        append(if (ended) "the trip has just ended and the car is standing still, and you are thanking the driver. " else "the car is moving and you are giving the driver one short, friendly remark. ")
        append(if (ended) "Say at most TWO short sentences (about ${verbosity.maxWords * 2} words in all), then stop. The point: "
               else "Say ONE sentence of at most ${verbosity.maxWords} words, then stop. The point: ")
        append(
            when (tip.kind) {
                TipKind.BREAK -> "suggest a short break to stretch and rest soon"
                TipKind.SPEED -> "keeping to a steady 100 to 110 km/h would save a lot of fuel"
                TipKind.SMOOTH -> "gentler acceleration and easing off early before stops saves energy, because the car recovers it when slowing"
                TipKind.CONSUMPTION -> "this stretch is using more energy than the car expected, and a smoother, steadier pace would help"
                TipKind.EV_IN_TOWN -> "in town, driving on electric while the battery has charge is the most economical"
                TipKind.AC_HEAVY -> "the air conditioning is a real draw on the range, and a degree or two less would stretch it further"
                TipKind.STEADY_GOOD -> "a warm word that this has been a smooth, efficient stretch and it shows"
                TipKind.TRIP_START -> "a warm, light send-off for the drive, like a friend waving goodbye; no advice"
                TipKind.LONG_STOP -> "on a long drive a short stop soon for a stretch and a drink would feel good, said gently and without any hurry"
                TipKind.RANGE_LOW -> "the range left is getting short, so a fuel or charging stop is worth planning soon, said calmly"
                TipKind.CALM -> "help the driver ease off, warmly"
                TipKind.TRIP_END -> "warmly thank the driver for the drive and wish them well; praise ONLY the things listed as having gone well, in your own words, and never praise anything else; if a gentle suggestion is listed add it kindly in one short clause; if none is listed give no advice"
            },
        )
        append(" (what was measured: ${tip.facts}). Sound like a friend, never like a warning or a lecture. ")
        append(if (tip.kind == TipKind.TRIP_START) "Do not ask anything, and do not mention numbers. " else "Do not greet, do not ask anything, and say a number only if it helps. ")
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }
}
