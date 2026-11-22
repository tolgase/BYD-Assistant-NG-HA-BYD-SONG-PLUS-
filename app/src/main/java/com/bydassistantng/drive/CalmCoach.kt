package com.bydassistantng.drive

import com.bydassistantng.greeting.SpokenLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class CalmReason {
    /** Very fast for more than a moment, or extremely fast at all. */
    VERY_FAST,

    /** The speed keeps jumping up and down by a lot: hurried, restless driving. */
    RESTLESS,
}

/** The line chosen for a calming word: its id (remembered, so it is not said again soon), its words and their language. */
data class CalmChoice(val id: String, val text: String, val writtenIn: String)

/** A calming word is due now, and what was measured (for the log and for the model, which is told not to say it). */
data class CalmDue(val reason: CalmReason, val facts: String)

/**
 * Song PLUS 1.7.9: notices when the driver is going very fast or driving restlessly, so that the assistant can say one
 * short, warm line to help them ease off. It is advice and nothing else: it reads the speed the car already reports and
 * never touches the car.
 *
 * It is fed with the drive samples, one about every thirty seconds, so it sees the speed over time, not a single hard
 * push on a pedal: "restless" means the speed changed by a lot, both up and down, several times within a few minutes.
 *
 * It is held back hard, because it speaks unprompted to somebody who is driving: nothing in the first minutes of a trip,
 * never more than [Config.perTripCap] times in a trip, and after each line a silence that grows (the cooldown, then twice
 * it). A stop longer than [Config.tripBreakMs] starts a new trip. Pure, unit-tested.
 */
class CalmCoach(private val c: Config = Config()) {
    data class Config(
        /** Going at least this fast … */
        val sustainedKmh: Double = 130.0,
        /** … for at least this long is "very fast". */
        val sustainedMs: Long = 60_000L,
        /** One reading at or above this is enough. */
        val extremeKmh: Double = 150.0,
        /** A change of speed of at least this much between two readings is a swing … */
        val swingKmh: Double = 35.0,
        /** … when the faster of the two is at least this (stop-and-go in town is not restless driving). */
        val swingTopKmh: Double = 80.0,
        /** This many swings, up and down both, within [swingWindowMs] is "restless". */
        val swingsNeeded: Int = 5,
        val swingWindowMs: Long = 5 * 60_000L,
        /** Two readings further apart than this are not compared. */
        val maxPairGapMs: Long = 60_000L,
        /** The silence after a calming line; after the second line of a trip it is twice this. */
        val cooldownMs: Long = 10 * 60_000L,
        /** How many calming lines a trip can have at most. */
        val perTripCap: Int = 3,
        /** Nothing is said in the first minutes of a trip. */
        val quietStartMs: Long = 3 * 60_000L,
        /** Standing still for longer than this ends the trip. */
        val tripBreakMs: Long = RideTracker.BREAK_MS,
        /** A reading above this is taken for a fault of the reading, not for a speed. */
        val maxPlausibleKmh: Double = 260.0,
    )

    private var tripStartMs: Long? = null
    private var lastMovingMs = 0L
    private var prevAtMs = 0L
    private var prevSpeed: Double? = null
    private var fastSinceMs: Long? = null
    private val swings = ArrayDeque<Pair<Long, Boolean>>()
    private var saidInTrip = 0
    private var lastSaidMs: Long? = null

    /** How many calming lines this trip has had. */
    val saidCount: Int @Synchronized get() = saidInTrip

    private fun forget() {
        tripStartMs = null; prevSpeed = null; fastSinceMs = null; swings.clear(); saidInTrip = 0; lastSaidMs = null
    }

    /**
     * Takes one reading of the speed and says whether a calming line is due now. A reading that is missing or impossible
     * is no reading: nothing is concluded from it, and what came before it is not joined to what comes after.
     * [gapMult] stretches the silences (the companion's "how often" setting).
     */
    @Synchronized
    fun update(atMs: Long, speedKmh: Double?, gapMult: Double = 1.0): CalmDue? {
        val speed = speedKmh?.takeIf { it >= 0.0 && it <= c.maxPlausibleKmh }
        if (speed == null) {
            prevSpeed = null
            fastSinceMs = null
            return null
        }
        // A clock that went back would make every duration wrong.
        if (atMs < prevAtMs) forget()
        val moving = speed >= DriveAnalysis.MOVING_KMH
        if (moving) {
            if (tripStartMs == null || atMs - lastMovingMs > c.tripBreakMs) {
                forget()
                tripStartMs = atMs
            }
            lastMovingMs = atMs
        }
        val before = prevSpeed
        val joined = before != null && atMs - prevAtMs in 1..c.maxPairGapMs
        if (joined && abs(speed - before!!) >= c.swingKmh && max(speed, before) >= c.swingTopKmh) swings.addLast(atMs to (speed > before))
        while (swings.isNotEmpty() && atMs - swings.first().first > c.swingWindowMs) swings.removeFirst()
        fastSinceMs = when {
            speed < c.sustainedKmh -> null
            fastSinceMs == null || !joined -> atMs
            else -> fastSinceMs
        }
        prevAtMs = atMs
        prevSpeed = speed

        val start = tripStartMs ?: return null
        if (!moving || atMs - start < c.quietStartMs || saidInTrip >= c.perTripCap) return null
        lastSaidMs?.let { if (atMs - it < (c.cooldownMs * gapMult * saidInTrip).toLong()) return null }

        if (speed >= c.extremeKmh) return CalmDue(CalmReason.VERY_FAST, "about ${speed.roundToInt()} km/h")
        val since = fastSinceMs
        if (since != null && atMs - since >= c.sustainedMs) {
            return CalmDue(CalmReason.VERY_FAST, "at or above ${c.sustainedKmh.roundToInt()} km/h for ${(atMs - since) / 1000} seconds, now about ${speed.roundToInt()} km/h")
        }
        if (swings.size >= c.swingsNeeded && swings.any { it.second } && swings.any { !it.second }) {
            return CalmDue(CalmReason.RESTLESS, "the speed jumped up or down by ${c.swingKmh.roundToInt()} km/h or more ${swings.size} times in the last ${c.swingWindowMs / 60_000} minutes")
        }
        return null
    }

    /** A calming line was said at [atMs]: the silence starts, and the swings seen so far are done with. */
    @Synchronized
    fun said(atMs: Long) {
        saidInTrip++
        lastSaidMs = atMs
        swings.clear()
    }
}

/** The calming lines: a little wisdom and a little humour, never a warning, an order or a reproach. */
object CalmLines {
    private fun l(id: String, en: String, fr: String, ar: String, tn: String) = SpokenLine(id, en, fr, ar, tn)

    val VERY_FAST = listOf(
        l("fast.1", "Easy does it — the road will still be there in five minutes.", "Tout doux — la route sera encore là dans cinq minutes.", "على مهلك، الطريق لن يهرب.", "بالشوية بالشوية، الثنية ما تهربش."),
        l("fast.2", "Five minutes saved aren't worth the calm we'd lose — let's ease off a touch.", "Cinq minutes gagnées ne valent pas le calme perdu — levons un peu le pied.", "خمس دقائق نربحها لا تساوي الهدوء الذي نخسره، لنخفّف قليلاً.", "خمسة دقايق نربحوهم ما يسواوش الرزانة اللي نخسروها، ننقصو شوية."),
        l("fast.3", "Someone is waiting to see you arrive, not to see you hurry.", "Quelqu'un vous attend à l'arrivée, pas au chronomètre.", "هناك من ينتظر وصولك، لا سرعتك.", "فما شكون يستنى فيك توصل، موش تزرب."),
        l("fast.4", "Slow and steady wins the race — and gets to enjoy the view.", "Rien ne sert de courir, il faut partir à point — et profiter du paysage.", "في التأنّي السلامة، وفي الطريق ما يستحقّ التأمّل.", "اللي يمشي بالشوية يوصل، ويتفرّج في الثنية زادة."),
        l("fast.5", "We're flying a little — let's come back down to cruising altitude.", "On vole un peu — redescendons à l'altitude de croisière.", "نحن نطير قليلاً، لنعد إلى ارتفاع الرحلة الهادئ.", "رانا طايرين شوية، نرجعو للارتفاع الرايض."),
        l("fast.6", "A light foot makes a long road short.", "Pied léger, route légère.", "القدم الهادئة تقصّر الطريق الطويل.", "الساق الرايضة تقصّر الثنية الطويلة."),
        l("fast.7", "The best drivers are never in a hurry — and you're one of them.", "Les meilleurs conducteurs ne sont jamais pressés — et vous en faites partie.", "أفضل السائقين لا يستعجلون، وأنت منهم.", "أحسن الشوافرية ما يزربوش، وإنت منهم."),
        l("fast.8", "Let's give a few minutes back to the road — we have time.", "Rendons quelques minutes à la route — on a le temps.", "لنمنح الطريق بضع دقائق، فالوقت معنا.", "نعطيو للثنية دقايق أخرى، الوقت معانا."),
    )

    val RESTLESS = listOf(
        l("restless.1", "Let's breathe out and let the car glide for a while.", "On souffle un coup et on laisse la voiture glisser un moment.", "لنأخذ نفساً عميقاً ونترك السيارة تنساب قليلاً.", "ناخذو نفس ونخليو الكرهبة تنساب شوية."),
        l("restless.2", "Smooth is fast too — the gentle way gets us there just as well.", "La douceur, c'est aussi de la vitesse — on arrivera tout aussi bien.", "الهدوء سرعة أيضاً، وسنصل بالراحة نفسها.", "الرزانة سرعة زادة، نوصلو كيف كيف."),
        l("restless.3", "Busy road, calm driver — that's the winning combination.", "Route agitée, conducteur serein — c'est la combinaison gagnante.", "طريق مزدحم وسائق هادئ، تلك هي المعادلة الرابحة.", "ثنية معجوقة وسوّاق رايض، هاذي هي الرابحة."),
        l("restless.4", "The others can keep their hurry; we'll keep our calm.", "Laissons leur hâte aux autres, gardons notre calme.", "ليحتفظ الآخرون بعجلتهم، ونحتفظ نحن بهدوئنا.", "خلي الزربة للناس الأخرى، وأحنا نشدّو في الرزانة."),
        l("restless.5", "A steady pace is kind to you, to the car and to the battery.", "Une allure régulière fait du bien à vous, à la voiture et à la batterie.", "الإيقاع الثابت رفيق بك وبالسيارة وبالبطارية.", "المشية الرايضة تريّحك وتريّح الكرهبة والبطارية."),
        l("restless.6", "There's no trophy at the next light — let's roll up to it gently.", "Pas de trophée au prochain feu — arrivons-y en douceur.", "لا كأس عند الإشارة القادمة، لنصل إليها بهدوء.", "ما فما حتى كاس في الضو الجاي، نوصلولو بالشوية."),
        l("restless.7", "Patience is a short cut too.", "La patience aussi est un raccourci.", "الصبر طريق مختصر أيضاً.", "الصبر زادة ثنية قصيرة."),
        l("restless.8", "Let's swap the hurry for a good song and an easy pace.", "Échangeons la hâte contre une bonne chanson et une allure tranquille.", "لنستبدل العجلة بأغنية جميلة وسير هادئ.", "نبدلو الزربة بغناية باهية ومشية رايضة."),
    )

    fun forReason(reason: CalmReason): List<SpokenLine> = when (reason) {
        CalmReason.VERY_FAST -> VERY_FAST
        CalmReason.RESTLESS -> RESTLESS
    }

    val ALL: List<SpokenLine> get() = VERY_FAST + RESTLESS
}
