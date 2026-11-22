package com.bydassistantng.drive

import com.bydassistantng.util.AppLogger
import com.bydassistantng.vehicle.StatusFacts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Song PLUS edition: watches the drive while the car is on, so "how am I driving?" can be answered for the last 15 or
 * 30 minutes, the assistant knows how long the ride has been (its manners, see [RideStyle]) and who is on board, and a
 * short tip can be spoken when the drive clearly calls for one (see [DriveTips]).
 *
 * One status reading every [DRIVING_INTERVAL_MS] while moving and every [PARKED_INTERVAL_MS] otherwise — both inside the
 * car helper's own idle time, so it is never restarted for this — and none while a conversation is going on. The samples
 * stay in memory ([DriveLog]): nothing is stored or sent anywhere.
 */
object DriveMonitor {
    private const val TAG = "DriveMonitor"
    const val DRIVING_INTERVAL_MS = 30_000L
    const val PARKED_INTERVAL_MS = 90_000L

    // After the car wakes, the greeting and the first command have the car to themselves for a moment.
    private const val FIRST_DELAY_MS = 45_000L

    // A tip is looked for this often while driving (it is said far less often, see [DriveTips]).
    private const val TIP_CHECK_MS = 5 * 60_000L

    val log = DriveLog()
    val ride = RideTracker()
    val trip = TripTracker()

    /** 1.7.9: notices very fast or restless driving, for the calming word. */
    val calm = CalmCoach()

    // A calming word is not said right after another remark of the companion.
    private const val CALM_AFTER_TIP_MS = 3 * 60_000L

    // How often the time the car was last moving is handed over to be remembered (for the next greeting).
    private const val REMEMBER_MOVING_MS = 60_000L

    /** The last sample taken (who is on board, among others). */
    @Volatile var latest: DriveSample? = null
        private set

    private val lastSaid = HashMap<TipKind, Long>()
    @Volatile private var job: Job? = null

    /**
     * Starts watching (once). [enabled] is asked before every reading (the setting and vehicle control), [busy] says a
     * conversation is under way, and [read] returns the car's status text (see [com.bydassistantng.vehicle.CarStatus]).
     * [tipsEnabled] and [speak] are for the spoken tips: [speak] says an automatic message and returns whether it started.
     */
    fun start(
        scope: CoroutineScope,
        enabled: suspend () -> Boolean,
        busy: () -> Boolean,
        read: suspend () -> String?,
        tipsEnabled: suspend () -> Boolean = { false },
        frequency: suspend () -> DriveTipFrequency = { DriveTipFrequency.NORMAL },
        speak: suspend (DriveTip) -> Boolean = { false },
        // 1.7.9, the calming word: its own switch; [quiet] says not now (a phone call); [calmLine] gives the line to say
        // for a reason, in the driver's language, and [calmSaid] is told the one that was said.
        calmEnabled: suspend () -> Boolean = { false },
        quiet: () -> Boolean = { false },
        calmLine: suspend (CalmReason) -> CalmChoice? = { null },
        calmSaid: (CalmChoice) -> Unit = {},
        // 1.7.9: the car is moving at this time, this many minutes into the ride (remembered for the next greeting).
        onMoving: (Long, Int) -> Unit = { _, _ -> },
    ) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            AppLogger.log(TAG, "Watching the drive")
            delay(FIRST_DELAY_MS)
            var lastSpeed: Double? = null
            var failedInARow = 0
            var lastTipCheck = 0L
            var tripEvent: TripEvent? = null
            var calmDue: CalmDue? = null
            var lastRemembered = 0L
            while (isActive) {
                if (enabled() && !busy()) {
                    val facts = try {
                        StatusFacts.parse(read())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        StatusFacts()
                    }
                    if (facts.hasAny) {
                        val sample = DriveSample(System.currentTimeMillis(), facts)
                        log.add(sample)
                        ride.update(sample.atMs, facts.speedKmh)
                        tripEvent = trip.update(sample.atMs, facts)
                        latest = sample
                        lastSpeed = facts.speedKmh
                        failedInARow = 0
                        calmDue = calm.update(sample.atMs, facts.speedKmh, frequency().gapMult)
                        if ((facts.speedKmh ?: 0.0) >= DriveAnalysis.MOVING_KMH && Math.abs(sample.atMs - lastRemembered) >= REMEMBER_MOVING_MS) {
                            lastRemembered = sample.atMs
                            try {
                                onMoving(sample.atMs, ride.minutes(sample.atMs))
                            } catch (e: Exception) {
                                AppLogger.log(TAG, "Could not remember the drive: $e")
                            }
                        }
                    } else if (++failedInARow == 3) {
                        AppLogger.log(TAG, "The car gave no status three times running — still trying")
                    }
                    val now = System.currentTimeMillis()
                    tripEvent?.let { maybeTripMoment(it, tipsEnabled, frequency, busy, speak) }
                    tripEvent = null
                    // Only on a reading taken just now: a calming word about a minute ago would come too late.
                    calmDue?.let { maybeCalm(it, now, tipsEnabled, calmEnabled, busy, quiet, calmLine, calmSaid, speak) }
                    calmDue = null
                    val moving = (lastSpeed ?: 0.0) >= DriveAnalysis.MOVING_KMH
                    if (moving && now - lastTipCheck >= TIP_CHECK_MS) {
                        lastTipCheck = now
                        maybeTip(now, tipsEnabled, frequency, busy, speak)
                    }
                }
                delay(if ((lastSpeed ?: 0.0) >= DriveAnalysis.MOVING_KMH || trip.watching()) DRIVING_INTERVAL_MS else PARKED_INTERVAL_MS)
            }
        }
    }

    private suspend fun maybeTip(now: Long, tipsEnabled: suspend () -> Boolean, frequency: suspend () -> DriveTipFrequency, busy: () -> Boolean, speak: suspend (DriveTip) -> Boolean) {
        if (!tipsEnabled() || busy()) return
        val freq = frequency()
        val report = DriveAnalysis.analyse(log.snapshot(), 15, now)
        val f = latest?.facts
        val ev = f?.electricRangeKm; val fuel = f?.fuelRangeKm
        val left = if (ev != null || fuel != null) (ev ?: 0.0) + (fuel ?: 0.0) else null
        val tip = synchronized(lastSaid) { DriveTips.pick(report, ride.minutes(now), lastSaid.toMap(), now, freq, left, ev, fuel) } ?: return
        AppLogger.log(TAG, "Drive tip due: ${tip.kind} (${tip.facts})")
        val said = try {
            speak(tip)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.log(TAG, "The drive tip could not be said: $e")
            false
        }
        // Only a tip that was said counts: one that could not start (no connection) is looked at again later.
        if (said) synchronized(lastSaid) { lastSaid[tip.kind] = now }
    }

    /**
     * The calming word: only with the companion and its own switch on, never over a conversation or a phone call, and
     * not right after another remark. How rarely it is due at all is [CalmCoach]'s business.
     */
    private suspend fun maybeCalm(
        due: CalmDue,
        now: Long,
        tipsEnabled: suspend () -> Boolean,
        calmEnabled: suspend () -> Boolean,
        busy: () -> Boolean,
        quiet: () -> Boolean,
        calmLine: suspend (CalmReason) -> CalmChoice?,
        calmSaid: (CalmChoice) -> Unit,
        speak: suspend (DriveTip) -> Boolean,
    ) {
        if (!tipsEnabled() || !calmEnabled() || busy()) return
        if (quiet()) {
            AppLogger.log(TAG, "A calming word was due (${due.reason}) but a call is going on — not said")
            return
        }
        val lastAny = synchronized(lastSaid) { lastSaid.values.maxOrNull() }
        if (lastAny != null && now - lastAny in 0 until CALM_AFTER_TIP_MS) return
        val choice = try {
            calmLine(due.reason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        AppLogger.log(TAG, "Calming word due: ${due.reason} (${due.facts}), line ${choice?.id ?: "left to the assistant"}")
        val said = try {
            speak(DriveTip(TipKind.CALM, due.facts, choice?.text, choice?.writtenIn))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.log(TAG, "The calming word could not be said: $e")
            false
        }
        if (said) {
            calm.said(now)
            synchronized(lastSaid) { lastSaid[TipKind.CALM] = now }
            choice?.let(calmSaid)
        }
    }

    /** A moment of the trip (the send-off, the thank-you), said at most once per trip and never while a conversation is going on. */
    private suspend fun maybeTripMoment(e: TripEvent, tipsEnabled: suspend () -> Boolean, frequency: suspend () -> DriveTipFrequency, busy: () -> Boolean, speak: suspend (DriveTip) -> Boolean) {
        if (!tipsEnabled() || busy()) return
        val tip = when (e) {
            is TripEvent.Underway -> {
                // A send-off only when the companion is not set to "rarely"; otherwise the trip simply goes by quietly.
                if (frequency() == DriveTipFrequency.RARE) { trip.ackUnderway(); return }
                DriveTip(TipKind.TRIP_START, "the drive has just begun")
            }
            is TripEvent.Ended -> DriveTip(TipKind.TRIP_END, TripCoach.endFacts(e.summary))
        }
        AppLogger.log(TAG, "Trip moment due: ${tip.kind} (${tip.facts})")
        val said = try {
            speak(tip)
        } catch (c: CancellationException) {
            throw c
        } catch (x: Exception) {
            AppLogger.log(TAG, "The trip message could not be said: $x")
            false
        }
        if (said) when (e) { is TripEvent.Underway -> trip.ackUnderway(); is TripEvent.Ended -> trip.ackEnded() }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
