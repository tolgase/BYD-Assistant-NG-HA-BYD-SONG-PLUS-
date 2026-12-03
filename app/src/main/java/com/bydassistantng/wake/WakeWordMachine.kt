package com.bydassistantng.wake

/** What the wake word is doing. Only [LISTENING] has the microphone open. */
enum class WakeState { OFF, LISTENING, PAUSED, TRIGGERED, COOLDOWN }

/** Why the wake word is not listening, most pressing first (the first that applies is the one shown and logged). */
enum class PauseReason {
    /** The microphone permission is off. */
    NO_PERMISSION,

    /** The detector could not be loaded (or is still loading). */
    ENGINE,

    /** The microphone could not be opened or stopped delivering; retried after a growing wait. */
    MIC_ERROR,

    /** The system handed the microphone to another app and is sending this one silence; retried after a growing wait. */
    SILENCED,

    /** The screen is off: the car is asleep or nobody is there to talk to. */
    SCREEN_OFF,

    /** A phone call is ringing or in progress. */
    PHONE_CALL,

    /** The assistant itself is connecting, listening, thinking or speaking. */
    ASSISTANT,

    /** Another app (the car's own voice assistant, a recorder, the remote agent) has opened the microphone. */
    OTHER_APP,
}

/** Everything outside the wake word that decides whether it may listen, read afresh at each step. */
data class WakeConditions(
    val enabled: Boolean,
    val micPermission: Boolean = true,
    val engineReady: Boolean = true,
    val screenOn: Boolean = true,
    val inCall: Boolean = false,
    val assistantBusy: Boolean = false,
    val otherAppRecording: Boolean = false,
)

/** Kept for tuning: how often the word was taken as said, and how often nobody then spoke. */
data class WakeCounters(val detections: Int = 0, val falseStarts: Int = 0, val suppressed: Int = 0)

/**
 * Song PLUS 1.8.0: the rules of the wake word, with no Android in them so they can be tested as they are.
 *
 * [update] is called a few times a second with the current [WakeConditions] and settles the state; the owner opens the
 * microphone exactly while [shouldCapture] is true. The microphone is given up the moment anything else needs it and is
 * taken back by itself, a moment ([settleMs]) after that thing has finished, so the tail of a phone call, of the
 * assistant's own voice or of another app's recording is never listened to.
 *
 * A detection is accepted only while listening ([onDetection]); it moves to [WakeState.TRIGGERED] until the assistant has
 * taken over, and no second detection is accepted until [cooldownMs] after it, so one "Hey Sofia" can never start two
 * conversations.
 */
class WakeWordMachine(
    private val cooldownMs: Long = COOLDOWN_MS,
    private val triggerGraceMs: Long = TRIGGER_GRACE_MS,
) {
    var state: WakeState = WakeState.OFF
        private set

    /** Why it is paused; kept while it waits out the settle time after the cause has gone. Null in every other state. */
    var reason: PauseReason? = null
        private set

    var counters: WakeCounters = WakeCounters()
        private set

    val shouldCapture: Boolean get() = state == WakeState.LISTENING

    // When the cause of the pause went away (-1 while it is still there), and when listening may start again.
    private var clearedAt = -1L
    private var resumeAt = 0L
    private var cooldownUntil = 0L
    private var triggeredAt = 0L

    // A microphone that failed or was silenced is left alone for a wait that doubles each time, up to a minute.
    private var problem: PauseReason? = null
    private var problemUntil = 0L
    private var problemBackoffMs = PROBLEM_FIRST_WAIT_MS

    /** Restores counters saved by an earlier run. */
    fun restore(saved: WakeCounters) {
        counters = saved
    }

    fun resetCounters() {
        counters = WakeCounters()
    }

    /** Settles the state for the conditions as they are at [now] (elapsed milliseconds). */
    fun update(now: Long, c: WakeConditions): WakeState {
        if (!c.enabled) {
            state = WakeState.OFF
            reason = null
            clearedAt = -1L
            problem = null
            problemBackoffMs = PROBLEM_FIRST_WAIT_MS
            return state
        }
        if (state == WakeState.TRIGGERED) {
            when {
                // Handed over: from here it is an ordinary pause for the assistant.
                c.assistantBusy -> Unit
                // The assistant never started (no key, setup not finished...): back to listening after the cooldown.
                now - triggeredAt >= triggerGraceMs -> state = WakeState.COOLDOWN
                else -> return state
            }
        }
        val blocking = blockingReason(now, c)
        if (blocking != null) {
            state = WakeState.PAUSED
            reason = blocking
            clearedAt = -1L
            return state
        }
        if (state == WakeState.PAUSED) {
            if (clearedAt < 0) {
                clearedAt = now
                resumeAt = now + settleMs(reason)
            }
            if (now < resumeAt) return state
        }
        reason = null
        state = if (now < cooldownUntil) WakeState.COOLDOWN else WakeState.LISTENING
        return state
    }

    private fun blockingReason(now: Long, c: WakeConditions): PauseReason? = when {
        !c.micPermission -> PauseReason.NO_PERMISSION
        !c.engineReady -> PauseReason.ENGINE
        problem != null && now < problemUntil -> problem
        !c.screenOn -> PauseReason.SCREEN_OFF
        c.inCall -> PauseReason.PHONE_CALL
        c.assistantBusy -> PauseReason.ASSISTANT
        c.otherAppRecording -> PauseReason.OTHER_APP
        else -> null
    }

    /**
     * The detector heard the word. True when the assistant should be started: only while listening. Anything else (a
     * result that arrives after the microphone was given up, or inside the cooldown) is counted and dropped.
     */
    fun onDetection(now: Long): Boolean {
        if (state != WakeState.LISTENING) {
            counters = counters.copy(suppressed = counters.suppressed + 1)
            return false
        }
        state = WakeState.TRIGGERED
        reason = null
        triggeredAt = now
        cooldownUntil = now + cooldownMs
        counters = counters.copy(detections = counters.detections + 1)
        return true
    }

    /** The conversation the word started is over; [driverSpoke] false means nobody said anything: a false start. */
    fun onWakeTurnEnded(driverSpoke: Boolean) {
        if (!driverSpoke) counters = counters.copy(falseStarts = counters.falseStarts + 1)
    }

    /** The microphone could not be opened, stopped delivering, or is being fed silence: leave it alone for a while. */
    fun onCaptureProblem(now: Long, kind: PauseReason) {
        problem = kind
        problemUntil = now + problemBackoffMs
        problemBackoffMs = (problemBackoffMs * 2).coerceAtMost(PROBLEM_MAX_WAIT_MS)
    }

    /** The microphone has been delivering sound for a while: the next problem starts from the short wait again. */
    fun onCaptureHealthy() {
        problem = null
        problemBackoffMs = PROBLEM_FIRST_WAIT_MS
    }

    companion object {
        /** No second start within this long of a detection. */
        const val COOLDOWN_MS = 4_000L

        /** How long the assistant has to take over after a detection before listening resumes without it. */
        const val TRIGGER_GRACE_MS = 6_000L

        const val PROBLEM_FIRST_WAIT_MS = 5_000L
        const val PROBLEM_MAX_WAIT_MS = 60_000L

        /** How long after its cause has gone a pause still lasts. */
        fun settleMs(reason: PauseReason?): Long = when (reason) {
            // The done tone and the tail of the assistant's voice in the cabin.
            PauseReason.ASSISTANT -> 1_500L
            // The call's audio path takes a moment to be released.
            PauseReason.PHONE_CALL -> 2_500L
            // The other app may reopen at once (a recogniser between two phrases).
            PauseReason.OTHER_APP -> 2_000L
            PauseReason.SCREEN_OFF -> 1_000L
            else -> 0L
        }
    }
}

/** A microphone stream of another client, as the system lists it. */
data class RecorderSeen(val sessionId: Int, val source: Int)

/**
 * Decides whether the microphone must be left to another app.
 *
 * Any recording that appears makes the wake word give the microphone up at once. One exception keeps this from switching
 * the wake word off for good: a recording that has been there, unchanged, for longer than [toleranceMs] is taken to be
 * an always-on listener (a vendor's own hot-word engine) and is then listened beside rather than waited for. A call's
 * audio is never tolerated, however long it lasts.
 */
class OtherRecorderTracker(private val toleranceMs: Long = TOLERANCE_MS) {
    private val firstSeen = HashMap<Int, Long>()

    fun mustYield(now: Long, others: List<RecorderSeen>): Boolean {
        firstSeen.keys.retainAll(others.map { it.sessionId }.toSet())
        var yield = false
        for (recorder in others) {
            val since = firstSeen.getOrPut(recorder.sessionId) { now }
            if (isCallAudio(recorder.source) || now - since < toleranceMs) yield = true
        }
        return yield
    }

    fun clear() = firstSeen.clear()

    companion object {
        const val TOLERANCE_MS = 60_000L

        // MediaRecorder.AudioSource values, written out so this file needs no Android: VOICE_UPLINK, VOICE_DOWNLINK,
        // VOICE_CALL and VOICE_COMMUNICATION.
        private val CALL_SOURCES = setOf(2, 3, 4, 7)

        fun isCallAudio(source: Int): Boolean = source in CALL_SOURCES
    }
}
