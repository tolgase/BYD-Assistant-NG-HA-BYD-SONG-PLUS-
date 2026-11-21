package com.bydassistantng.audio

/**
 * The second opinion on a barge-in. [BargeInDetector] can be fooled by a short burst of sound at the
 * start of a reply — the assistant's own voice before the echo canceller has settled, a window or
 * seat-massage motor starting — which sits just above its bar for a fraction of a second. The user's voice
 * can't be told from that at the moment of detection, but a moment later it can: the controller turns the
 * reply's volume right down for a few hundred milliseconds, which takes the echo with it, and this class
 * watches what the mic does next. Speech carries on at full level; a burst or an echo falls away.
 *
 * Feed it one mic RMS per 50ms chunk after [begin].
 *
 * Song PLUS 1.7.8: two things the first version took for granted do not hold on a Song PLUS. The turned-down sound takes
 * a few hundred milliseconds to come out of the speakers (the output's own delay), and until it does the mic still
 * hears the reply at full volume: judged in the first 150 ms, the echo always "confirmed" and replies were cut in
 * mid-sentence. So the first [settleChunks] chunks are not judged at all. And the echo here is as loud as a voice, so
 * even 18 dB down it can stay above [confirmRms]: a chunk only counts as the user when it is also at least
 * [holdFraction] of the level that tripped the detector ([begin]'s argument), which a voice is and a dipped echo is not.
 * Both default to off, which is the first version's behaviour; the conversation sets them.
 */
class DipConfirmer(
    /** How long to watch, in chunks, before deciding it wasn't the user. */
    private val windowChunks: Int = 8,
    /** Loud chunks needed to call it speech. They need not be consecutive: speech dips between words. */
    private val confirmChunks: Int = 3,
    /** What counts as loud. Below the detector's own bar on purpose: the first words were what tripped
     * it, and a quiet talker's next words are no louder; the dip already removed the echo that a lower
     * level could be mistaken for. */
    private val confirmRms: Int = 900,
    /** Chunks after [begin] that are not judged: the dip has not reached the speakers yet. */
    private val settleChunks: Int = 0,
    /** A loud chunk must also be at least this share of the level that tripped the detector (0 = no such rule). */
    private val holdFraction: Double = 0.0,
) {
    enum class Verdict { PENDING, CONFIRMED, REJECTED }

    private var seen = 0
    private var loud = 0
    private var settling = 0
    private var loudFrom = confirmRms

    /** Starts a check. [triggerRms] is the mic level that tripped the detector (0 when it is not known). */
    fun begin(triggerRms: Int = 0) {
        seen = 0
        loud = 0
        settling = settleChunks
        loudFrom = maxOf(confirmRms, (triggerRms * holdFraction).toInt())
    }

    fun onChunk(micRms: Int): Verdict {
        if (settling > 0) {
            settling--
            return Verdict.PENDING
        }
        seen++
        if (micRms >= loudFrom) loud++
        return when {
            loud >= confirmChunks -> Verdict.CONFIRMED
            seen >= windowChunks -> Verdict.REJECTED
            else -> Verdict.PENDING
        }
    }
}
