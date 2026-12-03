package com.bydassistantng.intercom

/**
 * Song PLUS 1.7.13: the pure rules and orchestration for playing an intercom clip on the cars exterior
 * (AVAS / pedestrian-warning) speaker. Kept free of Android so the safeguards can be unit-tested on their own.
 *
 * The exterior speaker is the pedestrian-warning device, so taking it over is fenced three ways:
 *  - **Parked only.** It is never taken over while the car is moving (or when we cannot tell it is stationary).
 *  - **Time cap.** It is held no longer than the clip plus a small margin, and never past the helpers hard limit.
 *  - **Auto-restore.** Whatever happens — normal finish, error, or timeout — the speaker (and the cabin mute state
 *    it changed) is always put back, so the pedestrian warning is never left disabled.
 *
 * If the exterior speaker is not this cars verified feature, nothing is touched and the owner is told so (we
 * refuse rather than surprise them with indoor audio).
 */
object OutsideClipGuard {
    /** The longest the exterior speaker may ever be held, mirroring the helpers own hard cap (ExteriorSpeakerGuard.MAX_ON_MS). */
    const val MAX_HOLD_MS = 60_000L

    /** A little past the clip, so the tail is not clipped before the switch goes back. */
    const val MARGIN_MS = 1_500L

    /** The app-side hold cap for a clip of [clipDurationMs]: the clip plus a margin, never past [MAX_HOLD_MS]. */
    fun holdCapMs(clipDurationMs: Long): Long = (clipDurationMs.coerceAtLeast(0L) + MARGIN_MS).coerceAtMost(MAX_HOLD_MS)
}

/**
 * The exterior speaker as the intercom clip player uses it. The real one wraps the apps own
 * `ExteriorSpeaker`; a fake stands in for it in tests, so the open/play/always-close orchestration is checked
 * without a car.
 */
interface ExteriorClipSink {
    /** Whether this car names the exterior-speaker feature the way it was verified (ExteriorSpeakerSwitch.isOnThisCar()). */
    val availableOnThisCar: Boolean

    /** Switches the car over to the exterior speaker; false when it could not be done (nothing is left on). */
    suspend fun open(): Boolean

    /** Plays [pcm] (24 kHz mono 16-bit) outside at [volumePercent], for no longer than [holdCapMs]. May throw. */
    suspend fun play(pcm: ByteArray, volumePercent: Int, holdCapMs: Long)

    /** Puts the exterior speaker (and the cabin mute state it changed) back. Must be safe to call at any time. */
    fun close()
}

/** Why an outside clip was not played, for the log and the server/agent side. */
sealed interface OutsideClipResult {
    object Played : OutsideClipResult
    data class Refused(val reason: String) : OutsideClipResult
}

object OutsideClipPlayback {
    const val REASON_NOT_AVAILABLE = "exterior speaker not available on this car"
    const val REASON_NOT_PARKED = "the car is not parked (never over the pedestrian warning while moving)"
    const val REASON_COULD_NOT_OPEN = "could not switch to the exterior speaker"

    /**
     * Runs the full guarded playback. [parked] is null when it cannot be told (treated as "not parked", so we refuse).
     * [close] is always called after a successful [open], on normal finish, on error and on a thrown timeout alike.
     */
    suspend fun run(
        sink: ExteriorClipSink,
        parked: Boolean?,
        pcm: ByteArray,
        clipDurationMs: Long,
        volumePercent: Int,
    ): OutsideClipResult {
        // Order matters: availability first (so a car without the feature is told so), then the parked gate,
        // before anything at all is switched on.
        if (!sink.availableOnThisCar) return OutsideClipResult.Refused(REASON_NOT_AVAILABLE)
        if (parked != true) return OutsideClipResult.Refused(REASON_NOT_PARKED)
        if (pcm.isEmpty()) return OutsideClipResult.Refused("nothing to play")

        val cap = OutsideClipGuard.holdCapMs(clipDurationMs)
        if (!sink.open()) return OutsideClipResult.Refused(REASON_COULD_NOT_OPEN)
        // From here the speaker is on: it MUST be put back whatever happens.
        try {
            sink.play(pcm, volumePercent, cap)
            return OutsideClipResult.Played
        } finally {
            sink.close()
        }
    }
}
