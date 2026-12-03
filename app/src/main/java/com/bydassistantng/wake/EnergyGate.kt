package com.bydassistantng.wake

import kotlin.math.sqrt

/**
 * Lets the detector rest while the cabin is quiet, so the wake word costs next to nothing when nobody is talking.
 *
 * It follows the level of the quiet (the noise floor: quick to fall, slow to rise, so road noise is followed but a
 * sentence is not) and opens when a chunk is clearly louder than it. It then stays open until [hangoverChunks] chunks have
 * passed without such a sound, so the end of the word and the silence after it reach the detector. When it opens, the few
 * chunks from just before are handed over first ([prerollChunks]): the soft start of a word is what tripped it.
 *
 * Erring on the side of open is deliberate: an open gate only costs a little processor time, a closed one costs the word.
 */
class EnergyGate(
    private val openRatio: Float = OPEN_RATIO,
    private val minOpenRms: Float = MIN_OPEN_RMS,
    private val hangoverChunks: Int = HANGOVER_CHUNKS,
    private val prerollChunks: Int = PREROLL_CHUNKS,
) {
    private var floor = -1f
    private var quietChunks = Int.MAX_VALUE / 2
    private val preroll = ArrayDeque<ShortArray>()

    var isOpen = false
        private set

    /** Chunks seen and chunks passed on, for the log (how much of the time the detector worked). */
    var seen = 0L
        private set
    var passed = 0L
        private set

    /** Takes one chunk of 16-bit samples and returns the chunks the detector should be given now, oldest first. */
    fun offer(chunk: ShortArray): List<ShortArray> {
        seen++
        val rms = rmsOf(chunk)
        val loud = floor >= 0f && rms > maxOf(floor * openRatio, minOpenRms)
        floor = when {
            floor < 0f -> rms
            rms < floor -> floor + (rms - floor) * FLOOR_FALL
            else -> floor + (rms - floor) * FLOOR_RISE
        }
        if (loud) quietChunks = 0 else quietChunks++
        val wasOpen = isOpen
        isOpen = quietChunks <= hangoverChunks
        val out: List<ShortArray> = when {
            isOpen && !wasOpen -> preroll.toList() + listOf(chunk)
            isOpen -> listOf(chunk)
            else -> emptyList()
        }
        // Only what was held back is kept for later: a chunk already handed over must never be handed over twice.
        if (out.isEmpty()) {
            preroll.addLast(chunk)
            while (preroll.size > prerollChunks) preroll.removeFirst()
        } else {
            preroll.clear()
        }
        passed += out.size
        return out
    }

    companion object {
        /** A chunk this many times louder than the quiet opens the gate (about 5 dB). */
        const val OPEN_RATIO = 1.8f

        /** ...and at least this loud (16-bit units), so the hiss of a silent input never does. */
        const val MIN_OPEN_RMS = 12f

        /** With 100 ms chunks: 2 s of quiet before it closes, 0.5 s handed over from before it opened. */
        const val HANGOVER_CHUNKS = 20
        const val PREROLL_CHUNKS = 5

        private const val FLOOR_FALL = 0.5f
        private const val FLOOR_RISE = 0.01f

        fun rmsOf(chunk: ShortArray): Float {
            if (chunk.isEmpty()) return 0f
            var sum = 0.0
            for (s in chunk) sum += s.toDouble() * s
            return sqrt(sum / chunk.size).toFloat()
        }
    }
}
